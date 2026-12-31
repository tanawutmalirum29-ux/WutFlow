package com.wutflow.app.pool.research

import com.wutflow.app.pool.Detection
import com.wutflow.app.pool.Model
import com.wutflow.app.pool.json
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToLong

internal data class RunSettings(val fps:Int,val record:Boolean,val condition:String,val dataset:String) {
    init {
        require(fps in listOf(30,60,90,120) && condition in Protocol.conditions)
        require(dataset=="TRAIN" || dataset=="VALIDATION")
    }
}

internal class FrameClock(val fps:Int) {
    val interval=1_000_000_000L/fps
    private var origin:Long?=null
    private var previous:Long?=null
    private val intervals=ArrayDeque<Long>()
    private var cadence=interval
    var frames=0L
        private set
    var skipped=0L
        private set
    var breaks=0L
        private set
    var elapsed=0L
        private set
    val rate get()=if (elapsed>0) (frames-1)*1e6/elapsed else null
    data class Tick(val us:Long,val deltaUs:Long?,val missed:Long,val discontinuity:Boolean)
    fun accept(ns:Long):Tick? {
        val prev=previous
        if (ns<=0 || prev!=null && ns-prev<interval*.95) { skipped++; return null }
        if (origin==null) origin=ns
        val delta=prev?.let { ns-it }
        elapsed=(ns-requireNotNull(origin))/1000
        val missed=if (delta!=null && delta>interval*1.55) (delta.toDouble()/interval).roundToLong()-1 else 0
        // A 120 Hz request on a sustained 60 Hz display is still usable.
        // Keep requested-slot shortfalls separate from gaps at observed cadence.
        val discontinuity=delta!=null && (delta>cadence*1.65 || delta>120_000_000L)
        if (discontinuity) breaks++
        if (delta!=null && delta<=120_000_000L) {
            intervals.addLast(delta)
            if (intervals.size>15) intervals.removeFirst()
            if (intervals.size>=5) cadence=intervals.sorted()[intervals.size/2]
        }
        previous=ns
        frames++
        return Tick(elapsed,delta?.div(1000),missed,discontinuity)
    }
}

internal class ResearchSession(val log:ResearchLog,val settings:RunSettings,val width:Int,val height:Int) {
    val clock=FrameClock(settings.fps)
    private val dir=log.dir
    private val collector=MotionCollector(log)
    private var visible=0L
    private var videoStart:Long?=null
    private var encoded=0L
    private val start=System.currentTimeMillis()
    init { dir.save("protocol.json",Protocol.plan(settings.condition,settings.dataset)) }

    fun frame(tick:FrameClock.Tick,ns:Long,d:Detection?,issue:String,videoUs:Long?,workUs:Long) {
        val t=tick.us
        if (videoUs==0L) videoStart=t
        if (videoUs!=null) encoded++
        val box=d?.table
        val ui=d?.ui
        log.line(Stream.RAW,json("kind" to "frame","source" to "MEASURED","t_us" to t,
            "image_ns" to ns,"frame_time_us" to tick.deltaUs,"estimated_missing_slots" to tick.missed,
            "cadence_gap" to tick.discontinuity,
            "video_pts_us" to videoUs,"analysis_us" to workUs,"status" to issue,"confidence" to d?.confidence,
            "table_px" to box?.let { JSONArray(listOf(it.l,it.t,it.r,it.b)) },
            "pockets" to d?.let { JSONArray(it.pockets.map { p -> p.point() }) },
            "cue_deg" to ui?.cueAngle,"aim_deg" to ui?.aimAngle,"gauge" to ui?.power,"pull" to ui?.pull,
            "placing" to ui?.placing,"spin_ui" to ui?.spin?.point(),"balls" to d?.balls?.size))
        if (tick.discontinuity) collector.gap(t,"CADENCE_GAP")
        if (d==null || d.balls.isEmpty()) collector.gap(t,"NO_OPTICAL_DATA")
        else {
            visible++
            collector.observe(t,d)
        }
        log.tick(t)
    }

    fun summary()=json("session" to dir.name,"started_wall_ms" to start,"duration_us" to clock.elapsed,
        "requested_fps" to settings.fps,"capture_fps" to clock.rate,"frames" to clock.frames,
        "skipped_timestamps" to clock.skipped,"cadence_gaps" to clock.breaks,"table_frames" to visible,
        "encoder_inputs" to encoded,"width" to width,"height" to height,"samples" to collector.samples,"collisions" to collector.hits,
        "cushions" to collector.banks,"shots" to collector.shots,"dataset" to settings.dataset,
        "condition" to settings.condition,"video_requested" to settings.record,"video_start_us" to videoStart,
        "limits" to "Capture intervals only. Missing slots estimated against request. Motion, impacts, spin UI, stops and pocket candidates are optical evidence, not solver state.")

    fun finish(video:Boolean,reason:String,model:Model?) {
        log.use {
            collector.gap(clock.elapsed,"SESSION_END")
            log.line(Stream.RAW,json("kind" to "end","t_us" to clock.elapsed,"reason" to reason))
        }
        val values=collector.parameters.report()
        dir.save("physics_parameters.json",values)
        dir.save("parameter_confidence.json",collector.parameters.confidence(values))
        val summary=summary().put("video_verified",video).put("end_reason",reason)
        dir.save("profile_history.json",JSONArray())
        evaluate(dir,summary,model)
        dir.save("summary.json",summary)
    }

    companion object {
        fun evaluate(dir:File,summary:JSONObject,model:Model?) {
            val result=OfflineValidation.run(dir,model,summary.getString("dataset"))
            val history=JSONArray(File(dir,"profile_history.json").readText())
            if (model!=null) history.put(json("time_ms" to System.currentTimeMillis(),"profile" to model.json(),
                "endpoint_error_H" to result.getJSONObject("endpoint_error_H"),"excluded" to result.getInt("excluded")))
            dir.save("profile_history.json",history)
            dir.save("offline_validation.json",result)
            val parameters=dir.readJson("physics_parameters.json")
            dir.save("report.html",buildString {
                append("<!doctype html><html lang=th><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>")
                append("<title>WP Physics Research</title><style>body{font:16px system-ui;max-width:70rem;margin:auto;padding:1rem;color:#252247}h1,h2{color:#5947cd}pre{white-space:pre-wrap;overflow-wrap:anywhere;padding:1rem;background:#f3f3fb}</style>")
                append("<h1>WP • Physics Research</h1><p>เวลา t_us เริ่มจากภาพแรก หน่วยระยะ H เท่ากับความสูงผ้า ความเร็ว H/s • มุมตามเข็มนาฬิกา</p>")
                append("<p>อ่านตำแหน่งตามเวลาและ track ใน ball_positions.csv เทียบ video_pts_us ใน raw_observations.jsonl หากแนบวิดีโอ การชนและลงหลุมเป็นข้อสันนิษฐานจากภาพ ค่า UNKNOWN ยังระบุไม่ได้</p>")
                fun section(title:String,data:JSONObject) {
                    append("<h2>$title</h2><pre>")
                    append(data.toString(2).replace("&","&amp;").replace("<","&lt;").replace(">","&gt;"))
                    append("</pre>")
                }
                section("Session",summary)
                section("Access",dir.readJson("access_capabilities.json"))
                section("Game",dir.readJson("game_metadata.json"))
                section("Physics",parameters)
                section("Validation",result)
                section("APK / ELF",dir.readJson("binary_inspection.json"))
                append("</html>")
            })
        }
    }
}
