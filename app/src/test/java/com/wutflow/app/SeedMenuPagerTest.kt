package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

/** Drawn fixtures are not screenshots or training evidence. */
internal object SeedPageFixture {
    fun draw(f:HarvestFrame,left:Int,top:Int,size:Int,page:Int=2,reverse:Boolean=false,missingDots:Boolean=false) {
        fun set(x:Int,y:Int,c:Int){if(x in 0 until f.w && y in 0 until f.h) f.rgb[y*f.w+x]=c}
        val gap=(size*3.55).roundToInt()
        fun button(cx:Int,back:Boolean) {
            for(y in top..top+(size*.84).roundToInt())for(x in cx-size/2..cx+size/2) {
                val dx=(x-cx)/(size*.50);val dy=(y-top-size*.42)/(size*.42)
                if(dx*dx+dy*dy<=1.1)set(x,y,0xffab10)
            }
            // Rasterize the double-chevron glyph as a compact 14-column
            // white stencil. The fixture is independently drawn, not a photo.
            val glyph=if(back)listOf("00011000110000","00111001100000","00110011100000",
                "01110011100000","00110001100000","00011001110000") else
                listOf("00011001110010","10001100110010","00001110011000",
                    "00001110111000","00001100111000","00011001110000")
            val bw=size+1
            for(j in glyph.indices)for(i in 1..12){
                val x=(cx-size/2+bw*(i+.5)/14).roundToInt()
                val y=(top+bw*(-.16+(j+1.5)/12*.98)).roundToInt()
                if(glyph[j][i]=='1')for(dy in -1..1)for(dx in -1..1)set(x+dx,y+dy,0xfffff2)
            }
        }
        button(left,!reverse);button(left+gap,reverse)
        if(missingDots)return
        val cy=top+(size*.30).roundToInt()
        for(i in 0..3) {
            val cx=left+(size*(.92+i*.53)).roundToInt()
            val radius=size*.20
            for(y in (cy-radius-2).roundToInt()..(cy+radius+2).roundToInt())
                for(x in (cx-radius-2).roundToInt()..(cx+radius+2).roundToInt()) {
                    val d=hypot((x-cx).toDouble(),(y-cy).toDouble())
                    if(d in radius-1.7..radius+1.7 || i==page-1 && d<=radius)set(x,y,0xfffff2)
                }
        }
    }
}
class SeedMenuPagerTest {
    private fun frame()=HarvestFrame(640,360,IntArray(640*360){0x6CAA39})
    @Test fun compressedOutlineNeedsAllFourEdgesAndRejectsGreenOrOneLine(){
        val f=frame()
        val p=OverlayPoint(360,200);val w=74;val h=40
        for(dx in -w/2..w/2)for(dy in -h/2..h/2){
            val d=abs(dx)/(w/2.0)+abs(dy)/(h/2.0)
            if(d in .94..1.06)f.rgb[(p.y+dy)*f.w+p.x+dx]=0xdcd9d6
        }
        assertFalse(PlantVision.selected(f,p,w,h))
        assertTrue(SeedMenuPager.compressedOutline(f,p,w,h))
        assertFalse(SeedMenuPager.compressedOutline(frame(),p,w,h))
        for(y in p.y..p.y+h/2)for(x in p.x..p.x+w/2) f.rgb[y*f.w+x]=0x6caa39
        assertFalse(SeedMenuPager.compressedOutline(f,p,w,h))
    }
    @Test fun pairedPageControlsRequireOpposedArrowsAndOneActiveDot(){
        val f=frame();SeedPageFixture.draw(f,100,205,42,page=2)
        val p=SeedMenuPager.controls(f,OverlayPoint(285,180),52,null)
        assertNotNull(p);assertEquals(2,p!!.page)
        assertTrue(SeedMenuPager.panelVisible(f))
        assertNull(p.anchor) // controls alone cannot identify a tile
        // Native controls remain the same size while the farm zoom changes.
        assertEquals(2,SeedMenuPager.controls(f,OverlayPoint(285,180),26,null)?.page)
        assertEquals(2,SeedMenuPager.controls(f,OverlayPoint(285,180),82,null)?.page)
        assertTrue(abs(p.back.x-100)<5)
        val noDots=frame();SeedPageFixture.draw(noDots,100,205,42,missingDots=true)
        assertNull(SeedMenuPager.controls(noDots,OverlayPoint(285,180),52,null))
        val reversed=frame();SeedPageFixture.draw(reversed,100,205,42,reverse=true)
        assertNull(SeedMenuPager.controls(reversed,OverlayPoint(285,180),52,null))
        assertFalse(SeedMenuPager.panelVisible(noDots))
        assertFalse(SeedMenuPager.panelVisible(reversed))
        assertFalse(SeedMenuPager.panelVisible(frame()))
        assertNull(SeedMenuPager.controls(f,OverlayPoint(285,180),52,ScanBox(0,180,180,100)))
        assertNull(SeedMenuPager.controls(frame(),OverlayPoint(285,180),52,null))
    }
}
