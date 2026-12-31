package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ln

/** Sequential, local comparison. Under a conditional mean gain <= MIN_GAIN,
 * the product of (1 + bet * (boundedGain - MIN_GAIN)) is a nonnegative
 * supermartingale. Crossing 20 controls a one-sided false pass at 5% per
 * comparison, including repeated looks. No independence of time bins assumed. */
internal object PracticeGate {
    const val MIN_PAIRS=16
    // Bound even an exact tie or missing evidence. This can only reject,
    // never promote or reduce the coverage / confidence requirements.
    const val MAX_ATTEMPTS=64
    const val MIN_GAIN=.006
    private const val BOUND=.05
    private const val SUCCESS=.04
    private const val BET=.8/(BOUND+MIN_GAIN)
    private val threshold=ln(20.0)
    fun config()=JSONObject().put("schema",1).put("min_fit",PracticeFit.MIN).put("min_pairs",MIN_PAIRS)
        .put("gain_h",MIN_GAIN).put("clip_h",BOUND).put("success_h",SUCCESS).put("bet",BET)
        .put("alpha",.05).put("coverage",.8).put("max_regression_h",.01)
        .put("max_success_drop",.25).put("tolerance_h",StudyLayout.TOLERANCE).put("allow_fouls",0).put("allow_scratches",0)

    fun add(stats:JSONObject,old:Double,new:Double,success:Int=0):String {
        require(old in .0..3.0 && new in .0..3.0 && success in -1..1)
        val gain=(old-new+SUCCESS*success).coerceIn(-BOUND,BOUND)
        val n=stats.optInt("pairs")+1
        val positive=stats.optDouble("log_e",.0)+ln(1+BET*(gain-MIN_GAIN))
        val negative=stats.optDouble("log_loss",.0)+ln(1+BET*(-gain-MIN_GAIN))
        val wins=stats.optInt("net_success")+success
        val sum=stats.optDouble("sum_h",.0)+gain
        val difference=stats.optDouble("error_delta_h",.0)+new-old
        stats.put("pairs",n).put("log_e",positive).put("log_loss",negative).put("sum_h",sum)
            .put("mean_h",sum/n).put("net_success",wins).put("error_delta_h",difference)
        if (n<MIN_PAIRS) return "MORE"
        if (negative>=threshold || difference/n>.01 || wins<=-.25*n) return "REJECT"
        if (n<.8*stats.optInt("attempts") || wins<0) return "MORE"
        return if (positive>=threshold && sum/n>MIN_GAIN) "PASS" else "MORE"
    }
}

internal enum class PracticePart { FIT, SHADOW, PAIR }

/** Only the SQLite journal advances this state, in the same transaction as the
 * immutable shot. The caller never carries an optimizer across a transition. */
internal class PracticeLoop(var winner:PracticeVersion) {
    var previous:PracticeVersion?=null
        private set
    var candidate:PracticeVersion?=null
        private set
    var shadow=JSONObject()
        private set
    var live=JSONObject()
        private set
    var first:JSONObject?=null
        private set
    var paired=false
        private set
    var shots=0
        private set
    var lessons=0
        private set
    var generation=0
        private set
    var rejected=0
        private set
    var decision:JSONObject?=null
        private set
    var comparison:JSONObject?=null
        private set
    // Sensor calibration stays with this TRAIN checkpoint, across new
    // optimizers and restarts. Never restore coordinates or queued actions.
    val touch=JSONObject()
    private val rows=mutableListOf<JSONObject>()
    var fresh=0
        private set
    private var shadowNext=true
    var event="START"
        private set

    fun part(editor:Boolean)=when {
        candidate==null -> PracticePart.FIT
        paired -> if (editor) PracticePart.PAIR else PracticePart.FIT
        shadowNext -> PracticePart.SHADOW
        else -> PracticePart.FIT
    }
    fun shooter(editor:Boolean)=if (part(editor)==PracticePart.PAIR && first!=null) requireNotNull(candidate) else winner
    fun opponent(editor:Boolean)=if (shooter(editor)==winner) candidate else winner
    // Untimed auto play never inherits an experimental shooter, even
    // when a saved editor comparison was interrupted after its first shot.
    fun approved()=winner.takeIf { generation>0 && it.model.practice!=null &&
        previous!=null && previous?.id==it.parent }

    fun detachPair() { first=null }

    fun json()=JSONObject().put("schema",1).put("winner",winner.json()).put("previous",previous?.json())
        .put("candidate",candidate?.json()).put("shadow",shadow).put("live",live).put("first",first)
        .put("paired",paired).put("shots",shots).put("lessons",lessons).put("generation",generation)
        .put("rejected",rejected).put("decision",decision).put("comparison",comparison)
        .put("rows",JSONArray(rows)).put("fresh",fresh).put("shadow_next",shadowNext)
        .put("swipes_v1",touch.optJSONObject("swipes_v1"))
        .put("criteria",PracticeGate.config())

    companion object {
        fun read(o:JSONObject):PracticeLoop {
            require(o.getInt("schema")==1 && o.getJSONObject("criteria").toString()==PracticeGate.config().toString())
            return PracticeLoop(PracticeVersion.read(o.getJSONObject("winner"))).apply {
                previous=o.optJSONObject("previous")?.let(PracticeVersion::read)
                candidate=o.optJSONObject("candidate")?.let(PracticeVersion::read)
                shadow=o.getJSONObject("shadow")
                live=o.getJSONObject("live")
                first=o.optJSONObject("first")
                paired=o.getBoolean("paired")
                shots=o.getInt("shots")
                lessons=o.getInt("lessons")
                generation=o.getInt("generation")
                rejected=o.getInt("rejected")
                decision=o.optJSONObject("decision")
                comparison=o.optJSONObject("comparison")
                o.optJSONObject("swipes_v1")?.let { touch.put("swipes_v1",it) }
                rows.addAll(o.getJSONArray("rows").objects())
                fresh=o.getInt("fresh")
                shadowNext=o.getBoolean("shadow_next")
                require(shots>=0 && lessons>=0 && generation>=0 && rejected>=0 && fresh>=0)
                require(rows.size<=PracticeFit.WINDOW && rows.all { it.getString("partition")=="FIT" && it.getString("role")=="TRAIN" })
                require(candidate==null || candidate?.parent==winner.id)
                require(!paired || candidate!=null)
                require(first==null || paired && first?.getString("shooter")==winner.id)
            }
        }

        /** Compare observed, ordered centres (cue first), radii, ball tint,
         * table size, requested tip and power ceiling before the second shot. */
        fun placement(d:Detection,cap:Int)=JSONObject().put("height",d.table.h).put("cap",cap)
            .put("balls",JSONArray(d.balls.sortedBy { it.number!=0 }.map {
                JSONArray(listOf(it.center.x,it.center.y,it.radius,it.tint ?: -1))
            }))
        fun comparable(a:JSONObject,b:JSONObject):Boolean {
            if (a.getInt("cap")!=b.getInt("cap") || abs(a.getInt("height")-b.getInt("height"))>2) return false
            val x=a.getJSONArray("balls")
            val y=b.getJSONArray("balls")
            return x.length()==y.length() && x.length() in 1..2 && (0 until x.length()).all { i ->
                val p=x.getJSONArray(i)
                val q=y.getJSONArray(i)
                V(p.getDouble(0)-q.getDouble(0),p.getDouble(1)-q.getDouble(1)).length()<=StudyLayout.TOLERANCE &&
                    abs(p.getDouble(2)-q.getDouble(2))<=.003 && (i==0 || p.getInt(3)==q.getInt(3))
            }
        }
    }

    fun progress():String=when {
        paired -> "ยิงคู่ ${live.optInt("pairs")}/${PracticeGate.MIN_PAIRS}"
        candidate!=null -> "เทียบ ${shadow.optInt("pairs")}/${PracticeGate.MIN_PAIRS}"
        fresh>=PracticeFit.MIN -> "เก็บเพิ่ม"
        else -> "ฝึก $fresh/${PracticeFit.MIN}"
    }

    private fun build(soloRelease:Boolean) {
        if (fresh<PracticeFit.MIN || candidate!=null) return
        // A sparse batch may reach twelve rows before any effect does.
        // Retry on the very next observation, keeping the unused labels.
        val batch=if (soloRelease) rows.filter { row ->
            val signals=row.getJSONObject("signals")
            signals.length()==1 && signals.has("RESIDUAL")
        } else rows
        val (next,report)=PracticeFit.build(winner,batch,soloRelease) ?: return
        if (soloRelease && decision?.optString("event")=="ROLLBACK") {
            val failed=PracticeVersion.read(requireNotNull(decision).getJSONObject("trial"))
            if (failed.parent==winner.id && failed.model==next.model) return
        }
        fresh=0
        comparison=report
        candidate=next
        // Keep sparse topics until their first sufficiently populated fit.
        val used=report.getJSONObject("used")
        rows.removeAll { row ->
            if (soloRelease && row !in batch) return@removeAll false
            val signals=row.getJSONObject("signals")
            for (effect in StudyEffect.entries) if (used.has(effect.name)) signals.remove(effect.name)
            signals.length()==0
        }
        shadow=JSONObject()
        live=JSONObject()
        shadowNext=true
        if (event=="SHOT") event="CREATE"
    }

    private fun decide(promote:Boolean,reason:String,soloRelease:Boolean) {
        val trial=requireNotNull(candidate)
        event=if (promote) "PROMOTE" else "ROLLBACK"
        decision=JSONObject().put("event",event).put("reason",reason).put("shot",shots)
            .put("trial",trial.json()).put("shadow",shadow).put("live",live)
        if (promote) {
            previous=winner
            winner=trial
            generation++
        } else rejected++
        paired=false
        first=null
        candidate=null
        // Only disjoint FIT observations were accumulated during shadowing.
        // On a win the next fit starts from the new parent's weights.
        build(soloRelease)
    }

    fun advance(before:JSONObject,result:JSONObject,group:String,editor:Boolean) {
        val part=part(editor)
        require(before.getString("partition")==part.name && before.getString("shooter")==shooter(editor).id)
        require(before.optString("trial","")==candidate?.id.orEmpty())
        event="SHOT"
        shots++
        if (part!=PracticePart.PAIR || first!=null) lessons++
        val ok=result.optString("reason")=="OK"
        val error=result.optDouble("error_h")
        val solo=before.optJSONObject("layout")?.optString("drill")==StudyDrill.SOLO.name
        val soloRelease=solo && before.has("release_prior_h_s")
        val reliable=ok && error in .0..3.0 && result.optJSONObject("topics")?.optString("cue_motion")=="OK" &&
            (!solo || result.optBoolean("solo_valid"))
        fun compare(stats:JSONObject,phase:String,verdict:String?) {
            when {
                verdict=="PASS" -> if (phase=="SHADOW") { paired=true;event="PAIRED" } else decide(true,"LIVE_GAIN",soloRelease)
                verdict=="REJECT" || stats.optInt("attempts")>=PracticeGate.MAX_ATTEMPTS -> decide(false,phase+"_LOSS",soloRelease)
            }
        }
        when (part) {
            PracticePart.FIT -> {
                shadowNext=true
                val signals=result.optJSONObject("signals") ?: return
                val endpoint=solo && ok && result.optBoolean("solo_endpoint") && !result.optBoolean("solo_valid") &&
                    result.optJSONObject("topics")?.optString("cue_motion")=="GAP" && error in .0..3.0
                if (!reliable && !endpoint) return
                // SOLO predicts release, but LAUNCH measures a later interval.
                // Keep those measurements in the journal. Fit the signed
                // terminal miss, including the effect of any banks, once.
                val labels=if (endpoint || soloRelease)
                    JSONObject().put("RESIDUAL",signals.optJSONArray("RESIDUAL"))
                else JSONObject(signals.toString())
                if (labels.length()==0) return
                rows+=JSONObject().put("role","TRAIN").put("partition","FIT").put("group",group)
                    .put("fingerprint",result.getString("fingerprint")).put("signals",labels)
                if (rows.size>PracticeFit.WINDOW) rows.removeAt(0)
                fresh++
                build(soloRelease)
            }
            PracticePart.SHADOW -> {
                shadowNext=false
                shadow.put("attempts",shadow.optInt("attempts")+1)
                if (before.optBoolean("unsafe") || before.optBoolean("candidate_scratch"))
                    return decide(false,"UNSAFE_FORECAST",soloRelease)
                val other=result.optDouble("candidate_error_h")
                compare(shadow,"SHADOW",if (reliable && other in .0..3.0)
                    PracticeGate.add(shadow,error,other) else null)
            }
            PracticePart.PAIR -> {
                val a=first
                first=null
                val unsafe=result.optBoolean("scratch") || result.optBoolean("foul")
                if (a!=null && unsafe) return decide(false,"UNSAFE_SHOT",soloRelease)
                if (a==null) live.put("attempts",live.optInt("attempts")+1)
                if (a==null && (before.optBoolean("unsafe") || before.optBoolean("candidate_scratch")))
                    return decide(false,"UNSAFE_FORECAST",soloRelease)
                if (!reliable || unsafe || result.isNull("success") || result.isNull("scratch") || result.isNull("foul"))
                    return compare(live,"LIVE",null)
                val placement=before.getJSONObject("placement")
                val success=result.getBoolean("success")
                if (a==null) {
                    first=JSONObject().put("shooter",winner.id).put("error",error).put("success",success)
                        .put("layout",before.getJSONObject("layout")).put("placement",placement)
                        .put("shot_id",before.getString("shot_id"))
                    return
                }
                if (a.getJSONObject("layout").toString()!=before.getJSONObject("layout").toString() ||
                    !comparable(a.getJSONObject("placement"),placement)) return compare(live,"LIVE",null)
                val delta=success.compareTo(a.getBoolean("success"))
                compare(live,"LIVE",PracticeGate.add(live,a.getDouble("error"),error,delta))
            }
        }
    }
}
