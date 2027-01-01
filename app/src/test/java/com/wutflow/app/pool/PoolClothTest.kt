package com.wutflow.app.pool

import java.awt.BasicStroke
import java.awt.Color
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

/** Numerical fixtures only. Vary the felt, the surrounds and the capture
 * size independently. No control bar is required for a read-only preview. */
class PoolClothTest {
    private val green=listOf(0x005736,0x00b557,0x009a4d)
    private fun scene(colors:List<Int>,scale:Double,jpeg:Boolean,wells:Int=6,dim:Boolean=false,
                      paint:((Graphics2D)->Unit)?=null):Pixels {
        val w=(1024*scale).toInt()
        val h=(576*scale).toInt()
        val canvas=BufferedImage(w,h,BufferedImage.TYPE_INT_RGB)
        val g=canvas.createGraphics()
        g.scale(scale,scale)
        fun disk(x:Int,y:Int,r:Int,c:Int) {
            g.color=Color(c)
            g.fillOval(x-r,y-r,2*r+1,2*r+1)
        }
        g.color=Color(if (paint==null) 0x16243a else 0x121c20)
        g.fillRect(0,0,1024,576)
        g.color=Color(0xe6a125)
        g.fillRect(80,94,864,474)
        g.color=Color(colors[2])
        g.fillRect(106,120,812,422)
        g.paint=GradientPaint(0f,136f,Color(colors[0]),0f,331f,Color(colors[1]),true)
        g.fillRect(122,136,780,390)
        for (i in 0 until wells) {
            val x=listOf(114,512,910)[i%3]
            val dy=if (i%3==1) 15 else 8
            disk(x,if (i<3) 136-dy else 526+dy,if (i%3==1) 18 else 22,0x14090a)
        }
        for ((x,y,c) in listOf(Triple(195,210,0xfff2d8),Triple(585,210,0xf3a408),
                Triple(705,396,0x193db6),Triple(505,303,0x228333),Triple(473,365,0x090908))) {
            disk(x,y,13,0x15242a)
            disk(x,y,11,c)
        }
        for ((width,c) in listOf(5f to Color.BLACK,2f to if (dim) Color(0x9d9d9d) else Color.WHITE)) {
            g.color=c
            g.stroke=BasicStroke(width)
            g.drawLine(195,210,550,210)
            g.drawOval(550,199,22,22)
        }
        paint?.invoke(g)
        g.dispose()
        val frame=if (jpeg) {
            val bytes=ByteArrayOutputStream().also { ImageIO.write(canvas,"jpg",it) }
            ImageIO.read(bytes.toByteArray().inputStream())
        } else canvas
        return Pixels(w,h,frame.getRGB(0,0,w,h,null,0,w))
    }

    @Test fun aSolidBlueBlockerNeedsBothThePaintedFaceAndItsShadow() {
        val cloth=listOf(0x608ab5,0x638db8,0x121c20)
        for (scale in listOf(1.0,1.25)) for (jpeg in listOf(false,true)) {
            val image=scene(cloth,scale,jpeg) { g ->
                fun disk(x:Int,r:Int,colour:Int) {
                    g.color=Color(colour)
                    g.fillOval(x-r,272-r,2*r+1,2*r+1)
                }
                // All three blue centres have nearly the same hue as the cloth.
                disk(330,14,0x244060)
                disk(330,11,0x3065be)
                disk(430,11,0x3065be) // no shadow
                disk(530,14,0x244060)
                disk(530,11,0x608ab5) // hollow
            }
            val d=requireNotNull(PoolVision.detect(image,FrameAudit(),positionsOnly=true))
            fun near(x:Int)=d.balls.filter { (it.center-d.table.point(x*scale,272*scale)).length()<.04 }
            val msg="scale=$scale jpeg=$jpeg ${d.balls}"
            assertEquals(msg,1,near(330).size)
            val ball=near(330).single()
            assertNull(ball.number)
            assertEquals(2,ball.tint)
            assertEquals(.0295,ball.radius,1e-5)
            assertTrue(msg,(ball.center-d.table.point(330*scale,272*scale)).length()<.006)
            assertTrue(msg,near(430).isEmpty() && near(530).isEmpty())
        }
    }

    @Test fun matchingPaintNeedsASeparateFaceAndShadowOnRedAndGreenFelt() {
        for ((tint,felt,paint) in listOf(Triple(3,0xaf210d,0xfa2711),Triple(6,0x008342,0x08d264))) {
            for (scale in listOf(1.0,1.25)) for (jpeg in listOf(false,true)) {
                val image=scene(listOf(felt,felt,0x121c20),scale,jpeg) { g ->
                    fun disk(x:Int,r:Int,color:Int) {
                        g.color=Color(color)
                        g.fillOval(x-r,272-r,2*r+1,2*r+1)
                    }
                    disk(330,14,0x1e1514)
                    disk(330,11,paint)
                    disk(430,11,paint) // flat paint without shadow
                    disk(530,14,0x1e1514)
                    disk(530,11,felt) // hollow outline
                    disk(630,14,0x1e1514)
                    disk(630,11,felt)
                    disk(630,4,0xffffff) // small number-like speck
                }
                val d=requireNotNull(PoolVision.detect(image,FrameAudit(),positionsOnly=true))
                fun near(x:Int)=d.balls.filter { (it.center-d.table.point(x*scale,272*scale)).length()<.04 }
                val msg="tint=$tint scale=$scale jpeg=$jpeg ${d.balls}"
                assertNull("Felt alone cannot be the cue stick",d.ui.cueAngle)
                assertEquals(msg,1,near(330).size)
                val ball=near(330).single()
                assertNull(msg,ball.number)
                assertEquals(msg,tint,ball.tint)
                assertTrue(msg,(ball.center-d.table.point(330*scale,272*scale)).length()<.006)
                for (x in listOf(430,530,630)) assertTrue(msg,near(x).isEmpty())
            }
        }
    }

    @Test fun touchingTriangleDoesNotCollapseIntoItsCentralDistancePeak() {
        val group=listOf(Triple(747,331,0x141313),Triple(747,354,0xfbc20b),Triple(767,343,0xdc1130))
        for (scale in listOf(1.0,1.25)) for (jpeg in listOf(false,true)) {
            val image=scene(listOf(0x075681,0x8dd8ed,0x3baddd),scale,jpeg) { g ->
                for (r in listOf(13,11)) for ((x,y,color) in group) {
                    g.color=Color(if (r==13) 0x15242a else color)
                    g.fillOval(x-r,y-r,2*r+1,2*r+1)
                }
            }
            val d=requireNotNull(PoolVision.detect(image,FrameAudit(),positionsOnly=true))
            val msg="scale=$scale jpeg=$jpeg ${d.balls}"
            assertEquals(msg,8,d.balls.size)
            for ((x,y) in group) assertEquals(msg,1,d.balls.count {
                (it.center-d.table.point(x*scale,y*scale)).length()<.012
            })
        }
    }

    // Manually measured landmarks in the portrait screenshot. This tests
    // geometry after rotation, independently of pixel classification.
    @Test fun redTableLandmarksFitTheOpeningWithoutChangingPhysics() {
        val box=Bounds(123,136,905,527)
        fun point(x:Int,y:Int)=box.point(y-199.0,711.0-x)
        val wells=listOf(point(586,311),point(596,713),point(586,1116),
            point(172,311),point(162,713),point(172,1116))
        assertTrue(requireNotNull(PoolMouths.read(wells)).recessed)
        val rack=listOf(point(379,909),point(391,929),point(367,929),
            point(403,950),point(379,950),point(355,950),
            point(415,970),point(391,970),point(367,970),point(344,970),
            point(427,991),point(403,991),point(379,991),point(355,991),point(332,991))
        val balls=listOf(Reading(0,point(379,519),.0295,.90))+rack.map { Reading(null,it,.0295,.35) }
        val d=Detection(box,wells,balls,Indicators(),positionsOnly=true)
        assertEquals(1,requireNotNull(PoolOpening.read(d)).target)
        assertNull(PoolOpening.read(d.copy(balls=balls.dropLast(1))))
    }

    @Test fun onlyASmallOrnamentOnAContinuousShaftCanResolveAnExtraPeak() {
        for (shaft in listOf(false,true)) {
            val image=scene(green,1.0,false) { g ->
                for (i in 0..10) {
                    val x=290+50*i
                    g.color=Color(0x192028)
                    g.fillOval(x-13,457,27,27)
                    g.color=Color(0xe4a829)
                    g.fillOval(x-11,459,23,23)
                }
                g.color=Color(0x905b21)
                if (shaft) g.fillRect(192,228,7,256)
                g.fillOval(186,441,19,19)
            }
            val audit=FrameAudit()
            val d=PoolVision.detect(image,audit,positionsOnly=true)
            if (shaft) {
                assertEquals(16,requireNotNull(d).balls.size)
                assertTrue(d.balls.none { (it.center-d.table.point(195.0,450.0)).length()<.04 })
            } else {
                assertNull(d)
                assertEquals(FrameIssue.CLUTTER,audit.issue)
            }
        }
    }

    @Test fun longWhiteLineAlongTheCushionCannotMoveTheSeam() {
        val blue=listOf(0x075681,0x8dd8ed,0x3baddd)
        for (y in listOf(149,513)) for (jpeg in listOf(false,true)) {
            val image=scene(blue,1.0,jpeg) { g ->
                for ((width,color) in listOf(7f to Color.BLACK,3f to Color.WHITE)) {
                    g.stroke=BasicStroke(width)
                    g.color=color
                    g.drawLine(218,y,873,y)
                }
            }
            val d=requireNotNull(PoolVision.detect(image,FrameAudit(),positionsOnly=true))
            assertTrue(d.table.toString(),abs(d.table.t-136)<=2 && abs(d.table.b-526)<=2)
            assertEquals(6,d.pockets.size)
        }
    }

    @Test fun skinChangesKeepTheSameMeasuredGeometryAndPreview() {
        val scratch=PoolVision.Scratch()
        for (scale in listOf(1.0,1.25)) for (jpeg in listOf(false,true)) {
            for (colors in listOf(green,listOf(0x6c1421,0xc32137,0xb41f36),
                    listOf(0x4b1769,0x9730d4,0x8624c3),listOf(0x075681,0x8dd8ed,0x3baddd))) {
                val image=scene(colors,scale,jpeg)
                val audit=FrameAudit()
                val d=PoolVision.detect(image,audit,scratch)
                val msg="$colors $scale jpeg=$jpeg ${audit.issue} ${audit.box} $d"
                assertNotNull(msg,d)
                requireNotNull(d)
                assertTrue(msg,abs(d.table.w-780*scale)<5 && abs(d.table.h-390*scale)<5)
                assertTrue(msg,PoolMouths.read(d.pockets)?.recessed==true)
                assertEquals(msg,5,d.balls.size)
                assertTrue(msg,d.balls.any { (it.center-V(.982,.428)).length()<.014 })
                assertEquals(msg,1,d.balls.count { it.number==0 })
                assertNull(msg,d.ui.meter)
                val preview=PoolPreview(PoolCourse.baseline).update(d,50,null,null,image)
                assertNotNull(msg,preview?.board)
            }
        }
    }

    @Test fun aDimOutlinedLineWithoutThePowerBarIsPreviewOnly() {
        val image=scene(green,1.0,false,dim=true)
        val tracker=PoolTracker("test",PoolCourse.baseline)
        val gate=PowerGate(50)
        repeat(7) {
            val ms=100L+it*90
            tracker.feed(image,ms,ms)
            val d=requireNotNull(tracker.latest)
            assertEquals(0.0,Math.IEEEremainder(requireNotNull(d.ui.aimAngle),360.0),1.0)
            assertNotNull(tracker.preview(50)?.board)
            assertNull(gate.check(d,tracker.gauge,ms,ms,1024,576,1024,576,PowerHistory()))
        }
    }

    @Test fun matchingColorAndRatioCannotReplaceHiddenPockets() {
        val audit=FrameAudit()
        assertNull(PoolVision.detect(scene(green,1.0,false,3),audit))
        assertEquals(FrameIssue.POCKETS,audit.issue)
    }
}
