package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class AimLesson { BALL, POCKET }

/** Selected by the player on a practice table. No access to a power plan,
 * the table editor, automatic shot selection or the model repository.
 * The two lessons share only a device response profile. */
internal class AimDrill(val lesson:AimLesson,val repetitions:Int,private var origin:Long,
                        private val memory:JSONObject=JSONObject(),val continuous:Boolean=false,val queued:Boolean=false,private val save:(String)->Unit={}) {
    init { require(repetitions in listOf(1,5,10)) }
    var trace=PoolPlayTrace(origin)
        private set
    private val attempts=ArrayDeque<JSONObject>()
    private var current:JSONObject?=null
    private var start=0L
    private val coverage=AimCoverage(memory,lesson)
    private var mastery=AimMastery()
    val queue=if(queued && lesson==AimLesson.BALL && continuous)AimTargetQueue() else null
    val targetMastered get()=continuous && mastery.complete
    private var plannedBand:Int?=null
    private var extra=false
    private var plannedPower:Int?=null
    private var routeKind:String?=null
    fun plannedPocket(percent:Int,kind:String) { if(lesson==AimLesson.POCKET){ plannedPower=percent;routeKind=kind } }
    val mastered get()=continuous && (queue?.complete ?: mastery.complete)
    private val reportId=UUID.randomUUID().toString()
    private var profileKey:String?=null
    private val dragCounts=mutableMapOf<Pair<String,Int>,Int>()
    private data class GainStats(var total:Double=0.0,var n:Int=0,val bins:MutableMap<Int,Int> = mutableMapOf())
    private val gainStats=mutableMapOf<Pair<String,Int>,GainStats>()
    private var verifiedGainCandidate:Pair<Pair<String,Int>,Double>?=null
    private var startTravel=0.0
    private var downs=0
    private var parts=0
    private var locked=0
    private var aligned=0
    private var cancelled=0
    private var failed=0
    private var rep=0
    val number get()=locked+aligned+cancelled+failed+1
    var shotBegin:((Long)->Unit)?=null
    var shotFinish:((Long,Long,JSONObject)->Unit)?=null
    var resetting=false
        private set
    var targetAngle=.0
        private set
    var result=""
        private set
    val progress get()=if (continuous) {
        (if (resetting) "ตั้งมุมรอบ $number" else "เล็งรอบ $number")+(plannedPower?.let{" $it%"} ?: "")+" • "+mastery.progress
    } else if (resetting) "ตั้งมุม $rep/$repetitions" else "เล็ง $rep/$repetitions"
    fun recording(at:Long) {
        check(number==1 && current==null)
        origin=at
        trace=PoolPlayTrace(at)
    }

    fun select(f:AssistFrame,ball:Reading,pocket:V?,at:Long) {
        require((lesson==AimLesson.POCKET)==(pocket!=null))
        rep=1
        coverage.restart()
        val entry=queue?.let{q->q.active?.let{q.targets[it]}}
        if(entry!=null) { mastery=entry.mastery;mastery.restartBlock() } else mastery.restart()
        plannedBand=null
        extra=false
        plannedPower=null
        routeKind=null
        begin(f,ball,pocket,at)
    }
    private fun begin(f:AssistFrame,ball:Reading,pocket:V?,at:Long) {
        check(current==null)
        resetting=false
        verifiedGainCandidate=null
        start=at
        shotBegin?.invoke(at)
        downs=trace.drags
        parts=trace.parts
        startTravel=trace.turnTravelPx
        current=JSONObject().put("round",number).put("repeat",rep).put("t_ms",(at-origin).coerceAtLeast(0))
            .put("cue",f.d.balls.single { it.number==0 }.center.xy()).put("target",ball.center.xy())
            .put("pocket",pocket?.xy()).put("before_deg",f.d.ui.aimAngle)
    }

    fun aim(f:AssistFrame,angle:Double):PoolAutoAim {
        targetAngle=angle
        profileKey="${f.screen.sw}x${f.screen.sh}/${f.screen.w}x${f.screen.h}/${(f.d.table.h+8)/16}"
        current?.put("goal_deg",angle)
        return PoolAutoAim(PoolSwipeMemory(memory,f.screen,f.d.table.h,fit=true,drillSeed=true))
    }

    // The return/setup turns are unscored, but can reuse a calibrated lever
    // instead of probing from scratch each round. fit=false never records.
    fun setupAim(f:AssistFrame)=PoolAutoAim(PoolSwipeMemory(memory,f.screen,f.d.table.h,fit=false,drillSeed=true))

    fun feedback() {
        // Only invoked after a newly accepted optical/device response.
        val key=profileKey
        val rows=key?.let{memory.optJSONObject("swipes_v1")?.optJSONArray(it)}
        if(key!=null && rows!=null && rows.length()>0) {
            val row=rows.getJSONArray(rows.length()-1)
            val lane=row.optInt(0,-1)
            val gain=row.optDouble(1)
            if(current!=null && lane>=0 && abs(gain) in .01..2.0 && row.optInt(5)==1) {
                // Report only the final measured candidate of a successful
                // scored round, not a partial or cancelled gesture.
                verifiedGainCandidate=(key to lane) to gain
            }
        }
        save(memory.toString())
    }
    fun miss(cancel:Boolean,at:Long) {
        val row=current ?: return
        if (cancel) cancelled++ else failed++
        trace.abandon()
        finish(row,if (cancel) "CANCELLED" else "FAILED",at)
    }
    private fun finish(row:JSONObject,status:String,at:Long) {
        row.put("status",status).put("elapsed_ms",(at-start).coerceAtLeast(0))
            .put("drags",trace.drags-downs).put("parts",trace.parts-parts)
        if(status=="LOCKED")verifiedGainCandidate?.let{(lane,gain)->
            val stats=gainStats.getOrPut(lane){GainStats()}
            stats.n++;stats.total+=gain
            val bin=(gain*100).roundToInt()
            stats.bins[bin]=(stats.bins[bin] ?: 0)+1
        }
        verifiedGainCandidate=null
        val key=status to row.getInt("drags")
        dragCounts[key]=(dragCounts[key] ?: 0)+1
        val travel=(trace.turnTravelPx-startTravel).coerceAtLeast(0.0)
        if(continuous) mastery.record(plannedBand,extra,row,travel)
        queue?.let{q->q.active?.let{q.targets[it].record(status)}}
        if(continuous && row.has("before_deg") && row.has("goal_deg")) {
            coverage.record(row.getDouble("before_deg"),row.getDouble("goal_deg"),status,
                row.getLong("elapsed_ms"),row.getInt("drags"),travel,
                row.optDouble("error_deg").takeIf { it.isFinite() })
        }
        if (attempts.size>=32) attempts.removeFirst()
        attempts.addLast(row)
        shotFinish?.invoke(start,at,JSONObject(row.toString()))
        current=null
        save(memory.put("last",row).put("lesson",lesson.name).toString())
    }

    /** A return angle is a separate, unscored setup. It cannot authorize
     * a hit, change the nomination or contribute any calibration samples. */
    fun verified(f:AssistFrame,at:Long):Double? {
        val row=requireNotNull(current)
        val actual=requireNotNull(f.d.ui.aimAngle)
        val error=abs(PoolAutoAim.error(targetAngle,actual))
        check(error<=PoolAutoAim.TOLERANCE)
        val count=trace.drags-downs
        if (count==0) aligned++ else locked++
        trace.locked(at,error)
        row.put("actual_deg",actual).put("error_deg",error.rounded())
        finish(row,if (count==0) "ALIGNED" else "LOCKED",at)
        result=if (continuous) String.format(Locale.ROOT,"รอบ %d %.2f° %d ลาก",number-1,error,count)
            else String.format(Locale.ROOT,"%d/%d %.2f° %d ลาก %.1fวิ",rep,repetitions,error,count,(at-start)/1000.0)
        if(targetMastered) {
            result=if(queue==null)"ฝึกสำเร็จ • 108 มุมทดสอบผ่าน 3 ชุด" else "ฝึกสำเร็จ • "+queue.label
            return null
        }
        return nextAngle()
    }

    private fun nextAngle():Double? {
        if (!continuous && rep>=repetitions) return null
        // Legacy report schema remains compatible: repeat is the position
        // inside a rotating block of ten; rounds is the unbounded total.
        val offsets=doubleArrayOf(20.0,-35.0,55.0,-80.0,12.0,-25.0,40.0,-65.0,90.0,-20.0)
        val offset=if(continuous) coverage.offset() else offsets[(rep-1).coerceIn(offsets.indices)]
        if(continuous) { plannedBand=AimCoverage.band(-offset);extra=coverage.lastExtra }
        rep=rep%repetitions+1
        resetting=true
        return (targetAngle+offset+360)%360
    }

    fun failedRound(at:Long):Double? {
        if (!continuous) return null
        val row=current ?: return null
        // A failed solver hasn't established a goal. Never rotate blindly.
        val nominated=row.has("goal_deg")
        miss(false,at)
        result="รอบ ${number-1} ยังไม่ตรง • ฝึกต่อ"
        return if (nominated) nextAngle() else null
    }

    fun repeatFrom(f:AssistFrame,ball:Reading,pocket:V?,at:Long):PoolAutoAim {
        check(resetting)
        begin(f,ball,pocket,at)
        return aim(f,targetAngle)
    }

    private fun summaryReport(version:String,model:JSONObject)=
        JSONObject().put("schema",1).put("game_id","pool").put("kind","aim_mastery")
            .put("session_id",reportId).put("app_version",version).put("model_version",model.optString("version","unknown"))
            .put("stage",lesson.name).put("rounds",number-1).put("locked",locked).put("aligned",aligned)
            .put("failed",failed).put("cancelled",cancelled).put("evaluated_blocks",queue?.targets?.sumOf{it.mastery.evaluated} ?: mastery.evaluated)
            .put("proofs",if(queue!=null && !mastered)JSONArray() else mastery.evidence()).put("bands",queue?.bands() ?: mastery.statistics())
            .put("power_pct",plannedPower).put("route_kind",routeKind)

    fun masteryReport(version:String,model:JSONObject):JSONObject {
        check(mastered)
        return summaryReport(version,model)
    }
    fun sessionReport(version:String,model:JSONObject):JSONObject? {
        if(number==1)return null
        val recent=JSONArray(attempts.map{r->JSONObject().apply{
            for(k in listOf("round","before_deg","goal_deg","actual_deg","error_deg","elapsed_ms","drags","parts","status"))
                if(r.has(k))put(k,r.get(k))
        }})
        val histogram=JSONArray(dragCounts.map{(k,n)->JSONArray().put(k.first).put(k.second).put(n)})
        val lanes=JSONArray(gainStats.map{(k,g)->
            val most=g.bins.values.maxOrNull() ?: 0
            JSONObject().put("geometry",k.first).put("lane",k.second).put("n",g.n)
                .put("mean",(g.total/g.n).rounded()).put("mode_count",most)
                .put("modes",JSONArray(g.bins.filterValues{it==most}.keys.sorted()))
        })
        return summaryReport(version,model).put("kind","aim_session")
            .put("outcome",if(mastered)"MASTERED" else "STOPPED")
            .put("recent",recent).put("drag_histogram",histogram).put("lane_gain",lanes)
            .apply{queue?.let{put("targets",it.json())}}
    }

    fun report(session:String):JSONObject {
        val total=number-1
        return JSONObject().put("schema",1).put("session_id",session).put("game_id","pool")
            .put("stage",lesson.name).put("repetitions",repetitions).put("rounds",total)
            .put("locked",locked).put("aligned",aligned).put("failed",failed).put("cancelled",cancelled)
            .put("attempts",JSONArray(attempts.toList())).put("omitted",total-attempts.size)
            .put("swipes_v1",memory.optJSONObject("swipes_v1"))
    }

    companion object {
        // For a centre-only drill, a short physical gap is not a reason
        // to refuse a nomination. This measures the readable contact ray,
        // not the distance required to begin rotating.
        fun ballRange(reach:Double,height:Int,radius:Double)=
            height>=260 && radius>0 && reach.isFinite() && reach*height>=2

        fun centre(d:Detection,index:Int,allowBlocked:Boolean=false,rejected:(String)->Unit={}):Double? {
            val bodies=d.positionBodies()
            val cue=bodies.singleOrNull { it.id==0 } ?: return null
            val target=bodies.getOrNull(index)?.takeIf { it.id!=0 } ?: return null
            val v=target.p-cue.p
            val reach=v.length()-cue.radius-target.radius
            // Two distinct measured centres define a heading even when
            // their rims touch. Refuse only an effectively overlapping
            // observation, not a normal short separation (real 11:15).
            if(d.table.h<260 || v.length()<maxOf(2.0/d.table.h,.65*(cue.radius+target.radius))) {
                rejected("อ่านตำแหน่งลูกซ้อนกัน")
                return null
            }
            val readableReach=maxOf(reach,.002)
            if (!allowBlocked && !PoolShotPlanner.clear(bodies,cue.p,cue.p+v.unit()*readableReach,cue.radius,target.id,true)) {
                rejected("มีลูกขวางแนวเล็ง")
                return null
            }
            return (v.degrees()+360)%360
        }

        fun verify(data:JSONObject) {
            val id=data.getString("session_id")
            val settings=data.getJSONObject("capture_settings")
            val r=data.getJSONObject("aim_drill")
            require(UUID.fromString(id).toString()==id && r.getString("session_id")==id &&
                r.getString("game_id")=="pool" && r.getInt("schema")==1 &&
                AimLesson.valueOf(r.getString("stage")).name==settings.getString("aim_lesson") &&
                !data.has("training") && !settings.has("learning_role") && !settings.has("lab") &&
                data.getInt("shot_count")==0 && data.getString("video_clock")=="surface_elapsed")
            val n=r.getInt("rounds")
            require(n>=0 && n==listOf("locked","aligned","failed","cancelled").sumOf { r.getInt(it) } &&
                n==r.getJSONArray("attempts").length()+r.getInt("omitted") && r.getJSONArray("attempts").length()<=32)
            require(data.getJSONObject("lab_control").getJSONArray("events").objects().all { it.getString("kind")=="ROTATE" })
        }
    }
}
