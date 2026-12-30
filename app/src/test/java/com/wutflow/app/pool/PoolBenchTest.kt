package com.wutflow.app.pool

import java.awt.BasicStroke
import java.awt.Color
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

/** Independent labelled fixtures. No PracticeTable rendering, training seeds, screenshots or game art. */
class PoolBenchTest {
    private val layout=listOf(
        V(.45,.53),V(1.66,.53),V(1.44,.038),V(1.67,.35),V(1.36,.95),V(1.40,.77),
        V(1.598,.535),V(.99,.43),V(1.54,.49),V(1.62,.81),V(1.85,.88),V(1.47,.75),
        V(1.84,.39),V(1.69,.27),V(1.13,.63),V(1.63,.68))
    private val colors=listOf(0xfaf6df,0xffbf16,0x2059ad,0xeb2022,0x5a2c80,
        0xf77817,0x228934,0x752b1c,0x101015)
    private fun image(h:Int,angle:Int,jpeg:Boolean,stretch:Double=1.0): Pixels {
        val w=(h*2*stretch).roundToInt()
        val img=BufferedImage(w+h*2/3,h*3/2,BufferedImage.TYPE_INT_RGB)
        val g=img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON)
        g.color=Color(0x132438)
        g.fillRect(0,0,img.width,img.height)
        g.translate(h/3,h/3)
        fun box(pad:Int,c:Int) {
            g.color=Color(c)
            g.fillRect(-pad,-pad,w+2*pad,h+2*pad)
        }
        box(h/9,0x8b2f14)
        box(h/25,0x39b5e3)
        g.paint=GradientPaint(0f,0f,Color(0x034775),0f,h*.52f,Color(0x83d6ee),true)
        g.fillRect(0,0,w,h)
        fun disk(x:Int,y:Int,r:Int,c:Int) {
            g.color=Color(c)
            g.fillOval(x-r,y-r,r*2+1,r*2+1)
        }
        for (x in listOf(-h/32,w/2,w+h/32)) for (y in listOf(-h/25,h+h/25)) {
            if (angle==139 || angle==128) disk(x+h/12,y+h/16,h/44,0x080705)
            disk(x,y,h/18,0x290801)
            disk(x,y,h/24,0x070506)
        }
        val r=(h*.03).roundToInt()
        for ((i,p) in layout.withIndex()) {
            val x=(p.x*w/2).roundToInt()
            val y=(p.y*h).roundToInt()
            disk(x+1,y+1,r+1,0x143444)
            disk(x,y,r,colors[if (i>8) i-8 else i])
            if (i>8) disk(x+r/3,y-r/5,(r*.68).roundToInt(),0xfdfbfa)
            else if (i>0) disk(x-r/3,y,(r*.34).roundToInt(),0xfefdfb)
        }
        val x=(layout[0].x*w/2).roundToInt()
        val y=(layout[0].y*h).roundToInt()
        g.translate(x,y)
        g.rotate(Math.toRadians(angle.toDouble()))
        g.color=Color(0xe7af62)
        g.stroke=BasicStroke(max(2f,h*.011f))
        g.drawLine(-2*r,0,-h/3,0)
        g.stroke=BasicStroke(max(1f,h*.006f))
        g.color=Color.WHITE
        g.drawLine(0,0,h/4,0)
        g.dispose()
        val src=if (!jpeg) img else {
            val bytes=ByteArrayOutputStream().also { ImageIO.write(img,"jpg",it) }
            ImageIO.read(bytes.toByteArray().inputStream())
        }
        return Pixels(src.width,src.height,src.getRGB(0,0,src.width,src.height,null,0,src.width))
    }

    @Test fun regressionSet() {
        org.junit.Assume.assumeTrue("Synthetic image benchmark is opt-in",System.getenv("WUTFLOW_RUN_SYNTHETIC_IMAGES")=="1")
        measure(false)
    }
    @Test fun heldOut() {
        org.junit.Assume.assumeTrue("Synthetic image benchmark is opt-in",System.getenv("WUTFLOW_RUN_SYNTHETIC_IMAGES")=="1")
        measure(true)
    }
    private fun measure(heldOut:Boolean) {
        var count=0
        var hits=0
        var extras=0
        var holes=0
        var accurate=0
        var angles=0
        var goodBounds=0
        var confidence=0.0
        val heights=if (heldOut) listOf(228,314,407,518) else listOf(216,300,376,488)
        val anglesToTest=if (heldOut) listOf(27,79,128,217,321) else listOf(17,68,139,227,313)
        for (h in heights) for (angle in anglesToTest) for (jpeg in listOf(false,true)) {
            val stretch=when(angle) { 68 -> .955; 227 -> 1.05; 79 -> .965; 217 -> 1.04; else -> 1.0 }
            val scene=image(h,angle,jpeg,stretch)
            if (heldOut) {
                for (y in 0 until scene.h/2) for (x in 0 until scene.w) {
                    val a=y*scene.w+x
                    val b=(scene.h-1-y)*scene.w+x
                    val tmp=scene.rgb[a]; scene.rgb[a]=scene.rgb[b]; scene.rgb[b]=tmp
                }
            }
            val d=PoolVision.detect(scene)
            val found=d?.balls.orEmpty().toMutableList()
            val start=hits
            for ((id,point) in layout.withIndex()) {
                val v=if (heldOut) V(point.x,1.0-point.y) else point
                val b=found.minByOrNull { (it.center-v).length() } ?: continue
                if ((b.center-v).length()>.018) continue
                hits++
                if (b.number==id) accurate++
                found.remove(b)
            }
            extras+=found.size
            count++
            holes+=d?.pockets?.size ?: 0
            confidence+=d?.confidence ?: 0.0
            val target=if (heldOut) 360-angle else angle
            if (d?.ui?.cueAngle?.let { abs((it-target+540)%360-180)<4 }==true) angles++
            if (d!=null && abs(d.table.h-h)<=4 && abs(d.table.w-h*2*stretch)<=4 &&
                abs(d.table.l-h/3)<=3 && abs(d.table.t-(if (heldOut) scene.h-h-h/3 else h/3))<=3) goodBounds++
            println("WP frame h=$h a=$angle jpeg=$jpeg centers=${hits-start} holes=${d?.pockets?.size} extra=${found.size} score=${d?.confidence} box=${d?.table}")
        }
        println("WP bench heldOut=$heldOut frames=$count centers=$hits/${count*16} extra=$extras ID=$accurate holes=$holes/${count*6} cue=$angles bounds=$goodBounds confidence=${confidence/count}")
        assertEquals(40,count)
        assertTrue(hits>=600 && extras<15)
        assertTrue(accurate>=500 && holes>=230 && goodBounds>=38)
        assertTrue(angles>=24)
    }
}
