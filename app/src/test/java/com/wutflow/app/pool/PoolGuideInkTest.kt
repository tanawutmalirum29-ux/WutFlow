package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.pow
import kotlin.math.roundToInt

class PoolGuideInkTest {
    private val table=Bounds(0,0,800,400)
    private val inks=(0..8).map { GuideInk.colour(it,0) }+
        listOf(GuideInk.OBSERVED,GuideInk.PREDICTED,GuideInk.SECONDARY)

    private fun composite(background:Int,ink:Int):Int {
        var pixel=0xff000000.toInt()
        for (shift in 0..16 step 8) {
            val base=background shr shift and 255
            val delta=(ink shr shift and 255)-base
            pixel=pixel or ((base+delta*GuideInk.OPACITY).roundToInt() shl shift)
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
        assertTrue(GuideInk.OPACITY<.8f)
        for (ink in inks) {
            val edge=GuideInk.outline(ink)
            val a=luminance(ink)+.05
            val b=luminance(composite(ink,edge))+.05
            assertTrue("ink ${ink.toUInt().toString(16)}",maxOf(a,b)/minOf(a,b)>=3.0)
            assertNotEquals(-1,edge)
        }
    }

    @Test fun cleansBothStrokeLayersButPreservesDiskFacesAndRestoresTheCapture() {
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
            val edge=composite(bg,GuideInk.outline(ink))
            pixels.rgb[center]=composite(bg,ink)
            val mix=((ink and 0xfefefe) ushr 1)+((GuideInk.outline(ink) and 0xfefefe) ushr 1)
            pixels.rgb[center+2*800]=composite(bg,mix)
            pixels.rgb[center+3*800]=edge
            pixels.rgb[center+100+3*800]=edge // inside the clipped disk
            pixels.rgb[center+4]=-1 // real white guide
            if (number==2) pixels.rgb[center+8]=pixels.rgb[center] // blue patch without the outline
            val before=pixels.rgb.copyOf()
            mask.clean(pixels,listOf(drawing))
            assertEquals(bg,pixels.rgb[center])
            assertEquals(bg,pixels.rgb[center+2*800])
            assertEquals(bg,pixels.rgb[center+3*800])
            assertEquals(edge,pixels.rgb[center+100+3*800])
            assertEquals(-1,pixels.rgb[center+4])
            assertEquals(before[center+8],pixels.rgb[center+8])
            mask.restore(pixels)
            assertArrayEquals(before,pixels.rgb)
        }
    }
}
