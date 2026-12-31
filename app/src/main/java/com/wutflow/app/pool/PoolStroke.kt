package com.wutflow.app.pool

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/** Calibrate a stationary, nearly full shaft before comparing the moving
 * tip with its fixed lower endpoint. Never interpret shaft colour as force. */
internal class PullMeter {
    private var rest: Bounds?=null
    private var candidate: Bounds?=null
    private var drawn: Detection?=null
    private var drawnAt=0L
    private var anchor: V?=null

    fun reset() { rest=null; candidate=null; drawn=null; anchor=null }
    fun measure(frame:Detection,ms:Long):Detection {
        val m=frame.ui.meter
        val h=frame.table.h
        val cue=frame.balls.singleOrNull { it.number==0 && it.confidence>=.74 }?.center
        if (cue==null || m==null) {
            candidate=null
            return frame
        }
        val tolerance=maxOf(2,h/60)
        fun aligned(b:Bounds)=abs(b.l+b.r-m.l-m.r)<=2*tolerance && abs(m.b-b.b)<=tolerance
        if (rest?.let { !aligned(it) }==true) reset()
        val old=candidate
        candidate=m
        if (m.h>=.62*h && m.t-frame.table.t<=.21*h && old!=null &&
            aligned(old) && abs(old.t-m.t)<=tolerance && (rest?.t ?: Int.MAX_VALUE)>m.t) {
            rest=m
        }
        val ref=rest
        val pull=if (ref!=null && m.t>=ref.t-tolerance && m.t<ref.b) {
            ((m.t-ref.t).toDouble()/ref.h).coerceIn(0.0,1.0)
        } else frame.ui.pull ?: return frame
        val d=frame.copy(ui=frame.ui.copy(pull=pull))
        if (pull>=.035) {
            drawn=d
            drawnAt=ms
            anchor=cue
        }
        return d
    }

    /** A release may restore the meter just before the first moving frame. */
    fun release(ms:Long,before:V?,after:V?):Detection? {
        val frame=drawn
        drawn=null
        val at=anchor ?: return null
        if (frame==null || ms-drawnAt !in 1..350 || before==null || after==null ||
            (at-before).length()>.012 || (after-before).length()<.005) return null
        // Direction disagreement is a forecast error, not a reason to discard the prediction.
        return frame
    }
}

/** Estimated speed uses two post-release positions, never the mixed interval
 * spanning release. Distance is the sampled path, including rebounds. */
internal class CueMotion(private val pull:Double, start:V) {
    private var last=start
    private var elapsed=0
    private var travel=0.0
    private var speed:Double?=null
    private var drag:Double?=null
    private var lastDirection:V?=null
    private val straight=mutableListOf<Pair<Int,V>>()
    private var continuous=true
    private var samples=0
    private var unobstructed=true
    fun point(ms:Int,pos:V?,clear:Boolean) {
        if (pos==null || ms-elapsed !in 1..350) { continuous=false; return }
        val step=(pos-last).length()
        val rate=1000*step/(ms-elapsed)
        if (rate>10) continuous=false
        unobstructed=unobstructed && clear
        val direction=(pos-last).unit()
        if (lastDirection?.let { (direction dot it)<.985 }==true || ms-elapsed>200 || step<=.005)
            unobstructed=false
        if (samples==1 && unobstructed) speed=rate
        if (unobstructed && straight.size<10) {
            straight+=ms to pos
            if (straight.size>=5) drag=deceleration()
        }
        lastDirection=direction
        if (step>.004) travel+=step
        samples++
        elapsed=ms
        last=pos
    }
    // Fit distance = v*t - drag*t²/2 to post-release samples only.
    // Short adjacent differences amplify a single compressed pixel.
    private fun deceleration():Double? {
        val (start,origin)=straight.first()
        if (straight.last().first-start<300) return null
        val axis=(straight.last().second-origin).unit()
        var tt=0.0
        var t3=0.0
        var t4=0.0
        var tx=0.0
        var ttx=0.0
        for ((ms,p) in straight) {
            val t=(ms-start)/1000.0
            val x=(p-origin) dot axis
            tt+=t*t; t3+=t*t*t; t4+=t*t*t*t
            tx+=t*x; ttx+=t*t*x
        }
        val det=tt*t4-t3*t3
        if (det<=1e-10) return null
        val v=(t4*tx-t3*ttx)/det
        val loss=2*(t3*tx-tt*ttx)/det
        if (loss !in .05..10.0 || v !in .0..10.0) return null
        for ((ms,p) in straight) {
            val t=(ms-start)/1000.0
            if (v<loss*t || (p-origin-axis*((v-loss*t/2)*t)).length()>.012) return null
        }
        return loss
    }

    fun result(complete:Boolean):JSONObject {
        val out=JSONObject().put("pull",pull.rounded()).put("samples",samples)
        if (complete && continuous && samples>=3) {
            out.put("cue_continuous",true).put("travel",travel.rounded()).put("speed",speed?.rounded()).put("drag",drag?.rounded())
        }
        return out
    }
}

/** Local descriptive statistics only. These never alter physics parameters
 * or mark observations as labelled training data. */
internal class PullHistory(val data:JSONObject=JSONObject()) {
    private fun key(pull:Double)=(pull*10).roundToInt().toString()
    private fun fineIndex(pull:Double)=(pull*20).roundToInt()

    fun accept(stroke:JSONObject) {
        if (!stroke.has("speed") || !stroke.has("travel")) return
        val pull=stroke.getDouble("pull")
        if (pull !in 0.0..1.0) return
        val bin=key(pull)
        val row=data.optJSONObject(bin) ?: JSONObject()
        add(row,stroke)
        // Keep the original aggregate for older installations and the
        // summary. Only new observations have a known finer interval.
        val fine=row.optJSONObject("fine") ?: JSONObject()
        val k=fineIndex(pull).toString()
        val sample=fine.optJSONObject(k) ?: JSONObject()
        add(sample,stroke)
        row.put("fine",fine.put(k,sample))
        data.put(bin,row)
    }

    private fun add(row:JSONObject,stroke:JSONObject) {
        val n=row.optInt("n",0)+1
        for (k in listOf("speed","travel")) {
            val old=row.optDouble(k,0.0)
            val delta=stroke.getDouble(k)-old
            val mean=old+delta/n
            row.put(k,mean).put(k+"Var",row.optDouble(k+"Var",0.0)+delta*(stroke.getDouble(k)-mean))
        }
        if (stroke.has("drag")) {
            val count=row.optInt("dragN",0)+1
            val old=row.optDouble("drag",0.0)
            val value=stroke.getDouble("drag")
            val mean=old+(value-old)/count
            row.put("dragN",count).put("drag",mean)
                .put("dragVar",row.optDouble("dragVar",0.0)+(value-old)*(value-mean))
        }
        row.put("n",n)
    }
    private fun reliable(row:JSONObject,k:String,n:Int)=n>=3 &&
        row.getDouble(k+"Var")/(n-1)<=.09*row.getDouble(k)*row.getDouble(k)

    private fun interval(pull:Double):JSONObject? {
        val broad=data.optJSONObject(key(pull)) ?: return null
        val fine=broad.optJSONObject("fine") ?: return broad
        val k=fineIndex(pull)
        val local=fine.optJSONObject(k.toString())
        if (local!=null && local.optInt("n")>=3) return local
        // Pulls near opposite edges (e.g. .46 and .54) used to select
        // exactly the same speed. Wait for local evidence in that case.
        if (fine.has((k-2).toString()) || fine.has((k+2).toString())) return null
        return broad
    }

    fun launch(pull:Double):MeasuredLaunch? = interval(pull)?.let(::measured)

    /** Display only. Power is a fraction of the active gauge, whereas
     * the stored pull is a fraction of the entire shaft. Interpolate
     * between reliable 5% anchors so single percent changes still move
     * the line. Reject contradictory calibration instead of reversing
     * the power slider. No preview is ever fed back to accept(). */
    fun previewSpeed(percent:Int,fullSpeed:Double,extrapolate:Boolean=true):Double? {
        require(percent in 1..100)
        var lastPct=0
        var lastSpeed=0.0
        var speed:Double?=null
        val used=mutableSetOf<JSONObject>()
        for (pct in 5..100 step 5) {
            val pull=pct*.01*GaugeSample.ACTIVE_FRACTION
            val broad=data.optJSONObject(key(pull)) ?: continue
            // Do not interpolate the same broad bin as two measurements.
            val row=broad.optJSONObject("fine")?.optJSONObject(fineIndex(pull).toString())
                ?: broad.takeUnless { it.has("fine") } ?: continue
            if (!used.add(row)) continue
            val sample=measured(row) ?: continue
            if (sample.speed !in .001..10.0) return null
            if (lastSpeed>=sample.speed) return null
            // A half-power sample cannot anchor full power on the
            // recessed cloth. The caller has a release prior outside
            // the measured range, including below the first anchor.
            if (!extrapolate && lastPct==0 && percent<pct) return null
            if (speed==null && percent<=pct)
                speed=lastSpeed+(sample.speed-lastSpeed)*(percent-lastPct)/(pct-lastPct)
            lastPct=pct
            lastSpeed=sample.speed
        }
        if (lastPct==0) return null
        if (speed!=null) return speed
        if (!extrapolate) return null
        val top=if (fullSpeed>lastSpeed) fullSpeed else minOf(10.0,lastSpeed*100/lastPct)
        return lastSpeed+(top-lastSpeed)*(percent-lastPct)/(100-lastPct)
    }

    private fun measured(row:JSONObject):MeasuredLaunch? {
        val n=row.getInt("n")
        if (!reliable(row,"speed",n)) return null
        val drag=if (reliable(row,"drag",row.optInt("dragN",0))) row.getDouble("drag") else null
        return MeasuredLaunch(row.getDouble("speed"),n,drag)
    }

    fun summary():String {
        val rows=(0..10).mapNotNull { i ->
            val bin=data.optJSONObject(i.toString()) ?: return@mapNotNull null
            val sample=description(bin) ?: "วัดได้ ${bin.getInt("n")} ครั้ง • รอข้อมูลที่สอดคล้องกัน"
            "ดึงราว ${i*10}% • $sample"
        }
        return if (rows.isEmpty()) "ไม้ซ้าย • รอภาพดึง ปล่อย และลูกขาววิ่งต่อเนื่อง" else
            "ไม้ซ้าย • ความเร็วและระยะลูกขาวจากภาพที่วัดได้\n"+rows.joinToString("\n")
    }
    fun estimate(pull:Double):String? = interval(pull)?.let(::description)

    private fun description(row:JSONObject):String? {
        val n=row.getInt("n")
        if (measured(row)==null) return null
        val distance=if (reliable(row,"travel",n)) " • วิ่ง ≈ %.2f เท่าความสูงโต๊ะ".format(row.getDouble("travel")) else ""
        return "ดึงใกล้เคียง $n ครั้ง • ≈ %.2f ความสูงโต๊ะ/วิ".format(row.getDouble("speed"))+distance
    }
}
