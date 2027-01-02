package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** A snapshot of a stationary table. Unknown outlines obstruct other balls
 * in physics only. Their temporary IDs never enter the observed record. */
internal class PoolForecast private constructor(
    val frame:Detection, private val launch:MeasuredLaunch?,
    private val angle:Double, private val end:List<Ball>, private val down:Set<Int>,
    private val rails:Map<Int,Int>, private val previousPocket:V?, private val firstHit:Int?,
    val focus:PoolFocus,private val selectedSpin:V?,val replayInput:PoolShotReplayInput
) {
    fun json(lead:Long)=JSONObject().put("angle_deg",angle).put("speed",if(replayInput.soloFormula)PoolSoloFormula.speed(replayInput.shot.power).rounded() else requireNotNull(launch).speed.rounded())
        .put("solo_formula",PoolSoloFormula.ID.takeIf { replayInput.soloFormula })
        .put("power_fraction",replayInput.shot.power.takeIf { replayInput.soloFormula })
        .put("power_source",if(replayInput.soloFormula)if(replayInput.observedPower!=null)"verified_gauge" else "shaft_estimate" else null)
        .put("selected_spin",selectedSpin?.vector())
        .put("samples",if(replayInput.soloFormula)0 else requireNotNull(launch).samples).put("drag",launch?.drag?.rounded()).put("lead_ms",lead)
        .put("end",JSONArray(end.map { it.json() })).put("potted",JSONArray(down.toList()))
        .put("previous_pocket",previousPocket?.xy())
        .put("first_hit",firstHit)
        .put("motion",if (lead>0) motion() else null)
        .put("first_rail",JSONArray(rails.map { JSONArray(listOf(it.key,it.value)) }))

    /** The wire IDs of the historical forecast belong to labelled
     * observations only. Keep a compact geometric prediction for every
     * moving outline, indexed strictly within this pre-shot frame. */
    private fun motion():JSONObject {
        val plan=requireNotNull(focus.board)
        return JSONObject().put("target_index",plan.target)
            .put("contact",frame.ui.guide?.centre?.xy())
            .put("paths",JSONArray(plan.lines.map { line ->
                JSONArray().put(line.index).put(line.points.first().xy()).put(line.points[1].xy())
                    .put(line.points.last().xy()).put(line.potted)
            }))
    }

    val measuredLaunch get()=launch!=null && !replayInput.soloFormula

    fun compare(shot:JSONObject,after:Detection,potted:Set<Int>) {
        if (!frame.ready || !after.ready) return
        val measured=after.known.associateBy { it.id }
        if (measured.keys+potted!=end.map { it.id }.toSet()) return
        val errors=JSONArray()
        for (b in end) {
            if (b.id in potted || b.id in down) continue
            val point=measured[b.id]?.p ?: continue
            errors.put(JSONArray(listOf(b.id,(b.p-point).length().rounded())))
        }
        shot.put("endpoint_errors",errors)
            .put("pot_mismatch",JSONArray(((down-potted)+(potted-down)).toList()))
    }

    companion object {
        /** Only use a painted first contact when saving the aligned
         * frame. Alternative candidates have no observed guide yet. */
        fun lab(d:Detection,balls:List<Ball>,model:Model,shot:Shot,speed:Double?,expert:PoolExpertModel,aligned:Boolean):Trace {
            require(balls.size==d.balls.size && !d.packed)
            val contact=if (aligned) d.ui.guide?.let { g ->
                balls.getOrNull(g.target)?.let { FirstWhiteContact(it.id,g.centre,g.cueExit,g.objectExit) }
            } else null
            return PoolPhysics.play(balls,shot,model,holes=d.pockets,white=contact,
                previewSpeed=speed,expert=expert,recordPath=aligned,practice=model.practice)
        }

        fun make(d:Detection,model:Model,launch:MeasuredLaunch?,previousPocket:V?=null,selectedSpin:V?=null,soloFormula:Boolean=false):PoolForecast? {
            val angle=d.ui.aimAngle ?: d.ui.cueAngle ?: return null
            val pull=d.ui.pull ?: return null
            val holes=d.pockets+listOfNotNull(previousPocket)
            if (d.packed || d.missingBlockers || d.balls.size !in 1..16 || pull<.035) return null
            if (PoolMouths.read(holes)==null) return null
            val known=d.balls.filter { it.number!=null && it.confidence>=.74 }
            val ids=known.map { requireNotNull(it.number) }.toSet()
            if (0 !in ids || ids.size!=known.size) return null
            val spare=(1..15).filterNot { it in ids }.iterator()
            val balls=d.balls.map { b ->
                Ball(if (b in known) requireNotNull(b.number) else spare.next(),b.center,b.radius)
            }
            // Pull selects a bin of *earlier* observations. Speed never
            // comes from multiplying the current pull by a simulator scale.
            val white=d.ui.guide?.let { g->balls.getOrNull(g.target)?.let { FirstWhiteContact(it.id,g.centre,g.cueExit,g.objectExit) } }
            // Use verified tip + colour evidence, like the preview. Keep raw
            // shaft travel for history lookup and the recorded observation;
            // fall back to the active-gauge fraction only without optics.
            val power=d.ui.verifiedPower ?: (pull/GaugeSample.ACTIVE_FRACTION).coerceAtMost(1.0)
            val spin=d.ui.spin ?: selectedSpin ?: V.ZERO
            val shot=Shot(angle,power,spin)
            val trialEligible=soloFormula && d.positionsOnly && white==null && PoolSoloFormula.applicable(balls,shot,model,holes)
            val trial=if(trialEligible)PoolSoloFormula.playOrNull(balls,shot,model,holes) ?: return null else null
            val input=try { PoolShotReplayInput(d.table,d.balls.toList(),balls,holes,shot,
                pull,if(trial!=null || launch==null)d.ui.verifiedPower else d.ui.verifiedPower ?: d.ui.power,launch.takeIf { trial==null },white,
                if (d.ui.spin!=null) "observed" else if (selectedSpin!=null) "selected" else "assumed_center",
                previousPocket!=null,model,trial!=null) } catch (_:IllegalArgumentException) { return null }
            val effective=input.effectiveLaunch(model)
            val path=trial ?: input.predict()
            if (!path.stopped) return null
            val rails=mutableMapOf<Int,Int>()
            for (e in path.events) if (e.kind==Impact.CUSHION && e.id in ids) rails.putIfAbsent(e.id,e.other)
            val first=path.events.firstOrNull { it.kind==Impact.BALL && (it.id==0 || it.other==0) }
            val hit=first?.let { if (it.id==0) it.other else it.id }?.takeIf { it in ids }
            return PoolForecast(d,effective,angle,path.end.filter { it.id in ids },path.potted.intersect(ids),rails,previousPocket,hit,
                PoolFocus.fromTrace(balls,path,pockets=holes),selectedSpin.takeIf { d.ui.spin==null },input)
        }

        private fun clearCue(frame:JSONObject?):JSONArray? {
            val rows=frame?.optJSONArray("balls") ?: return null
            return (0 until rows.length()).mapNotNull { rows.optJSONArray(it) }
                .singleOrNull { it.optInt(0,-1)==0 }?.takeIf { it.optDouble(4)>=.74 }
        }

        private fun continuousStop(shot:JSONObject):JSONArray? {
            val stroke=shot.optJSONObject("stroke") ?: return null
            if ((shot.optJSONObject("forecast")?.optInt("lead_ms") ?: 0) !in 1..350 ||
                !stroke.optBoolean("cue_continuous") || stroke.optInt("samples")<3 ||
                clearCue(shot.optJSONObject("observations"))==null) return null
            val pots=shot.optJSONArray("potted") ?: return null
            if ((0 until pots.length()).any { pots.optInt(it)==0 }) return null
            return clearCue(shot.optJSONObject("actual_results"))
        }

        /** Diagnostic only. Both distance and radius use table heights. */
        fun cueError(shot:JSONObject):Pair<Double,Double>? {
            val cue=continuousStop(shot) ?: return null
            val f=shot.optJSONObject("forecast") ?: return null
            val down=f.optJSONArray("potted") ?: return null
            if ((0 until down.length()).any { down.optInt(it)==0 }) return null
            val ends=f.optJSONArray("end") ?: return null
            val b=(0 until ends.length()).mapNotNull { ends.optJSONArray(it) }.singleOrNull { it.optInt(0,-1)==0 }
                ?: return null
            val distance=kotlin.math.hypot(2*(b.optDouble(1)-cue.optDouble(1)),b.optDouble(2)-cue.optDouble(2))
            val radius=cue.optDouble(3)
            return if (distance in .0..3.0 && radius in .01.. .05) distance to radius else null
        }

        /** Only display comparisons in WP, after the stroke. Distances use
         * table heights, while displayed coordinates use width and height. */
        fun describe(shot:JSONObject):String {
            val f=shot.getJSONObject("forecast")
            val obs=shot.getJSONObject("observations")
            fun JSONArray.rows()=(0 until length()).map { getJSONArray(it) }.associateBy { it.getInt(0) }
            fun JSONArray.ids()=(0 until length()).map { getInt(it) }.toSet()
            fun JSONArray.xy()="${(getDouble(1)*100).roundToInt()}%, ${(getDouble(2)*100).roundToInt()}%"
            val begin=obs.getJSONArray("balls").rows()
            fun name(id:Int)=when (id) {
                0 -> "ลูกขาว"
                else -> begin[id]?.let { "ลูกจาก ${it.xy()}" } ?: "ลูกอื่น"
            }
            val end=f.getJSONArray("end").rows()
            val errors=shot.optJSONArray("endpoint_errors")?.rows()
            val actual=shot.optJSONObject("actual_results")?.getJSONArray("balls")?.rows().orEmpty()
            val potted=shot.getJSONArray("potted").ids()
            val down=f.getJSONArray("potted").ids()
            val rails=f.getJSONArray("first_rail").rows()
            // A partial board stays quarantined. CueMotion marks a
            // continuous path only on an uninterrupted, settled finish.
            // Derive a display-only distance without scoring unknown IDs
            // or treating a missing cue as a pot.
            val cueStop=if (errors==null) continuousStop(shot) else null
            val pull=(obs.getDouble("pull")*100).roundToInt()
            val drag=if (f.has("drag")) "ความหน่วงจากจอ" else "ความหน่วงจำลอง"
            val gauge=if (obs.has("power")) " • แถบแรง %.1f%%".format(obs.getDouble("power")*100) else ""
            val lines=mutableListOf("คำทายล่าสุดก่อนแทง • ระยะดึงไม้ $pull%$gauge • อิงความเร็วจาก ${f.getInt("samples")} ครั้ง",
                "$drag • ตำแหน่งวัดจากซ้ายและบน")
            if (f.has("previous_pocket")) lines+="อิง 1 หลุมจากภาพก่อนหน้า"
            if (f.has("selected_spin")) lines+="ใช้สปินที่เลือกตอนปล่อยนิ้ว"
            else if (!obs.has("spin")) lines+="อ่านสปินไม่ได้ • คำนวณโดยสมมติว่าตีกลาง"
            val motion=f.optJSONObject("motion")
            val starts=obs.getJSONArray("balls")
            val first=motion?.optInt("target_index",-1) ?: -1
            if (first in 0 until starts.length()) lines+="คาดว่าลูกขาวชนลูกที่ ${starts.getJSONArray(first).xy()} ก่อน"
            else if (f.has("first_hit")) lines+="คาดว่าลูกขาวชน${name(f.getInt("first_hit"))} ก่อน"
            shot.optJSONArray("observed_contacts")?.let { events ->
                for (i in 0 until minOf(6,events.length())) {
                    val event=events.getJSONArray(i)
                    val source=name(event.getInt(2))
                    val other=event.getInt(3)
                    val target=if (event.getInt(1)==0) name(other) else "ขอบ"+listOf("ซ้าย","ขวา","บน","ล่าง")[other]
                    lines+="ภาพที่ ${event.getInt(0)} ms • $source อาจชน$target"
                }
            }
            if (errors==null) lines+=if (cueStop!=null) "เทียบเฉพาะลูกขาว • ไม่ใช้ฝึกจากผลทั้งโต๊ะ"
                else "ติดตามไม่ครบ • ยังไม่ให้คะแนน"
            motion?.optJSONArray("paths")?.let { paths ->
                for (i in 0 until paths.length()) {
                    val row=paths.getJSONArray(i)
                    val b=starts.getJSONArray(row.getInt(0))
                    if (b.getInt(0) in end && b.getDouble(4)>=.74) continue
                    val p=row.getJSONArray(3)
                    val stop=if (row.getBoolean(4)) "ลงหลุม" else "หยุด"
                    lines+="ลูกจาก ${b.xy()} • คาด${stop}ที่ ${(p.getDouble(0)*100).roundToInt()}%, ${(p.getDouble(1)*100).roundToInt()}%"
                }
            }
            for ((id,b) in end) {
                val predicted=if (id in down) "ลงหลุม" else b.xy()
                val real=when {
                    id==0 && cueStop!=null -> cueStop.xy()
                    errors==null -> "–"
                    id in potted -> "ลงหลุม"
                    else -> actual[id]?.xy() ?: "–"
                }
                if (id!=0 && begin[id]?.xy()==predicted && (real=="–" || real==predicted) && id !in rails) continue
                val rail=rails[id]?.let { " ชนขอบ"+listOf("ซ้าย","ขวา","บน","ล่าง")[it.getInt(1)] }.orEmpty()
                val distance=if (id==0 && cueStop!=null && id !in down)
                    kotlin.math.hypot(2*(b.getDouble(1)-cueStop.getDouble(1)),b.getDouble(2)-cueStop.getDouble(2))
                    else errors?.get(id)?.getDouble(1)
                val error=distance?.let { " • ห่าง %.3f เท่าความสูงโต๊ะ".format(it) }.orEmpty()
                lines+="${name(id)} • คาด $predicted$rail • วัดได้ $real$error"
            }
            return lines.joinToString("\n")
        }
    }
}
