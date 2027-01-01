package com.wutflow.app.pool

import java.io.File
import kotlin.math.*
import org.json.JSONObject

/** Extra coverage for clutter and changed scale. Position proposals are a
 * deterministic permutation of lattice points. Clearances, inverse seeds
 * and all collisions still come from the current WP engine. */
internal object Challenges {
    private fun board(id:Int,slot:Int,mode:Int,blockers:Int,split:Int):Scene? {
        val phase=split*.213
        val hole=Scenes.holes[slot]
        val centre=V(1.0,.5)
        val axis=V.direction((centre-hole).degrees()+(id%9-4)*2.3+phase)
        val r=listOf(.0265,.028,.0295,.031,.0325)[(id+mode+slot)%5]
        val p=hole+axis*(.27+.046*(id%8)+phase*.02)
        val ghost=p+axis*(2*r)
        val approach=V.direction(axis.degrees()+(id*31%101)-50+phase)
        val q=ghost+approach*(.205+.035*(id%10)+phase*.01)
        val balls=mutableListOf<Ball>()
        fun place(x:V,radius:Double=r,open:Boolean=false):Boolean {
            if (minOf(x.x,x.y,2-x.x,1-x.y)<radius ||
                Scenes.holes.any { (x-it).length()<.082 } ||
                balls.any { (x-it.p).length()<it.radius+radius+.001 }) return false
            val body=Ball(balls.size,x,radius)
            if (open && PoolShotPlanner.direct(balls+body,Scenes.holes,1,slot)==null) return false
            balls.add(body)
            return true
        }
        if (!place(q) || !place(p)) return null
        val middle=(q+ghost)*.5
        when (mode) {
            1 -> if (!place(middle)) return null
            2 -> if (!place(p+(hole-p)*.44)) return null
            3 -> if (!place(middle+approach.normal()*(2*r+(id%11-5)*.0014))) return null
        }
        for (k in 0 until 180) {
            if (balls.size==blockers+2) break
            val cell=(k*47+id*31+slot*19+split*11)%180
            val x=(cell%18+.64+phase*.33)*.109
            val y=(cell/18+.54+phase*.42)*.098
            val point=V(x,y)+V.direction(k*137.51+id*90.0)*.008
            val radius=r+(k%3-1)*.0006
            place(point,radius,mode==0)
        }
        if (balls.size!=blockers+2) return null
        val family=listOf("crowd-open","crowd-screen","crowd-exit","crowd-partial")[mode]
        val spin=if (id%3==0) Scenes.spins[(id+slot)%Scenes.spins.size] else V.ZERO
        return Scene("m$split-$slot-$mode-$id",family,balls,slot,spin)
    }

    fun crowds(split:Int,deep:Boolean):List<Scene> = buildList {
        for (slot in Scenes.holes.indices) for (mode in 0..3) {
            for (i in 0 until if (deep) 144 else 36) {
                board(i,slot,mode,3+i%12,split)?.let(::add)
            }
        }
    }

    /** Finer ring around an actual control miss. Unlike a generic grid
     * subdivision this varies cue and object directions independently. */
    fun around(s:Scene):List<Scene> = (0..7).mapNotNull { k->
        val q=s.cue.p+V.direction(k*45.0)*.03125
        val t=s.target.p+V.direction(k*135.0+22.5)*.044
        if ((q-t).length()<s.cue.radius+s.target.radius+.0005 ||
            listOf(q,t).any { p->minOf(p.x,p.y,2-p.x,1-p.y)<Scenes.R ||
                Scenes.holes.any { (it-p).length()<.075 } }) return@mapNotNull null
        s.copy(name="r-${s.name}-$k",family="control-miss",balls=listOf(s.cue.copy(p=q),s.target.copy(p=t)))
    }

    fun extra(o:AtlasOptions):List<Scene> {
        val initial=o.subset(Scenes.base())
        val focus=mutableListOf<Scene>()
        var unsolved=0
        var skippedDirect=0
        var calls=0L
        val started=System.nanoTime()
        ordered(initial,o.threads,{ s->
            val job=DirectShot(s.detection(),1,s.pocket,50,autoPower=true)
            job.solve(o.model,PullHistory(),PoolExpertModel())
            s to job
        }) { (s,job)->
            calls+=job.simulations
            val solution=job.solution
            if (solution==null) {
                unsolved++
                focus+=s
            } else if (solution.route.indirect &&
                (PoolShotPlanner.direct(s.balls,Scenes.holes,1,s.pocket)!=null ||
                 PoolShotPlanner.direct(s.balls,Scenes.holes,1,s.pocket,PoolMouths.read(Scenes.holes))!=null)) {
                skippedDirect++
                focus+=s
            }
        }
        val harder=focus.flatMap(::around).distinctBy { it.geometry() }
        val crowds=o.subset(crowds(0,o.deep))
        val info=o.metadata().put("control_scenes",initial.size).put("control_unsolved",unsolved)
            .put("control_indirect_with_direct_seed",skippedDirect).put("simulations",calls)
            .put("seconds",((System.nanoTime()-started)*1e-9).rounded())
            .put("extra",harder.size).put("crowds",crowds.size)
            .put("crowd_by_object_count",JSONObject(crowds.groupingBy { (it.balls.size-2).toString() }.eachCount()))
        File(o.folder,"control-misses.json").writeText(info.toString(2)+"\n")
        println(info)
        return harder+crowds
    }
}
