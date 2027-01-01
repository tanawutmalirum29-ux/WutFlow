package com.wutflow.app.block.control

import com.wutflow.app.block.WbRect
import org.junit.Assert.*
import org.junit.Test

class WbAssistMotionWatchTest {
    private val board=WbRect(.1,.2,.9,.65)
    private val tray=WbRect(.1,.7,.9,.92)
    private val w=100;private val h=180
    private fun pixels()=IntArray(w*h){0xff304860.toInt()}
    @Test fun staticCompositedGhostCanStayVisibleAndIgnoresScoreAnimation(){
        val watch=WbAssistMotionWatch()
        watch.begin("current",1000,board,tray)
        assertTrue(watch.unchanged("current",1120,w,h,pixels()))
        val changed=pixels()
        for(y in 0..20)for(x in 10..80)changed[y*w+x]=0xffffffff.toInt()
        assertTrue(watch.unchanged("current",1500,w,h,changed))
        assertTrue(watch.canWatch("current",4000))
        assertFalse(watch.canWatch("current",4500))
        assertFalse(watch.unchanged("current",4500,w,h,changed))
    }
    @Test fun consumedTrayPieceWakesCleanCaptureRatherThanBecomingVisionInput(){
        val watch=WbAssistMotionWatch();watch.begin("current",1000,board,tray)
        val initial=pixels();for(y in 145..154)for(x in 18..28)initial[y*w+x]=0xffee9933.toInt()
        assertTrue(watch.unchanged("current",1120,w,h,initial))
        assertFalse(watch.unchanged("current",1360,w,h,pixels()))
        assertFalse(watch.canWatch("current",1400))
    }
    @Test fun changedBoardOrHintIdentityCannotReuseSentinel(){
        val watch=WbAssistMotionWatch();watch.begin("first",1000,board,tray)
        assertTrue(watch.unchanged("first",1100,w,h,pixels()))
        val change=pixels();for(y in 45..56)for(x in 35..46)change[y*w+x]=0xff70cc20.toInt()
        assertFalse(watch.unchanged("first",1340,w,h,change))
        watch.begin("second",1400,board,tray)
        assertFalse(watch.unchanged("first",1500,w,h,pixels()))
        assertFalse(watch.canWatch("second",1550))
    }
    @Test fun evenSmallGradualChangesAreComparedToFirstSample(){
        val watch=WbAssistMotionWatch();watch.begin("same",1000,board,tray)
        assertTrue(watch.unchanged("same",1120,w,h,pixels()))
        val mild=pixels();for(y in 140..159)for(x in 18..30)mild[y*w+x]=0xff404860.toInt()
        assertTrue(watch.unchanged("same",1360,w,h,mild))
        val larger=pixels();for(y in 140..159)for(x in 18..30)larger[y*w+x]=0xff524860.toInt()
        assertFalse(watch.unchanged("same",1600,w,h,larger))
    }
    @Test fun actualVideoGhostWithChangingHudAndThenManualDrag(){
        val root=System.getenv("WB_PRIVATE_FIXTURES")?:return
        val dir=java.io.File(root,"wb-review-2135/watch")
        org.junit.Assume.assumeTrue(java.io.File(dir,"129.0.png").isFile)
        fun rgb(name:String):IntArray{
            val src=javax.imageio.ImageIO.read(java.io.File(dir,name))
            val img=java.awt.image.BufferedImage(90,160,java.awt.image.BufferedImage.TYPE_INT_RGB)
            val g=img.createGraphics()
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
            g.drawImage(src,0,0,90,160,null);g.dispose()
            return img.getRGB(0,0,90,160,null,0,90)
        }
        val watch=WbAssistMotionWatch()
        watch.begin("clip",1000,WbRect(.055,.174,.946,.677),WbRect(.055,.685,.946,.93))
        assertTrue(watch.unchanged("clip",1080,90,160,rgb("129.0.png")))
        assertTrue(watch.unchanged("clip",1250,90,160,rgb("129.25.png")))
        assertTrue(watch.unchanged("clip",1500,90,160,rgb("129.5.png")))
        // Actual player changes tray/board while dragging next piece.
        assertFalse(watch.unchanged("clip",3250,90,160,rgb("131.25.png")))
    }
}
