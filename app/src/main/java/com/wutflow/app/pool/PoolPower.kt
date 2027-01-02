package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Only a live, stationary left-hand control can produce this vertical path.
 * Screen pixels include the insets of the full-display projection. */
internal data class PowerPlan(
    val target:Int, val screenW:Int, val screenH:Int, val frameW:Int, val frameH:Int,
    val x:Int, val y:Int, val endY:Int, val dragMs:Long, val holdMs:Long,
    val interval:Int, val bucket:Int, val adjusted:Boolean, val angle:Double?,
    val frame:Detection, val gauge:GaugeSample, val capturedAt:Long
) {
    val spanPx get()=gauge.span/minOf(frameW.toDouble()/screenW,frameH.toDouble()/screenH)
    fun json()=JSONObject().put("target_pct",target).put("screen",JSONArray(listOf(screenW,screenH)))
        .put("start_px",JSONArray(listOf(x,y))).put("end_px",JSONArray(listOf(x,endY)))
        .put("drag_px",endY-y).put("span_px",spanPx.rounded()).put("drag_ms",dragMs)
        .put("hold_ms",holdMs).put("frame_ms",interval).put("bucket_ms",bucket)
        .put("adjusted",adjusted).put("aim_deg",angle)
}

/** Five baseline releases, then freeze a bounded bias correction. Samples
 * after the change never influence the baseline or the tested correction. */
internal class PowerHistory(val data:JSONObject=JSONObject()) {
    private fun key(w:Int,h:Int,bucket:Int,target:Int)="$w/$h/$bucket/$target"
    fun correction(w:Int,h:Int,bucket:Int,target:Int):Double? =
        data.optJSONObject(key(w,h,bucket,target))?.optDouble("correction")?.takeIf { it.isFinite() }

    fun accept(record:JSONObject) {
        val a=record.optJSONObject("power_action") ?: return
        if (record.optString("source")!="observation" || record.optBoolean("usable") ||
            a.optString("status")!="MEASURED" || !a.has("measured_pct") ||
            a.optInt("samples")<2 || !record.has("actual_results")) return
        val display=a.getJSONArray("screen")
        val target=a.getInt("target_pct")
        val key=key(display.getInt(0),display.getInt(1),a.getInt("bucket_ms"),target)
        val row=data.optJSONObject(key) ?: JSONObject()
        val adjusted=a.getBoolean("adjusted")
        if (adjusted!=row.has("correction")) return
        val pct=a.getDouble("measured_pct")
        if (pct !in 0.0..100.0) return
        val phase=if (adjusted) "after" else "before"
        val group=row.optJSONObject(phase) ?: JSONObject()
        val n=group.optInt("n",0)+1
        val old=group.optDouble("mean",0.0)
        val mean=old+(pct-old)/n
        val m2=group.optDouble("m2",0.0)+(pct-old)*(pct-mean)
        group.put("n",n).put("mean",mean).put("m2",m2)
        row.put(phase,group)
        if (!adjusted && n>=5 && sqrt(m2.coerceAtLeast(0.0)/(n-1))<=5.0) {
            row.put("correction",((target-mean)/100).coerceIn(-.10,.10))
        }
        data.put(key,row).put("last",key)
    }

    fun summary():String {
        val key=data.optString("last","")
        val row=data.optJSONObject(key) ?: return "รอช็อตที่อ่านแถบได้ต่อเนื่อง"
        fun stats(name:String):String {
            val g=row.optJSONObject(name) ?: return "ยังไม่มี"
            val n=g.getInt("n")
            val mean=g.getDouble("mean")
            val sd=if (n>=5) " • SD %.2f จุด".format(sqrt(g.getDouble("m2").coerceAtLeast(0.0)/(n-1))) else " • รอครบ 5"
            return "$n ครั้ง • เฉลี่ย %.1f%%".format(mean)+sd
        }
        val (w,h,ms,target)=key.split("/")
        return "เป้า $target% • $w × $h • กลุ่ม ≤ $ms ms/เฟรม\nก่อนปรับ ${stats("before")}\nหลังปรับ ${stats("after")}"
    }
}

internal class PowerGate(private val target:Int,private val cap:Int?=null,private val solo:Boolean=false,private val exact:Boolean=false) {
    init { require(target in 1..100) }
    private var previous:Detection?=null
    private var lastStamp=0L
    private val periods=ArrayDeque<Int>()
    fun reset() { previous=null; periods.clear() }

    fun check(d:Detection?,gauge:GaugeSample?,stamp:Long,now:Long,w:Int,h:Int,sw:Int,sh:Int,
              history:PowerHistory):PowerPlan? {
        val old=previous
        val dt=stamp-lastStamp
        lastStamp=stamp
        val angle=d?.ui?.aimAngle ?: d?.ui?.cueAngle
        val cue=d?.balls?.singleOrNull { it.number==0 && it.confidence>=.74 }
        val sx=w.toDouble()/sw
        val sy=h.toDouble()/sh
        if (d==null || d.ui.placing || d.ui.aimOnly || d.ui.prohibited!=null || gauge?.idle!=true || gauge.rest!=d.ui.meter || angle==null ||
            angle !in 0.0..360.0 || cue==null || d.pockets.size<4 || (d.ui.pull ?: 1.0)>.015 ||
            sw<=sh || sh<1 || w<=h || h<1 || abs(sx/sy-1)>.05) {
            reset()
            return null
        }
        val m=gauge.rest
        val prevAngle=old?.ui?.aimAngle ?: old?.ui?.cueAngle
        val prevCue=old?.balls?.singleOrNull { it.number==0 }
        val prevMeter=old?.ui?.meter
        previous=d
        if (prevMeter==null || prevCue==null || prevAngle==null || dt !in 10..200 ||
            abs(Math.IEEEremainder(angle-prevAngle,360.0))>1.5 ||
            (cue.center-prevCue.center).length()>.008 || abs(m.t-prevMeter.t)>2 ||
            abs(m.b-prevMeter.b)>2 || abs(m.l+m.r-prevMeter.l-prevMeter.r)>4 ||
            abs(old.table.l-d.table.l)>3 || abs(old.table.t-d.table.t)>3 ||
            abs(old.table.r-d.table.r)>3 || abs(old.table.b-d.table.b)>3) {
            periods.clear()
            return null
        }
        periods.addLast(dt.toInt())
        if (periods.size<3) return null
        if (periods.size>5) periods.removeFirst()
        // A single delayed frame can leave only one reading on a short
        // plateau. Budget for the slowest of the recent real SOLO frames.
        val period=if (solo) periods.max() else periods.sorted()[periods.size/2]
        return plan(d,gauge,angle,period,now,w,h,sw,sh,history)
    }

    /** The user's own tap needs the live slot, not a solved shot. Never
     * export a guessed heading or a default cadence as a measurement. */
    fun manual(d:Detection?,gauge:GaugeSample?,now:Long,w:Int,h:Int,sw:Int,sh:Int,
               history:PowerHistory):PowerPlan? {
        if (cap!=null || d==null || d.ui.aimOnly || d.ui.prohibited!=null || gauge?.confirmsRest(d.ui)!=true ||
            sw<=sh || sh<1 || w<=h || h<1 || abs(w.toDouble()*sh/(sw.toDouble()*h)-1)>.05) return null
        return plan(d,gauge,null,periods.sorted().let { it.getOrNull(it.size/2) } ?: 100,
            now,w,h,sw,sh,history)
    }

    private fun plan(d:Detection,gauge:GaugeSample,angle:Double?,period:Int,now:Long,
                     w:Int,h:Int,sw:Int,sh:Int,history:PowerHistory):PowerPlan? {
        val m=gauge.rest
        val sx=w.toDouble()/sw
        val sy=h.toDouble()/sh
        val bucket=when { period<=60 -> 60; period<=100 -> 100; period<=150 -> 150; else -> 200 }
        val correction=if (exact) null else history.correction(sw,sh,bucket,target)
        val fraction=(target*.01+(correction ?: 0.0)).coerceIn(.01,(m.h-1)/gauge.span)
        // MediaProjection fits the complete screen into the encoder surface.
        val scale=minOf(sx,sy)
        val x=((gauge.center-(w-sw*scale)/2)/scale).roundToInt()
        val y=((m.t-(h-sh*scale)/2)/scale).roundToInt()
        // Integer rounding can turn 10% into 9.89% on a 263 px bar.
        val minimum=if (cap!=null && cap>=20 && target>=SoloPractice.MIN_POWER)
            kotlin.math.ceil(gauge.span*SoloPractice.MIN_POWER/100/scale).toInt() else 1
        val requested=(gauge.span*fraction/scale).roundToInt().coerceAtLeast(minimum)
        // On a cloud display the tip and brightness can lead the requested
        // drag by two percentage points. Reserve that headroom only when
        // approaching an automatic ceiling, including the opening shot.
        val end=y+if (cap==null) requested else {
            val margin=if (exact) .0 else minOf(2.1,cap*.08)
            minOf(requested,(gauge.span*(cap-margin)/100/scale).toInt())
        }
        if (m.l<=0 || m.r>=d.table.l || m.t<d.table.t || m.b>d.table.b ||
            x !in 1 until sw || y<=0 || end<=y || end>=sh || end>y+m.h/scale) return null
        return PowerPlan(target,sw,sh,w,h,x,y,end,maxOf(600L,bucket*5L),bucket*3L,
            period,bucket,correction!=null || end-y<requested,angle,d,gauge,now)
    }
}

internal val WP_QUICK_POWER_LEVELS=listOf(25,50,75,100)

/** User button and gesture callbacks run on the main thread. Camera frames
 * and the SQLite handoff run on the WP worker. No timer can start a shot. */
internal class PowerPractice(target:Int,private val cap:Int?=null,private val solo:Boolean=false,private val exact:Boolean=false) {
    companion object { const val MANUAL_FRAME_MS=500L }
    @Volatile var target=target
        private set
    private var gate=PowerGate(target,cap,solo,exact)
    private var waitReason="รอโต๊ะ"

    /** Called on the WP worker after the expanded panel has flushed the shot. */
    @Synchronized fun select(percent:Int) {
        check(active==null)
        if (target==percent) return
        manual=null
        gate=PowerGate(percent,cap,solo,exact)
        target=percent
        ready=null
        lastResult=""
        waitReason="รอโต๊ะ"
    }
    /** The live manual strip may change the next pull, never the shot
     * already in progress or an optimizer-owned power setting. */
    @Synchronized fun selectManualPreset(percent:Int):Boolean {
        if (cap!=null || active!=null || percent !in WP_QUICK_POWER_LEVELS) return false
        select(percent)
        return true
    }

    /** The nominated-pocket solver publishes the exact predicted force.
     * This only changes the next manual W pull and never releases a shot. */
    @Synchronized fun selectAimPower(percent:Int):Boolean {
        if(cap!=null || active!=null || percent !in WP_QUICK_POWER_LEVELS)return false
        select(percent)
        return true
    }

    private var ready:PowerPlan?=null
    private var manual:PowerPlan?=null
    private var active:Attempt?=null
    private var lastResult=""
    private class Attempt(val plan:PowerPlan,val start:Long) {
        val id=UUID.randomUUID().toString()
        var hold=0L
        var release=0L
        var cancelled=false
        var movement=0L
        var invalid=false
        var noteSent=false
        var lastTime=0L
        var lastStamp=0L
        var samples=0
        var pct=0.0
        var tipFraction=0.0
        private var minTip=0
        private var maxTip=0
        private var minPct=0.0
        private var maxPct=0.0
        val aim=PoolFocus.direction(plan.frame)
        val targetId=aim?.target?.let { plan.frame.balls[it].number }
        fun action()=plan.json().put("id",id).put("expected_touch",aim?.touch?.xy())
            .put("expected_ball",targetId)
        fun sample(now:Long,stamp:Long,gauge:GaugeSample?) {
            if (hold==0L || now<hold || release>0 && now>release || movement!=0L) return
            val pctNow=gauge?.power?.times(100)
            if (gauge==null || pctNow==null || gauge.idle || gauge.tip<=plan.gauge.rest.t ||
                abs(gauge.rest.t-plan.gauge.rest.t)>2 ||
                abs(gauge.center-plan.gauge.center)>2 || abs(gauge.rest.b-plan.gauge.rest.b)>2) {
                samples=0
                return
            }
            // A slow final step can look like a plateau in colour alone.
            // Bound the spread over the entire contiguous hold, including
            // both tip positions, before averaging the colour readings.
            val tip=gauge.tip
            val tolerance=maxOf(1,(plan.gauge.rest.h*.004).roundToInt())
            if (samples==0 || stamp-lastStamp !in 10..200 ||
                tip !in maxTip-tolerance..minTip+tolerance ||
                pctNow<maxPct-2.0 || pctNow>minPct+2.0) {
                samples=0
                minTip=tip
                maxTip=tip
                minPct=pctNow
                maxPct=pctNow
            } else {
                minTip=minOf(minTip,tip)
                maxTip=maxOf(maxTip,tip)
                minPct=minOf(minPct,pctNow)
                maxPct=maxOf(maxPct,pctNow)
            }
            lastTime=now
            lastStamp=stamp
            samples++
            pct+=(pctNow-pct)/samples
            tipFraction=(tip-plan.gauge.rest.t).toDouble()/plan.gauge.rest.h
        }
        fun measured()=samples>=2 && release-lastTime in 0..200 && !invalid && !cancelled &&
            hold-start in plan.dragMs-50..plan.dragMs+250 &&
            release-hold in plan.holdMs-50..plan.holdMs+250 && movement-release in -60..350
    }

    @Synchronized fun label():String {
        val a=active
        val state=when {
            manual!=null -> "พร้อม"
            a==null -> if (ready==null) waitReason else "พร้อม"
            a.cancelled -> "ยกเลิก"
            a.movement!=0L -> "รอลูกหยุด"
            a.release!=0L -> "ปล่อยแล้ว"
            a.hold!=0L -> "ค้าง"
            else -> "ดึง"
        }
        val read=if (a==null) lastResult else if (a.samples>=2) "%.1f%%".format(a.pct) else ""
        return "$state • เป้า $target% • วัด ${read.ifEmpty { "–" }}"
    }
    @Synchronized fun shotInProgress()=active!=null
    @Synchronized fun currentPlan()=ready?.takeIf { active==null }
    @Synchronized fun available()=ready!=null && active==null
    @Synchronized fun canTap()=cap==null && (manual!=null || available())

    @Synchronized fun tap(now:Long):PowerPlan? {
        if (cap!=null) return null
        val live=manual
        manual=null
        // Keep the full measurement when available. Otherwise only send
        // the requested drag. No pending tap, inferred angle or retry.
        if (available() && now-requireNotNull(ready).capturedAt in 0..200) return begin(now)
        ready=null
        gate.reset()
        return live?.takeIf { now-it.capturedAt in 0..MANUAL_FRAME_MS }
    }

    @Synchronized fun hint()=when {
        active?.movement?.let { it!=0L }==true -> "กำลังตรวจว่าลูกหยุดครบ"
        active!=null -> "รอช็อตนี้จบก่อน"
        ready!=null -> "รอภาพล่าสุด"
        else -> waitReason
    }
    @Synchronized fun begin(now:Long):PowerPlan? {
        val plan=ready ?: return null
        manual=null
        ready=null
        gate.reset()
        if (active!=null || now-plan.capturedAt !in 0..200) {
            waitReason="รอภาพล่าสุด"
            return null
        }
        active=Attempt(plan,now)
        lastResult=""
        return plan
    }
    @Synchronized fun held(plan:PowerPlan,now:Long) {
        active?.takeIf { it.plan===plan }?.hold=now
    }
    @Synchronized fun released(plan:PowerPlan,now:Long,ok:Boolean) {
        active?.takeIf { it.plan===plan }?.let {
            it.release=now
            it.cancelled=!ok
        }
    }

    /** Attach to exactly the first motion following this release. A failed
     * dispatch or a missing motion still receives an auditable WP record. */
    @Synchronized fun frame(
        d:Detection?,gauge:GaugeSample?,stable:Boolean,moving:Boolean,stamp:Long,now:Long,
        w:Int,h:Int,sw:Int,sh:Int,history:PowerHistory,decision:JSONObject?,shot:JSONObject?,
        base:(PowerPlan)->JSONObject
    ):JSONObject? {
        val a=active
        manual=if (cap==null && (a==null || a.release>0 && now>a.release))
            gate.manual(d,gauge,now,w,h,sw,sh,history) else null
        if (a==null) {
            ready=gate.check(d?.takeIf { stable && !moving && shot==null },gauge,stamp,now,w,h,sw,sh,history)
            val bar=d?.let { powerBarHint(it.ui,gauge?.idle==true) }
            waitReason=when {
                moving || shot!=null -> "รอลูกหยุด"
                sw<=sh || sh<=0 || w<=h || h<=0 || abs(w.toDouble()*sh/(sw.toDouble()*h)-1)>.05 -> "แชร์เต็มจอแนวนอน"
                d==null || d.pockets.size<4 -> "รอโต๊ะ"
                d.balls.count { it.number==0 && it.confidence>=.74 }!=1 -> "รอลูกขาว"
                d.ui.prohibited!=null -> "วงแดงห้ามแทง • เล็งลูกอื่น"
                bar!=null -> bar
                d.ui.aimOnly -> "วงเล็งชิดลูกขาว • ปรับแนวไม้"
                d.ui.aimAngle==null && d.ui.cueAngle==null -> "รอแนวเล็ง"
                else -> "เล็งให้นิ่ง"
            }
            return null
        }
        if (now<a.start) return null
        if (!a.noteSent && decision!=null) {
            decision.put("power_action",a.action())
            a.noteSent=true
        }
        val p=a.plan
        if (w!=p.frameW || h!=p.frameH || sw!=p.screenW || sh!=p.screenH) a.invalid=true
        if (moving && a.movement==0L) {
            a.movement=now
            if (a.hold==0L || now<a.hold+p.holdMs-60) a.invalid=true
        }
        a.sample(now,stamp,gauge)
        val timeout=now-a.start>p.dragMs+p.holdMs+1200 && a.movement==0L
        val endedWithoutRecord=a.movement!=0L && !moving && shot==null
        if (a.cancelled || timeout || endedWithoutRecord || now-a.start>30_000 || a.invalid && a.movement!=0L) {
            return finish(null,base,if (a.cancelled) "CANCELLED" else "MISSED")
        }
        if (shot!=null && a.movement!=0L) finish(shot,base,null)
        return null
    }
    @Synchronized fun interrupt(shot:JSONObject?,base:(PowerPlan)->JSONObject):JSONObject? {
        gate.reset()
        manual=null
        ready=null
        return finish(shot?.takeIf { active?.movement!=0L },base,"INTERRUPTED")
    }

    private fun finish(shot:JSONObject?,base:(PowerPlan)->JSONObject,status:String?):JSONObject? {
        val a=active ?: return null
        val p=a.plan
        active=null
        val record=shot ?: base(p).put("observations",PoolData.detection(p.frame,p.frameW,p.frameH))
            .put("trajectories",JSONArray(p.frame.known.map { Sample(0,it.id,it.p,V.ZERO).json() }))
            .put("potted",JSONArray()).put("usable",false).put("failed_cases","uncertain")
        val valid=status==null && a.measured() && record.has("actual_results") &&
            record.optJSONObject("stroke")?.optDouble("pull")?.let {
                abs(it-a.tipFraction)<.025
            }==true
        val action=a.action().put("samples",a.samples)
            .put("status",status ?: if (valid) "MEASURED" else "UNREADABLE")
        if (a.release>a.start) action.put("elapsed_ms",a.release-a.start)
        if (a.samples>0) action.put("tip_px",(a.tipFraction*p.gauge.rest.h*p.spanPx/p.gauge.span).rounded())
        if (valid) {
            action.put("measured_pct",a.pct.rounded()).put("error_pct",(a.pct-p.target).rounded())
            lastResult="%.1f%%".format(a.pct)
        }
        record.optJSONObject("impact")?.let { hit ->
            val expected=a.aim?.touch
            if (expected!=null && a.targetId==hit.getInt("ball") && record.optString("failed_cases")=="none") {
                val point=hit.getJSONArray("point")
                action.put("touch_error",(expected-V(point.getDouble(0)*2,point.getDouble(1))).length().rounded())
            }
        }
        record.put("power_action",action)
        return if (shot==null) record else null
    }
}
