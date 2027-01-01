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

/** Static owner image replay, not a live Redfinger acceptance or verified registry. */
class WbShapePrivateReplayTest {
    private val expected=linkedMapOf(
        "game" to listOf("1/1/1/1","111/001/001","11/10"),
        "game-1" to listOf("1/1","1/1/1","01/11/10"),
        "game-2" to listOf("11","11","1111"),
        "game-3" to listOf("1/1","111/111","01/01/11"))
    private val expectedBoards=linkedMapOf(
        "game" to "00000000/00000000/00000000/00000000/00000000/00000000/00000000/00000000",
        "game-1" to "11000111/10000001/00000001/00000000/10000000/10000000/10000000/10000000",
        "game-2" to "11100111/11100001/11000001/00000000/00000000/00000000/00000000/00000000",
        "game-3" to "00000000/00000000/11110001/00000000/00000000/00000000/00000000/00000000")
    private fun bits(mask:String)=mask.replace("/","").foldIndexed(0L){i,value,c->if(c=='1')value or (1L shl i)else value}
    private fun gray(img:BufferedImage):Triple<Int,Int,IntArray>{
        val factor=minOf(1.0,720.0/max(img.width,img.height))
        val w=(img.width*factor).roundToInt();val h=(img.height*factor).roundToInt()
        val resized=BufferedImage(w,h,BufferedImage.TYPE_INT_RGB)
        val g=resized.createGraphics();g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(img,0,0,w,h,null);g.dispose()
        val pixels=resized.getRGB(0,0,w,h,null,0,w)
        return Triple(w,h,IntArray(pixels.size){i->val p=pixels[i];((p shr 16 and 255)*77+(p shr 8 and 255)*150+(p and 255)*29) shr 8})
    }
    private fun detect(img:BufferedImage):WbFullTray? {
        val (w,h,p)=gray(img)
        val b=WbGridProposal.find(w,h,p)?.relative?:return null
        val t=WbTrayProposal.find(w,h,p,b)?:return null
        return WbShapeVision.find(w,h,p,b,t)
    }
    @Test fun actualFourCompleteTraysAndRotatedDuplicates(){
        val path=System.getenv("WB_PRIVATE_FIXTURES")
        assumeTrue("Owner private images only",!path.isNullOrBlank())
        val dir=File(path!!)
        for((name,masks) in expected){
            for(orientation in listOf("portrait","landscape")){
                val file=File(dir,"$name-$orientation.png")
                val result=detect(ImageIO.read(file))
                assertNotNull(file.name,result)
                assertEquals(file.name,masks,result!!.pieces.map{it.shape.serial})
                val (w,h,p)=gray(ImageIO.read(file))
                val b=requireNotNull(WbGridProposal.find(w,h,p)).relative
                val t=requireNotNull(WbTrayProposal.find(w,h,p,b))
                assertEquals(file.name,bits(expectedBoards.getValue(name)),WbBoardOccupancy.upright(w,h,p,b,t.rotationToUpright))
            }
        }
    }
    @Test fun latestRedfingerStaticSnapshotAndPartialAbstention(){
        val path=System.getenv("WB_PRIVATE_FIXTURES")
        assumeTrue("Owner private images only",!path.isNullOrBlank())
        val dir=File(path!!)
        val full=File(dir,"new/IMG_4554.jpeg");val partial=File(dir,"new/IMG_4556.jpeg")
        assumeTrue(full.isFile&&partial.isFile)
        fun crop(file:File)=ImageIO.read(file).getSubimage(160,238,695,1236)
        val result=detect(crop(full))
        assertNotNull("latest screenshot",result)
        assertEquals(expected.getValue("game-3"),result!!.pieces.map{it.shape.serial})
        val (w,h,p)=gray(crop(full));val b=requireNotNull(WbGridProposal.find(w,h,p)).relative
        // Board modal means only the known board boundary is available.
        val (pw,ph,after)=gray(crop(partial))
        assertNull(WbTrayProposal.find(pw,ph,after,b))
    }
    @Test fun latestActualTrayCanBeReadWithPreviouslyMeasuredBoard(){
        val path=System.getenv("WB_PRIVATE_FIXTURES")
        assumeTrue("Owner private images only",!path.isNullOrBlank())
        val dir=File(path!!)
        val full=File(dir,"new/IMG_4554.jpeg");val latest=File(dir,"new/IMG_4562.jpeg")
        assumeTrue(full.isFile&&latest.isFile)
        fun crop(file:File)=ImageIO.read(file).getSubimage(160,238,695,1236)
        val (w,h,p)=gray(crop(full));val board=requireNotNull(WbGridProposal.find(w,h,p)).relative
        val (lw,lh,lp)=gray(crop(latest))
        val tray=requireNotNull(WbTrayProposal.find(lw,lh,lp,board)){"visible tray geometry"}
        val observed=requireNotNull(WbShapeVision.find(lw,lh,lp,board,tray)){"visible tray masks"}
        assertEquals(listOf("1111","11/10/10","11/11/11"),observed.pieces.map{it.shape.serial})
        // Previous board geometry is not board state; overlay still obscures it.
    }
    @Test fun actualRecordingFramesReadFullAndPartialTraysIndependently(){
        val path=System.getenv("WB_PRIVATE_FIXTURES")
        assumeTrue("Owner private images only",!path.isNullOrBlank())
        val dir=File(path!!,"live-1124/frames")
        val short=File(dir,"short-1.55.png")
        assumeTrue(short.isFile)
        fun rgb(f:File):Triple<Int,Int,IntArray>{
            val source=ImageIO.read(f);val factor=minOf(1.0,720.0/max(source.width,source.height))
            val w=(source.width*factor).roundToInt();val h=(source.height*factor).roundToInt()
            val resized=BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);val g=resized.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(source,0,0,w,h,null);g.dispose()
            return Triple(w,h,resized.getRGB(0,0,w,h,null,0,w))
        }
        val (w,h,p)=gray(ImageIO.read(short))
        val board=requireNotNull(WbGridProposal.find(w,h,p)).relative
        fun masks(name:String):Map<Int,String>{
            val (rw,rh,raw)=rgb(File(dir,name))
            return WbPieceDiscovery.find(rw,rh,raw,board).associate{it.slot to it.piece.shape.serial}
        }
        assertEquals(mapOf(0 to "1111",1 to "11/10/10",2 to "11/11/11"),masks("short-1.55.png"))
        assertEquals(mapOf(0 to "1111",1 to "11/10/10"),masks("long-1.408.png"))
        assertEquals(mapOf(0 to "1/1/1/1",1 to "1/1/1/1/1",2 to "1/1/1/1"),masks("long-31.275.png"))
        assertEquals(mapOf(0 to "1/1/1/1"),masks("long-33.802.png"))
        assertTrue(masks("long-5.318.png").isEmpty())
    }
    @Test fun actualDiagonalPiecesRemainSingleOrientedMasks(){
        val path=System.getenv("WB_PRIVATE_FIXTURES")
        assumeTrue("Owner private recording frames only",!path.isNullOrBlank())
        val dir=File(path!!,"live-1657/frames")
        val anchor=File(dir,"0001.jpg");assumeTrue(anchor.isFile)
        val (w,h,p)=gray(ImageIO.read(anchor))
        val board=requireNotNull(WbGridProposal.find(w,h,p)).relative
        fun masks(name:String):Map<Int,String>{
            val source=ImageIO.read(File(dir,name));val factor=minOf(1.0,720.0/max(source.width,source.height))
            val rw=(source.width*factor).roundToInt();val rh=(source.height*factor).roundToInt()
            val resized=BufferedImage(rw,rh,BufferedImage.TYPE_INT_RGB);val g=resized.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(source,0,0,rw,rh,null);g.dispose()
            return WbPieceDiscovery.find(rw,rh,resized.getRGB(0,0,rw,rh,null,0,rw),board).associate{it.slot to it.piece.shape.serial}
        }
        for((frame,slot,expected) in listOf(Triple("0002.jpg",1,"01/10"),Triple("0005.jpg",1,"01/10"),
            Triple("0105.jpg",0,"100/010/001"),Triple("0108.jpg",0,"100/010/001"),
            Triple("0187.jpg",2,"001/010/100"),Triple("0182.jpg",2,"001/010/100"))){
            assertEquals(frame,expected,masks(frame)[slot])
        }
    }

}
