package com.wutflow.app.block.control

import com.wutflow.app.block.WbRect
import com.wutflow.app.block.model.WbModelFormat
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.PublicKey
import java.security.Signature
import java.util.zip.ZipInputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Actual owner-reviewed, signed positive UI template. No guessed 'game over'
 * regex, color, score or solver result. Template download/import is inert data
 * only, bound to exact game/profile/capture geometry. No default template.
 */
internal class WbGameOverTemplate private constructor(
    val templateSha256:String,private val geometrySha256:String,private val width:Int,private val height:Int,private val region:WbRect,
    private val pixels:ByteArray,private val maxMeanAbs:Int,private val maxDiffPermille:Int
){
    fun match(w:Int,h:Int,p:IntArray,captureSha256:String,currentGeometrySha256:String):WbGameOverTemplateMatch?{
        if(w!=width || h!=height || p.size!=w*h || currentGeometrySha256!=geometrySha256)return null
        val x0=ceil(region.left*w).toInt();val x1=floor(region.right*w).toInt()
        val y0=ceil(region.top*h).toInt();val y1=floor(region.bottom*h).toInt()
        val actual=ByteArray((x1-x0)*(y1-y0));if(actual.size!=pixels.size)return null
        var diff=0L;var outliers=0;var i=0
        for(y in y0 until y1)for(x in x0 until x1){
            val v=p[y*w+x];if(v !in 0..255)return null
            val d=abs(v-(pixels[i].toInt() and 255));actual[i++]=v.toByte()
            diff+=d;if(d>12)outliers++
        }
        if(diff>maxMeanAbs.toLong()*actual.size || outliers*1000L>maxDiffPermille.toLong()*actual.size)return null
        val png=WbEvidenceImage.singleCrop(w,h,p,region)?.png()
        return WbGameOverTemplateMatch(templateSha256,WbModelFormat.sha256(actual),captureSha256,png)
    }
    companion object{
        fun verify(p:WbGameOverTemplatePackage,key:PublicKey?,profile:String,gamePackage:String):WbGameOverTemplate?=runCatching{
            require(key!=null)
            val manifest=p.manifest.copyOf();val sig=p.signature.copyOf();val template=p.template.copyOf()
            val check=Signature.getInstance(WbModelFormat.signAlgorithm(key))
            check.initVerify(key);check.update(manifest);require(check.verify(sig))
            with(WbModelFormat){
                val o=objectOf(manifest)
                require(fields(o)==setOf("schema","kind","runtime","profile_id","game_package","source","review_status",
                    "review_attestation","evidence_sha256","template_sha256","geometry_sha256","width","height","region","max_mean_abs","max_diff_permille"))
                require(integer(o,"schema")==1 && integer(o,"runtime")==RUNTIME && string(o,"kind")=="wb_game_over_template")
                require(id(o,"profile_id")==profile && id(o,"game_package")==gamePackage && string(o,"source")=="real" &&
                    string(o,"review_status")=="verified" && string(o,"review_attestation")=="actual_visible_evidence_reviewed")
                digest(o,"evidence_sha256")
                val hash=digest(o,"template_sha256");require(sha256(template)==hash)
                val w=integer(o,"width");val h=integer(o,"height");require(w in 160..768 && h in 160..768)
                val r=o.getJSONObject("region")
                require(fields(r)==setOf("left","top","right","bottom"))
                val area=WbRect(r.getDouble("left"),r.getDouble("top"),r.getDouble("right"),r.getDouble("bottom"))
                require(area.valid && area.width*w>=12 && area.height*h>=12 && area.width*area.height<=.25)
                val size=(floor(area.right*w).toInt()-ceil(area.left*w).toInt())*(floor(area.bottom*h).toInt()-ceil(area.top*h).toInt())
                require(template.size==size && template.size in 144..65_536)
                require(template.maxOf{it.toInt() and 255}-template.minOf{it.toInt() and 255}>=30){"Flat UI template cannot identify game-over"}
                val mean=integer(o,"max_mean_abs");val ratio=integer(o,"max_diff_permille")
                require(mean in 0..4 && ratio in 0..25)
                WbGameOverTemplate(hash,digest(o,"geometry_sha256"),w,h,area,template,mean,ratio)
            }
        }.getOrNull()
    }
}
internal data class WbGameOverTemplatePackage(val manifest:ByteArray,val signature:ByteArray,val template:ByteArray){
    init{require(manifest.size in 1..16_384 && signature.size in 1..1024 && template.size in 1..65_536)}
    companion object{
        fun readZip(input:InputStream):WbGameOverTemplatePackage?=runCatching{
            val all=ByteArrayOutputStream();val b=ByteArray(2048)
            while(true){val n=input.read(b);if(n<0)break;require(all.size()+n<=85_000);all.write(b,0,n)}
            val limits=mapOf("manifest.json" to 16_384,"manifest.sig" to 1024,"template.bin" to 65_536)
            val parts=linkedMapOf<String,ByteArray>()
            ZipInputStream(ByteArrayInputStream(all.toByteArray())).use{z->
                while(true){val e=z.nextEntry?:break;val max=limits[e.name]?:error("Unknown template member")
                    require(!e.isDirectory && e.name !in parts)
                    val out=ByteArrayOutputStream();while(true){val n=z.read(b);if(n<0)break;require(out.size()+n<=max);out.write(b,0,n)}
                    parts[e.name]=out.toByteArray();z.closeEntry()
                }
            }
            require(parts.keys==limits.keys)
            WbGameOverTemplatePackage(parts.getValue("manifest.json"),parts.getValue("manifest.sig"),parts.getValue("template.bin"))
        }.getOrNull()
    }
}
internal class WbGameOverTemplateStore(private val file:File,private val key:PublicKey?,private val profile:String,private val gamePackage:String){
    @Synchronized fun load():WbGameOverTemplate?=runCatching{
        require(file.isFile && file.length() in 16..83_000)
        val p=DataInputStream(ByteArrayInputStream(file.readBytes())).use{i->
            require(i.readInt()==0x57425431)
            fun part(max:Int):ByteArray{val n=i.readInt();require(n in 1..max && n<=i.available());return ByteArray(n).also{i.readFully(it)}}
            WbGameOverTemplatePackage(part(16384),part(1024),part(65536)).also{require(i.available()==0)}
        }
        WbGameOverTemplate.verify(p,key,profile,gamePackage)
    }.getOrNull()
    @Synchronized fun install(input:WbGameOverTemplatePackage):WbGameOverTemplate?=runCatching{
        val p=WbGameOverTemplatePackage(input.manifest.copyOf(),input.signature.copyOf(),input.template.copyOf())
        val verified=WbGameOverTemplate.verify(p,key,profile,gamePackage)?:return null
        val bytes=ByteArrayOutputStream().also{b->DataOutputStream(b).use{o->
            o.writeInt(0x57425431);listOf(p.manifest,p.signature,p.template).forEach{o.writeInt(it.size);o.write(it)}
        }}.toByteArray()
        val dir=file.absoluteFile.parentFile?:error("Missing template path");require(dir.isDirectory || dir.mkdirs())
        val tmp=File.createTempFile("wb-template-",".tmp",dir)
        try{FileOutputStream(tmp).use{it.write(bytes);it.fd.sync()};Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)}
        finally{tmp.delete()}
        verified
    }.getOrNull()
}
