package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.sqrt

/** Extra weights belong to local practice. Model.json() remains the signed five-value format. */
internal data class PracticeTune(val friction:Double=1.0,val follow:Double=1.0,
                                 val bend:Double=.0,val residual:Double=.0) {
    init {
        require(friction in .8..1.2 && follow in .7..1.3 && abs(bend)<=.6 && abs(residual)<=.05)
    }
    fun launch(x:Double,slope:Double)=StudyCurve.speed(x,slope,bend)*(1+residual)
    fun json()=JSONArray(listOf(friction,follow,bend,residual))
}

internal data class PracticeVersion(val id:String,val parent:String?,val model:Model) {
    fun json()=JSONObject().put("id",id).put("parent",parent).put("model",model.json())
        .put("tune",model.practice?.json())
    companion object {
        fun read(o:JSONObject):PracticeVersion {
            val tune=o.optJSONArray("tune")?.let {
                PracticeTune(it.getDouble(0),it.getDouble(1),it.getDouble(2),it.getDouble(3))
            }
            return PracticeVersion(o.getString("id"),o.optString("parent","").ifEmpty { null },
                parseModel(o.getJSONObject("model")).copy(practice=tune))
        }
    }
}

/** Estimate bounded corrections, then require *new* shadow and live evidence.
 * Interval velocities include losses around impact. They supply a direction
 * and a small step, never an unconstrained replacement for solver constants. */
internal object PracticeFit {
    const val MIN=12
    const val WINDOW=64
    fun build(parent:PracticeVersion,rows:List<JSONObject>,soloRelease:Boolean=false):Pair<PracticeVersion,JSONObject>? {
        require(rows.all { it.getString("role")=="TRAIN" && it.getString("partition")=="FIT" })
        require(rows.distinctBy { it.getString("fingerprint") }.size==rows.size)
        if (rows.size<MIN) return null
        val start=System.nanoTime()
        val cpu=cpu()
        val ram=heap()
        val base=parent.model
        val k=base.k
        val tune=base.practice ?: PracticeTune()
        val used=JSONObject()
        fun points(effect:StudyEffect)=rows.mapNotNull { row ->
            val p=row.getJSONObject("signals").optJSONArray(effect.name) ?: return@mapNotNull null
            val x=p.getDouble(0)
            val y=p.getDouble(1)
            require(x in .0..1.0 && y in effect.low..effect.high)
            x to y
        }
        fun adjust(effect:StudyEffect,old:Double,step:Double,low:Double,high:Double,
                   estimate:(Double,Double)->Double?):Double {
            val values=points(effect).mapNotNull { (x,y) -> estimate(x,y) }.filter { it.isFinite() }
            if (values.size<MIN) return old
            val target=LearningBatch.quantile(values,.5)
            used.put(effect.name,values.size)
            return (old+(target-old).coerceIn(-step,step)).coerceIn(low,high).rounded()
        }
        val speed=adjust(StudyEffect.LAUNCH,k.speed,.08,1.0,3.0) { x,y -> if (x>=.1) y/x else null }
        // Straight interval deceleration can include sliding. Only the
        // resolved low-speed rolling band can alter the recessed cloth roll.
        val drag=adjust(StudyEffect.DRAG,k.drag,.025,.25,1.2) { _,y -> y.takeIf { it>=.25 } }
        val friction=adjust(StudyEffect.DRAG,tune.friction,.03,.8,1.2) { _,y ->
            if (y in .05.. .15) y/PoolPhysics.ROLL_DRAG else null
        }
        val cushion=adjust(StudyEffect.REBOUND,k.cushion,.015,.5,1.0) { _,y -> y }
        // For two equal masses, v_target/v_in = incidence * (1+e)/2.
        val restitution=adjust(StudyEffect.TRANSFER,k.restitution,.015,.65,1.0) { x,y ->
            if (x>=.4) 2*sqrt(y)/x-1 else null
        }
        val side=adjust(StudyEffect.SIDE,k.spin,.01,.0,.25) { x,y ->
            if (abs(2*x-1)>.1) y/(2*x-1) else null
        }
        val follow=adjust(StudyEffect.FOLLOW,tune.follow,.04,.7,1.3) { x,y ->
            if (abs(2*x-1)>.1) (y-(1-k.restitution)/2)/(2*x-1) else null
        }
        // A centre-struck free roll covers ~3.08 v² heights. The
        // derivative w.r.t. fractional launch speed is twice that. A
        // square bank retains roughly half the speed. Bound the influence
        // of any one miss and let the new comparisons decide the gain.
        val residual=if (soloRelease) adjust(StudyEffect.RESIDUAL,tune.residual,.015,-.05,.05) { x,y ->
            if (x<.1) null else {
                val v=SoloPractice.nominal(x)
                val sensitivity=6.16*v*v*(if (x<=.15) 1.0 else .25)
                (y/sensitivity.coerceIn(.6,8.0)).coerceIn(-.05,.05)
            }
        } else adjust(StudyEffect.RESIDUAL,tune.residual,.005,-.05,.05) { _,y -> y*.1 }
        if (used.length()==0) return null
        val report=StudyExperiments.compare(rows,practice=true)
        // Only introduce curvature with sufficient power coverage and a
        // development advantage. The neural probe cannot directly drive a shot.
        val launch=points(StudyEffect.LAUNCH)
        val fits=report.getJSONObject("LAUNCH").optJSONArray("fits")?.objects().orEmpty()
        val best=fits.minByOrNull { it.getDouble("mae") }
        val linear=fits.firstOrNull { it.getString("family")=="LINEAR" }
        val bend=if (best!=null && linear!=null && best.getDouble("mae")+.005<linear.getDouble("mae") &&
            used.has("LAUNCH") && launch.maxOf { it.first }-launch.minOf { it.first }>=.2) {
            val num=launch.sumOf { (x,y) -> x*(1-x)*(y-speed*x) }
            val den=launch.sumOf { (x,_) -> x*x*(1-x)*(1-x) }
            (tune.bend+(num/(.05+den)-tune.bend).coerceIn(-.04,.04)).coerceIn(-.6,.6).rounded()
        } else tune.bend
        val next=base.copy(k=Coefficients(speed,drag,cushion,restitution,side),
            practice=PracticeTune(friction,follow,bend,residual))
        if (next.k==k && next.practice==tune) return null
        for (effect in StudyEffect.entries) report.getJSONObject(effect.name).remove("fingerprints")
        report.put("n",rows.size).put("used",used).put("wall_ns",System.nanoTime()-start)
            .put("cpu_ns",cpu?.let { startCpu -> cpu()?.minus(startCpu) }).put("heap_delta_bytes",heap()-ram)
            .put("batch_sha256",rows.joinToString("/") { it.getString("fingerprint") }.studyHash())
        return PracticeVersion(studyId(),parent.id,next) to report
    }
    private fun cpu()=runCatching { android.os.Debug.threadCpuTimeNanos() }.getOrNull()?.takeIf { it>0 }
    private fun heap()=Runtime.getRuntime().let { it.totalMemory()-it.freeMemory() }
}
