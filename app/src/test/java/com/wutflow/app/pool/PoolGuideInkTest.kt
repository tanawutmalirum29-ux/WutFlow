package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.pow
import kotlin.math.roundToInt

class PoolGuideInkTest {
    private val table=Bounds(0,0,800,400)
    private val inks=(0..8).map { GuideInk.colour(it,0) }+
        listOf(GuideInk.OBSERVED,GuideInk.PREDICTED,GuideInk.SECONDARY)

    private fun pot(well:V,numbers:List<Int>):RouteDrawing {
        val path=listOf(V(1.0,.5),V(well.x.coerceIn(.03,1.97),well.y.coerceIn(.03,.97)))
        val lines=numbers.mapIndexed { i,n -> BoardLine(i,n==0,.03,path,true,well) }
        return RouteDrawing(Bounds(100,100,900,500),1000,600,PoolRoute(path,"POCKET"),
            board=BoardPlan(lines,0,true,emptyList()),numbers=numbers,byBall=true)
    }

    @Test fun allSixRimsLeaveTheEntranceAndTheCentreClear() {
        for (slot in PoolPhysics.pockets) {
            val outward=V(slot.x-1,slot.y*2-1).unit()
            val well=slot+outward*.04
            val d=pot(well,listOf(3))
            val center=GuideInk.pixel(d.table,well)
            val bounds=GuideInk.bounds(d)
            val half=GuideInk.rimWidth(d.table)*GuideInk.OUTLINE_SCALE/2
            var count=0
            GuideInk.segments(d) { a,b,ink ->
                assertEquals(GuideInk.colour(3,0),ink)
                if (count++==0) {
                    assertEquals(GuideInk.pixel(d.table,d.route.points.last()),b)
                } else for (point in listOf(a,b)) {
                    val delta=point-center
                    assertEquals(d.table.h*GuideInk.POCKET_RADIUS,delta.length(),1e-6)
                    assertTrue((delta dot outward)>half)
                    assertTrue(point.x in bounds.l+half..bounds.r-half)
                    assertTrue(point.y in bounds.t+half..bounds.b-half)
                }
            }
            assertTrue(count>2)
        }
    }

    @Test fun sharedRimKeepsEachColourVisibleAndIgnoresDetectionOrder() {
        val well=V(1.0,-.04)
        fun arcs(d:RouteDrawing)=buildList {
            GuideInk.pocketArcs(d) { a,b,ink -> add(Triple(a,b,ink)) }
        }
        val d=pot(well,listOf(0,2,10,5))
        val marks=arcs(d)
        assertEquals(marks,arcs(pot(well,listOf(5,10,0,2))))
        assertEquals(setOf(GuideInk.CUE,GuideInk.colour(2,0),GuideInk.colour(5,0)),marks.map { it.third }.toSet())
        assertTrue(marks.zipWithNext().all { (a,b) -> a.second==b.first })
        assertNotEquals(marks.first().first,marks.last().second)
        val board=requireNotNull(d.board)
        assertTrue(arcs(d.copy(board=board.copy(contactOnly=true))).isEmpty())
        assertTrue(arcs(d.copy(board=board.copy(lines=board.lines.map { it.copy(potted=false) }))).isEmpty())
        assertTrue(arcs(d.copy(rolls=listOf(RollGuide(0,.03,d.route.points)))).isEmpty())
        val unknown=d.copy(board=board.copy(lines=board.lines.map { it.copy(pocket=null) }))
        assertTrue(arcs(unknown).isEmpty())
        assertEquals(marks,arcs(unknown.copy(pockets=listOf(well))))
    }

    @Test fun recaptureFiltersTheOuterArcBeyondTheClothAndRestoresIt() {
        val d=pot(V(1.0,-.04),listOf(0))
        val bg=0xff3488ba.toInt()
        val pixels=Pixels(d.width,d.height,IntArray(d.width*d.height) { bg })
        val outside=57*d.width+500
        val opening=100*d.width+500
        pixels.rgb[outside]=composite(bg,GuideInk.CUE,GuideInk.WINDOW_OPACITY)
        pixels.rgb[opening]=pixels.rgb[outside]
        val original=pixels.rgb.copyOf()
        val mask=GuideMask()
        mask.clean(pixels,listOf(d))
        assertEquals(bg,pixels.rgb[outside])
        assertEquals(original[opening],pixels.rgb[opening])
        mask.restore(pixels)
        assertArrayEquals(original,pixels.rgb)
    }

    private fun composite(background:Int,ink:Int,opacity:Float=GuideInk.OPACITY):Int {
        var pixel=0xff000000.toInt()
        for (shift in 0..16 step 8) {
            val base=background shr shift and 255
            val delta=(ink shr shift and 255)-base
            pixel=pixel or ((base+delta*opacity).roundToInt() shl shift)
        }
        return pixel
    }

    @Test fun outlineIsDistinctEvenOnMatchingClothAtWindowOpacity() {
        fun luminance(c:Int):Double {
            fun channel(shift:Int):Double {
                val s=(c shr shift and 255)/255.0
                return if (s<=.04045) s/12.92 else ((s+.055)/1.055).pow(2.4)
            }
            return .2126*channel(16)+.7152*channel(8)+.0722*channel(0)
        }
        assertTrue(GuideInk.WINDOW_OPACITY<.8f)
        for (ink in inks) {
            val edge=GuideInk.outline(ink)
            val a=luminance(ink)+.05
            val b=luminance(composite(ink,edge,GuideInk.WINDOW_OPACITY))+.05
            assertTrue("ink ${ink.toUInt().toString(16)}",maxOf(a,b)/minOf(a,b)>=3.0)
            assertNotEquals(-1,edge)
        }
    }

    @Test fun reflectedCueLeavesTheObservedShaftClearAndContinuesPastTheCue() {
        val start=V(1.0,.5)
        val edge=V(.03,.5)
        val path=listOf(start,edge,V(1.97,.501),V(.03,.502),V(1.5,.503))
        val plan=BoardPlan(listOf(BoardLine(0,true,.03,path,false)),null,false,emptyList(),previewPct=100)
        val focus=PoolFocus("PREVIEW","CUSHION",path.take(2),board=plan)
        fun strokes(contact:V?)=buildList {
            val d=Detection(table,PoolPhysics.pockets,listOf(Reading(0,start,.03,.99)),
                Indicators(aimAngle=180.0,contact=contact))
            val drawing=requireNotNull(RouteHistory().update(d,800,400,1,focus,listOf(0),false))
            GuideInk.lines(drawing) { a,b,_ -> add(a to b) }
        }
        val lines=strokes(edge)
        assertTrue(lines.all { (a,b) -> minOf(a.x,b.x)>=399.99 })
        assertTrue(lines.any { (a,b) -> a.x<=400.01 && b.x>780 })
        assertTrue(lines.any { (a,b) -> b.x<=400.01 && a.x>780 })
        assertTrue(strokes(null).any { (a,b) -> a.x>380 && b.x<13 })
    }

    @Test fun liveStrokesUse109OpacityAndWidth() {
        assertEquals(.65f,GuideInk.OPACITY,0f)
        assertEquals(.76f,GuideInk.WINDOW_OPACITY,0f)
        assertEquals(150.0,GuideInk.RIM_SWEEP,0.0)
        assertEquals(3.6,GuideInk.rimWidth(table),1e-6)
        assertEquals(1.8f,GuideInk.OUTLINE_SCALE,0f)
        assertEquals(2.4,GuideInk.width(table),1e-6)
        assertEquals(1.5,GuideInk.width(Bounds(0,0,400,200)),1e-6)
        for (ink in inks) assertEquals(if (ink==GuideInk.PREDICTED) 2.4 else 2.4*.72,
            GuideInk.strokeWidth(table,ink),1e-6)
    }

    @Test fun cleansSingleStrokeButPreservesDiskFacesAndRestoresTheCapture() {
        val points=listOf(V(.2,.5),V(1.8,.5))
        val disk=Reading(0,V(1.0,.5),.03,.99)
        val mask=GuideMask()
        for (number in 0..8) {
            val ink=GuideInk.colour(number,0)
            val line=BoardLine(0,number==0,.03,points,false)
            val drawing=RouteDrawing(table,800,400,PoolRoute(points,"STOP"),
                board=BoardPlan(listOf(line),0,true,emptyList()),numbers=listOf(number),
                byBall=true,disks=listOf(disk))
            val bg=0xff3488ba.toInt()
            val pixels=Pixels(800,400,IntArray(800*400) { bg })
            val center=200*800+300
            pixels.rgb[center]=composite(bg,ink)
            pixels.rgb[center+100]=pixels.rgb[center] // inside the clipped disk
            pixels.rgb[center+3*800]=pixels.rgb[center] // outside the thin stroke
            pixels.rgb[center+4]=-1 // real white guide
            val before=pixels.rgb.copyOf()
            mask.clean(pixels,listOf(drawing))
            // Low contrast blue on blue lacks independent evidence.
            assertEquals(if (number==2) before[center] else bg,pixels.rgb[center])
            assertEquals(before[center+3*800],pixels.rgb[center+3*800])
            assertEquals(before[center+100],pixels.rgb[center+100])
            assertEquals(-1,pixels.rgb[center+4])
            mask.restore(pixels)
            assertArrayEquals(before,pixels.rgb)
        }
    }
}
