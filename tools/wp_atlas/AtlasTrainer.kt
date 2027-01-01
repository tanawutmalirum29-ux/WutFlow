package com.wutflow.app.pool

import kotlin.math.*

internal data class Seed(val route:LabRoute,val kind:Int)
internal data class Attempt(val seed:Seed,val angle:Double,val power:Int) {
    fun shot(spin:V)=Shot(angle,power/100.0,spin)
}
internal data class Evaluation(val shot:Attempt,val trace:Trace,val travel:Double,
                               val kept:Int,val tested:Int) {
    val stability=(100.0*kept/tested).roundToInt()
    val rails=trace.events.count { it.kind==Impact.CUSHION }
    val approachRails=trace.events.takeWhile { it.kind!=Impact.POCKET || it.id!=shot.seed.route.finisher }
        .count { it.kind==Impact.CUSHION }
    val route get()=shot.seed.route
    fun hint(s:Scene)=AtlasHint.from(s.balls,Scenes.holes,route,shot.shot(s.spin),shot.seed.kind,
        stability,rails,travel)
    companion object {
        val order=compareByDescending<Evaluation> { it.stability }
            .thenBy { it.approachRails }.thenBy { it.rails }.thenBy { it.travel }
            .thenBy { it.shot.power }.thenBy { it.shot.angle }
    }
}
internal data class Lesson(val scene:Scene,val candidates:Int,val calls:Int,val answers:List<Evaluation>) {
    val needsRefine get()=answers.isEmpty() || answers.first().stability<80
}

/** The only integrator here is the one used to draw the preview in WP.
 * Fast tests may reject impossible sequences early. The stored solution
 * and holdout scores always use the unshortened fixed-step replay. */
internal class AtlasTrial(private val s:Scene,private val model:Model) {
    private val mouths=requireNotNull(PoolMouths.read(Scenes.holes))
    private val launches=HashMap<Int,PoolPreviewPhysics.Launch>()
    var calls=0
        private set

    fun seeds():List<Seed> {
        val combinations=PoolCombinations(s.balls,Scenes.holes,PoolNomination.ratio(mouths,model))
        val rails=if (s.transfer) combinations.routes(s.balls.drop(1)) { it==2 }
            .filter { it.finisher==1 && it.pocket==s.pocket && !it.glance }
        else if (s.carom) combinations.caroms(s.target,s.pocket)
        else combinations.indirect(s.target,s.pocket)
        val height=s.detection().table.h
        return buildList {
            if (!s.transfer && !s.carom) {
                PoolShotPlanner.direct(s.balls,Scenes.holes,1,s.pocket)?.let { add(Seed(it,AtlasHint.DIRECT)) }
                PoolShotPlanner.direct(s.balls,Scenes.holes,1,s.pocket,mouths)?.let { add(Seed(it,AtlasHint.MOUTH)) }
            }
            for (r in rails) add(Seed(r,if (r.glance) AtlasHint.CAROM else AtlasHint.RAIL))
        }.distinctBy { listOf(it.route.angle,it.route.kick,it.route.bankRail,it.route.second,it.route.relayRail) }
            .filter { it.route.approach*height>=2 }
    }

    fun play(a:Attempt,exact:Boolean,record:Boolean=false):Trace? {
        val route=a.seed.route
        val shot=a.shot(s.spin)
        val launch=launches.getOrPut(a.power) { PoolPreviewPhysics.launch(mouths,shot,model,null,a.power) }
        val reject:((Int,Event)->Boolean)?=if (record) null else { i,e-> PoolNomination.rejects(route,i,e) }
        calls++
        val trace=PoolPreviewPhysics.play(s.balls,shot,model,Scenes.holes,null,launch,
            recordPath=record,fixedStep=exact,rejectEvent=reject)
        return trace.takeIf { PoolNomination.made(it,route,!record) }
    }

    fun audit(a:Attempt):Evaluation? {
        val trace=play(a,true,true) ?: return null
        // An unchanged legacy fallback can propose 5%. Never train it,
        // but measure the exact same +/-2 pp around that control result.
        val variants=if (a.power>=PoolNomination.MIN_POWER) PoolNomination.neighbourhood(a.angle,a.power)
            else PoolNomination.neighbourhood(a.angle,50).map { it.first to it.second-50+a.power }
        val kept=variants.count { (deg,power)->play(a.copy(angle=deg,power=power),true)!=null }
        return Evaluation(a,trace,travel(s.balls,trace),kept,variants.size)
    }

    private fun travel(balls:List<Ball>,trace:Trace):Double {
        var total=.0
        for (b in balls) {
            var last=b.p
            for (sample in trace.path) if (sample.id==b.id) {
                total+=(last-sample.p).length()
                last=sample.p
            }
            total+=(last-trace.end.single { it.id==b.id }.p).length()
        }
        return total
    }
}

/** Inverse geometry and bounded coarse-to-fine search. Do not sweep 360
 * degrees per case. Only probe the neighbourhood of a legal inverse ray. */
internal class AtlasTrainer(private val s:Scene,private val options:AtlasOptions) {
    private val trial=AtlasTrial(s,options.model)
    private val quick=options.profile=="quick"
    private val deep=options.profile=="deep"
    private val solutions=mutableListOf<Evaluation>()
    private val seen=hashSetOf<Attempt>()

    private fun propose(seed:Seed) {
        val route=seed.route
        val start=solutions.size
        val cap=if (quick) 1 else if (route.indirect) 3 else 4
        val powers=when {
            s.fixed!=null -> listOf(s.fixed)
            quick -> listOf(35,55,80,100)
            route.indirect -> listOf(40,55,70,85,100,30,60,75,95)
            else -> listOf(15,25,35,45,55,65,80,95,100)
        }
        fun tryShot(angle:Double,power:Int):Evaluation? {
            if (power !in 10..100 || s.fixed!=null && s.fixed!=power) return null
            val a=Attempt(seed,(angle+360)%360,power)
            if (!seen.add(a) || trial.play(a,false)==null) return null
            val evaluated=trial.audit(a) ?: return null
            solutions+=evaluated
            return evaluated
        }
        fun full()=solutions.size-start>=cap
        val sides=if (route.indirect) listOf(.003,.006,.012,.020) else listOf(.0015,.003,.005)
        val angles=buildList {
            add(.0)
            if (route.bank && route.kick==null) for (deg in listOf(.03,.07,.13)) { add(deg); add(-deg) }
            for (side in sides) {
                val error=Math.toDegrees(atan2(side,route.approach))
                add(error); add(-error)
            }
        }
        fun sample(deltas:List<Double>,forces:List<Int>) {
            for (delta in deltas) {
                for (power in forces) {
                    val angle=route.angle+delta
                    val best=tryShot(angle,power) ?: continue
                    if (full()) return
                    // Move back toward the force threshold. A marginal cut
                    // also gets both sides of a smaller angular interval.
                    if (best.stability<100) {
                        for (d in listOf(-.08,.08,-.16,.16)) {
                            tryShot(angle+d,power)
                            if (full()) return
                        }
                    }
                    for (p in listOf(power-5,power-2,power+2)) {
                        tryShot(angle,p)
                        if (full()) return
                    }
                    if (best.stability==100 && s.fixed!=null) return
                }
                if (solutions.size>start) return
            }
        }
        sample(if (quick) angles.take(3) else angles,powers)
        if (deep && solutions.size==start && s.fixed==null) {
            val steps=angles.filter { it>=.0 }.sorted().zipWithNext().map { (a,b)->(a+b)*.5 }
            val deltas=steps.distinct().flatMap { listOf(it,-it) }
            sample(deltas,listOf(35,50,65,80,90,100))
        }
    }

    fun train():Lesson {
        val all=trial.seeds()
        val classes=mutableSetOf<Pair<Int?,Int?>>()
        var tested=0
        for (seed in all) {
            if (tested>=when { quick->3; deep->10; else->6 }) break
            val key=seed.route.kick to seed.route.bankRail
            if (key in classes && seed.route.indirect) continue
            val before=solutions.size
            propose(seed)
            tested++
            if (solutions.size>before) classes+=key
            if (classes.size>=if (deep) 3 else 2) break
        }
        // Retain different paths for situations in which the nearest
        // solution is now blocked, before filling extra force alternatives.
        val sorted=solutions.sortedWith(Evaluation.order)
        val varied=sorted.distinctBy { Triple(it.route.kick,it.route.bankRail,it.route.second) }
        val kept=(varied+sorted).distinctBy { it.shot }.take(if (deep) 5 else 3).sortedWith(Evaluation.order)
        return Lesson(s,tested,trial.calls,kept)
    }
}
