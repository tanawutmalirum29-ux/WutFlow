package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject

/** Read-only tracks use only measured positions and frame timestamps.
 * A disappearing ball is unresolved unless it was seen entering a pocket. */
internal class PoolTracker(private val app: String, private val model: Model,
                           private val calibration:()->PullHistory?={ null }) {
    private var draft:PoolForecast?=null
    private var forecast:PoolForecast?=null
    private var drawnMs=0L
    private var leadMs=0L
    private val meter=PullMeter()
    private val pockets=PocketHistory()
    private var motion:CueMotion?=null
    var latest: Detection?=null
        private set
    private var last: Detection?=null
    private var lastMs=0L
    private var stable=0
    private var firstMs=0L
    private var previousStable: Detection?=null
    private var trace=JSONArray()
    private var potted=mutableSetOf<Int>()
    private var misses=mutableMapOf<Int,Int>()
    private var lost=false
    var moving=false
        private set
    var confirmed: Detection?=null
        private set
    var status="รอภาพโต๊ะ"
        private set
    private var record: JSONObject?=null
    private var lastPixels: Pixels?=null
    private var cached: Detection?=null
    var audit=FrameAudit()
        private set
    private var retries=0
    var evaluations=0
        private set

    fun feed(f: Pixels,ms: Long,wall: Long): JSONObject? {
        val prev=lastPixels
        // Exact pixel equality, not an integer hash collision. This single
        // in-memory frame dies with the observation session.
        val raw=if (prev?.w==f.w && prev.h==f.h && f.rgb.contentEquals(prev.rgb)) cached
            else {
                audit=FrameAudit()
                PoolVision.detect(f,audit).also { cached=it; lastPixels=f; evaluations++ }
            }
        val dt=ms-lastMs
        val prior=last
        if (prior==null || raw==null || dt !in 1..2000 || !sameTable(prior.table,raw.table)) {
            meter.reset()
            pockets.reset()
            draft=null
        }
        val d=if (raw==null || moving) raw else meter.measure(raw,ms)
        latest=d
        // Four or five measured pockets still support cue motion. The
        // complete-table gate remains mandatory for scoring and pots.
        if (d==null || d.known.isEmpty()) {
            meter.reset()
            previousStable=null
            // Show measured outlines, including uncertain identities, but
            // never use a partial rack to infer a pot or train the model.
            confirmed=d
            stable=0
            retries++
            status=if (d==null) "หลักฐานไม่พอ • ${audit.issue.label} • กำลังตรวจเพิ่ม"
                else "อ่านได้ ${d.known.size}/${d.balls.size} ลูก • กำลังตรวจเพิ่ม"
            if (moving) {
                lost=true
                motion?.point((ms-firstMs).toInt(),null,false)
            }
            if (retries>=3) {
                last=null
                previousStable=null
                return finish(true)
            }
            return null
        }
        retries=0
        val previousPocket=pockets.observe(d,ms)
        val oldMs=lastMs
        lastMs=ms
        last=d
        if (prior==null || dt !in 1..2000 || !sameTable(prior.table,d.table)) {
            stable=0
            confirmed=null
            previousStable=null
            status="กำลังยืนยันโต๊ะ"
            return finish(true)
        }
        fun reliable(frame: Detection)=frame.known.filter { ball ->
            frame.balls.any { it.number==ball.id && it.confidence>=.74 }
        }.associateBy { it.id }
        val before=reliable(prior)
        val current=reliable(d)
        val uncertain=!prior.ready || !d.ready
        val movementThreshold=maxOf(.005,2.1/d.table.h)
        val changed=current.any { (id,b) -> before[id]?.let { (it.p-b.p).length()>movementThreshold }==true } ||
            (!uncertain && current.keys!=before.keys)
        stable=if (changed) 0 else stable+1
        confirmed=if (stable>=2 || moving) d else null
        if (!moving && changed && previousStable!=null) {
            moving=true
            firstMs=oldMs
            val draw=meter.release(ms,before[0]?.p,current[0]?.p)
            val start=draw ?: requireNotNull(previousStable)
            val pull=draw?.ui?.pull
            if (pull!=null) {
                motion=CueMotion(pull,requireNotNull(before[0]).p)
                leadMs=ms-drawnMs
                forecast=draft?.takeIf { it.frame==draw && leadMs in 1..350 }
            }
            draft=null
            meter.reset()
            record=PoolData.base(app,model,"observation",f.w,f.h,wall-dt)
                .put("observations",PoolData.detection(start,f.w,f.h))
            for (b in reliable(start).values) trace.put(Sample(0,b.id,b.p,V.ZERO).json())
            if (trace.length()==0) { moving=false; record=null; return null }
        }
        if (!moving && stable>=2) {
            previousStable=d
            // Freeze the prediction on a stationary frame, strictly before
            // observing any moving positions or updating the calibration.
            val pull=d.ui.pull
            if (pull!=null && pull>=.035) {
                drawnMs=ms
                if (d.pockets.size<6 && previousPocket==null) draft=null
                else if (draft?.frame!=d) draft=calibration()?.launch(pull)?.let {
                    PoolForecast.make(d,model,it,previousPocket)
                }
            }
        }
        status=when {
            uncertain -> "${audit.issue.label} • ระบุได้ ${current.size}/${d.balls.size} ลูก"
            moving -> "กำลังติดตาม • ${d.balls.size} ลูก"
            stable>=2 -> "หยุดนิ่ง • ${d.balls.size} ลูก"
            else -> "กำลังตรวจซ้ำ"
        }
        if (!moving) {
            val pull=d.ui.pull
            if (pull!=null && pull>=.035) status+=when {
                draft?.frame==d -> " • บันทึกคำทายก่อนแทง"
                calibration()?.launch(pull)==null -> " • รอสอบเทียบ"
                d.pockets.size<6 && previousPocket==null -> " • รอภาพหลุมเพิ่ม"
                else -> " • รอแนวเล็งชัด"
            }
            return null
        }
        val cue=current[0]
        val clear=cue!=null && d.balls.none { it.number!=0 && (it.center-cue.p).length()<3*cue.radius } &&
            current.none { (id,b) -> id!=0 && before[id]?.let { (it.p-b.p).length()>movementThreshold }==true }
        motion?.point((ms-firstMs).toInt(),cue?.p,clear)
        if (uncertain || forecast?.frame?.ready==false || current.keys.any { it !in before } || dt>500) lost=true
        for ((id,b) in before) if (id !in current) {
            if (!uncertain && d.pockets.any { (it-b.p).length()<=b.radius*2.6 }) misses[id]=1
            else lost=true
        }
        for (id in misses.keys.toList()) {
            if (uncertain || id in current) { misses.remove(id); potted.remove(id); lost=true }
            else if (id !in before && misses.compute(id) { _,v -> (v ?: 0)+1 }!!>=3) potted+=id
        }
        for ((id,b) in current) {
            val a=before[id] ?: continue
            val velocity=(b.p-a.p)*(1000.0/dt)
            trace.put(Sample((ms-firstMs).toInt(),id,b.p,velocity).json())
        }
        if (stable>=3 || ms-firstMs>25000 || trace.length()>2000) {
            record?.put("actual_results",PoolData.detection(d,f.w,f.h))
            previousStable=if (stable>=3) d else null
            return finish(stable<3)
        }
        return null
    }

    private fun sameTable(a: Bounds,b: Bounds): Boolean {
        // The sampled edge can move by a pixel between compressed frames.
        val t=maxOf(3,a.h/120)
        return kotlin.math.abs(a.l-b.l)<=t && kotlin.math.abs(a.t-b.t)<=t &&
            kotlin.math.abs(a.r-b.r)<=t && kotlin.math.abs(a.b-b.b)<=t
    }

    fun finish(interrupted: Boolean): JSONObject? {
        val complete=!lost && !interrupted
        // An unresolved colour elsewhere on the table does not erase the
        // observed cue path. Keep the whole shot quarantined regardless.
        motion?.let { record?.put("stroke",it.result(!interrupted)) }
        forecast?.let { prediction ->
            record?.let { shot ->
                shot.put("forecast",prediction.json(leadMs))
                if (complete) last?.let { prediction.compare(shot,it,potted) }
            }
        }
        forecast=null
        motion=null
        val out=record?.put("trajectories",trace)?.put("potted",JSONArray(if (complete) potted.toList() else emptyList<Int>()))
            ?.put("failed_cases",if (lost || interrupted) "uncertain" else "none")
            ?.put("usable",false)
        trace=JSONArray()
        moving=false
        lost=false
        potted.clear()
        misses.clear()
        record=null
        return out
    }
}
