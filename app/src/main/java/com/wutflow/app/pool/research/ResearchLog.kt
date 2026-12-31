package com.wutflow.app.pool.research

import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

internal enum class Stream(val path:String,val header:String?=null) {
    RAW("raw_observations.jsonl"),
    POS("ball_positions.csv","t_us,track,number,x,y,radius,confidence"),
    VEL("ball_velocities.csv","t_us,track,from_us,vx,vy,speed,direction_deg,ax,ay,tangential_acceleration,distance"),
    HIT("collision_events.jsonl"), BANK("cushion_events.jsonl"), SHOTS("shots.jsonl"),
    METRICS("runtime_metrics.csv","t_us,capture_fps,frame_time_us,wp_cpu_one_core_pct,wp_pss_kib,available_bytes,total_bytes,game_foreground,game_process,game_pss_kib,game_cpu_pct,free_bytes"),
    ERRORS("errors.log")
}

/** One writer. Rotating blocks bound data at risk and keep heap independent of session length. */
internal class ResearchLog(val dir:File):Closeable {
    private var part=0
    private val open=mutableMapOf<Stream,BufferedWriter>()
    private var lastFlush=0L
    private var start=0L
    init { check(dir.isDirectory || dir.mkdirs()) }
    fun line(type:Stream,line:Any) {
        open.getOrPut(type) { block(dir,type,part).bufferedWriter() }.apply {
            append(line.toString())
            newLine()
        }
    }
    fun tick(us:Long) {
        if (us-lastFlush>=1_000_000) {
            open.values.forEach { it.flush() }
            lastFlush=us
        }
        if (us-start>=30_000_000) {
            close()
            part++
            start=us
        }
    }
    override fun close() {
        var failure:Exception?=null
        open.values.forEach { try { it.close() } catch (e:Exception) { failure=e } }
        open.clear()
        failure?.let { throw it }
    }
    companion object {
        private fun block(dir:File,s:Stream,i:Int)=File(dir,"${s.path}.${i.toString().padStart(8,'0')}")
        fun blocks(dir:File,s:Stream)=dir.listFiles().orEmpty().filter {
            it.name.startsWith(s.path+".") && it.name.substringAfterLast('.').toIntOrNull()!=null
        }.sortedBy { it.name }
        fun rows(dir:File,s:Stream)=blocks(dir,s).asSequence().flatMap { file ->
            // Each block is bounded in time. Close even when the UI requests only a page.
            file.readLines().asSequence()
        }
        fun each(dir:File,s:Stream,visit:(String)->Unit) {
            blocks(dir,s).forEach { file -> file.forEachLine { visit(it) } }
        }
    }
}

internal fun File.save(name:String,value:Any) {
    val temp=File(this,"$name.pending")
    temp.writeText(value.toString())
    check(temp.renameTo(File(this,name)))
}
internal fun File.readJson(name:String)=JSONObject(File(this,name).readText())

internal object ResearchExport {
    private val files=listOf("report.html","summary.json","device_info.json","game_metadata.json",
        "access_capabilities.json","binary_inspection.json","physics_parameters.json","parameter_confidence.json",
        "experiment_results.csv","protocol.json","offline_validation.json","profile_history.json")

    /** Explicit allowlist. Never walk application storage, include Android paths, crash text or inbox payloads. */
    fun write(dir:File,output:OutputStream,includeVideo:Boolean) {
        val summary=dir.readJson("summary.json")
        val video=includeVideo && summary.optBoolean("video_verified")
        val entries=JSONArray()
        ZipOutputStream(output.buffered()).use { zip ->
            fun entry(name:String,write:(OutputStream)->Unit) {
                zip.putNextEntry(ZipEntry(name))
                val digest=MessageDigest.getInstance("SHA-256")
                write(DigestOutputStream(zip,digest))
                zip.closeEntry()
                entries.put(json("name" to name,"sha256" to digest.digest().hex()))
            }
            for (name in files) entry(name) { out -> File(dir,name).inputStream().use { it.copyTo(out) } }
            for (s in Stream.entries) entry(s.path) { out ->
                s.header?.let { out.write((it+"\n").toByteArray()) }
                ResearchLog.blocks(dir,s).forEach { file -> file.inputStream().use { it.copyTo(out) } }
            }
            if (video) {
                zip.setLevel(0)
                entry("capture.mp4") { out -> File(dir,"capture.mp4").inputStream().use { it.copyTo(out) } }
            }
            val manifest=json("schema" to 1,"session" to summary.getString("session"),
                "video_included" to video,"files" to entries,
                "coordinates" to "table heights, x right [0,2], y down [0,1], clockwise degrees",
                "time" to "t_us from first accepted image timestamp. video_pts_us relative to first encoded image",
                "sources" to "DIRECT Android metadata, MEASURED optical observations, INFERRED estimates, UNKNOWN unavailable")
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toString().toByteArray())
            zip.closeEntry()
        }
    }
}
