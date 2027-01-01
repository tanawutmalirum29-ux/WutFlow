package com.wutflow.app.block

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.AtomicFile
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal data class WbConfirmedShape(val packageId:String,val record:WbShapeRecord,val crop:File)
internal data class WbShapeReview(val record:WbShapeRecord,val crop:File)

/** Private, score-free crop store. The accepted viewport frame remains volatile;
 * only the tight observed piece rect is copied. Registry JSON is atomically
 * replaced after all required evidence crops are durable. */
internal class WbShapeRegistryStore(context:Context,private val packageId:String) {
    private val directory=File(root(context),wbSha(packageId))
    private val ledgerFile=File(directory,"registry.json")
    private val ledger=AtomicFile(ledgerFile)
    fun snapshot():WbShapeLedger?=synchronized(lock){runCatching{read()}.getOrNull()}
    private fun read():WbShapeLedger {
        require(WbGeometry.packageAllowed(packageId))
        if(!ledgerFile.exists()&&!File(directory,"registry.json.bak").exists())return WbShapeLedger.empty(packageId)
        val bytes=ledger.readFully();require(bytes.size in 1..MAX_LEDGER_BYTES)
        return WbShapeLedger.parse(JSONObject(bytes.toString(Charsets.UTF_8)),packageId)
    }
    private fun evidencePath(id:String):File {
        require(id.matches(Regex("[0-9a-f]{64}")))
        return File(directory,"$id.png")
    }
    private fun validCrop(file:File):Boolean {
        if(!file.isFile || file.length() !in 1L..MAX_CROP_BYTES.toLong())return false
        val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(file.path,opts)
        return opts.outMimeType=="image/png"&&opts.outWidth in 1..CROP_EDGE&&opts.outHeight in 1..CROP_EDGE
    }
    fun crop(id:String):File?=synchronized(lock){runCatching{evidencePath(id).takeIf(::validCrop)}.getOrNull()}
    fun pendingReview(excluded:Set<String>,onlyUnprompted:Boolean):WbShapeReview?=synchronized(lock){runCatching{
        read().records.values.firstNotNullOfOrNull{r->
            if(r.status!=WbShapeStatus.PENDING||r.shape.id in excluded||onlyUnprompted&&r.promptedAtMs!=null)null
            else evidencePath(r.shape.id).takeIf(::validCrop)?.let{WbShapeReview(r,it)}
        }
    }.getOrNull()}
    fun observe(tray:WbFullTray,atMs:Long,crops:Map<String,Bitmap>):WbShapeLedger?=
        observeWith(crops){it.observe(tray,atMs)}
    fun observeCandidates(pieces:List<WbPieceCandidate>,atMs:Long,crops:Map<String,Bitmap>):WbShapeLedger?=
        observeWith(crops){it.observeCandidates(pieces,atMs)}
    private fun observeWith(crops:Map<String,Bitmap>,update:(WbShapeLedger)->WbShapeLedger):WbShapeLedger?=synchronized(lock){runCatching{
        val before=read();val after=update(before)
        if(after===before)return@synchronized before
        require(directory.isDirectory||directory.mkdirs())
        val fresh=after.records.keys-before.records.keys
        val written=ArrayList<File>()
        try{
            for(id in fresh){
                val image=requireNotNull(crops[id]){"missing_crop"}
                require(image.width in 1..CROP_EDGE && image.height in 1..CROP_EDGE && !image.isRecycled)
                val encoded=ByteArrayOutputStream()
                require(image.compress(Bitmap.CompressFormat.PNG,100,encoded))
                val data=encoded.toByteArray();require(data.size in 1..MAX_CROP_BYTES)
                val file=evidencePath(id)
                atomic(AtomicFile(file),data);written+=file
                require(validCrop(file))
            }
            save(after)
        }catch(error:Exception){
            // Only uncommitted, newly discovered crop files are eligible for cleanup.
            written.forEach{AtomicFile(it).delete()}
            throw error
        }
        after
    }.getOrNull()}
    fun markPrompted(id:String,atMs:Long):WbShapeLedger?=synchronized(lock){runCatching{
        require(validCrop(evidencePath(id))){"missing_evidence"}
        val old=read();val next=old.markPrompted(id,atMs)
        if(next!==old)save(next)
        next
    }.getOrNull()}
    fun review(id:String,choice:WbShapeStatus,atMs:Long):WbShapeLedger?=synchronized(lock){runCatching{
        val old=read()
        require(validCrop(evidencePath(id))){"missing_evidence"}
        val next=old.review(id,choice,atMs)
        save(next);next
    }.getOrNull()}
    fun confirmedExports():List<WbConfirmedShape> = synchronized(lock){runCatching{
        readConfirmed(read())
    }.getOrDefault(emptyList())}
    private fun readConfirmed(state:WbShapeLedger)=state.records.values.mapNotNull{r->
        if(r.status!=WbShapeStatus.CONFIRMED)null
        else evidencePath(r.shape.id).takeIf(::validCrop)?.let{WbConfirmedShape(packageId,r,it)}
    }
    private fun save(state:WbShapeLedger){
        val data=state.json().toString().toByteArray(Charsets.UTF_8)
        require(data.size in 1..MAX_LEDGER_BYTES)
        require(directory.isDirectory||directory.mkdirs())
        atomic(ledger,data)
    }
    private fun atomic(file:AtomicFile,data:ByteArray){
        var stream:FileOutputStream?=null
        try{
            stream=file.startWrite()
            stream.write(data)
            file.finishWrite(stream)
        }catch(ex:Exception){
            stream?.let{file.failWrite(it)}
            throw ex
        }
    }
    companion object {
        private val lock=Any()
        private const val CROP_EDGE=192
        private const val MAX_CROP_BYTES=128*1024
        private const val MAX_LEDGER_BYTES=1024*1024
        private fun root(context:Context)=File(context.applicationContext.filesDir,"wb-shapes-v1")
        fun allConfirmedExports(context:Context):List<WbConfirmedShape> = synchronized(lock){
            root(context).listFiles()?.asSequence()?.filter{it.isDirectory && it.name.matches(Regex("[0-9a-f]{64}"))}
                ?.flatMap{dir->
                    runCatching{
                        val bytes=AtomicFile(File(dir,"registry.json")).readFully()
                        require(bytes.size in 1..MAX_LEDGER_BYTES)
                        val json=JSONObject(bytes.toString(Charsets.UTF_8));val id=json.getString("profile")
                        require(WbGeometry.packageAllowed(id)&&wbSha(id)==dir.name)
                        WbShapeRegistryStore(context,id).readConfirmed(WbShapeLedger.parse(json,id)).asSequence()
                    }.getOrDefault(emptySequence())
                }?.toList().orEmpty()
        }
        /** Must be called only after runtime's final foreground+frame+bubble
         * check; piece rect is relative to the accepted GAME viewport bitmap. */
        fun cropPiece(frame:Bitmap,piece:WbPieceCandidate):Bitmap?=runCatching{
            val r=piece.relative;require(r.valid)
            val x0=ceil(r.left*frame.width).toInt();val y0=ceil(r.top*frame.height).toInt()
            val x1=floor(r.right*frame.width).toInt();val y1=floor(r.bottom*frame.height).toInt()
            require(x0>=0 && y0>=0 && x1<=frame.width && y1<=frame.height &&
                x1-x0>=5 && y1-y0>=5 && r.width*r.height<.15 && piece.rotationToUpright in 0..3)
            var crop=Bitmap.createBitmap(frame,x0,y0,x1-x0,y1-y0)
            require(crop!==frame)
            if(piece.rotationToUpright!=0){
                val matrix=Matrix().apply{postRotate(piece.rotationToUpright*90f)}
                val turned=Bitmap.createBitmap(crop,0,0,crop.width,crop.height,matrix,true)
                if(turned!==crop)crop.recycle()
                crop=turned
            }
            val factor=minOf(1.0,CROP_EDGE.toDouble()/maxOf(crop.width,crop.height))
            if(factor<1.0){
                val small=Bitmap.createScaledBitmap(crop,(crop.width*factor).roundToInt().coerceAtLeast(1),
                    (crop.height*factor).roundToInt().coerceAtLeast(1),true)
                if(small!==crop)crop.recycle()
                crop=small
            }
            crop
        }.getOrNull()
    }
}
