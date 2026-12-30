package com.wutflow.app.gardens

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

/**
 * A private bounded local report. The frame ID, observed bounds, normalized
 * decision and actual dispatched pixels are separate fields. An accessibility
 * completion callback is NOT a successful purchase or gameplay receipt.
 * Pictures are opt-in, low-resolution, and never uploaded automatically.
 */
internal class WgActionJournal(private val context: Context) {
    private data class Frame(val observation: WgObservation, val width:Int, val height:Int, val argb:IntArray?)
    private data class Entry(val number:Int,val json:JSONObject,var before:ByteArray?,var after:ByteArray?=null)
    private val entries=ArrayDeque<Entry>()
    private data class ObservationSample(val json:JSONObject,var image:ByteArray?)
    private val observations=ArrayDeque<ObservationSample>()
    private var lastSampleFrame=Long.MIN_VALUE
    private var lastSampleScene:WgScene?=null
    private var latest:Frame?=null
    private var awaitingAfter:Entry?=null
    private var awaitingResult:Entry?=null
    private var sequence=0
    private val session=UUID.randomUUID().toString()
    @Volatile var includeImages:Boolean=false
        set(value) { synchronized(this) { field=value; if(!value) { latest=latest?.copy(argb=null); entries.forEach { it.before=null; it.after=null }; observations.forEach { it.image=null } } } }

    @Synchronized fun recordObservation(o:WgObservation,width:Int,height:Int,argb:IntArray?=null) {
        if(o.packageName!=WgEngine.PACKAGE || width<=0 || height<=0) { latest=null;return }
        val f=Frame(o,width,height,argb?.takeIf { includeImages && it.size.toLong()==width.toLong()*height && it.size<=12_000_000 })
        val previous=awaitingAfter
        if(previous!=null && o.frameId>previous.json.getLong("beforeFrameId")) {
            previous.json.put("nextObservation",summary(f))
            previous.after=jpeg(f)
            awaitingAfter=null
        }
        latest=f
        // Even when the engine cannot authorize an action, preserve a few
        // observation windows for visual correction. Never retain unbounded frames.
        if(lastSampleScene!=o.scene || lastSampleFrame==Long.MIN_VALUE || o.frameId-lastSampleFrame>=3000L) {
            observations.addLast(ObservationSample(summary(f),jpeg(f)))
            lastSampleFrame=o.frameId;lastSampleScene=o.scene
            while(observations.size>8)observations.removeFirst()
        }
    }

    @Synchronized fun recordDispatch(o:WgObservation,a:WgAction,points:List<WgPixel>,width:Int,height:Int) {
        val f=latest?.takeIf { it.observation.frameId==o.frameId } ?: Frame(o,width,height,null)
        val raw=when(a){is WgAction.Tap->listOf(a.point);is WgAction.Swipe->listOf(a.from,a.to)}
        val detected=a.control?.let { o.controlBounds[it] }
        val item=JSONObject().put("sequence",++sequence).put("beforeFrameId",o.frameId)
            .put("beforeObservation",summary(f)).put("action",if(a is WgAction.Tap)"tap" else "swipe")
            .put("control",a.control?.name?:JSONObject.NULL).put("detectedBounds",detected?.let(::bounds)?:JSONObject.NULL)
            .put("requestedNormalized",JSONArray(raw.map(::point)))
            .put("actionBounds",JSONArray(raw.map { p -> (detected ?: o.board.singleOrNull{it.point==p}?.bounds)?.let(::bounds) ?: JSONObject.NULL }))
            .put("requestedDisplayPixels",JSONArray(points.map { JSONObject().put("x",it.x).put("y",it.y) }))
            .put("screenWidth",width).put("screenHeight",height)
            .put("gestureResult","pending")
        val entry=Entry(sequence,item,jpeg(f))
        entries.addLast(entry);awaitingAfter=entry;awaitingResult=entry
        while(entries.size>24)entries.removeFirst()
    }

    @Synchronized fun recordResult(ok:Boolean,reason:String) {
        awaitingResult?.json?.let { result ->
            result.put("gestureResult",if(ok)"completed" else "unverified")
                .put("gestureDetail",reason.take(120))
                .put("completedDispatchPixels",if(ok) result.getJSONArray("requestedDisplayPixels") else JSONObject.NULL)
        }
        awaitingResult=null
    }

    private fun point(p:WgPoint)=JSONObject().put("x",p.x).put("y",p.y)
    private fun bounds(b:WgBounds)=JSONObject().put("left",b.left).put("top",b.top).put("right",b.right).put("bottom",b.bottom)
    private fun summary(f:Frame):JSONObject {
        val o=f.observation
        return JSONObject().put("frameId",o.frameId).put("scene",o.scene.name).put("confidence",o.confidence)
            .put("stable",o.stable).put("width",f.width).put("height",f.height)
            .put("level",o.level?:JSONObject.NULL).put("moves",o.moves?:JSONObject.NULL)
            .put("darts",o.darts?:JSONObject.NULL).put("coins",o.coins?:JSONObject.NULL)
            .put("currency",o.currency.name).put("price",o.price?:JSONObject.NULL)
            .put("targets",JSONObject(o.targets))
            .put("controls",JSONObject().apply { for((key,p) in o.controls)put(key.name,JSONObject()
                .put("center",point(p)).put("bounds",o.controlBounds[key]?.let(::bounds)?:JSONObject.NULL)) })
            .put("board",JSONArray(o.board.take(200).map { c -> JSONObject().put("r",c.row).put("c",c.col)
                .put("label",c.label).put("point",point(c.point)).put("bounds",c.bounds?.let(::bounds)?:JSONObject.NULL).put("confidence",c.confidence)
                .put("layers",c.obstacleLayers).put("targets",JSONArray(c.targetIds.toList())) }))
    }

    private fun jpeg(f:Frame):ByteArray? {
        val data=f.argb?:return null
        if(!includeImages)return null
        return runCatching {
            val ratio=minOf(1.0,720.0/maxOf(f.width,f.height))
            val w=(f.width*ratio).roundToInt().coerceAtLeast(1); val h=(f.height*ratio).roundToInt().coerceAtLeast(1)
            val sampled=IntArray(w*h){i->data[(i/w*f.height/h)*f.width+(i%w*f.width/w)]}
            val b=Bitmap.createBitmap(sampled,w,h,Bitmap.Config.ARGB_8888)
            try { ByteArrayOutputStream().use { out ->
                if(!b.compress(Bitmap.CompressFormat.JPEG,72,out))null
                else out.toByteArray().takeIf { it.size<=200_000 }
            } } finally { b.recycle() }
        }.getOrNull()
    }

    /** Explicit user action. The system chooser is the only sharing path. */
    @Synchronized fun shareIntent():Intent? {
        if(entries.isEmpty() && observations.isEmpty())return null
        return runCatching {
            val folder=File(context.filesDir,"recordings/wg-reports").apply{mkdirs()}
            val output=File(folder,"wg-$session.zip")
            val temp=File(folder,"wg-$session.tmp")
            ZipOutputStream(temp.outputStream()).use { zip ->
                fun add(name:String,bytes:ByteArray){zip.putNextEntry(ZipEntry(name));zip.write(bytes);zip.closeEntry()}
                val report=JSONObject().put("schema",1).put("game","gardenscapes").put("session",session)
                    .put("note","Gesture completion is not verification of gameplay or purchase.")
                    .put("entries",JSONArray(entries.map { it.json }))
                    .put("observationSamples",JSONArray(observations.map { it.json }))
                add("report.json",report.toString(2).toByteArray(Charsets.UTF_8))
                observations.forEachIndexed { i,sample ->
                    sample.image?.takeIf{includeImages}?.let{add("observation-$i.jpg",it)}
                }
                for(entry in entries) {
                    entry.before?.takeIf { includeImages }?.let { add("before-${entry.number}.jpg",it) }
                    entry.after?.takeIf { includeImages }?.let { add("after-${entry.number}.jpg",it) }
                }
            }
            check(temp.renameTo(output))
            val uri=FileProvider.getUriForFile(context,context.packageName+".recordings",output)
            Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type="application/zip";putExtra(Intent.EXTRA_STREAM,uri)
                clipData=ClipData.newRawUri("WG report",uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },"แชร์รายงาน WG").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }.getOrNull()
    }
}
