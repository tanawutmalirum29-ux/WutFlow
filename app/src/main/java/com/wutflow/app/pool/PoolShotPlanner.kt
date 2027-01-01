package com.wutflow.app.pool

import kotlin.math.*

internal enum class LabMode(val title:String) {
    PLAY("เน้นลงหลุม"), LAB("ทดลองฟิสิกส์"), HYBRID("เล่นสลับทดลอง")
}
internal enum class LabGroup(val title:String) {
    OPEN("โต๊ะเปิด"), SOLID("ลูกสี"), STRIPE("ลูกลาย");
    fun accepts(id:Int)=when (this) {
        OPEN -> id in 1..15 && id!=8
        SOLID -> id in 1..7
        STRIPE -> id in 9..15
    }
}
internal data class LabSettings(val mode:LabMode=LabMode.PLAY,val cap:Int=75,val explore:Int=20,
    val limit:Int=10,val group:LabGroup=LabGroup.OPEN,val spin:Boolean=false,val depth:Int=2,
    val fixed:Boolean=false,val untimed:Boolean=false,val learning:Boolean=false,val lockedPower:Int?=null) {
    init {
        require(cap in 1..100 && explore in 0..100 && limit in 1..100 && depth in 1..5)
        require(!learning || untimed && cap>=SoloPractice.MIN_POWER)
        require(lockedPower==null || fixed && learning && lockedPower in SoloPractice.MIN_POWER..cap)
        require(!untimed || mode==LabMode.PLAY && group==LabGroup.OPEN)
    }
    fun forPracticeTable()=copy(mode=LabMode.PLAY,group=LabGroup.OPEN,untimed=true)
    val target get()=lockedPower ?: cap
    fun allowsPower(percent:Int)=percent in (if (learning) SoloPractice.MIN_POWER else 1)..cap && (!fixed || percent==target)
}

internal data class LabRoute(val ball:Int,val pocket:Int?,val angle:Double,val cut:Double,
    val distance:Double,val approach:Double,val bank:Boolean,
    val kick:Int?=null,val second:Int?=null,val relayRail:Int?=null,val bankRail:Int?=null,
    val glance:Boolean=false) {
    // ball is always the first legal contact, including a kick. The
    // nominated pot belongs to the last ball, or the first on a carom.
    val finisher get()=if (glance) ball else second ?: ball
    val indirect get()=bank || kick!=null || second!=null
    val difficulty get()=distance+cut*1.6+(if (bank) .8 else 0.0)+
        (if (kick!=null) 1.0 else 0.0)+(if (second!=null) 1.0 else 0.0)+(if (relayRail!=null) .8 else 0.0)
    val kind get()=buildList {
        if (kick!=null) add("kick")
        if (relayRail!=null) add("relay")
        if (second!=null) add(if (glance) "carom" else "combo")
        if (bank) add("bank")
        if (isEmpty()) add(if (pocket==null) "contact" else if (cut>.55) "cut" else "direct")
    }.joinToString("+")
}

/** Enumerate legal targets first. The eight is reserved for a solo end
 * position. No group is inferred from the opponent's tray or icon. */
internal object PoolShotPlanner {
    fun targets(balls:List<Ball>,group:LabGroup):List<Ball> =
        balls.filter { group.accepts(it.id) || it.id==8 && balls.all { a->a.id==0 || a.id==8 } }

    fun clear(balls:List<Ball>,p:V,q:V,r:Double,id:Int,leavingCue:Boolean=false,
              destination:Int?=null):Boolean {
        val v=q-p
        val length=v.length()
        if (length<.001) return false
        val u=v.unit()
        return balls.none { b ->
            if (b.id==0 || b.id==id || b.id==destination) return@none false
            val delta=b.p-p
            val along=delta dot u
            val contact=r+b.radius
            // A shaft can hide part of a touching ball behind the cue.
            // Permit only a small fitting error when separation strictly
            // increases from the start. Keep the disk in every simulation.
            val noise=min(r,b.radius)*.34
            if (leavingCue && along < -noise && delta.length()>=contact-noise) return@none false
            (delta-u*along.coerceIn(0.0,length)).length()<contact+.003
        }
    }

    /** Only this pair. Do not enumerate legal groups, other pockets or banks. */
    fun direct(balls:List<Ball>,holes:List<V>,index:Int,pocket:Int,mouths:PoolMouths?=null):LabRoute? {
        val cue=balls.singleOrNull { it.id==0 } ?: return null
        val target=balls.getOrNull(index)?.takeUnless { it.id==0 } ?: return null
        val hole=holes.getOrNull(pocket) ?: return null
        val aim=if (mouths==null) hole else mouths.approach(pocket,target.p,target.radius) ?: return null
        return line(balls,cue,target,pocket,hole,aim,false,null)
    }

    private fun line(balls:List<Ball>,cue:Ball,b:Ball,i:Int,hole:V,aim:V,bank:Boolean,rail:Int?):LabRoute? {
        val r=b.radius
        if (!clear(balls,b.p,aim,r,b.id)) return null
        if (bank && !clear(balls,aim,hole,r,b.id)) return null
        val ghost=PoolPhysics.ghost(cue,b,aim)
        if (minOf(ghost.x,2-ghost.x,ghost.y,1-ghost.y)<cue.radius ||
            !clear(balls,cue.p,ghost,cue.radius,b.id,leavingCue=true)) return null
        val ray=ghost-cue.p
        val cos=ray.unit() dot (aim-b.p).unit()
        if (cos<.30) return null
        return LabRoute(b.id,i,(ray.degrees()+360)%360,acos(cos.coerceIn(.0,1.0)),
            ray.length()+(aim-b.p).length()+(aim-hole).length(),ray.length(),bank,bankRail=rail)
    }

    fun routes(balls:List<Ball>,holes:List<V>,group:LabGroup,obstacles:Set<Int>?=null,
               contactOnly:Boolean=false,bankRatio:Double=1.0,includeBanks:Boolean=true):List<LabRoute> {
        val cue=balls.singleOrNull { it.id==0 } ?: return emptyList()
        if (PoolMouths.read(holes)==null) return emptyList()
        val routes=mutableListOf<LabRoute>()
        val candidates=if (obstacles==null) targets(balls,group) else
            balls.filter { it.id!=0 && it.id !in obstacles }
        if (contactOnly) {
            // Direct first contact, with no nominated pocket or kick.
            // The solver must still verify a legal continuation after impact.
            for (b in candidates) {
                val delta=b.p-cue.p
                val radii=b.radius+cue.radius
                if (delta.length()<=radii) continue
                for (cut in listOf(0.0,-.42,.42)) {
                    val angle=delta.degrees()+Math.toDegrees(asin(sin(cut)*radii/delta.length()))
                    val approach=sqrt(delta.length().pow(2)-(radii*sin(cut)).pow(2))-radii*cos(cut)
                    val ghost=cue.p+V.direction(angle)*approach
                    if (minOf(ghost.x,2-ghost.x,ghost.y,1-ghost.y)<cue.radius ||
                        !clear(balls,cue.p,ghost,cue.radius,b.id,leavingCue=true)) continue
                    routes+=LabRoute(b.id,null,(angle+360)%360,abs(cut),approach,approach,false)
                }
            }
            return routes.sortedBy { it.difficulty }
        }
        for (b in candidates) for ((i,hole) in holes.withIndex()) {
            val r=b.radius
            fun add(aim:V,bank:Boolean,rail:Int?=null) {
                line(balls,cue,b,i,hole,aim,bank,rail)?.let(routes::add)
            }
            add(hole,false)
            if (!includeBanks) continue
            // Unfold the rail at the ball centre. Tangential speed is
            // retained more than normal speed on a rolling rebound. Also
            // test the mirror for a ball still sliding at the cushion.
            for (axis in listOf(V(1.0,0.0),V(0.0,1.0))) {
                val end=if (axis.x==1.0) 2.0 else 1.0
                for (edge in listOf(r,end-r)) {
                    if (((b.p dot axis)-edge)*((hole dot axis)-edge)<=0) continue
                    val incoming=edge-(b.p dot axis)
                    val outgoing=edge-(hole dot axis)
                    val tangent=axis.normal()
                    val across=(hole-b.p) dot tangent
                    fun bank(ratio:Double) {
                        val fraction=incoming/(incoming+outgoing*ratio)
                        if (fraction !in .08.. .92) return
                        val bounce=b.p+axis*incoming+tangent*(across*fraction)
                        if (holes.none { (it-bounce).length()<.12 }) add(bounce,true,(if (axis.x==1.0) 0 else 2)+(if (edge==r) 0 else 1))
                    }
                    bank(bankRatio)
                    if (bankRatio!=1.0) bank(1.0)
                }
            }
        }
        return routes.sortedBy { it.difficulty }
    }
}
