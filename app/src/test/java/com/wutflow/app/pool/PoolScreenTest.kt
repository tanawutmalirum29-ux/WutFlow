package com.wutflow.app.pool

import java.awt.BasicStroke
import java.awt.Color
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** Analytic fixture, with no game assets or user screenshots. These tests
 * exercise the detector on gradients, low contrast, margins and compression. */
class PoolScreenTest {
    @Test fun ambiguousRimDoesNotAssignByColourAlone() {
        assertEquals(6,PoolColour.solid(42,142,60,.08))
        assertNull(PoolColour.solid(42,142,60,.12))
        assertNull(PoolColour.solid(115,115,115,.04))
    }

    @Test fun staticHandNeedsExposedIvoryAnOuterGloveAndADarkRim() {
        val b=Bounds(80,80,880,480)
        val f=Pixels(960,540,IntArray(960*540) { 0x2889b2 })
        val cue=Reading(null,V(.5,.5),.03,.35)
        fun patch(x:Int,y:Int,w:Int,h:Int,c:Int) {
            for (row in y until y+h) f.rgb.fill(c,row*f.w+x,row*f.w+x+w)
        }
        patch(290,285,10,11,0xe1e7ee)
        assertFalse(PoolVision.handOnCue(f,b,cue))
        patch(270,275,7,11,0xf5e3bf)
        assertFalse(PoolVision.handOnCue(f,b,cue))
        patch(268,275,1,11,0x353c41)
        assertTrue(PoolVision.handOnCue(f,b,cue))
        // Horizontal white shaft obscures the first crescent after a foul.
        patch(270,275,8,11,0x222222)
        patch(271,271,7,5,0xf5e3bf)
        assertTrue(PoolVision.handOnCue(f,b,cue))
        val ui=Indicators(359.0,.5,V(1.0,.51),meter=Bounds(10,100,17,400))
        assertTrue(PoolVision.handAim(ui))
        assertFalse(PoolVision.handAim(ui.copy(placing=true)))
        assertFalse(PoolVision.handAim(ui.copy(aimAngle=4.0)))
        assertFalse(PoolVision.handAim(ui.copy(contact=null)))
        assertFalse(PoolVision.handAim(ui.copy(cueAngle=null)))
        assertFalse(PoolVision.handAim(ui.copy(meter=null)))
        patch(290,285,10,11,0x2889b2)
        assertFalse(PoolVision.handOnCue(f,b,cue))
    }

    @Test fun animatedDialogIsNotAGreenBall() {
        val w=800
        val h=450
        for (span in listOf(10,40,100)) {
            val image=Pixels(w,h,IntArray(w*h) { 0x409ac9 })
            val y=h/2
            fun fill(l:Int,t:Int,r:Int,b:Int,c:Int) {
                for (j in t..b) image.rgb.fill(c,j*w+l,j*w+r)
            }
            fill(400-2*span,y-span*3/2,400+2*span,y+span/2,0x152731)
            fill(400+span/4,y-span/4,400+span*7/4,y+span/4,0x10e008)
            val one=FrameAudit()
            PoolVision.detect(image,one)
            assertFalse(one.issue==FrameIssue.OVERLAY)
            fill(400-span*7/4,y-span/4,400-span/4,y+span/4,0xe27610)
            val both=FrameAudit()
            assertNull(PoolVision.detect(image,both))
            assertEquals(FrameIssue.OVERLAY,both.issue)
        }
    }

    private fun scene(jpeg: Boolean): Pixels {
        val image=BufferedImage(960,640,BufferedImage.TYPE_INT_RGB)
        val g=image.createGraphics()
        fun disk(x: Int,y: Int,r: Int,rgb: Int) {
            g.color=Color(rgb)
            g.fillOval(x-r,y-r,2*r+1,2*r+1)
        }
        g.color=Color(0x243445)
        g.fillRect(0,0,960,640)
        g.color=Color(0x9a4920)
        g.fillRect(122,182,716,396)
        g.color=Color(0x3baddd)
        g.fillRect(147,207,666,346)
        g.paint=GradientPaint(0f,220f,Color(0x075681),0f,380f,Color(0x8dd8ed),true)
        g.fillRect(160,220,640,320)
        for (x in listOf(151,480,809)) for (y in listOf(210,550)) disk(x,y,17,0x050302)
        disk(480,380,10,0xfaf5d9)
        disk(661,380,10,0x090909)
        disk(663,382,4,0xffffff)
        disk(305,450,10,0xf67912)
        disk(305,450,5,0xffffff)
        disk(258,314,10,0x1444aa)
        disk(261,309,6,0xffffff)
        g.stroke=BasicStroke(4f)
        g.color=Color(0xe1ad69)
        g.drawLine(493,367,600,260)
        for ((width,c) in listOf(5f to Color.BLACK,2f to Color.WHITE)) {
            g.color=c
            g.stroke=BasicStroke(width)
            g.drawLine(480,380,360,500)
            g.drawOval(350,490,20,20)
        }
        disk(861,135,20,0xfffef3)
        disk(865,135,4,0xe62619)
        disk(865,135,2,0xfffef3)
        disk(642,145,10,0xe62619)
        g.color=Color.WHITE
        g.fillRect(85,264,6,5)
        g.color=Color(0xd7934e)
        g.fillRect(85,276,6,210)
        g.dispose()
        val pixels=if (jpeg) {
            val bytes=ByteArrayOutputStream().also { ImageIO.write(image,"jpg",it) }.toByteArray()
            ImageIO.read(bytes.inputStream())
        } else image
        return Pixels(960,640,pixels.getRGB(0,0,960,640,null,0,960))
    }

    @Test fun gradientSeamsIndicatorsAndCompression() {
        for (jpeg in listOf(false,true)) {
            val d=requireNotNull(PoolVision.detect(scene(jpeg)))
            val message="jpeg=$jpeg $d"
            assertTrue(message,abs(d.table.h-320)<5 && abs(d.table.w-640)<5)
            assertEquals(message,6,d.pockets.size)
            assertEquals(message,setOf(0,5,8,10),d.known.map { it.id }.toSet())
            assertEquals(message,135.0,d.ui.cueAngle ?: -1.0,3.0)
            assertEquals(message,135.0,d.ui.aimAngle ?: -1.0,2.0)
            assertTrue(message,d.ui.contact?.let { (it-V(.625,.875)).length()<.03 }==true)
            assertEquals(message,.2,d.ui.spin?.x ?: -1.0,.1)
            assertNotNull(message,d.ui.meter)
            assertNull(message,d.ui.power)
        }
    }

    /** Optional local calibration. Do not commit screen files to the repository. */
    @Test fun localCameraSamples() {
        val folder=System.getenv("WP_FRAMES") ?: return
        val output=java.io.File("build/reports/wp/samples.json").apply { requireNotNull(parentFile).mkdirs() }
        val readings=org.json.JSONArray()
        for (file in java.io.File(folder).listFiles().orEmpty().sortedBy { it.name }) {
            if (file.extension.lowercase() !in setOf("png","jpg","jpeg")) continue
            val img=ImageIO.read(file) ?: continue
            val w=img.width
            val h=img.height
            val d=PoolVision.detect(Pixels(w,h,img.getRGB(0,0,w,h,null,0,w)))
            readings.put(d?.let { PoolData.detection(it,w,h) } ?: org.json.JSONObject.NULL)
        }
        output.writeText(readings.toString())
    }

    @Test fun positionalPaletteNeverAssignsAnObjectNumber() {
        for (jpeg in listOf(false,true)) {
            val d=requireNotNull(PoolVision.detect(scene(jpeg),FrameAudit(),positionsOnly=true))
            assertEquals(listOf(0),d.known.map { it.id })
            assertEquals(setOf(0,2,5,8),d.balls.map { it.displayNumber }.toSet())
            assertFalse(d.ready)
            val wire=PoolData.detection(d,960,640).getJSONArray("balls")
            for (i in 0 until wire.length()) assertTrue(wire.getJSONArray(i).getInt(0)<=0)
        }
    }

    @Test fun liveColourKeepsTwoSameHueDisksSeparateWithoutReadingPatterns() {
        for (colour in 1..7) {
            val input=listOf(Ball(0,V(.3,.5)),Ball(colour,V(.8,.5)),Ball(colour+8,V(1.35,.5)))
            val pixels=PracticeTable.render(input,432)
            val live=requireNotNull(PoolVision.detect(pixels,FrameAudit(),positionsOnly=true))
            assertEquals(listOf(0),live.known.map { it.id })
            val objects=live.balls.filter { it.number==null }
            assertEquals(listOf(colour,colour),objects.map { it.tint })
            assertTrue((objects.first().center-objects.last().center).length()>.5)
            val lab=requireNotNull(PoolVision.detect(pixels))
            assertEquals(setOf(0,colour,colour+8),lab.known.map { it.id }.toSet())
        }
    }

    @Test fun ambiguousBallsStayUnknown() {
        val f=PracticeTable.render(listOf(Ball(3,V(.45,.5)),Ball(3,V(.8,.5))))
        val d=requireNotNull(PoolVision.detect(f))
        assertFalse(d.ready)
        assertEquals(2,d.balls.size)
        assertTrue(d.balls.all { it.number==null })
        val tracker=PoolTracker("0.13.0",PoolCourse.baseline)
        repeat(5) { assertNull(tracker.feed(f,100L*it,2000L+it*100)) }
        assertFalse(tracker.moving)
        assertTrue(tracker.confirmed?.known?.isEmpty()==true)
    }
}
