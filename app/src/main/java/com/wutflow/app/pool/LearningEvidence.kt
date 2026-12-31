package com.wutflow.app.pool

import com.wutflow.app.sha256
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

internal enum class StudyRole { TRAIN, VALIDATION, TEST }
internal enum class StudyTopic(val title:String) {
    POWER("แรง"), AIM("มุม"), CUE_MOTION("ลูกขาว"), OBJECT_MOTION("ลูกเป้า"),
    RAIL("ชิ่ง"), COLLISION("ชน"), SPIN("สปิน"), POCKET("หลุม")
}
internal fun StudyTopic.key()=name.lowercase()

internal data class EvidenceResult(val phase:String,val data:JSONObject) {
    val eligible get()=StudyTopic.entries.filter { data.optJSONObject("topics")?.optString(it.key())=="OK" }
    val usable get()=(data.optBoolean("solo_valid",true) || data.optBoolean("solo_endpoint")) && eligible.isNotEmpty()
}

internal fun studyHint(reason:String):String=when (reason) {
    "OK" -> "ใช้ได้"
    "NO_MOTION" -> "ยังไม่เห็นลูกเคลื่อน • ตรวจภาพสดและแถบแรง"
    "NO_STOP" -> "รอให้ลูกหยุดนิ่งและเห็นโต๊ะต่อเนื่อง"
    "CONTROL" -> "ตรวจแถบแรงและอย่าบังไม้ซ้าย"
    "SPIN" -> "เปิดให้เห็นจุดสปินและตั้งกลางลูก"
    "ANGLE" -> "เปิดให้เห็นเส้นเล็งตอนปล่อย"
    "IDENTITY" -> "ลูกเป้าซ้อนหรือสลับกัน • แยกลูกสีเดียวกัน"
    "GAP" -> "ภาพขาดหรือไม่เห็นขาว • ลดงานอื่นและอย่าบังโต๊ะ"
    "DUPLICATE" -> "ข้อมูลซ้ำ • เปลี่ยนตำแหน่งตั้งต้น"
    "SETUP" -> "จัดโจทย์อัตโนมัติ • ไม่นับเป็นช็อต"
    "BREAK","RACK" -> "แยกการเปิดและจัดโต๊ะจากช็อตเดี่ยว"
    "INTERRUPTED" -> "ถูกขัดจังหวะ • ยืนยันสนามใหม่"
    "SOLO_TABLE" -> "ต้องเห็นขาวลูกเดียวตลอดช็อต"
    "SOLO_POWER" -> "แรงที่วัดได้ต่ำกว่า 10% หรือไม่ตรงโจทย์"
    "SOLO_ANGLE" -> "มุมปล่อยคลาดเกิน 0.30°"
    "NO_EVENT" -> "ยังไม่เห็นเหตุการณ์ชัดพอ"
    else -> reason
}

internal fun cueAt(observation:JSONObject?):V? {
    val a=observation?.optJSONArray("balls") ?: return null
    val i=(0 until a.length()).singleOrNull { a.getJSONArray(it).optInt(0,-1)==0 } ?: return null
    val b=a.getJSONArray(i)
    return V(b.optDouble(1)*2,b.optDouble(2)).takeIf {
        b.optDouble(4) in .74..1.0 && it.x in .0..2.0 && it.y in .0..1.0
    }
}

// Short-lived association keys only. Keep missing samples, never fill a
// gap with a predicted position. The cue and objects can fail separately.
internal class StudyTrack(val at:Long,private val origin:Detection,keys:List<Int>,targetIndex:Int?) {
    private val frames=JSONArray()
    private val contacts=PoolContacts()
    private val cueKey=keys.getOrNull(origin.balls.indexOfFirst { it.number==0 })
    private val target=targetIndex?.let { keys.getOrNull(it) }
    private val objectStart=targetIndex?.let { origin.balls.getOrNull(it) }
    private var prior=at
    private var gap=false
    private var lostCue=cueKey==null
    private var lostTarget=target==null
    private var objectMoved=false
    private var objectEnd:V?=null
    private var lastTarget:V?=null
    private var pocket:Int?=null
    private var absentAfterEntry=0
    private var soloClean=origin.balls.size==1
    private val endpoint=if (soloClean && origin.positionsOnly) SoloEndpoint(origin) else null
    private var cueMoved=false
    private var samples=0
    private var movingSince:Long?=null
    val motion get()=movingSince!=null
    private val start=origin.balls.single { it.number==0 }.center
    private val slots=keys.filter { it!=cueKey }.distinct().mapIndexed { i,k -> k to i+1 }.toMap()
    private val gaps=JSONArray()
    fun sample(time:Long,d:Detection?,keys:List<Int>,moving:Boolean):Boolean {
        if (frames.length()>=1000) { gap=true; return false }
        val first=moving && !motion
        if (first) movingSince=time
        val dt=time-prior
        prior=time
        endpoint?.observe(d,time,dt,motion)
        if (d!=null && d.balls.size>1) soloClean=false
        if (dt !in 1..350 || d==null || d.balls.isEmpty() || keys.size!=d.balls.size ||
            keys.distinct().size!=keys.size || d.balls.any { it.remembered }) {
            contacts.gap()
            gaps.put(time-at)
            frames.put(JSONArray().put(time-at).put(JSONObject.NULL))
            if (motion) gap=true
            return first
        }
        val balls=JSONArray()
        val observed=mutableMapOf<Int,Ball>()
        d.balls.forEachIndexed { i,b ->
            val key=keys[i]
            balls.put(JSONArray(listOf(key,if (b.number==0) 0 else -1,(b.center.x/2).rounded(),
                b.center.y.rounded(),b.confidence.rounded(),b.tint ?: -1,b.darkDisk)))
            val slot=if (key==cueKey && b.number==0) 0 else slots[key]
            if (slot!=null) observed[slot]=Ball(slot,b.center,b.radius)
        }
        frames.put(JSONArray().put(time-at).put(balls))
        if (!motion) return first
        val cue=d.balls.singleOrNull { it.number==0 && it.confidence>=.74 }
        if (cue==null || observed[0]==null) lostCue=true
        else {
            samples++
            if ((cue.center-start).length()>.012) cueMoved=true
        }
        val obj=d.balls.getOrNull(keys.indexOf(target))
        if (obj==null && pocket!=null) absentAfterEntry++
        if (obj!=null) {
            if (absentAfterEntry>0) { pocket=null;absentAfterEntry=0 }
            val previous=lastTarget
            if (previous!=null && !lostTarget && dt in 1..150 && (obj.center-previous).length()>.005) {
                // Require a directly observed centre entering the mouth.
                // A lost track by itself can never nominate a pocket.
                val entry=PoolMouths.read(origin.pockets)?.entry(obj.center,(obj.center-previous).unit(),obj.radius)
                pocket=entry?.takeIf { it>=0 && (obj.center-origin.pockets[it]).length()<obj.radius*1.7 &&
                    (previous-origin.pockets[it]).length()>(obj.center-origin.pockets[it]).length() }
            }
            lastTarget=obj.center
            objectEnd=obj.center
        }
        if (obj==null || objectStart==null || obj.number==0 ||
            obj.tint!=objectStart.tint || obj.darkDisk!=objectStart.darkDisk ||
            d.balls.any { it!==obj && it.number!=0 && it.tint==obj.tint &&
                (it.center-obj.center).length()<3.0*obj.radius }) lostTarget=true
        else if ((obj.center-objectStart.center).length()>.012) objectMoved=true
        if (observed.size!=d.balls.size || gap) contacts.gap()
        else contacts.observe((time-at).toInt(),observed,d.pockets,d.table.h)
        return first
    }
    fun audit()=JSONObject().put("samples",frames).put("gaps_ms",gaps)
        .put("moving_ms",movingSince?.minus(at)).put("events",contacts.result())
        .put("cue_key",cueKey).put("target_key",target).put("target_lost",lostTarget)
        .put("contact_keys",JSONArray(slots.keys.toList())).put("truncated_or_gap",gap)

    // Post-shot replay uses only the inputs locked before Android dispatch.
    // It cannot submit a gesture or change the primary paired measurement.
    fun curveReplay(before:JSONObject,result:EvidenceResult,model:StudyModel) {
        val actual=cueAt(result.data.optJSONObject("after")) ?: return
        if (!result.data.has("candidate_error_h") || origin.ui.spin!=V.ZERO || origin.packed) return
        val bend=before.optDouble("experimental_bend").takeIf { it in -.6.. .6 } ?: return
        val x=before.getInt("target_pct")*.01
        val v=StudyCurve.speed(x,model.model.k.speed,bend)
        val shot=Shot(requireNotNull(origin.ui.aimAngle),x,V.ZERO)
        val start=System.nanoTime()
        val adjusted=model.model.copy(k=model.model.k.copy(speed=(v/x).coerceIn(1.0,3.0)))
        val trace=PoolForecast.lab(origin,origin.positionBodies(),adjusted,shot,null,PoolExpertModel(),true)
        val duration=(System.nanoTime()-start)/1000
        val end=trace.end.singleOrNull { it.id==0 && trace.stopped && 0 !in trace.potted }
        result.data.put("curve_replay_us",duration).put("curve_basis","LOCKED_INPUT_REPLAY")
            .put("curve_error_h",end?.let { (it.p-actual).length().rounded() })
    }

    fun judge(before:JSONObject,record:JSONObject,delivered:Boolean,settled:Boolean):EvidenceResult {
        val action=record.optJSONObject("power_action")
        val after=record.optJSONObject("actual_results")
        val obs=record.optJSONObject("observations")
        val stroke=record.optJSONObject("stroke")
        val targetPct=before.getInt("target_pct")
        val measured=action?.optDouble("measured_pct")?.takeIf {
            it in .0..100.0 && action.optInt("target_pct")==targetPct &&
                action.optString("status")=="MEASURED" && action.optInt("samples")>=2
        }
        val angle=obs?.optDouble("aim_deg")?.takeIf { it.isFinite() }
        val spin=obs?.optJSONArray("spin")?.let { V(it.optDouble(0),it.optDouble(1)) }
            ?.takeIf { it.length() in .0..1.0 }
        val setSpin=origin.ui.spin
        val confirmedSpin=spin!=null && setSpin!=null && (setSpin-spin).length() in .0.. .1
        val actual=cueAt(after)
        val general=when {
            !delivered || record.optString("source")!="observation" -> "CONTROL"
            !motion || !cueMoved -> "NO_MOTION"
            !settled || after==null -> "NO_STOP"
            before.optString("kind")=="BREAK" -> "BREAK"
            else -> null
        }
        val inputs=when {
            measured==null -> "CONTROL"
            angle==null -> "ANGLE"
            !confirmedSpin -> "SPIN"
            else -> null
        }
        val cue=when {
            gap || lostCue || samples<3 || actual==null || stroke?.optBoolean("cue_continuous")!=true -> "GAP"
            else -> null
        }
        val obj=if (gap || lostTarget) "IDENTITY" else if (!objectMoved) "NO_EVENT" else null
        fun observed(kind:Impact)=contacts.result().let { events ->
            (0 until events.length()).any { i -> events.getJSONArray(i).let {
                it.getInt(1)==kind.ordinal && it.getInt(2)==0 &&
                    (kind!=Impact.BALL || it.getInt(3)==slots[target])
            } }
        }
        val topics=JSONObject()
        fun reason(topic:StudyTopic,why:String?) { topics.put(topic.key(),general ?: why ?: "OK") }
        reason(StudyTopic.POWER,if (measured==null) "CONTROL" else null)
        reason(StudyTopic.AIM,if (angle==null) "ANGLE" else null)
        reason(StudyTopic.CUE_MOTION,inputs ?: cue)
        reason(StudyTopic.OBJECT_MOTION,inputs ?: obj)
        reason(StudyTopic.RAIL,inputs ?: cue ?: "NO_EVENT".takeUnless { observed(Impact.CUSHION) })
        reason(StudyTopic.COLLISION,inputs ?: cue ?: obj ?: "NO_EVENT".takeUnless { observed(Impact.BALL) })
        reason(StudyTopic.SPIN,inputs ?: cue ?: "NO_EVENT".takeUnless { spin!=V.ZERO && (observed(Impact.BALL) && obj==null || observed(Impact.CUSHION)) })
        // Neither a missing track nor the simulator proves entry.
        val seenPocket=pocket?.takeIf { !gap && absentAfterEntry>=3 && after!=null &&
            after.optJSONArray("balls")?.length()==origin.balls.size-1 && origin.balls.count {
                it.number!=0 && it.tint==objectStart?.tint
            }==1 }
        reason(StudyTopic.POCKET,"NO_EVENT".takeIf { seenPocket==null })
        val out=audit().put("topics",topics).put("observed_pocket",seenPocket).put("settled",settled).put("source",record.optString("source"))
            .put("power_action",action).put("release",obs).put("stroke",stroke).put("after",after)
            .put("measured_pct",measured).put("power_delta_pp",measured?.let { (it-targetPct).rounded() })
            .put("angle_delta_deg",angle?.let { PoolAutoAim.error(before.getDouble("goal_deg"),it).rounded() })
            .put("actual_stop",actual?.xy()).put("actual_count",after?.optJSONArray("balls")?.length())
        // Only observed evidence decides a drill. A missing cue without a
        // confirmed pocket is unknown. A lone-rail exercise has no object foul.
        val pots=record.optJSONArray("potted")
        val scratch=when {
            general!=null -> null
            pots!=null && (0 until pots.length()).any { pots.optInt(it,-1)==0 } -> true
            cue==null -> false
            else -> null
        }
        val rail=before.optJSONObject("layout")?.optBoolean("cue_only")==true
        val contact=observed(Impact.BALL) || seenPocket!=null && origin.balls.size==2
        val foul=when {
            scratch==true -> true
            scratch!=false -> null
            rail || contact -> false
            !lostTarget && !objectMoved && origin.balls.size==2 -> true
            else -> null
        }
        // A low-power free roll needs no impact. Evaluate the endpoint
        // independently of whether a rail was visible between frames.
        val solo=before.optJSONObject("layout")?.optString("drill")==StudyDrill.SOLO.name
        val endpointOnly=solo && cue=="GAP" && general==null && inputs==null && actual!=null &&
            before.optString("partition")=="FIT" && before.has("solo_reference") &&
            record.optString("stop_basis")=="LEFT_CONTROL" && pots?.length()==0 &&
            endpoint?.confirmed(actual)==true && StudySignals.residual(out,before,requireNotNull(angle))!=null
        val rejected=if (!solo) null else general ?: inputs ?: cue?.takeUnless { endpointOnly } ?: when {
            !soloClean || scratch!=false && !endpointOnly || out.optInt("actual_count")!=1 -> "SOLO_TABLE"
            spin!=V.ZERO || setSpin!=V.ZERO -> "SPIN"
            measured==null || measured<SoloPractice.MIN_POWER || abs(measured-targetPct)>2.5 ||
                measured>(before.optJSONObject("placement")?.optInt("cap",100) ?: 100) -> "SOLO_POWER"
            abs(out.optDouble("angle_delta_deg"))>.30 -> "SOLO_ANGLE"
            else -> null
        }
        if (solo) {
            out.put("solo_valid",rejected==null && !endpointOnly)
            if (endpointOnly && rejected==null) {
                out.put("solo_endpoint",true)
                out.put("signals",JSONObject().put("RESIDUAL",StudySignals.residual(out,before,requireNotNull(angle))))
            }
            if (rejected!=null) for (topic in StudyTopic.entries) {
                if (topics.optString(topic.key())=="OK") topics.put(topic.key(),rejected)
            }
        }
        val success=when {
            foul==true -> false
            foul==null -> null
            solo -> true.takeIf { out.optBoolean("solo_valid") }
            rail -> contacts.result().optJSONArray(0)?.let { it.getInt(1)==Impact.CUSHION.ordinal &&
                it.getInt(2)==0 && it.getInt(3)==2 }
            seenPocket!=null -> seenPocket==(before.optJSONObject("layout")?.optInt("pocket",seenPocket) ?: seenPocket)
            !lostTarget -> false
            else -> null
        }
        out.put("scratch",scratch ?: JSONObject.NULL).put("foul",foul ?: JSONObject.NULL)
            .put("success",success ?: JSONObject.NULL)
        if (general==null && (cue==null || out.optBoolean("solo_endpoint")) && actual!=null) {
            fun error(name:String,key:String) {
                val end=before.optJSONArray(name) ?: return
                val distance=(V(2*end.getDouble(0),end.getDouble(1))-actual).length()
                out.put(key+"_h",distance.rounded()).put(key+"_px",(distance*origin.table.h).rounded())
            }
            error("cue_stop","error")
            error("candidate_stop","candidate_error")
            error("baseline_stop","baseline_error")
        }
        if (general==null && obj==null && objectEnd!=null) {
            out.put("actual_object_stop",objectEnd?.xy())
            for (prefix in listOf("","candidate_")) before.optJSONArray(prefix+"object_stop")?.let {
                val e=(V(it.getDouble(0)*2,it.getDouble(1))-requireNotNull(objectEnd)).length()
                out.put(prefix+"object_error_h",e.rounded()).put(prefix+"object_error_px",(e*origin.table.h).rounded())
            }
        }
        // This conditional replay uses measured inputs, never the first
        // predicted frame or the fitted speed. Keep its score separate.
        if (general==null && cue==null && inputs==null && actual!=null && before.has("model") &&
            !origin.packed && measured!=null && angle!=null && spin!=null && spin.length()<=1) {
            val model=before.optJSONObject("weights")?.let { PracticeVersion.read(it).model } ?: parseModel(before.getJSONObject("model"))
            val shot=Shot(angle,measured*.01,spin)
            val replay=if (solo && before.has("solo_reference") && rejected==null)
                SoloPractice.predict(origin.positionBodies().single(),origin.pockets,shot,model,
                    before.getDouble("solo_reference"),PoolExpertModel())
            else PoolForecast.lab(origin,origin.positionBodies(),model,shot,null,PoolExpertModel(),true)
            val end=replay.end.singleOrNull { it.id==0 && replay.stopped && 0 !in replay.potted }
            out.put("replay_measured",JSONObject().put("basis","POST_SHOT").put("cue_stop",end?.p?.xy())
                .put("error_h",end?.let { (it.p-actual).length().rounded() }))
        }
        // Directly measured interval speed, independent of final cue position.
        val eligible=rejected==null
        if (eligible && general==null && cue==null && inputs==null && spin==V.ZERO && setSpin==V.ZERO)
            stroke?.optDouble("speed")?.takeIf { it in .03..10.0 }?.let { out.put("speed_h_s",it) }
        if (eligible && general==null && inputs==null && cue==null && stroke!=null && spin!=null && angle!=null)
            out.put("signals",StudySignals.measure(out,before,spin,stroke,angle))
        val valid=eligible && StudyTopic.entries.any { topics.optString(it.key())=="OK" }
        val reason=rejected ?: general ?: if (!valid) inputs ?: cue ?: "NO_EVENT" else "OK"
        // Exclude UUIDs, track keys, frame timing and detector ordering so
        // a derivative of the same measured shot cannot cross splits.
        fun signature(observation:JSONObject?):JSONArray {
            val a=observation?.optJSONArray("balls") ?: return JSONArray()
            return JSONArray((0 until a.length()).map { i ->
                val b=a.getJSONArray(i)
                JSONArray(listOf(b.getInt(0),b.getDouble(1),b.getDouble(2))).toString()
            }.sorted())
        }
        val fingerprint=JSONArray().put(signature(before.optJSONObject("observations")))
            .put(measured).put(angle).put(spin?.vector()).put(signature(after))
        out.put("fingerprint",fingerprint.toString().toByteArray().sha256()).put("reason",reason)
        return EvidenceResult(if (valid) "REVIEWED" else "INSUFFICIENT",out)
    }
}
