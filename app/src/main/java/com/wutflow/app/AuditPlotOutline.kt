package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Read-only rectangle recovery for an audit, not a planting/harvest detector.
 * The map limits the search, but cannot supply a hit: both lower soil/canopy
 * rims must independently separate textured cultivated pixels from lawn/snow.
 * No maturity, species, empty-cell or touch-route claims are made here. */
internal object AuditPlotOutline {
    data class Reading(val box:ScanBox,val occupiedTexture:Int,val leftVotes:Int,val rightVotes:Int) {
        val score get() = occupiedTexture/24.0 + minOf(leftVotes,rightVotes)/42.0
    }
    private fun r(c:Int)=c shr 16 and 255
    private fun g(c:Int)=c shr 8 and 255
    private fun b(c:Int)=c and 255
    private fun color(c:Int):Boolean {
        val r=r(c);val g=g(c);val b=b(c)
        return r-g>25 && g-b>14 && r>100 || r>150 && g>127 && g-b>55 || g>85 && g-b>42 && g>r-20
    }
    private fun ground(c:Int):Boolean {
        val r=r(c);val g=g(c);val b=b(c)
        return r>=97 && r-g>=24 && g-b>=13 || r>=170 && g>=140 && g-b>=50
    }
    private fun outside(c:Int):Boolean {
        val r=r(c);val g=g(c);val b=b(c)
        return g>r+10 && g>b+25 || r>170 && g>180 && b>140 && abs(r-g)<45
    }
    private fun difference(a:Int,z:Int)=abs(r(a)-r(z))+abs(g(a)-g(z))+abs(b(a)-b(z))

    fun find(f:HarvestFrame,region:ScanBox,mask:ScanBox?):Reading? {
        if(!region.fits(f.w,f.h) || region.w<84 || region.h<40 ||
            region.w.toDouble()/region.h !in 1.75..2.20 || mask?.overlaps(region)==true)return null
        val cx=region.x+region.w*.5;val cy=region.y+region.h*.5
        val rs=IntArray(49);val gs=IntArray(49);val bs=IntArray(49)
        var best:Reading?=null
        for(cols in listOf(4,3))for(factor in listOf(1.0,.88,1.12))
            for(dx in listOf(0.0,-.08,.08))for(dy in listOf(0.0,-.12,.12,.22)){
                val rows=12/cols;val w=region.w*factor;val h=region.h*factor
                val x=cx+dx*region.w;val y=cy+dy*region.h
                val box=ScanBox((x-w/2).roundToInt(),(y-h/2).roundToInt(),w.roundToInt(),h.roundToInt(),ScanHint.FIELD)
                if(box.x<5 || box.right>=f.w-5 || box.y<8 || box.bottom>=f.h-8 ||
                    box.iou(region)<.55 || mask?.overlaps(box)==true)continue
                fun pixel(u:Double,v:Double):Int {
                    val px=(x+w*(cols*(u-.5)-rows*(v-.5))/7).roundToInt()
                    val py=(y+h*(cols*(u-.5)+rows*(v-.5))/7).roundToInt()
                    if(px !in 0 until f.w || py !in 0 until f.h || mask?.let{px in it.x until it.right && py in it.y until it.bottom}==true)return 0
                    return f.rgb[py*f.w+px]
                }
                // Require continuity of the two near boundaries; a textured
                // object, game UI or uniform grass by itself cannot pass.
                fun edge(first:Boolean):Int {
                    var n=0
                    for(i in 0..20){
                        val q=.12+.76*i/20
                        val a=if(first)pixel(.95,q) else pixel(q,.95)
                        val b=if(first)pixel(1.08,q) else pixel(q,1.08)
                        if(ground(a)&&outside(b)&&difference(a,b)>=55)n++
                    }
                    return n
                }
                val left=edge(true);val right=edge(false)
                if(minOf(left,right)<13 || maxOf(left,right)<18)continue
                var tiles=0
                for(col in 0 until cols)for(row in 0 until rows){
                    var k=0;var pigment=0
                    for(j in 0..6)for(i in 0..6){
                        val c=pixel((col+.15+.70*i/6)/cols,(row+.15+.70*j/6)/rows)
                        if(color(c))pigment++
                        rs[k]=r(c);gs[k]=g(c);bs[k]=b(c);k++
                    }
                    if(pigment<32)continue
                    rs.sort();gs.sort();bs.sort()
                    if(maxOf(rs[44]-rs[4],gs[44]-gs[4],bs[44]-bs[4])>=35)tiles++
                }
                if(tiles<10)continue
                val reading=Reading(box,tiles,left,right)
                if(reading.score>(best?.score?:0.0))best=reading
            }
        return best
    }
}
