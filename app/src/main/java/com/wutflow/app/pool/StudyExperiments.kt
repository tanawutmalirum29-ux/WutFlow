package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.tanh

internal enum class StudyEffect(val title:String,val low:Double,val high:Double,val unit:String,val goal:Double) {
    LAUNCH("ความเร็วต้น",.03,10.0,"H/s",.05),
    DRAG("ความหน่วงทางตรง",.05,1.2,"H/s²",.04),
    TRANSFER("สัดส่วนพลังงานถึงเป้า",.0,1.0,"",.04),
    REBOUND("อัตราเร็วตั้งฉากหลังชิ่ง",.0,1.0,"",.04),
    FOLLOW("สปินบนล่างหลังชน",-1.0,1.0,"",.05),
    SIDE("สปินข้างหลังชิ่ง",-1.0,1.0,"",.05),
    RESIDUAL("คลาดตามแนวแทง",-1.0,1.0,"H",.015)
}

/** Development-only probes. All three fits see identical training
 * prefixes and one disjoint development group. No Android gestures or
 * official physics parameters are reachable from the experiment. */
internal object StudyExperiments {
    private enum class Family { LINEAR, QUADRATIC, TINY }
    private data class Row(val id:String,val group:String,val x:Double,val y:Double)
    private fun initial(f:Family)=when (f) {
        Family.LINEAR -> doubleArrayOf(.0,.0)
        Family.QUADRATIC -> doubleArrayOf(.0,.0,.0)
        // 1 -> 4 tanh -> 1. Fixed initialization makes a replay deterministic.
        Family.TINY -> doubleArrayOf(.0,1.3,-.9,.1,-1.1,-.3,.1,1.1,.3,-.1,-1.3,.9,-.1)
    }
    private fun forward(w:DoubleArray,x:Double,grad:DoubleArray?=null):Double {
        var result=w[0]
        grad?.set(0,1.0)
        if (w.size<=3) {
            grad?.set(1,x)
            if (w.size==3) grad?.set(2,x*x)
            return result+w[1]*x+if (w.size==3) w[2]*x*x else .0
        }
        for (i in 1..10 step 3) {
            val h=tanh(w[i]*x+w[i+1])
            val derivative=(1-h*h)*w[i+2]
            grad?.set(i,derivative*x)
            grad?.set(i+1,derivative)
            grad?.set(i+2,h)
            result+=w[i+2]*h
        }
        return result
    }
    private fun fit(f:Family,rows:List<Row>):DoubleArray {
        val w=initial(f)
        val derivative=DoubleArray(w.size)
        val gradient=DoubleArray(w.size)
        val counts=rows.groupingBy { it.group }.eachCount()
        val weights=DoubleArray(rows.size) { 1.0/counts.size/counts.getValue(rows[it].group) }
        // Each group has equal mass even when one session ran all day.
        repeat(80) {
            gradient.fill(.0)
            for (i in rows.indices) {
                val row=rows[i]
                val error=(forward(w,2*row.x-1,derivative)-row.y)*weights[i]
                for (j in w.indices) gradient[j]+=error*derivative[j]
            }
            val rate=if (f==Family.TINY) .09 else .22
            for (j in w.indices) w[j]-=rate*(gradient[j]+if (j==0) .0 else .001*w[j])
        }
        return w
    }
    private fun cpu()=runCatching { android.os.Debug.threadCpuTimeNanos() }.getOrNull()?.takeIf { it>0 }
    private fun heap()=Runtime.getRuntime().let { it.totalMemory()-it.freeMemory() }
    fun compare(rows:List<JSONObject>,practice:Boolean=false):JSONObject {
        require(rows.none { it.has("partition") && it.getString("partition")!="FIT" })
        require(rows.all { it.getString("role")=="TRAIN" })
        require(rows.distinctBy { it.getString("fingerprint") }.size==rows.size)
        val report=JSONObject().put("schema",1).put("control",false).put("scope",if (practice) "WITHIN_TRAIN" else "TRAIN_DEVELOPMENT")
        for (effect in StudyEffect.entries) {
            val data=rows.mapNotNull { r ->
                val point=r.optJSONObject("signals")?.optJSONArray(effect.name) ?: return@mapNotNull null
                val x=point.getDouble(0)
                val y=point.getDouble(1)
                require(x in .0..1.0 && y in effect.low..effect.high)
                Row(r.getString("fingerprint"),r.getString("group"),x,y)
            }.takeLast(256)
            val groups=data.groupBy { it.group }
            val result=JSONObject().put("samples",data.size).put("groups",groups.size).put("goal",effect.goal)
                .put("unit",effect.unit).put("status","INSUFFICIENT")
            report.put(effect.name,result)
            // A temporal tail is only a development diagnostic. It never
            // contributes an independent group or a promotion vote.
            if (!practice && groups.size<4) continue
            val withheld=if (practice) data.takeLast(4) else groups.values.last()
            val train=if (practice) data.dropLast(4) else data.filter { it.group!=withheld.first().group }
            val minimum=if (practice) 8 else 12
            if (train.size<minimum || withheld.size<4) continue
            val fits=JSONArray()
            val steps=if (practice) listOf(train.size) else listOf(12,train.size/2,train.size).distinct().sorted()
            val reached=mutableSetOf<Family>()
            for (size in steps) {
                val prefix=train.take(size)
                if (size<minimum || !practice && prefix.distinctBy { it.group }.size<3 ||
                    prefix.distinctBy { (it.x*20).toInt() }.size<3) continue
                for (family in Family.entries) {
                    val ram=heap()
                    val tick=cpu()
                    val start=System.nanoTime()
                    val w=fit(family,prefix)
                    val time=System.nanoTime()-start
                    val cpuTime=cpu()?.let { end -> tick?.let { end-it } }
                    val change=heap()-ram
                    val errors=withheld.map { row ->
                        abs(forward(w,2*row.x-1).coerceIn(effect.low,effect.high)-row.y)
                    }
                    val mae=errors.average()
                    if (mae<=effect.goal && reached.add(family)) result.put(family.name+"_n",size)
                    fits.put(JSONObject().put("family",family.name).put("n",size).put("mae",mae.rounded())
                        .put("p95",LearningBatch.quantile(errors,.95).rounded()).put("wall_ns",time)
                        .put("cpu_ns",cpuTime).put("heap_delta_bytes",change).put("weight_bytes",w.size*8)
                        .put("weights",JSONArray(w.toList())))
                }
            }
            if (fits.length()>0) result.put("status","DEVELOPMENT").put("holdout",if (practice) "LAST_FOUR" else withheld.first().group)
                .put("holdout_n",withheld.size).put("fits",fits).put("fingerprints",JSONArray(data.map { it.id }))
        }
        return report
    }
}
