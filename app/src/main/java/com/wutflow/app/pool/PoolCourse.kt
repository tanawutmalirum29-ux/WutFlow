package com.wutflow.app.pool

import kotlin.math.*
import kotlin.random.Random

/** Original synthetic training environment. The reference coefficients and
 * integration frequency are independent of the learner. No device input. */
internal object PracticeTable {
    private val reference get() = Coefficients(2.24,.64,.82,.95,.12)
    fun run(start: List<Ball>,shot: Shot) = PoolPhysics.play(start,shot,reference,900)

    // A compact renderer for detector calibration and evidence. No captured pixels.
    fun render(balls: List<Ball>, height: Int = 320): Pixels {
        val margin = height/8
        val w=height*2+2*margin
        val h=height+2*margin
        val pixels=IntArray(w*h) { 0xff925b38.toInt() }
        for (y in margin until margin+height)
            pixels.fill(0xff137f8a.toInt(),y*w+margin,y*w+margin+height*2)
        fun disk(p: V, radius: Double, color: Int, stripe: Boolean=false) {
            val x=margin+(p.x*height).roundToInt()
            val y=margin+(p.y*height).roundToInt()
            val r=(radius*height).roundToInt()
            for (j in -r..r) for (i in -r..r) if (i*i+j*j<=r*r) {
                pixels[(y+j)*w+x+i]=if (stripe && abs(j)>r*.48) -1 else color or (255 shl 24)
            }
        }
        PoolPhysics.pockets.forEach { disk(it,.044,0x101119) }
        val colors=intArrayOf(0xfafafa,0xf7d12a,0x274abb,0xd42c37,0x803798,0xfa8124,0x249454,0x832e23,0x202020)
        balls.forEach { disk(it.p,it.radius,colors[if (it.id>8) it.id-8 else it.id],it.id>8) }
        return Pixels(w,h,pixels)
    }
}

internal data class Scenario(val balls: List<Ball>,val shot: Shot,val followUp: Shot? = null)
internal data class Model(val version: String, override val k: Coefficients, val practice:PracticeTune?=null,
                         override val dynamics:PoolDynamics=PoolDynamics.DEFAULT,val formulaVersion:String?=null):PhysicsInput
internal data class Run(val start: List<Ball>,val action: Shot,val forecast: Trace,val observed: Trace)
internal data class Errors(val angle: Double?,val force: Double?,val rail: Double?,val final: Double,
                           val speed: Double,val distance: Double,val collisions: Int,val pockets: Int)
internal data class Experiment(val scenario: Scenario,val runs: List<Run>,val detection: Detection?,
                               val hits: Int,val errors: Errors,val complete: Boolean) {
    val accuracy get() = hits.toDouble()/max(scenario.balls.size,detection?.balls?.size ?: 0)
}

internal object PoolCourse {
    val lessons = listOf("ตรวจโต๊ะและลูก","แรงกับความเร็ว","ระยะหยุด","ชนลูกเดียว","สะท้อนขอบ",
        "ชนต่อเนื่อง","สปิน","ตำแหน่งสุดท้าย","หลายจังหวะ","ทบทวนข้อผิดพลาด")
    val baseline get() = Model("1.0.0",Coefficients())
    // Use the largest recent error and under-sampled bins to choose the next setup.
    fun select(counts: List<Int>, errors: List<Double>): Int =
        counts.indices.filter { counts[it]<=counts.min()+1 }
            .maxBy { if (counts[it]==0) 100.0 else errors[it].coerceAtMost(3.0)+1/sqrt(counts[it].toDouble()) }

    fun generate(stage: Int,bin: Int,seed: Int): Scenario {
        val rng=Random(seed)
        val sign=if (bin%2==0) 1 else -1
        val y=.5+rng.nextDouble(-.12,.12)
        val cue=Ball(0,V(.35,y))
        val target=Ball(8,V(.83,y))
        val balls=when (stage) {
            1 -> (0..15).map { Ball(it,V(.24+(it%4)*.47+rng.nextDouble(-.04,.04),.17+(it/4)*.21+rng.nextDouble(-.03,.03))) }
            4 -> listOf(cue,target)
            6 -> listOf(cue,target,Ball(2,V(1.14,y))) + (1..bin).map { Ball(it+2,V(1.14+it*.13,y)) }
            8,9,10 -> listOf(cue,target,Ball(10,V(1.17,y+sign*.026)),Ball(3,V(1.52,.32)))
            else -> listOf(cue)
        }
        val angle=when (stage) {
            4,6,8,9,10 -> {
                val pocket=if (stage==6) V(2.0,y) else V(2.0,y+sign*(.08+.09*bin))
                (PoolPhysics.ghost(cue,target,pocket)-cue.p).degrees()
            }
            5,7 -> sign*(31+bin*13+rng.nextDouble(-4.0,4.0))
            else -> rng.nextDouble(-13.0,13.0)
        }
        val power=when(stage) {
            1 -> 0.0
            2,3 -> .12+bin*.11+rng.nextDouble(.01,.06)
            else -> .58+bin*.11+rng.nextDouble(.0,.07)
        }
        val spin=if (stage>=7) V(sign*(.26+.16*bin),rng.nextDouble(-.56,.56)) else V.ZERO
        return Scenario(balls,Shot(angle,power,spin),
            if (stage==9) Shot(rng.nextDouble(-170.0,170.0),.45+.09*bin) else null)
    }

    fun measure(s: Scenario, model: Model,inspectImage: Boolean=true): Experiment {
        val detection=if (inspectImage) PoolVision.detect(PracticeTable.render(s.balls)) else null
        val hits=s.balls.count { b -> detection?.known?.singleOrNull { it.id==b.id }?.let {
            (it.p-b.p).length()<b.radius*.65 }==true }
        val predicted=PoolPhysics.play(s.balls,s.shot,model)
        val prediction2=s.followUp?.takeIf { 0 !in predicted.potted }?.let {
            PoolPhysics.play(predicted.end.filterNot { it.id in predicted.potted },it,model)
        }
        val actual=PracticeTable.run(s.balls,s.shot)
        val runs=mutableListOf(Run(s.balls,s.shot,predicted,actual))
        if (s.followUp!=null && prediction2!=null && 0 !in actual.potted) {
            val start=actual.end.filterNot { it.id in actual.potted }
            runs+=Run(start,s.followUp,prediction2,PracticeTable.run(start,s.followUp))
        }
        return Experiment(s,runs,detection,hits,compare(runs,model.k),
            runs.all { it.observed.stopped && it.forecast.stopped } && (s.followUp==null || runs.size==2))
    }

    private fun compare(runs: List<Run>,k: Coefficients): Errors {
        val first=runs.first()
        val measured=first.observed.path.first { it.id==0 }.v
        val predicted=first.forecast.path.first { it.id==0 }.v
        fun angle(a: V,b: V)=abs((a.degrees()-b.degrees()+540)%360-180)
        val rails=mutableListOf<Double>()
        var collisionError=0
        var pocketError=0
        var total=0.0
        var count=0
        for (run in runs) {
            val p=run.forecast
            val a=run.observed
            for (b in a.end) {
                val end=p.end.find { it.id==b.id }
                total+=if (end==null) 1.0 else (end.p-b.p).length()
                count++
            }
            val expected=p.events.filter { it.kind==Impact.CUSHION }
            val real=a.events.filter { it.kind==Impact.CUSHION }
            for ((e,r) in expected.zip(real)) if (e.id==r.id && e.other==r.other)
                rails+=angle(e.outgoing,r.outgoing)
            fun keys(t: Trace)=t.events.filter { it.kind!=Impact.POCKET }.map { Triple(it.kind,it.id,it.other) }
            val x=keys(p); val y=keys(a)
            collisionError+=abs(x.size-y.size)+x.zip(y).count { it.first!=it.second }
            pocketError+=(a.potted-p.potted).size+(p.potted-a.potted).size
        }
        return Errors(if (measured==V.ZERO) null else angle(predicted,measured),
            if (measured==V.ZERO) null else abs(measured.length()/k.speed-first.action.power),
            rails.takeIf { it.isNotEmpty() }?.average(),total/count,
            abs(predicted.length()-measured.length()),
            (first.observed.end.first().p-first.forecast.end.first().p).length(),collisionError,pocketError)
    }

    /** A lesson must actually exercise its target. Low confidence, missing
     * bounces and timed-out runs never count as successes. */
    fun passed(stage: Int, trial: Experiment): Boolean {
        if (!trial.complete || trial.detection?.ready!=true || trial.accuracy<.999) return false
        val e=trial.errors
        val impacts=trial.runs.first().observed.events.count { it.kind==Impact.BALL }
        val same=e.collisions==0 && e.pockets==0
        return when(stage) {
            1 -> trial.hits==16
            2 -> e.speed<.085 && e.force!=null && e.force<.05
            3 -> e.distance<.08
            4 -> impacts==1 && same && e.final<.075
            5 -> same && e.rail!=null && e.rail<3.0
            6 -> impacts>=2 && same && e.final<.07
            7 -> trial.scenario.shot.spin.length()>.1 && same && e.final<.085
            8 -> same && e.final<.055
            9 -> trial.runs.size==2 && same && e.final<.09
            10 -> same && e.final<.05
            else -> false
        }
    }
}
