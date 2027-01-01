package com.wutflow.app.pool

import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class PoolFineGridTest {
    private val table=Bounds(96,72,864,456)
    private val cue=Reading(0,V(.5,.5),.0295,.98)
    private val felt=0xff608ab5.toInt()
    private fun frame(t:Bounds=table,ui:Indicators=Indicators()):FocusFrame {
        val w=t.r+32
        val h=t.b+32
        val pixels=Pixels(w,h,IntArray(w*h){felt})
        val d=Detection(t,PoolPhysics.pockets,listOf(cue,Reading(null,V(1.5,.25),.029,.35)),ui)
        return FocusFrame(pixels,d,null,1,40)
    }

    @Test fun independentSwitchesDoNotCreateOrReplaceAPredictionOrSurvey() {
        val f=frame()
        assertNull(f.overlays(false,false,false))
        assertNull(f.overlays(true,false,false))
        val only=requireNotNull(f.overlays(false,true,false))
        assertNotNull(only.fineGrid)
        assertNull(only.board)
        assertNull(only.survey)
        var marks=0
        GuideInk.segments(only){ _,_,_-> marks++ }
        assertEquals(0,marks)
        val path=listOf(cue.center,V(1.6,.6))
        val route=only.copy(route=PoolRoute(path,"STOP"),measured=path,fineGrid=null)
        val live=f.copy(guide=route)
        assertSame(route,live.overlays(true,false,false))
        assertEquals(route,live.overlays(true,true,false)!!.copy(fineGrid=null))
        assertEquals(only,live.overlays(false,true,false))
        assertNull(live.overlays(false,true,true))
        assertSame(route,live.overlays(true,true,true))
        assertNull(live.guide?.fineGrid)
    }

    @Test fun alignedToClothAndClearsDisksPocketsAndTheGameGuide() {
        for (t in listOf(table,Bounds(43,21,1322,661))) {
            val f=frame(t,Indicators(aimAngle=.0,contact=V(1.25,.5)))
            val grid=requireNotNull(f.overlays(false,true,false)?.fineGrid)
            val vertical=grid.strips.filter { it.h>it.w }.groupBy { it.l }
            val horizontal=grid.strips.filter { it.w>it.h }.groupBy { it.t }
            assertEquals(31,vertical.size)
            assertEquals(15,horizontal.size)
            for ((i,x) in vertical.keys.sorted().withIndex()) {
                val line=vertical.getValue(x).first()
                assertEquals(t.l+(i+1)*t.w/32.0,x+line.w*.5,.501)
                assertEquals(if ((i+1)%4==0) 2 else 1,line.w)
            }
            fun painted(p:V):Boolean {
                val q=GuideInk.pixel(t,p)
                return grid.strips.any { q.x>=it.l && q.x<it.r && q.y>=it.t && q.y<it.b }
            }
            assertTrue(grid.strips.all { it.l>t.l && it.r<t.r && it.t>t.t && it.b<t.b })
            assertFalse(painted(cue.center))
            assertFalse(painted(V(1.5,.25)))
            assertFalse(painted(V(1.0,.03)))
            assertFalse(painted(V(1.25,.5)))
            assertFalse(painted(V(1.0,.5)))
            assertTrue(painted(V(1.0,.25)))
        }
    }

    @Test fun missingOrInvalidCurrentTableNeverReusesAnOldMap() {
        val f=frame()
        val d=f.detection
        for (bad in listOf(d.copy(pockets=d.pockets.drop(1)),d.copy(pockets=List(6){V.ZERO}),
            d.copy(table=table.copy(l=-1)),d.copy(balls=emptyList()))) {
            assertNull(f.copy(detection=bad).overlays(false,true,false))
        }
        assertEquals(1 to 1,PoolFineGrid.cell(V.ZERO))
        assertEquals(17 to 9,PoolFineGrid.cell(V(1.0,.5)))
        assertEquals(32 to 16,PoolFineGrid.cell(V(2.0,1.0)))
        assertNull(PoolFineGrid.cell(V(2.1,.1)))
    }

    @Test fun preservesTheWoodAndBothContactBranches() {
        val ring=V(1.25,.5)
        val guide=WhiteContact(1,ring,V(.0,1.0),V(1.0,.0))
        val f=frame(ui=Indicators(cueAngle=.0,aimAngle=.0,contact=ring,guide=guide))
        val grid=requireNotNull(f.overlays(false,true,false)?.fineGrid)
        for (p in listOf(V(.25,.5),V(1.25,.625),V(1.625,.25))) {
            val q=GuideInk.pixel(table,p)
            assertFalse(grid.strips.any { q.x>=it.l && q.x<it.r && q.y>=it.t && q.y<it.b })
        }
    }

    private fun composite(bg:Int):Int {
        var c=0xff000000.toInt()
        for (shift in 0..16 step 8) {
            val base=bg shr shift and 255
            val delta=(PoolFineGrid.INK shr shift and 255)-base
            c=c or ((base+delta*PoolFineGrid.OPACITY).roundToInt() shl shift)
        }
        return c
    }

    @Test fun cleansOnlyRecapturedInkIncludingIntersectionsAndKeepsTheOriginalForReview() {
        val f=frame()
        val map=requireNotNull(f.overlays(false,true,false))
        val p=f.pixels
        val mask=GuideMask()
        val untouched=p.rgb.copyOf()
        mask.clean(p,listOf(map))
        assertArrayEquals(untouched,p.rgb)
        for (s in map.fineGrid!!.strips) for (y in s.t until s.b) for (x in s.l until s.r)
            p.rgb[y*p.w+x]=composite(felt)
        val raw=p.rgb.copyOf()
        mask.clean(p,listOf(map,map))
        assertArrayEquals(untouched,p.rgb)
        mask.restore(p)
        assertArrayEquals(raw,p.rgb)
        // This time test a newly moving face and game guide at known grid positions.
        val center=(table.t+table.h/4)*p.w+table.l+table.w/2
        p.rgb[center]=-1
        p.rgb[center+12*p.w]=0xffbe1c32.toInt()
        val outside=table.t*p.w+table.l
        p.rgb[outside]=composite(felt)
        mask.clean(p,listOf(map),retain=false)
        assertEquals(-1,p.rgb[center])
        assertEquals(0xffbe1c32.toInt(),p.rgb[center+12*p.w])
        assertEquals(composite(felt),p.rgb[outside])
    }
}
