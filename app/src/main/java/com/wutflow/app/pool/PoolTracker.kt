package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject

/** Read-only tracks use only measured positions and frame timestamps.
 * A disappearing ball is unresolved unless it was seen entering a pocket. */
internal class PoolTracker(private val app: String, private var model: Model,
                           private val expert:()->PoolExpertModel={ PoolExpertModel() },
                           private val positionsOnly:Boolean=false,
                           private val leftControlRestOnly:Boolean=false,
                           private val soloTraining:Boolean=false,
                           private val aimVision:Boolean=false,
                           private val centrePractice:Boolean=false,
                           private val gridTraining:Boolean=false,
                           private val manualMatch:Boolean=false,
                           private val formulaCapture:()->Boolean={false},
                           private val soloFormula:()->Boolean={false},
                           private val calibration:()->PullHistory?={ null }) {
    private var preview=PoolPreview(model,soloFormula)
    fun practiceModel(next:Model) {
        if (next==model) return
        check(!moving && record==null)
        model=next
        preview=PoolPreview(next,soloFormula)
        draft=null
    }
    // Committed input is a fallback for computation, never a measurement.
    var selectedSpin:V?=null
    // For autoplay, only a dispatched power gesture can start a shot record.
    // Aim swipes must not be misclassified as a stroke by outline tracking.
    var automaticStrokeExpected=false
    private var draft:PoolForecast?=null
    private var draftSoloSetting=false
    private var forecast:PoolForecast?=null
    private var drawnMs=0L
    private var leadMs=0L
    // Measurement-only sessions retain independent raw observations.
    private val steadyPlay=positionsOnly && (manualMatch ||
        leftControlRestOnly && !soloTraining && !gridTraining && !centrePractice)
    private val scanner=MotionScanner(rememberTable=steadyPlay)
    private var scanStart=0L
    private var scanEnd=0L
    private var analysed=0
    private var localScans=0
    private var unread=0
    private var scanNanos=0L
    private var cachedMotion=false
    var regionScan=false
        private set
    fun profileStages(timestamps:LongArray) { scanner.profile(timestamps) }
    private val tracks=PoolTracks()
    private val turn=PoolTurnMemory()
    private val stationary=if (steadyPlay) PoolStationaryBalls() else null
    private val rest=PoolRestWindow()
    val trackKeys get()=tracks.keys
    private var contacts=PoolContacts()
    private val meter=PullMeter()
    private val scale=PoolGauge()
    var gauge:GaugeSample?=null
        private set
    private val pockets=PocketHistory()
    private var previousPocket:V?=null
    private var quietSince=0L
    private var motion:CueMotion?=null
    private var rolling:PoolRoll?=null
    val rollGuides get()=rolling?.guides.orEmpty()
    var latest: Detection?=null
        private set
    private var last: Detection?=null
    private var lastMs=0L
    private var stable=0
    private var firstMs=0L
    private var previousStable: Detection?=null
    private var previousIdle=false
    private var soloStillSince:Long?=null
    private var nextAimSince:Long?=null
    private var trace=JSONArray()
    private var replayGaps=JSONArray()
    private fun replayGap(ms:Long,reason:String) {
        if(replayGaps.length()<64) replayGaps.put(JSONArray(listOf((ms-firstMs).coerceAtLeast(0),reason)))
    }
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
    private var cachedSolo=false
    private var cachedAudit=FrameAudit()
    // True only when the tracker observed a settled end on this frame.
    var settledResult=false
        private set
    var audit=FrameAudit()
        private set
    private var retries=0
    var evaluations=0
        private set

    fun feed(f: Pixels,ms: Long,wall: Long,blank:Boolean=false): JSONObject? {
        if(lastMs!=0L && ms<=lastMs) {
            // A duplicate or out-of-order capture never supplies dt or a stop.
            audit=FrameAudit().apply { issue=FrameIssue.DETECTOR }
            latest=null
            gauge=null
            return null
        }
        val begin=System.nanoTime()
        val wasMoving=moving
        val prev=lastPixels
        val scanMotion=moving && positionsOnly && !centrePractice
        regionScan=false
        val armedSolo=(soloTraining || gridTraining) && automaticStrokeExpected
        // Exact pixel equality, not an integer hash collision. This single
        // in-memory frame dies with the observation session.
        val raw=when {
            blank -> {
                scanner.forgetTable()
                lastPixels=null
                audit=FrameAudit().apply { issue=FrameIssue.BLANK }
                null
            }
            !scanMotion && !cachedMotion && cachedSolo==armedSolo && prev?.w==f.w && prev.h==f.h && f.rgb.contentEquals(prev.rgb) -> {
                audit=cachedAudit
                cached
            }
            else -> {
                // A local motion scan skips aim detection. Verify a possible
                // change of player with fresh full frames.
                val anchor=last?.takeIf { scanMotion && nextAimSince==null && prev?.w==f.w && prev.h==f.h &&
                    (retries==0 || manualMatch && ms-lastMs in 1..350) }
                scanner.read(f,ms,anchor,tracks,positionsOnly,armedSolo,centrePractice,allowRegion=retries==0).also {
                    audit=scanner.audit
                    regionScan=scanner.local
                    cachedMotion=scanMotion
                    cached=it; cachedSolo=armedSolo; cachedAudit=audit; lastPixels=f; evaluations++
                }
            }
        }
        val reading=scale.read(f,raw,ms)
        val enriched=if (raw!=null && reading?.power!=null) {
            val slot=reading.rest.copy(t=reading.tip)
            raw.copy(ui=raw.ui.copy(meter=slot,power=reading.power,verifiedPower=reading.power,
                pull=(reading.tip-reading.rest.t).toDouble()/reading.rest.h))
        } else raw
        val optics=if (aimVision && !regionScan && enriched!=null) AimDrillVision(f,audit.felt) else null
        val measured=if (optics!=null && enriched!=null) optics.read(enriched) else enriched
        val result=observe(measured,ms,wall,f.w,f.h,reading,optics)
        if(!wasMoving && moving) {
            scanStart=ms
            analysed=0
            localScans=0
            unread=0
            scanNanos=0L
        }
        if(wasMoving || moving) {
            scanEnd=ms
            analysed++
            if(regionScan)localScans++
            if(measured?.balls?.singleOrNull{it.number==0 && !it.remembered && it.confidence>=.74}==null)unread++
            scanNanos+=System.nanoTime()-begin
            if(result!=null && analysed>1 && scanEnd>scanStart) {
                result.put("motion_scan",JSONObject().put("frames",analysed).put("local",localScans)
                    .put("missing_cue",unread).put("span_ms",scanEnd-scanStart).put("read_us",scanNanos/1000))
            }
        }
        return result
    }

    internal fun observe(raw:Detection?,ms:Long,wall:Long,width:Int,height:Int,
                         reading:GaugeSample?=null,optics:AimDrillVision?=null):JSONObject? {
        settledResult=false
        gauge=reading
        val dt=ms-lastMs
        val prior=last
        val solo=soloTraining && leftControlRestOnly && moving && automaticStrokeExpected
        val gapLimit=when {
            solo && retries>0 -> 650
            manualMatch && moving && (retries>0 || raw==null || raw.balls.isEmpty()) -> 350
            else -> 500
        }
        val same=raw?.ui?.placing!=true && audit.issue!=FrameIssue.OVERLAY && prior!=null && dt in 1..gapLimit && (raw==null || sameTable(prior.table,raw.table))
        val idle=raw!=null && reading?.confirmsRest(raw.ui)==true
        val stayedIdle=same && idle && previousIdle && (!leftControlRestOnly || dt in 1..250)
        previousIdle=idle
        if (!solo || !idle || !same) soloStillSince=null
        if (!same) tracks.reset()
        if (!moving || !same || raw==null || raw.balls.isEmpty()) rest.reset()
        // A visible table with no readable disks is also a gap. Keep
        // the previous matches privately, never draw them on this frame.
        if (!same || moving) turn.reset()
        if (!same || moving || raw==null) stationary?.reset()
        val still=steadyPlay && raw?.positionsOnly==true && raw.ui.meter!=null && !raw.ui.placing
        val layout=if (raw==null || moving || !raw.positionsOnly) raw else {
            val current=stationary?.read(raw) ?: raw
            if (current.balls.isEmpty()) current
            else turn.project(current,optics.takeIf { idle },centrePractice=centrePractice,
                learnNew=!manualMatch || current.ui.manualAimRest())
        }
        val measured=if (layout==null || layout.balls.isEmpty()) layout else tracks.update(layout,ms,moving)
        if (tracks.moved) turn.reset()
        // Never carry a solved aim across a gap, motion or a new outline.
        if (measured==null || measured.balls.isEmpty() || tracks.incomplete || tracks.moved || moving)
            preview.reset()
        latest=measured
        if (measured!=null) audit.observed(measured)
        if (!same || measured==null || measured.balls.isEmpty()) {
            nextAimSince=null
            meter.reset()
            pockets.reset()
            previousPocket=null
            draft=null
        }
        if (measured==null || measured.balls.isEmpty()) {
            confirmed=measured
            stable=0
            retries++
            status="หลักฐานไม่พอ • ${audit.issue.label} • กำลังตรวจเพิ่ม"
            if (moving) {
                lost=true
                replayGap(ms,audit.issue.name)
                contacts.gap()
                rolling?.gap()
                motion?.point((ms-firstMs).toInt(),null,false)
            }
            // A brief halo can hide the entire outline while the gauge
            // returns. Keep the stroke open, never bridge the motion gap.
            if (solo && same && dt<=650 && raw!=null && raw.positionsOnly && raw.pockets.size==6)
                return null
            // A burst of missing captures during a manual stroke is time,
            // not a count of balls or a measured stop. The evidence above
            // is interrupted immediately. Only the observation stays open
            // until the short association window expires.
            if (manualMatch && moving && same && dt in 1..350) return null
            if (!same || retries>=3) {
                tracks.reset()
                last=null
                previousStable=null
                return finish(true)
            }
            return null
        }
        val gap=retries>0
        retries=0
        val oldMs=lastMs
        lastMs=ms
        if (!same) {
            if(moving) replayGap(ms,"TABLE_OR_CLOCK_CHANGED")
            stable=0
            confirmed=null
            previousStable=null
            if (measured.ui.placing) {
                status="กำลังวางลูกขาว • รอให้โต๊ะนิ่ง"
                last=null
                // The first few drag frames can precede the halo fade-in.
                // Drop only that brief, unarmed fragment. Preserve an
                // interrupted stroke when a release was actually measured.
                val placing=motion==null && ms-firstMs<350
                return finish(true)?.takeUnless { placing }
            }
            status="กำลังยืนยันโต๊ะ"
            last=meter.measure(measured,ms)
            latest=last
            pockets.observe(measured,ms)
            return finish(true)
        }
        fun reliable(frame: Detection)=frame.balls.mapNotNull { b ->
            b.number?.takeIf { b.confidence>=.74 }?.let { Ball(it,b.center,b.radius) }
        }.associateBy { it.id }
        val before=reliable(prior)
        val current=reliable(measured)
        val uncertain=!prior.ready || !measured.ready
        val movementThreshold=maxOf(.006,2.7/measured.table.h)
        val changed=tracks.moved || (!measured.positionsOnly && !uncertain && current.size!=before.size)
        // A user's pull needs no W action. The bar must actually leave
        // the image and the same cue must leave its measured draw point.
        // This opens observation only, never autoplay or a gesture.
        val handRelease=if (manualMatch && !automaticStrokeExpected && !moving && changed &&
            previousStable!=null && !gap && !idle && measured.ui.meter==null &&
            measured.positionsOnly && before[0]!=null && current[0]!=null)
            meter.release(ms,before[0]?.p,current[0]?.p)?.takeIf { it.ui.meter!=null }
        else null
        // WP restores the left control only on a stopped table. A changed
        // outline under it invalidates the aim, never starts another stroke.
        // The first returning frame may include the last real displacement.
        // Later jitter must not invent velocity, collisions or a training label.
        if (!solo && !(gridTraining && moving) && changed && (idle && (!moving || stayedIdle) ||
                !moving && (still || leftControlRestOnly && !automaticStrokeExpected && handRelease==null))) {
            preview.reset()
            previousStable=null
            draft=null
            confirmed=null
            stable=0
            quietSince=ms
            last=measured
            status=if (idle || still) "แถบแรงพร้อม • ตรวจตำแหน่งลูกใหม่" else "รอแถบแรงซ้าย • ตรวจตำแหน่งใหม่"
            if (moving) {
                record?.put("actual_results",PoolData.detection(measured,width,height))
                if (leftControlRestOnly) record?.put("stop_basis","LEFT_CONTROL")
                return finish(true)
            }
            return null
        }
        // Never let the first moving frame replace the pre-release draw.
        val d=if (moving || changed) measured else meter.measure(measured,ms)
        latest=d
        last=d
        previousPocket=pockets.observe(d,ms)
        if (changed || gap || tracks.incomplete || (!d.positionsOnly && prior.balls.size!=d.balls.size)) {
            stable=0
            quietSince=ms
        } else stable++
        confirmed=if (stable>=2 || moving || current.isEmpty()) d else null
        if (!moving && changed && previousStable!=null) {
            moving=true
            // Measured post-impact motion does not depend on a visible
            // power slider or a pre-shot aim forecast.
            rolling=PoolRoll(model,expert())
            firstMs=oldMs
            replayGaps=JSONArray()
            val draw=handRelease ?: meter.release(ms,before[0]?.p,current[0]?.p)
            val start=draw ?: requireNotNull(previousStable)
            lost=gap || !start.ready
            if (!gap && prior.ready) contacts.observe(0,before,prior.pockets,prior.table.h)
            val pull=draw?.ui?.pull
            if (pull!=null) {
                motion=CueMotion(pull,requireNotNull(before[0]).p)
                leadMs=ms-drawnMs
                forecast=draft?.takeIf { it.frame==draw && leadMs in 1..350 }
            }
            draft=null
            meter.reset()
            record=PoolData.base(app,model,"observation",width,height,wall-dt)
                .put("observations",PoolData.detection(start,width,height))
            for (b in reliable(start).values) trace.put(Sample(0,b.id,b.p,V.ZERO).json())
            // Anonymous disks still move. Keep tracking them for the
            // screen trace without inventing ids for a numbered trajectory.
            if (trace.length()==0) record=null
        }
        if (!moving && stable>=2) {
            previousStable=d
            // Freeze the prediction on a stationary frame, strictly before
            // observing any moving positions or updating the calibration.
            val pull=d.ui.pull
            if (d.ui.prohibited!=null) draft=null
            else if (pull!=null && pull>=.035) {
                drawnMs=ms
                if (d.pockets.size<6 && previousPocket==null) draft=null
                else if (draft?.frame!=d || draftSoloSetting!=soloFormula()) {
                    draftSoloSetting=soloFormula()
                    val launch=calibration()?.launch(pull)
                    draft=if(launch!=null || formulaCapture() || soloFormula() && d.balls.size==1 && d.ui.verifiedPower!=null)PoolForecast.make(d,model,launch,previousPocket,selectedSpin,soloFormula()) else null
                }
            }
        }
        status=when {
            !moving && d.ui.prohibited!=null -> "วงแดงห้ามแทง • เล็งลูกอื่น"
            moving && audit.issue==FrameIssue.IDENTITY -> "กำลังติดตามตำแหน่ง"
            moving && uncertain -> "กำลังติดตาม • ${audit.issue.label}"
            d.packed -> "รอวัดการกระจายหลังเปิดโต๊ะ"
            audit.issue==FrameIssue.IDENTITY -> "ติดตามจากตำแหน่ง"
            uncertain -> audit.issue.label
            moving -> "กำลังติดตาม"
            stable>=2 -> "โต๊ะนิ่ง"
            else -> "กำลังตรวจซ้ำ"
        }
        if (!moving) {
            val pull=d.ui.pull
            if (!d.packed && pull!=null && pull>=.035) status+=when {
                draft?.frame==d -> if(draft?.measuredLaunch==true)" • บันทึกคำทายก่อนแทง" else " • บันทึกคำทายจากสูตร (ยังไม่มีประวัติแรง)"
                calibration()?.launch(pull)==null -> " • รอสอบเทียบ"
                d.pockets.size<6 && previousPocket==null -> " • รอภาพหลุมเพิ่ม"
                else -> " • รอแนวเล็งชัด"
            }
            return null
        }
        if (!gap && !tracks.incomplete && d.pockets.size==6) {
            val visible=current.filterValues { b ->
                d.balls.none { it.number==null && (it.center-b.p).length()<b.radius*4 }
            }
            contacts.observe((ms-firstMs).toInt(),visible,d.pockets,d.table.h)
        }
        else contacts.gap()
        val cue=current[0]
        val clear=cue!=null && !gap && d.balls.none { it.number!=0 && (it.center-cue.p).length()<3*cue.radius } &&
            current.none { (id,b) -> id!=0 && before[id]?.let { (it.p-b.p).length()>movementThreshold }==true }
        motion?.point((ms-firstMs).toInt(),cue?.p,clear)
        if (gap) rolling?.gap() else rolling?.observe((ms-firstMs).toInt(),d,trackKeys)
        if (gap || tracks.incomplete || uncertain || forecast?.frame?.ready==false || current.keys.any { it !in before }) {
            lost=true
            replayGap(ms,when {
                gap -> "MISSING_CAPTURE"
                tracks.incomplete -> "IDENTITY_GAP"
                uncertain -> "UNVERIFIED_LAYOUT"
                else -> "UNMATCHED_IDENTITY"
            })
        }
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
            if (gap) continue
            // A dense break can fill the trace before the balls stop.
            // Bound storage, quarantine an incomplete trace and keep the
            // same stroke alive through the measured end of motion.
            if (trace.length()>=2000) { lost=true; replayGap(ms,"TRACE_LIMIT"); break }
            val velocity=(b.p-a.p)*(1000.0/dt)
            trace.put(Sample((ms-firstMs).toInt(),id,b.p,velocity).json())
        }
        // A burst of encoder duplicates must not end a shot in 30 ms.
        val measuredSettled=stable>=3 && ms-quietSince>=200 && rolling?.waiting!=true
        // A PLAY control may resume only when the game restores the full
        // left stick at rest. Stable ball pixels alone are not sufficient.
        // Position continuity is retained solely for measurement quality.
        // In SOLO the guide may still be waiting for its own fit. Require
        // two current, stationary white centres and the full left control
        // for at least 100 ms. A gap still disqualifies all path metrics.
        val soloReady=solo && idle && d.ready && d.balls.singleOrNull()?.let {
            it.number==0 && !it.remembered
        }==true
        if (!soloReady) soloStillSince=null
        else if (!stayedIdle || changed || gap || tracks.incomplete || soloStillSince==null) soloStillSince=ms
        // Grid timing belongs exclusively to the returning left stick. Motion
        // continuity can reject evidence but never decides the stop instant.
        val settled=if (gridTraining) leftControlRestOnly && stayedIdle
            else if (solo) soloStillSince?.let { ms-it>=100 }==true
            else measuredSettled && (!leftControlRestOnly || stayedIdle)
        if (gap || tracks.incomplete) rest.reset()
        // Reacquiring the idle controls can end a noisy run. Do not score
        // these endpoints or arm W from the recovery frame.
        val recovered=!solo && !settled && if (leftControlRestOnly) stayedIdle
            else !gap && !tracks.incomplete && rest.stopped(d,trackKeys,gauge,ms)
        // In a manual match the other player can aim and shoot before our
        // left stick returns. Close this observation only. Never treat their
        // aim as an idle control or a continuous trajectory for calibration.
        val aiming=manualMatch && leftControlRestOnly && measuredSettled && cue!=null &&
            d.pockets.size==6 && d.balls.none { it.remembered } && reading==null &&
            d.ui.meter==null && d.ui.power==null && d.ui.pull==null &&
            d.ui.cueAngle==null && d.ui.aimAngle?.isFinite()==true
        if (!aiming) nextAimSince=null
        else if (nextAimSince==null || dt>250) nextAimSince=ms
        // Our own aim line can appear a few frames before the left stick.
        val nextAim=nextAimSince?.let { ms-it>=500 }==true
        if (settled || recovered || nextAim || ms-firstMs>25000) {
            if (settled || recovered || nextAim || !manualMatch)
                record?.put("actual_results",PoolData.detection(d,width,height))
            if (nextAim) record?.put("stop_basis","NEXT_AIM")
            else if (leftControlRestOnly && stayedIdle) record?.put("stop_basis","LEFT_CONTROL")
            else if (manualMatch) record?.put("stop_basis","TIMEOUT")
            previousStable=if (settled) d else null
            if (!settled) {
                stable=0
                confirmed=null
            }
            settledResult=settled
            return finish(!settled)
        }
        return null
    }

    /** A user-selected strength can preview a fresh aiming frame immediately.
     * It cannot arm the gate, create observations or replace the frozen draft. */
    fun preview(percent:Int,finished:JSONObject?=null,exact:Boolean=false):PoolFocus? {
        val d=latest
        if (finished!=null || moving || d==null || d.ui.placing || audit.issue==FrameIssue.OVERLAY ||
            percent !in 1..100) {
            preview.reset()
            return null
        }
        val plan=if (d.ui.spin==null && selectedSpin!=null) d.copy(ui=d.ui.copy(spin=selectedSpin)) else d
        return preview.update(plan,percent,previousPocket,calibration(),lastPixels,exact)
    }

    fun focus(finished:JSONObject?=null,estimate:Boolean=true):PoolFocus? {
        val frame=latest ?: return null
        if (finished!=null || moving || stable<2 || frame.ui.prohibited!=null) return null
        draft?.takeIf { it.frame==frame && draftSoloSetting==soloFormula() }?.let { return it.focus }
        val direction=PoolFocus.direction(frame,lastPixels) ?: return null
        if (!estimate || direction.end=="UNCERTAIN" || direction.end=="BALL" && direction.route==null) return direction
        val board=BoardPlan.estimate(frame,model,previousPocket,soloFormula()) ?: return direction
        return direction.copy(board=board)
    }

    /** Snapshot at capture time. Plans belong to stationary frames only.
     * The shot UUID links the later, separately queued observation. */
    fun decision(us:Long,finished:JSONObject?,focus:PoolFocus?=focus(finished),preview:BoardPlan?=null):JSONObject {
        val current=latest
        val plan=draft?.takeIf { !moving && it.frame==current && stable>=2 && it.measuredLaunch }
        val state=when {
            current==null || current.balls.isEmpty() -> "RETRY"
            finished!=null -> if (finished.has("actual_results")) "END" else "INTERRUPTED"
            moving -> "TRACK"
            stable<2 -> "CONFIRM"
            plan!=null -> "FORECAST"
            (current.ui.pull ?: 0.0)<.035 -> "WAIT_PULL"
            calibration()?.launch(requireNotNull(current.ui.pull))==null -> "CALIBRATE"
            current.pockets.size<6 -> "CHECK_POCKETS"
            else -> "CHECK_AIM"
        }
        // Serialized frames deliberately omit remembered outlines. Never
        // leave indices from the unsliced display layout in a replay report.
        val visible=current?.balls?.indices?.filterNot{current.balls[it].remembered}.orEmpty()
        val exported=focus?.takeUnless{it.basis=="PREVIEW"}?.json()?.let { f->
            if(!f.has("target_index"))f
            else visible.indexOf(f.getInt("target_index")).takeIf{it>=0}?.let{f.put("target_index",it)}
        }
        return JSONObject().put("state",state).put("scan_us",us).put("stable",stable)
            .put("tracks",JSONArray(if (current==null || current.balls.isEmpty()) emptyList<Int>() else tracks.keys.filterIndexed { i,_ -> !current.balls[i].remembered }))
            .put("shot_id",(finished ?: record)?.getString("id"))
            .put("focus",exported)
            .put("preview",preview?.takeIf { it.previewPct!=null && current!=null && !moving &&
                finished==null && it.lines.isNotEmpty() && it.lines.all{line->line.index in visible} &&
                (it.target==null || it.target in visible) }?.let { plan ->
                JSONObject().put("target_pct",plan.previewPct).put("history",plan.fromHistory)
                    .put("contact_only",plan.contactOnly).put("target_index",plan.target?.let(visible::indexOf))
                    .put("paths",JSONArray(plan.lines.map { line ->
                        JSONArray().put(visible.indexOf(line.index)).put(line.points.last().xy()).put(line.potted)
                    }))
            })
            .put("roll_paths",rollGuides.takeIf { it.isNotEmpty() }?.let { lines -> JSONArray(lines.map { line ->
                JSONObject().put("ball",line.ball).put("track",line.track).put("path",JSONArray(line.path.map { it.xy() }))
            }) })
            .put("plan",plan?.json(0)?.apply { remove("lead_ms") })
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
        rolling?.finish()
        rolling?.result()?.takeIf { it.length()>0 }?.let { record?.put("roll_predictions",it) }
        rolling=null
        forecast?.let { prediction ->
            record?.let { shot ->
                if(prediction.measuredLaunch)shot.put("forecast",prediction.json(leadMs))
                else if(prediction.replayInput.soloFormula) {
                    val trial=prediction.json(leadMs)
                    if(complete)last?.let { prediction.compare(trial,it,potted) }
                    shot.put("solo_formula_prediction",trial)
                }
                // Private sidecar; removed before normal record/outbox persistence.
                runCatching {
                    prediction.replayInput.freeze(com.wutflow.app.BuildConfig.VERSION_CODE,app,drawnMs,
                        shot.getString("id"),leadMs=leadMs).put("observation_gaps",replayGaps)
                }.onSuccess { shot.put("wp_replay_private",it) }
                // Replay is optional; if unavailable, preserve the original
                // report and its established upload schema unchanged.
                if (complete && prediction.measuredLaunch) last?.let { prediction.compare(shot,it,potted) }
            }
        }
        if (contacts.result().length()>0) record?.put("observed_contacts",contacts.result())
        contacts.firstImpact?.let { record?.put("impact",it) }
        contacts=PoolContacts()
        forecast=null
        motion=null
        val out=record?.put("trajectories",trace)?.put("potted",JSONArray(if (complete) potted.toList() else emptyList<Int>()))
            ?.put("failed_cases",if (lost || interrupted) "uncertain" else "none")
            ?.put("usable",false)
        trace=JSONArray()
        replayGaps=JSONArray()
        moving=false
        soloStillSince=null
        nextAimSince=null
        rest.reset()
        lost=false
        potted.clear()
        misses.clear()
        record=null
        return out
    }
}
