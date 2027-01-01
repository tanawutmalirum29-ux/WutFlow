package com.wutflow.app.pool

import kotlin.math.*

/** No captured frames, labels or pull history. Coordinates use the cloth
 * axes of BoardSurvey. Every source of variation is a deterministic sweep. */
internal data class Scene(val name:String,val family:String,val balls:List<Ball>,val pocket:Int,
                          val spin:V=V.ZERO,val fixed:Int?=null,val heading:Double?=null) {
    val cue get()=balls[0]
    val target get()=balls[1]
    val transfer get()=family=="combo"
    val carom get()=family=="carom"
    val group get()=PoolGrid.index(pocket,cue.p,target.p)
    fun detection()=Detection(Bounds(122,136,901,525),Scenes.holes,balls.map {
        Reading(if (it.id==0) 0 else null,it.p,it.radius,if (it.id==0) .98 else .35)
    },Indicators(spin=spin,pull=.0),positionsOnly=true)
    /** Exclude exact repeats even if their names, spin or force differ. */
    fun geometry()=pocket.toString()+"/"+balls.joinToString("/") {
        "${(it.p.x*100000).roundToInt()},${(it.p.y*100000).roundToInt()}"
    }
}

internal object Scenes {
    val holes=listOf(V(-.02026,-.01378),V(.99872,-.04627),V(2.01972,-.01327),
        V(-.02008,1.02171),V(.9994,1.03775),V(2.0077,1.01542))
    const val R=.0295
    private val center=V(1.0,.5)
    private val mouths=requireNotNull(PoolMouths.read(holes))
    // As in PoolShotOptimizer, including the four diagonal training tips.
    val spins=buildList {
        add(V.ZERO)
        for (x in listOf(-.25,.25)) { add(V(x,.0)); add(V(.0,x)) }
        for (x in listOf(-.22,.22)) for (y in listOf(-.22,.22)) add(V(x,y))
        add(V(.0,-.55)); add(V(.0,.55))
    }
    private fun valid(p:V)=minOf(p.x,2-p.x,p.y,1-p.y)>=R-1e-8 &&
        holes.all { (it-p).length()>.075 }
    private fun rotate(v:V,degrees:Double)=V.direction(v.degrees()+degrees)
    private fun pair(a:V,b:V)=valid(a) && valid(b) && (a-b).length()>=2*R+1e-5
    private fun bodies(points:List<V>):List<Ball>? {
        for (i in points.indices) {
            if (!valid(points[i])) return null
            for (j in 0 until i) if (!pair(points[i],points[j])) return null
        }
        return points.mapIndexed { i,p-> Ball(i,p,R) }
    }
    private fun towards(slot:Int)= (center-holes[slot]).unit()
    private val offsets=listOf(V(-1.0,-1.0),V(1.0,-1.0),V(-1.0,1.0),V(1.0,1.0))

    /** 32 x 32 x 6, including distinct centres in the same cell.
     * Validation and held-out sets move both centres independently.
     * They are defined before any solve and never inform refinement. */
    fun base(split:Int=0):List<Scene> = buildList {
        for (c in 0 until PoolGrid.COUNT) for (t in 0 until PoolGrid.COUNT) for (h in holes.indices) {
            val id=(c*PoolGrid.COUNT+t)*6+h
            val a=PoolGrid.center(c)
            val b=PoolGrid.center(t)
            val skew=offsets[(id*3+split)%4]
            val q=when {
                c==t -> a-skew*(.039+split*.009)
                split==0 -> a
                else -> a+V.direction((id*137.508+split*83)%360)*(.038+split*.011)
            }
            val p=when {
                c==t -> b+skew*(.046+split*.008)
                split==0 -> b
                else -> b+V.direction((id*71.351+split*113)%360)*(.025+split*.013)
            }
            add(Scene("g$split-$id","grid",requireNotNull(bodies(listOf(q,p))),h))
        }
    }

    fun refine(s:Scene):List<Scene> = offsets.mapIndexedNotNull { i,v->
        val q=PoolGrid.center(PoolGrid.cell(s.cue.p))+v*.0625
        val t=PoolGrid.center(PoolGrid.cell(s.target.p))+v.normal()*.0625
        val b=bodies(listOf(q,t)) ?: return@mapIndexedNotNull null
        Scene("${s.name}.$i","refined",b,s.pocket)
    }

    /** Build from a pocket backwards to a ghost and a cue. The first leg
     * can be a few pixels long, a thin slice or a full-table approach. */
    fun extra(split:Int,deep:Boolean):List<Scene> = buildList {
        val phase=split*.37
        var serial=0
        fun offer(family:String,slot:Int,q:V,p:V,others:List<V> = emptyList(),
                  spin:V=V.ZERO,force:Int?=null,angle:Double?=null) {
            val balls=bodies(listOf(q,p)+others) ?: return
            add(Scene("x$split-${serial++}",family,balls,slot,spin,force,angle))
        }
        // Exact one-degree (deep: quarter-degree) sweep of the incoming
        // heading. The cue and object never overlap, even on short legs.
        val resolution=if (deep) 4 else 1
        for (i in 0 until 360*resolution) {
            val deg=i.toDouble()/resolution+phase*.1
            val axis=V.direction(deg)
            val p=center+V.direction(i*79.0+phase*71)*(.11+(i%7)*.017)
            val slot=holes.indices.minBy { abs(PoolAutoAim.error((holes[it]-p).degrees(),deg)) }
            val ghost=p-(holes[slot]-p).unit()*(2*R)
            val d=listOf(.006,.035,.12,.20,.51,1.12)[i%6]
            val reach=generateSequence(d){ it*.65 }.first { pair(ghost-axis*it,p) || it<.001 }
            offer("heading",slot,ghost-axis*reach,p,angle=deg)
        }
        val cutSteps=if (deep) 4 else 1
        for (slot in holes.indices) {
            val hole=holes[slot]
            val inward=towards(slot)
            val across=inward.normal()
            for (i in -70*cutSteps..70*cutSteps) {
                val alpha=i.toDouble()/cutSteps+.11*phase
                val leg=rotate(inward,if (slot%3==1) sin(i*.37+phase)*20 else sin(i*.53+phase)*9)
                val p=hole+leg*(.24+.053*((i+300)%11))
                val ghost=p+leg*(2*R)
                var length=listOf(.007,.025,.06,.16,.33,.58,.92,1.33)[(i+300)%8]
                val dir=rotate(leg,alpha)
                while (length>.004 && !pair(ghost+dir*length,p)) length*=.65
                offer("cut",slot,ghost+dir*length,p)
            }
            // Object alongside every rail and near each well. Include
            // long approaches, cases parallel to the cushion and frozen pairs.
            for (rail in 0..3) for (i in 1..7) for (gap in listOf(.0005,.012,.047)) {
                val offset=R+gap+phase*.004
                val f=(i+phase*.1)/8
                val p=when(rail) {
                    0 -> V(offset,f)
                    1 -> V(2-offset,f)
                    2 -> V(2*f,offset)
                    else -> V(2*f,1-offset)
                }
                val q=center+(p-center)*-.62+V.direction(rail*90.0+i*35+phase)*.052
                offer("rail-object",slot,q,p)
                offer("rail-cue",slot,p,q)
            }
            for (j in holes.indices) for (k in 0..7) {
                val origin=holes[j]
                val p=origin+rotate(towards(j),(k-3.5)*3+phase)*(.135+.009*(k%4))
                val q=center+V.direction(k*45.0+phase)*.36
                offer("pocket-object",slot,q,p)
                offer("pocket-cue",slot,p,q)
            }
            // Obstruct the incoming line, exit, tangent or actual first
            // rail seed. Every disk stays in the solver.
            for (i in 0 until if (deep) 96 else 40) {
                val dir=rotate(inward,((i*7)%21-10)+phase)
                val p=hole+dir*(.29+i%8*.045)
                val ghost=p+dir*(2*R)
                val q=ghost+rotate(dir,((i*17)%91-45)+phase)*(.27+i%5*.05)
                val base=bodies(listOf(q,p)) ?: continue
                val mid=q+(ghost-q)*(.35+(i%5)*.065)
                val side=(ghost-q).unit().normal()*(if (i%2==0) 1.0 else -1.0)
                offer("blocked-direct",slot,q,p,listOf(mid))
                offer("partial",slot,q,p,listOf(mid+side*(2*R+.003*(i%5-2))))
                offer("blocked-exit",slot,q,p,listOf(p+(hole-p)*.46))
                val routes=PoolCombinations(base,holes,PoolPhysics.RAIL_TANGENT/PoolPhysics.RAIL_NORMAL)
                    .indirect(base[1],slot).filter { it.kick!=null }
                if (routes.isNotEmpty()) {
                    val k=routes[i%routes.size]
                    val rim=q+V.direction(k.angle)*k.approach
                    offer("blocked-kick",slot,q,p,listOf(rim))
                    offer("two-blockers",slot,q,p,listOf(mid,rim))
                }
                val relay=ghost+dir*(.07+(i%6)*.035)
                offer("combo",slot,relay+dir*.23,p,listOf(relay))
                // The nominated ball can glance off a second disk and
                // still be the finisher. It must remain the first hit.
                val touch=p-dir*(.10+(i%4)*.025)
                val deflector=touch+dir.normal()*(if (i%2==0) 2*R else -2*R)
                val approach=(touch-p).unit()
                val start=touch-(approach+(deflector-touch).unit()*(.35+i%4*.14)).unit()*.16
                offer("carom",slot,start+(start-touch).unit()*.28,start,listOf(deflector))
            }
            for (i in 0..7) {
                val p=center+V.direction(i*45.0+phase)*.17
                val ring=List(6){p+V.direction(it*60.0+i*4+phase)*(2.12*R)}
                offer("sealed",slot,p+inward*.30,p,ring)
            }
            // Systematic force/spin cross, including both sides of every
            // GridFit power transition. These also exercise the same spin
            // handling as an optically measured live shot.
            val powers=if (deep) (10..100).toList() else
                ((10..100 step 5).toList()+listOf(24,26,29,31,34,36,49,51,59,61,74,76,79,81,89,91,99)).distinct()
            for (pct in powers) for ((j,spin) in spins.withIndex()) {
                val p=hole+inward*(.14+pct*.0024+.002*phase)+across*((j-5)*.001)
                val q=p+inward*(2*R+.01+pct*.0021)+across*((pct%9-4+phase)*.0016)
                offer("power-spin",slot,q,p,spin=spin,force=pct)
            }
            // Shift spin off the easy centre line too.
            for (i in 0 until if (deep) 180 else 60) {
                val p=hole+rotate(inward,(i%17-8)+phase)*(.26+.05*(i%10))
                val q=p+rotate(inward,(i%117-58)+phase)*(.16+.035*(i%15))
                offer("spin-cut",slot,q,p,spin=spins[i%spins.size])
            }
        }
    }

    fun split(n:Int,deep:Boolean):List<Scene> {
        val scenes=base(n)+extra(n,deep)
        return scenes.distinctBy { it.geometry()+"/"+it.spin+"/"+it.fixed+"/"+it.family }
    }
}
