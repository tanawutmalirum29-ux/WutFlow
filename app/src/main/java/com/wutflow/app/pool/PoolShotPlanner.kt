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
    val fixed:Boolean=false) {
    init { require(cap in 1..100 && explore in 0..100 && limit in 1..100 && depth in 1..5) }
    fun allowsPower(percent:Int)=percent in 1..cap && (!fixed || percent==cap)
}

internal data class LabRoute(val ball:Int,val pocket:Int,val angle:Double,val cut:Double,
    val distance:Double,val approach:Double,val bank:Boolean) {
    val difficulty get()=distance+cut*1.6+if (bank) .8 else 0.0
}

/** Enumerate legal targets first. The eight is reserved for a solo end
 * position. No group is inferred from the opponent's tray or icon. */
internal object PoolShotPlanner {
    fun targets(balls:List<Ball>,group:LabGroup):List<Ball> =
        balls.filter { group.accepts(it.id) || it.id==8 && balls.all { a->a.id==0 || a.id==8 } }

    fun routes(balls:List<Ball>,holes:List<V>,group:LabGroup,obstacles:Set<Int>?=null):List<LabRoute> {
        val cue=balls.singleOrNull { it.id==0 } ?: return emptyList()
        if (PoolMouths.read(holes)==null) return emptyList()
        val routes=mutableListOf<LabRoute>()
        fun clear(p:V,q:V,r:Double,id:Int):Boolean {
            val v=q-p
            val length=v.length()
            if (length<.001) return false
            val u=v.unit()
            return balls.none { b ->
                b.id!=0 && b.id!=id &&
                    (b.p-p-u*((b.p-p) dot u).coerceIn(0.0,length)).length()<r+b.radius+.003
            }
        }
        val candidates=if (obstacles==null) targets(balls,group) else
            balls.filter { it.id!=0 && (it.id !in obstacles || balls.size==2) }
        for (b in candidates) for ((i,hole) in holes.withIndex()) {
            val r=b.radius
            fun add(aim:V,bank:Boolean) {
                if (!clear(b.p,aim,r,b.id)) return
                if (bank && !clear(aim,hole,r,b.id)) return
                val ghost=PoolPhysics.ghost(cue,b,aim)
                if (minOf(ghost.x,2-ghost.x,ghost.y,1-ghost.y)<cue.radius ||
                    !clear(cue.p,ghost,cue.radius,b.id)) return
                val ray=ghost-cue.p
                val cos=ray.unit() dot (aim-b.p).unit()
                if (cos<.30) return
                routes+=LabRoute(b.id,i,(ray.degrees()+360)%360,acos(cos.coerceIn(.0,1.0)),
                    ray.length()+(aim-b.p).length()+(aim-hole).length(),ray.length(),bank)
            }
            add(hole,false)
            // Mirror across the centre's rail plane. Simulation subsequently
            // accounts for anisotropic losses and the actual mouth geometry.
            for (axis in listOf(V(1.0,0.0),V(0.0,1.0))) {
                val end=if (axis.x==1.0) 2.0 else 1.0
                for (edge in listOf(r,end-r)) {
                    if (((b.p dot axis)-edge)*((hole dot axis)-edge)<=0) continue
                    val path=hole+axis*(2*(edge-(hole dot axis)))-b.p
                    val fraction=(edge-(b.p dot axis))/(path dot axis)
                    if (fraction !in .08.. .92) continue
                    val bounce=b.p+path*fraction
                    if (holes.none { (it-bounce).length()<.12 }) add(bounce,true)
                }
            }
        }
        return routes.sortedBy { it.difficulty }
    }
}
