package com.wutflow.app.block.control

import com.wutflow.app.block.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.roundToInt

/** Owner's private actual screenshots; omitted from repository/CI. This
 * checks only the still-visible tray of the later modal image, NOT a board
 * transition or actual autoplay. Crop bounds label host viewport in test
 * fixtures only; runtime uses measured ROI. */
class WbPartialPrivateReplayTest {
    @Test fun actualRemainingTwoAndConsumedThird(){
        val path=System.getenv("WB_PRIVATE_FIXTURES")
        assumeTrue("Owner private images only",!path.isNullOrBlank())
        val a=File(path!!,"new/IMG_4554.jpeg");val b=File(path,"new/IMG_4556.jpeg")
        assumeTrue(a.isFile && b.isFile)
        fun read(file:File):Triple<Int,Int,IntArray>{
            val img=ImageIO.read(file).getSubimage(160,238,695,1236)
            val factor=minOf(1.0,720.0/max(img.width,img.height))
            val w=(img.width*factor).roundToInt();val h=(img.height*factor).roundToInt()
            val resize=BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);val g=resize.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(img,0,0,w,h,null);g.dispose()
            val p=resize.getRGB(0,0,w,h,null,0,w)
            for(i in p.indices){val v=p[i];p[i]=((v shr 16 and 255)*77+(v shr 8 and 255)*150+(v and 255)*29) shr 8}
            return Triple(w,h,p)
        }
        val (w,h,before)=read(a);val (w2,h2,after)=read(b)
        assertEquals(w,w2);assertEquals(h,h2)
        val board=requireNotNull(WbGridProposal.find(w,h,before)).relative
        val tray=requireNotNull(WbTrayProposal.find(w,h,before,board))
        val full=requireNotNull(WbShapeVision.find(w,h,before,board,tray))
        val shapes=full.pieces.map{WbObservedSlot.Piece(it.shape.serial,it.relative)}
        assertEquals(listOf("1/1","111/111","01/01/11"),shapes.map{it.mask})
        val tracker=WbPartialTrayTracker()
        assertTrue(tracker.reference(w,h,before,"private-fixture",tray.slots,shapes))
        assertEquals(shapes,tracker.read(w,h,before,"private-fixture"))
        val partial=tracker.read(w,h,after,"private-fixture")
        assertEquals(shapes[0],partial[0]);assertEquals(shapes[1],partial[1]);assertEquals(WbObservedSlot.Empty,partial[2])
    }
}
