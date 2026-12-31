package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** A two-parameter, monotone speed curve. Only the extra coefficient is
 * fitted here. It cannot alter the endpoints or enter the official model.
 * All inputs are pre-contact, centre-tip measurements from TRAIN. */
internal object StudyCurve {
    private const val MAX_BEND=.6
    private const val RIDGE=.05
    const val TARGET=.05 // H/s, development diagnostic only

    fun speed(x:Double,slope:Double,bend:Double):Double {
        require(x in .0..1.0 && slope in 1.0..3.0 && abs(bend)<=MAX_BEND)
        return x*(slope+(1-x)*bend).coerceIn(1.0,3.0)
    }
    fun bend(rows:List<JSONObject>,slope:Double):Double? {
        require(rows.all { it.getString("role")=="TRAIN" && it.optString("partition","FIT")=="FIT" })
        val p=rows.map { it.getDouble("measured_pct")*.01 }
        if (p.size<12 || p.max()-p.min()<.25 || p.map { (it*10).toInt() }.distinct().size<3) return null
        var numerator=.0
        var denominator=RIDGE
        val groups=rows.groupingBy { it.getString("group") }.eachCount()
        for ((i,r) in rows.withIndex()) {
            val x=p[i]
            val basis=x*(1-x)
            val w=1.0/groups.getValue(r.getString("group"))
            numerator+=w*basis*(r.getDouble("speed_h_s")-slope*x)
            denominator+=w*basis*basis
        }
        return (numerator/denominator).coerceIn(-MAX_BEND,MAX_BEND).rounded()
    }

    /** Compare identical prefixes on one untouched development group.
     * Report learning speed separately from wall time and accuracy. Never
     * use the diagnostic group to infer independent TEST performance. */
    fun compare(rows:List<JSONObject>,base:Model):JSONObject {
        require(rows.all { it.getString("role")=="TRAIN" && it.optString("partition","FIT")=="FIT" })
        val result=JSONObject().put("schema",1).put("metric","early_speed_mae_h_s")
            .put("threshold",TARGET).put("scope","TRAIN_DEVELOPMENT").put("control",false)
        val groups=rows.groupBy { it.getString("group") }
        if (groups.size<4) return result.put("status","MORE_GROUPS")
        val holdout=groups.values.last()
        val fit=rows.filter { it.getString("group")!=holdout.first().getString("group") }
        if (holdout.size<4 || fit.size<12) return result.put("status","MORE_SHOTS")
        val sizes=generateSequence(12) { it*2 }.takeWhile { it<fit.size }.toList()+fit.size
        val values=JSONArray()
        for (size in sizes) {
            val prefix=fit.take(size)
            val start=System.nanoTime()
            val slope=LearningBatch.fit(prefix,base) ?: continue
            val middle=System.nanoTime()
            val extra=bend(prefix,slope) ?: continue
            val end=System.nanoTime()
            fun mae(b:Double)=holdout.map {
                abs(speed(it.getDouble("measured_pct")*.01,slope,b)-it.getDouble("speed_h_s"))
            }.average()
            val linear=mae(.0)
            val curve=mae(extra)
            if (linear<=TARGET && !result.has("linear_n")) result.put("linear_n",size)
            if (curve<=TARGET && !result.has("curve_n")) result.put("curve_n",size)
            values.put(JSONObject().put("n",size).put("linear",linear.rounded()).put("curve",curve.rounded())
                .put("linear_fit_us",(middle-start)/1000).put("extra_fit_us",(end-middle)/1000))
        }
        return result.put("status",if (values.length()>0) "DEVELOPMENT" else "MORE_VARIETY")
            .put("held_out",holdout.size).put("steps",values)
    }
}
