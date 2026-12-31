package com.wutflow.app.pool

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToLong

/** A complete signed-angle syllabus before an optional extra weak round.
 * 179° is the back-facing test: unlike exactly 180°, its shortest direction
 * is unambiguous even after a small measurement error. */
internal class AimCoverage(private val memory:JSONObject,private val lesson:AimLesson) {
    private val source=memory.optJSONObject("coverage_v2") ?: JSONObject()
    private val stats=source.optJSONObject(lesson.name) ?: JSONObject()
    private var next=0
    private var block=0
    var lastExtra=false
        private set

    fun restart() { next=0;block=0;lastExtra=false }

    fun offset():Double {
        lastExtra=false
        if(next==OFFSETS.size) {
            next=0
            block++
            weakOffset()?.let { lastExtra=true;return it }
        }
        // Each full block has all 36 offsets; rotate its starting point so
        // early sessions don't always favour the same side of the table.
        return OFFSETS[(next++ + block%OFFSETS.size)%OFFSETS.size]
    }

    fun record(before:Double,goal:Double,status:String,ms:Long,drags:Int,pixels:Double,error:Double?) {
        if(status !in listOf("LOCKED","ALIGNED","FAILED") || !before.isFinite() ||
            !goal.isFinite() || !pixels.isFinite() || pixels<0 || ms<0 || drags<0) return
        val delta=PoolAutoAim.error(goal,before)
        if(abs(delta)<=PoolAutoAim.TOLERANCE) return // warm-up already aligned
        val index=band(delta)
        val key=index.toString()
        val row=stats.optJSONObject(key) ?: JSONObject()
        val n=row.optLong("attempts",0).coerceIn(0,1_000_000_000)
        val ok=status!="FAILED"
        val seen=row.optLong("success",0).coerceIn(0,n)
        val oldWeight=n.coerceAtMost(15).toDouble()
        fun average(name:String,value:Double)=
            ((row.optDouble(name,value).takeIf { it.isFinite() } ?: value)*oldWeight+value)/(oldWeight+1)
        row.put("attempts",n+1).put("success",seen+if(ok) 1 else 0)
            .put("mean_ms",average("mean_ms",ms.toDouble()).roundToLong())
            .put("mean_drags",average("mean_drags",drags.toDouble()))
            .put("mean_px",average("mean_px",pixels))
            .put("recent_failure",average("recent_failure",if(ok) 0.0 else 1.0))
        if(error!=null && ok && error.isFinite() && error>=0) {
            val measured=row.optLong("errors",0).coerceIn(0,1_000_000_000)
            val weight=measured.coerceAtMost(15).toDouble()
            val prior=row.optDouble("mean_error_deg",error).takeIf { it.isFinite() } ?: error
            row.put("errors",measured+1).put("mean_error_deg",(prior*weight+error)/(weight+1))
        }
        stats.put(key,row)
        source.put(lesson.name,stats)
        memory.put("coverage_v2",source)
    }

    private fun weakness(row:JSONObject):Double {
        val fail=row.optDouble("recent_failure",0.0)
        val ms=row.optDouble("mean_ms",0.0)
        val drags=row.optDouble("mean_drags",0.0)
        val error=row.optDouble("mean_error_deg",0.0)
        return if (fail>0.0 || ms>4000 || drags>1.0 || error>.15)
            fail*5.0+ms/5000+drags/3+error else 0.0
    }
    private fun weakOffset():Double? {
        val index=(0 until 36).maxByOrNull { weakness(stats.optJSONObject(it.toString()) ?: JSONObject()) } ?: return null
        if(weakness(stats.optJSONObject(index.toString()) ?: JSONObject())<=0) return null
        // The rotation direction is opposite to the initial offset.
        return -MAGNITUDES[index%18]*(if(index<18) 1 else -1)
    }

    fun summary():String {
        var count=0L
        var passed=0L
        var covered=0
        for (i in 0 until 36) {
            val r=stats.optJSONObject(i.toString()) ?: continue
            val n=r.optLong("attempts",0)
            if(n>0) covered++
            count+=n;passed+=r.optLong("success",0)
        }
        return "มุม $covered/36 • สำเร็จ $passed/$count"
    }

    companion object {
        private val MAGNITUDES=(1..17).map{it*10.0}.plus(179.0).toDoubleArray()
        // Interleave near and far starts rather than practice all front
        // angles before the back. Rear trials appear in the first four.
        private val OFFSETS=(0..8).flatMap { i ->
            val near=MAGNITUDES[i];val far=MAGNITUDES[17-i]
            listOf(near,-near,far,-far)
        }.toDoubleArray()
        fun band(delta:Double):Int {
            val k=((abs(delta)+5)/10).toInt().coerceIn(1,18)-1
            return k+(if(delta<0) 18 else 0)
        }
    }
}
