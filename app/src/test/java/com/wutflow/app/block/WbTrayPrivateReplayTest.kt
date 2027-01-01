package com.wutflow.app.block

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.roundToInt

/** Private real static samples only. Crop labels remove host browser chrome;
 * no crop coordinates are used by Android detection. */
class WbTrayPrivateReplayTest {
    private fun gray(img:BufferedImage):Triple<Int,Int,IntArray>{
        val factor=minOf(1.0,720.0/max(img.width,img.height))
        val w=(img.width*factor).roundToInt();val h=(img.height*factor).roundToInt()
        val resized=BufferedImage(w,h,BufferedImage.TYPE_INT_RGB)
        val g=resized.createGraphics();g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(img,0,0,w,h,null);g.dispose()
        val pixels=resized.getRGB(0,0,w,h,null,0,w)
        return Triple(w,h,IntArray(pixels.size){i->val p=pixels[i];((p shr 16 and 255)*77+(p shr 8 and 255)*150+(p and 255)*29) shr 8})
    }
    @Test fun actualFiveCompleteTraysAndPartialTrayAbstention(){
        val path=System.getenv("WB_PRIVATE_FIXTURES")
        assumeTrue("Owner private images only",!path.isNullOrBlank())
        val dir=File(path!!)
        val initial=listOf("game","game-1","game-2","game-3").map{File(dir,"$it-portrait.png")}
        for(file in initial){
            val (w,h,data)=gray(ImageIO.read(file))
            val b=requireNotNull(WbGridProposal.find(w,h,data)){file.name}.relative
            val c=requireNotNull(WbTrayProposal.find(w,h,data,b)){file.name}
            assertEquals(3,c.slots.size);assertTrue(c.pieces.indices.all{c.slots[it].contains(c.pieces[it])})
        }
        val full=File(dir,"new/IMG_4554.jpeg");val partial=File(dir,"new/IMG_4556.jpeg")
        assumeTrue("Latest owner screenshots available privately",full.isFile&&partial.isFile)
        // Manual viewport annotation solely for extracting Android game pixels.
        fun crop(file:File)=ImageIO.read(file).getSubimage(160,238,695,1236)
        val (w,h,first)=gray(crop(full))
        val b=requireNotNull(WbGridProposal.find(w,h,first)).relative
        val c=requireNotNull(WbTrayProposal.find(w,h,first,b)){"new full tray"}
        assertEquals(3,c.slots.size)
        // The later screenshot has WB's modal obscuring the board. It cannot
        // establish a board. Reuse only the known board boundary to check that
        // the visible two-piece tray ROI does not invent a third slot candidate.
        val (pw,ph,after)=gray(crop(partial))
        assertEquals(w,pw);assertEquals(h,ph)
        assertNull(WbTrayProposal.find(pw,ph,after,b))
    }
}
