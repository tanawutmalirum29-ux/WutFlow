package com.wutflow.app.pool

import kotlin.math.*

internal data class Score(val final: Double, val speed: Double, val rails: Double,
                          val impacts: Int, val pockets: Int) {
    fun improves(old: Score) = final<old.final && speed<=old.speed+1e-8 &&
        rails<=old.rails+1e-8 && impacts<=old.impacts && pockets<=old.pockets
}

/** Estimate physical parameters from samples. The learner never reads the
 * reference world's parameters. Any replacement must pass held-out replay. */
internal object PoolLearning {
    fun estimate(run: Run, old: Coefficients): Coefficients? {
        val path=run.observed.path.filter { it.id==0 }
        val initial=path.first().v.length()
        if (initial<.1 || !run.observed.stopped || run.action.power<=0) return null
        val v=initial/run.action.power
        var drag=old.drag
        var cushion=old.cushion
        var restitution=old.restitution
        var spin=old.spin
        val next=path.firstOrNull { it.ms==50 }
        if (next!=null && run.observed.events.none { it.ms<=50 } && next.v.length()>.02) {
            if (run.action.spin==V.ZERO) drag=(initial-next.v.length())/.05
            if (abs(run.action.spin.x)>.15) {
                val a=path.first().v.unit()
                val b=next.v.unit()
                spin=atan2(a.normal() dot b,a dot b)/(.05*run.action.spin.x*.97)
            }
        }
        val rail=run.observed.events.firstOrNull { it.kind==Impact.CUSHION }
        if (rail!=null) {
            val normal=if (rail.other<2) V(1.0,0.0) else V(0.0,1.0)
            if (abs(rail.incoming dot normal)>.05)
                cushion=abs((rail.outgoing dot normal)/(rail.incoming dot normal))
        }
        val hit=run.observed.events.firstOrNull()
        if (hit?.kind==Impact.BALL && hit.id==0 && run.action.spin==V.ZERO) {
            val target=run.start.single { it.id==hit.other }
            val n=(target.p-hit.contact).unit()
            val speed=hit.incoming dot n
            if (speed>.1) restitution=1-2*(hit.outgoing dot n)/speed
        }
        return runCatching { Coefficients(v.rounded(),drag.rounded(),cushion.rounded(),
            restitution.rounded(),spin.rounded()) }.getOrNull()
    }

    fun evaluate(model: Model): Score {
        var distance=0.0
        var speed=0.0
        var rail=0.0
        var impacts=0
        var pocket=0
        for (lesson in 2..9) for (bin in 0..2) {
            val s=PoolCourse.generate(lesson,bin, -1400-lesson*12-bin)
            val exp=PoolCourse.measure(s,model,inspectImage=false)
            val e=exp.errors
            distance+=e.final
            speed+=e.speed
            rail+=e.rail ?: 0.0
            impacts+=e.collisions
            pocket+=e.pockets
            if (!exp.complete) distance+=1.0
        }
        return Score(distance/24,speed/24,rail,impacts,pocket)
    }

    fun approve(old: Model, new: Model,allowVersionCollision:Boolean=false): Pair<Score,Score>? {
        if (old.k==new.k || !allowVersionCollision && old.version==new.version) return null
        val prior=evaluate(old)
        val candidate=evaluate(new)
        return if (candidate.improves(prior)) prior to candidate else null
    }
}
