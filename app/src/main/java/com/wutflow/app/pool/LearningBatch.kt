package com.wutflow.app.pool

import com.wutflow.app.sha256
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt
import kotlin.random.Random

internal fun String.studyHash()=toByteArray().sha256()
internal fun JSONArray.objects()=(0 until length()).map { getJSONObject(it) }

internal object StudyPlan {
    fun key(lesson:String,pct:Int)="$lesson/${pct/20}"
    fun build(rows:List<JSONObject>,currentGroup:String?=null):JSONObject {
        val plan=JSONObject()
        val train=rows.filter { it.optString("role")=="TRAIN" && it.optString("partition","FIT")=="FIT" &&
            it.optBoolean("solo_valid",true) && it.has("error_h") }
        for ((k,items) in train.groupBy { key(it.getString("lesson"),it.getInt("target_pct")) }) {
            plan.put(k,JSONObject().put("groups",items.map { it.getString("group") }.distinct().size)
                .put("current",items.any { it.getString("group")==currentGroup })
                .put("error",items.takeLast(8).map { it.getDouble("error_h") }.average())
                .put("since",train.lastIndex-train.lastIndexOf(items.last())))
        }
        return plan.put("seen",train.size)
    }
    fun priority(plan:JSONObject,choice:LabChoice):Double {
        val lesson=studyLesson(choice.route,choice.spin)
        val row=plan.optJSONObject(key(lesson,choice.percent))
        val n=plan.optInt("seen")
        if (n<4 && lesson=="ชนตรง") return 120.0
        val explore=24.0/sqrt(1.0+(row?.optInt("groups") ?: 0))
        val weak=24*((row?.optDouble("error",0.0) ?: .0)/.12).coerceIn(.0,1.0)
        val review=24*((row?.optInt("since") ?: 0)/24.0).coerceAtMost(1.0)
        return explore+weak+review+when (n%3) { 0 -> explore; 1 -> weak; else -> review }
    }
}

internal data class StudyModel(val id:String,val name:String,val model:Model,val parent:String,
                             val original:Model,val history:JSONObject) {
    fun json()=JSONObject().put("id",id).put("name",name).put("model",model.json())
        .put("parent",parent).put("original",original.json()).put("history",history)
    companion object {
        fun read(o:JSONObject)=StudyModel(o.getString("id"),o.getString("name"),parseModel(o.getJSONObject("model")),
            o.getString("parent"),parseModel(o.getJSONObject("original")),o.getJSONObject("history"))
    }
}

/** One bounded launch coefficient. No angle, drag, spin, touch, Expert
 * or main-channel update is inferred from a measured stopping distance. */
internal object LearningBatch {
    const val MIN_GROUPS=3
    const val MIN_SHOTS=12
    const val STEP=.08
    const val MIN_GAIN=.006
    const val MAX_REGRESSION=.01
    fun config()=JSONObject().put("schema",1).put("metric","paired_cue_stop_h").put("min_groups",MIN_GROUPS)
        .put("min_shots",MIN_SHOTS).put("min_gain_h",MIN_GAIN).put("max_p95_regression_h",MAX_REGRESSION)
        .put("max_step_h_s",STEP).put("min_coverage",.8).put("max_frame_age_ms",200)
        .put("bootstrap_groups",2000).put("seed",1701).put("independent_unit","group")

    fun fit(rows:List<JSONObject>,source:Model):Double? {
        require(rows.all { it.getString("role")=="TRAIN" && it.optString("partition","FIT")=="FIT" })
        val valid=rows.filter { it.optDouble("speed_h_s") in .03..10.0 && it.optDouble("measured_pct") in 10.0..100.0 }
        val groups=valid.groupBy { it.getString("group") }
        if (valid.size<MIN_SHOTS || groups.size<MIN_GROUPS ||
            valid.map { it.getString("fingerprint") }.distinct().size!=valid.size) return null
        val slopes=groups.values.map { group ->
            val xy=group.sumOf { .01*it.getDouble("measured_pct")*it.getDouble("speed_h_s") }
            val xx=group.sumOf { val x=.01*it.getDouble("measured_pct"); x*x }
            xy/xx
        }
        val old=source.k.speed
        return (old+(slopes.average()-old).coerceIn(-STEP,STEP)).coerceIn(1.0,3.0).rounded()
            .takeIf { abs(it-old)>.00001 }
    }

    fun quantile(values:List<Double>,fraction:Double)=values.sorted()[(ceil(values.size*fraction).toInt()-1).coerceAtLeast(0)]
    private fun range(means:List<Double>):Pair<Double,Double> {
        val random=Random(1701)
        val sample=DoubleArray(2000) {
            var sum=.0
            repeat(means.size) { sum+=means[random.nextInt(means.size)] }
            sum/means.size
        }
        sample.sort()
        return sample[49] to sample[1949]
    }
    private fun metrics(rows:List<JSONObject>):JSONObject {
        val summary=JSONObject()
        for (key in listOf("error_h","candidate_error_h","baseline_error_h","error_px","candidate_error_px",
            "object_error_h","candidate_object_error_h","object_error_px","candidate_object_error_px",
            "angle_delta_deg","power_delta_pp","curve_error_h")) {
            val values=rows.mapNotNull { r -> r.optDouble(key).takeIf { it.isFinite() }?.let { abs(it) } }
            if (values.isNotEmpty()) summary.put(key,JSONObject().put("n",values.size)
                .put("median",quantile(values,.5)).put("p95",quantile(values,.95)))
        }
        return summary
    }
    fun judge(rows:List<JSONObject>,role:StudyRole):JSONObject {
        require(role!=StudyRole.TRAIN && rows.all { it.getString("role")==role.name })
        require(rows.map { it.getString("fingerprint") }.distinct().size==rows.size)
        val pairs=rows.filter { it.optDouble("error_h") in .0..3.0 && it.optDouble("candidate_error_h") in .0..3.0 }
        val groups=pairs.groupBy { it.getString("group") }
        val coverage=pairs.size.toDouble()/maxOf(1,rows.size)
        val report=JSONObject().put("role",role.name).put("status","INSUFFICIENT").put("total",rows.size)
            .put("pairs",pairs.size).put("groups",groups.size).put("coverage",coverage).put("excluded",rows.size-pairs.size)
            .put("config",config()).put("shot_selection","UNEVALUATED").put("cases",JSONArray(rows))
            .put("metrics",metrics(rows))
            .put("lessons",JSONObject().apply {
                for ((lesson,items) in rows.groupBy { it.getString("lesson") }) put(lesson,metrics(items))
            })
            .put("excluded_by_reason",JSONObject(rows.filter { it !in pairs }.groupingBy {
                if (it.has("error_h")) "ABSTAIN" else it.optString("reason","UNKNOWN")
            }.eachCount()))
        if (pairs.isEmpty()) return report
        val old=pairs.map { it.getDouble("error_h") }
        val new=pairs.map { it.getDouble("candidate_error_h") }
        val deltas=groups.mapValues { (_,items) -> items.map { it.getDouble("error_h")-it.getDouble("candidate_error_h") }.average() }
        val spread=range(deltas.values.toList())
        val p95=quantile(new,.95)-quantile(old,.95)
        val reference=pairs.filter { it.optDouble("baseline_error_h") in .0..3.0 }
        if (reference.isNotEmpty()) {
            val means=reference.groupBy { it.getString("group") }.values.map { group ->
                group.map { it.getDouble("baseline_error_h")-it.getDouble("candidate_error_h") }.average()
            }
            val interval=range(means)
            report.put("original_gain_h",means.average()).put("original_ci95",JSONArray(listOf(interval.first,interval.second)))
        }
        val objectPairs=rows.filter { it.has("object_error_h") && it.has("candidate_object_error_h") }
        val regression=rows.any { it.optBoolean("candidate_scratch") || it.optBoolean("unsafe") } ||
            p95>MAX_REGRESSION || report.optJSONArray("original_ci95")?.let { it.getDouble(0) < -MAX_REGRESSION }==true ||
            objectPairs.isNotEmpty() && objectPairs.map {
                it.getDouble("candidate_object_error_h")-it.getDouble("object_error_h")
            }.average()>MAX_REGRESSION || pairs.groupBy { it.getString("lesson") }.values.any { subset ->
                subset.map { it.getDouble("candidate_error_h")-it.getDouble("error_h") }.average()>MAX_REGRESSION
            }
        val status=when {
            coverage<.8 || pairs.size!=rows.count { it.has("error_h") } ||
                reference.isNotEmpty() && reference.size!=pairs.size ||
                rows.mapNotNull { it.optString("reference","").takeIf(String::isNotBlank) }.distinct().size>1 -> "COVERAGE"
            pairs.size<MIN_SHOTS || groups.size<MIN_GROUPS -> "INSUFFICIENT"
            regression || spread.second<0 -> "REGRESSION"
            spread.first>MIN_GAIN -> "PASS"
            else -> "INSUFFICIENT"
        }
        return report.put("status",status).put("gain_h",deltas.values.average()).put("group_gains",JSONObject(deltas))
            .put("ci95",JSONArray(listOf(spread.first,spread.second))).put("p95_regression_h",p95)
            .put("source_median_h",quantile(old,.5)).put("median_h",quantile(new,.5))
            .put("source_p95_h",quantile(old,.95)).put("p95_h",quantile(new,.95))
    }
}
