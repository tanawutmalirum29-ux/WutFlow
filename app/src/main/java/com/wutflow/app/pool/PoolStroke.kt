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
        val direction=frame.ui.aimAngle ?: frame.ui.cueAngle
        if (direction!=null && abs(((after-before).degrees()-direction+540)%360-180)>18) return null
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
    private var firstMovingAt=0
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
        if (samples==0) firstMovingAt=ms
        if (lastDirection?.let { (direction dot it)<.985 }==true || ms-elapsed>200 || step<=.005)
            unobstructed=false
        if (samples==1 && unobstructed) speed=rate
        // The velocities are centred on two adjacent sampling intervals.
        // Only use slowing straight-line travel, before any contact or stop.
        if (samples==2 && unobstructed) speed?.let {
            val loss=(it-rate)*2000/(ms-firstMovingAt)
            if (loss>.05 && loss<=10) drag=loss
        }
        lastDirection=direction
        if (step>.004) travel+=step
        samples++
        elapsed=ms
        last=pos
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
    fun accept(stroke:JSONObject) {
        if (!stroke.has("speed") || !stroke.has("travel")) return
        val bin=key(stroke.getDouble("pull"))
        val row=data.optJSONObject(bin) ?: JSONObject()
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
        data.put(bin,row.put("n",n))
    }
    private fun reliable(row:JSONObject,k:String,n:Int)=n>=3 &&
        row.getDouble(k+"Var")/(n-1)<=.09*row.getDouble(k)*row.getDouble(k)

    fun launch(pull:Double):MeasuredLaunch? {
        val row=data.optJSONObject(key(pull)) ?: return null
        val n=row.getInt("n")
        if (!reliable(row,"speed",n)) return null
        val drag=if (reliable(row,"drag",row.optInt("dragN",0))) row.getDouble("drag") else null
        return MeasuredLaunch(row.getDouble("speed"),n,drag)
    }

    fun summary():String {
        val rows=(0..10).mapNotNull { i ->
            val bin=data.optJSONObject(i.toString()) ?: return@mapNotNull null
            val sample=estimate(i/10.0) ?: "วัดได้ ${bin.getInt("n")} ครั้ง • รอข้อมูลที่สอดคล้องกัน"
            "ดึงราว ${i*10}% • $sample"
        }
        return if (rows.isEmpty()) "ไม้ซ้าย • รอภาพดึง ปล่อย และลูกขาววิ่งต่อเนื่อง" else
            "ไม้ซ้าย • ความเร็วและระยะลูกขาวจากภาพที่วัดได้\n"+rows.joinToString("\n")
    }
    fun estimate(pull:Double):String? {
        val row=data.optJSONObject(key(pull)) ?: return null
        val n=row.getInt("n")
        if (launch(pull)==null) return null
        val distance=if (reliable(row,"travel",n)) " • วิ่ง ≈ %.2f เท่าความสูงโต๊ะ".format(row.getDouble("travel")) else ""
        return "ดึงใกล้เคียง $n ครั้ง • ≈ %.2f ความสูงโต๊ะ/วิ".format(row.getDouble("speed"))+distance
    }
}
