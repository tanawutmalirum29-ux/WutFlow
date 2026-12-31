package com.wutflow.app.block

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Four owner-captured static scenes and their derived orientation copies.
 * Private raw images are never committed or used by public CI. */
class WbGridPrivateReplayTest {
    @Test fun actualStaticBoardProposals(){
        val path=System.getenv("WB_PRIVATE_FIXTURES")
        assumeTrue("Set WB_PRIVATE_FIXTURES to the private, cropped game screenshots",!path.isNullOrBlank())
        for(stem in listOf("game","game-1","game-2","game-3")){
            for(orientation in listOf("portrait","landscape")){
                val img=ImageIO.read(File(path,"$stem-$orientation.png"))
                val factor=minOf(1.0,720.0/max(img.width,img.height))
                val w=(img.width*factor).roundToInt();val h=(img.height*factor).roundToInt()
                val resized=BufferedImage(w,h,BufferedImage.TYPE_INT_RGB)
                val g=resized.createGraphics()
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                g.drawImage(img,0,0,w,h,null);g.dispose()
                val pixels=resized.getRGB(0,0,w,h,null,0,w)
                val gray=IntArray(pixels.size){i->val p=pixels[i];((p shr 16 and 255)*77+(p shr 8 and 255)*150+(p and 255)*29) shr 8}
                // Approximate same-game manual board boundary, from actual game-only crop.
                // These are labels for evaluation only; no coordinates enter the detector.
                val expected=if(orientation=="portrait") WbRect(38.0/768,237.0/1365,730.0/768,928.0/1365)
                    else WbRect(237.0/1365,38.0/768,928.0/1365,730.0/768)
                val r=requireNotNull(WbGridProposal.find(w,h,gray)){"$stem $orientation abstained"}.relative
                val intersection=max(0.0,min(r.right,expected.right)-max(r.left,expected.left))*
                    max(0.0,min(r.bottom,expected.bottom)-max(r.top,expected.top))
                val iou=intersection/(r.width*r.height+expected.width*expected.height-intersection)
                assertTrue("$stem $orientation IoU=$iou",iou>=.95)
            }
        }
    }
}
