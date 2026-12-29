package com.wutflow.app

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Suggestions from an explicit scan are not confirmed knowledge. Keep a
 * bounded opt-in local tray, separate from VisionStore and ReviewInbox. */
internal data class ScanSuggestion(val key:String,val label:Identity,val score:Double,val image:File)

internal class ScanSuggestionStore(context:Context) {
    private val app=context.applicationContext
    private val prefs=app.getSharedPreferences("scan-learning-v1",Context.MODE_PRIVATE)
    private val dir=File(app.filesDir,"scan-suggestions")
    companion object { private val gate=Any();private const val MAX=24 }
    fun enabled()=prefs.getBoolean("collect",false)
    fun setEnabled(value:Boolean){synchronized(gate){check(prefs.edit().putBoolean("collect",value).commit())}}
    fun all():List<ScanSuggestion> = synchronized(gate){
        dir.listFiles()?.filter{it.name.matches(Regex("[a-f0-9]{64}[.]json"))}?.sortedByDescending{it.lastModified()}
            ?.mapNotNull{meta->runCatching{
                val j=JSONObject(meta.readText());val key=meta.nameWithoutExtension
                val image=File(dir,"$key.png");require(image.isFile && image.length()<=1_118_000)
                ScanSuggestion(key,Identity.parse(j.getJSONObject("label")),j.getDouble("score"),image)
            }.getOrNull()}?.take(MAX).orEmpty()
    }
    fun dismissed(key:String)=prefs.contains("dismissed/$key")
    fun add(key:String,label:Identity,score:Double,frame:HarvestFrame):Boolean = synchronized(gate){
        if(!enabled() || !key.matches(Regex("[a-f0-9]{64}")) || score !in .93..1.00001 || frame.sharpness()<.1)return@synchronized false
        if(prefs.contains("dismissed/$key") || all().any{it.key==key} || all().size>=MAX)return@synchronized false
        dir.mkdirs()
        val image=File(dir,"$key.png");val meta=File(dir,"$key.json")
        val bitmap=Bitmap.createBitmap(frame.rgb,frame.w,frame.h,Bitmap.Config.ARGB_8888)
        try{
            image.outputStream().use{check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
            require(image.length()<=1_118_000)
            meta.writeText(JSONObject().put("score",score).put("label",label.json()).toString())
            true
        }catch(e:Exception){image.delete();meta.delete();false}
        finally{bitmap.recycle()}
    }
    fun remove(key:String)=synchronized(gate){
        if(key.matches(Regex("[a-f0-9]{64}"))){
            File(dir,"$key.json").delete();File(dir,"$key.png").delete()
            // Keep a bounded dismissal history so a rejected guess doesn't
            // immediately reappear; it remains local and never leaves device.
            val old=prefs.all.keys.filter{it.startsWith("dismissed/")}
            val edit=prefs.edit();if(old.size>=256)old.take(64).forEach{edit.remove(it)}
            edit.putBoolean("dismissed/$key",true).apply()
        }
    }
    fun clear()=synchronized(gate){
        all().forEach{remove(it.key)}
    }
}

internal object ScanLearningCollector {
    private val worker=Executors.newSingleThreadExecutor()
    private val gate=Any()
    private var next=0L
    // Used only on clean scan/navigation frames, never picker or gesture frames.
    fun consider(context:Context,scanner:ScreenObjectScan,matches:List<ScanMatch>,mask:ScanBox?,w:Int,h:Int) {
        val app=context.applicationContext
        val store=ScanSuggestionStore(app)
        if(!store.enabled())return
        synchronized(gate){
            val now=SystemClock.elapsedRealtime()
            if(now<next)return
            next=now+10_000L
        }
        val keys=store.all().map{it.key}.toSet()
        if(keys.size>=24)return
        val hit=matches.filter{ScanLearningPolicy.eligible(it,scanner.registration,w,h,mask)}
            .sortedByDescending{it.score}.firstOrNull{val k=ScanLearningPolicy.bucket(it,w,h);k !in keys && !store.dismissed(k)}?:return
        val key=ScanLearningPolicy.bucket(hit,w,h)
        val crop=scanner.reviewCrop(hit)?:return
        worker.execute { runCatching{store.add(key,hit.label,hit.score,crop)} }
    }
}
