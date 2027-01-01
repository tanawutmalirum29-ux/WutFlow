package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.DataInputStream
import java.nio.ByteBuffer

/** Offline JVM entry point. Feed the exact same decoded BGRA frames to either
 * revision. Input timestamps, never labels or recorded detections, drive WP. */
fun main(args:Array<String>) {
    val input=DataInputStream(System.`in`.buffered())
    val continuous=java.lang.Boolean.getBoolean("wp.replay.session")
    var previous:JSONObject?=null
    var priorEnd=-1L
    var history=PullHistory()
    var routes=RouteHistory()
    var engine:PoolTracker?=null
    for ((part,path) in args.withIndex()) {
        val trace=JSONObject(File(path).readText())
        val event=trace.getJSONArray("events").getJSONObject(0)
        val clip=event.getJSONObject("data")
        require(trace.getJSONObject("settings").getString("game_id")=="pool" &&
            event.getString("type")=="pool_screen" && clip.getString("source")=="screen")
        val resolution=clip.getJSONArray("resolution")
        val w=resolution.getInt(0)
        val h=resolution.getInt(1)
        val bytes=ByteArray(w*h*4)
        val rgb=ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer()
        val frames=clip.getJSONArray("frames")
        val drill=clip.has("aim_drill")
        // Use the position-only reader for manual assist reports. Recorded
        // decisions identify the mode, never the location of a disk or cue.
        val manual=!drill && clip.optJSONObject("capture_settings")?.has("lab")!=true &&
            clip.optJSONArray("decisions")?.let { rows ->
                (0 until rows.length()).any { rows.optJSONObject(it)?.has("turn_signal")==true }
            }==true
        val guard=if (drill) PoolTurnGuard() else null
        var remembered=0
        var usable=0
        // Only a setting recorded before the shot may drive the preview.
        // Older clips without one keep their original observation path.
        val target=clip.optJSONObject("capture_settings")?.optInt("target_pct")?.takeIf { it in 1..100 }
        val offset=if (continuous) clip.getLong("session_ms") else 0L
        if (continuous) previous?.let { prior ->
            require(clip.getString("session_id")==prior.getString("session_id") &&
                clip.getInt("part")==prior.getInt("part")+1 &&
                clip.getLong("first_frame")==prior.getLong("first_frame")+prior.getJSONArray("frames").length() &&
                offset>priorEnd && prior.getJSONArray("resolution").similar(resolution) &&
                prior.getJSONObject("model_versions").similar(clip.getJSONObject("model_versions")) &&
                prior.getString("app_version")==clip.getString("app_version")) { "discontinuous replay" }
        }
        if (!continuous || engine==null) {
            history=PullHistory()
            routes=RouteHistory()
            engine=PoolTracker(clip.getString("app_version"),parseModel(clip.getJSONObject("model_versions")),
                // Offline replay has no dispatched gestures. Keep optical
                // motion detection while using the manual table/ball locks.
                positionsOnly=drill || manual,leftControlRestOnly=drill,aimVision=drill || manual,
                manualMatch=manual) { history }
        }
        val tracker=requireNotNull(engine)
        previous=clip
        val stages=LongArray(5)
        tracker.profileStages(stages)
        val rows=JSONArray()
        val shots=JSONArray()
        for (i in 0 until frames.length()) {
            input.readFully(bytes)
            val pixels=IntArray(w*h)
            rgb.rewind()
            rgb.get(pixels)
            val f=Pixels(w,h,pixels)
            val ms=frames.getJSONArray(i).getLong(0)
            val wall=clip.getLong("time_ms")+ms
            stages.fill(0)
            val begin=System.nanoTime()
            priorEnd=offset+ms
            val shot=tracker.feed(f,priorEnd,wall)
            val focus=if (drill) null else if (target!=null) tracker.preview(target,shot) else tracker.focus(shot)
            val drawing=if (drill) null else routes.update(tracker.latest,w,h,priorEnd,focus,tracker.trackKeys,tracker.moving,tracker.rollGuides)
            // Frame availability only. No controller, gesture replay or inferred locks.
            if (guard!=null) {
                val d=tracker.latest
                val signal=guard.observe(f,d?.table,priorEnd)
                if (d!=null) {
                    if (d.balls.any { it.remembered }) remembered++
                    val editor=signal==PoolTurnGuard.Signal.UNKNOWN &&
                        (PoolPracticeToolbar.visible(f,d.table) || PoolPracticeToolbar.triangle(f,d.table)!=null)
                    val view=AssistFrame(LabScreen(w,h,w,h),priorEnd,d,
                        tracker.gauge?.confirmsRest(d.ui)==true,tracker.confirmed!=null,editor)
                    if (view.editor && view.stable && view.usable() && !tracker.moving && shot==null) usable++
                }
            }
            val elapsed=System.nanoTime()-begin
            val profile=JSONArray()
            var prior=begin
            for (stamp in stages) {
                profile.put(if (stamp==0L) JSONObject.NULL else stamp-prior)
                if (stamp!=0L) prior=stamp
            }
            profile.put(if (stages.last()==0L) JSONObject.NULL else begin+elapsed-prior)
            rows.put(JSONArray().put(ms).put(tracker.latest?.let { PoolData.detection(it,w,h) } ?: JSONObject.NULL)
                .put(tracker.audit.issue.name).put(elapsed).put(tracker.moving).put(profile)
                .put(focus?.json() ?: JSONObject.NULL)
                .put(focus?.route?.let { route ->
                    JSONObject().put("path",JSONArray(route.points.map { it.xy() }))
                        .put("end",route.end).put("calibrated",route.calibrated)
                } ?: JSONObject.NULL).put(JSONArray(tracker.trackKeys))
                .put(drawing?.measured?.size ?: 0)
                .put(drawing?.board?.let { board ->
                    JSONObject().put("calibrated",board.calibrated).put("target_index",board.target)
                        .put("preview_pct",board.previewPct).put("contact_only",board.contactOnly)
                        .put("contacts",JSONArray(board.contacts.map { event ->
                            JSONArray().put(event.ms).put(event.surface.xy())
                        }))
                        .put("moving",tracker.moving).put("lines",JSONArray(board.lines.map { line ->
                            JSONObject().put("index",line.index).put("cue",line.cue).put("potted",line.potted)
                                .put("points",JSONArray(line.points.map { it.xy() }))
                        }))
                } ?: JSONObject.NULL))
            if (shot!=null) {
                shots.put(shot)
                shot.optJSONObject("stroke")?.takeIf { it.optBoolean("cue_continuous") }?.let(history::accept)
            }
        }
        if (!continuous || part==args.lastIndex) tracker.finish(true)?.let { shots.put(it) }
        val result=JSONObject().put("id",File(path).nameWithoutExtension).put("rows",rows).put("shots",shots)
        if (drill) result.put("aim_vision",JSONObject().put("frames",rows.length())
            .put("stable_usable_editor_frames",usable).put("with_remembered_disks",remembered))
        println(result)
    }
    check(input.read()==-1)
}
