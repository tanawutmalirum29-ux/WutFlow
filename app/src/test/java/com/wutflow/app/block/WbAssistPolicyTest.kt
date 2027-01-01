package com.wutflow.app.block

import com.wutflow.app.block.control.*
import com.wutflow.app.block.simulator.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.roundToInt

class WbAssistPolicyTest {
    private val one=SimShape.parse("1")
    @Test fun emptyFinishWinsEvenIfWeightsFavorNonempty(){
        val board=SimBoard(31L)
        val pieces=(0..2).map{SimPiece(it,one)}
        val plan=WbSolver.plan(board,pieces,SearchOptions(timeBudgetMs=5000,weights=EvalWeights(listOf(-10000,0,0,0,0,0,0))),listOf(one))
        assertTrue(plan.completeBatch);assertTrue(plan.emptyFinish);assertEquals(SearchTermination.EMPTY_GOAL,plan.termination)
        assertEquals(0L,plan.steps.last().result.board.bits)
        assertEquals(plan.steps,WbBitboard.replay(board,pieces,plan.steps.map{it.action}))
    }
    @Test fun earlyClearIsNotEmptyFinishAndBudgetIsNotImpossibility(){
        val b=SimBoard(127);val pieces=(0..2).map{SimPiece(it,one)}
        val plan=WbSolver.plan(b,pieces,SearchOptions(timeBudgetMs=5000,nodeBudget=1_000_000),listOf(one))
        assertTrue(plan.completeBatch);assertFalse(plan.emptyFinish)
        val cut=WbSolver.plan(b,pieces,SearchOptions(timeBudgetMs=5000,nodeBudget=2),listOf(one))
        assertFalse(cut.provenNoCompleteBatch);assertEquals(SearchTermination.NODE_BUDGET,cut.termination)
    }
    @Test fun ghostUsesOccupiedMaskCellsAndNotBoundingRectangle(){
        val g=WbGeometry("com.block.juggle",720,1280,0,WbRect(0.0,0.0,1.0,1.0));val target=WbLiveTarget(g,1)
        val b=WbRect(.1,.2,.9,.65);val src=WbRect(.1,.75,.25,.85)
        val frame=WbLiveFrame(target,g.packageId,100,WbSurface.PLAYABLE,true,0,b,WbRect(.05,.7,.95,.9),listOf(WbObservedSlot.Piece("01/10",src),WbObservedSlot.Empty,WbObservedSlot.Empty),0,"a".repeat(64))
        val hint=requireNotNull(WbAssistHint.from(frame,WbControlAction(0,2,3,0),true))
        assertEquals(2,hint.cells.size);assertEquals(b.within(WbRect(3.0/8,3.0/8,4.0/8,4.0/8)),hint.cells[0]);assertEquals(b.within(WbRect(2.0/8,4.0/8,3.0/8,5.0/8)),hint.cells[1]);assertTrue(hint.emptyFinish)
        assertNull(WbAssistHint.from(frame,WbControlAction(0,7,7,0),false))
    }
    @Test fun actualThemesRecalibrateWithoutFixedColor(){
        val dir=System.getenv("WB_PRIVATE_FIXTURES")?.let{File(it,"themes-1751")}?:return
        assumeTrue((1..7).all{File(dir,"theme-$it.png").isFile})
        val trays=listOf(listOf("110/011","111/001/001","111/111/111"),listOf("100/111"),
            listOf("111/001/001","100/100/111","11/10/10"),listOf("11/11/11","11/10/10","111/111"),
            listOf("1/1/1/1/1","011/110"),listOf("11/11"),listOf("11/11/11","111/111","111/001/001"))
        val expectedBoards=listOf(0L,0L,0x7070023a0a024270L,0x51d1df3f2e3b5b53L,0L,0x28680b3360063626L,0x2b6b0b3360063626L)
        for((i,expected) in trays.withIndex()){
            val src=ImageIO.read(File(dir,"theme-${i+1}.png"))
            val factor=minOf(1.0,720.0/max(src.width,src.height));val w=(src.width*factor).roundToInt();val h=(src.height*factor).roundToInt()
            val img=BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);val g=img.createGraphics();g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);g.drawImage(src,0,0,w,h,null);g.dispose()
            val rgb=img.getRGB(0,0,w,h,null,0,w);val gray=IntArray(rgb.size){j->val p=rgb[j];((p shr 16 and 255)*77+(p shr 8 and 255)*150+(p and 255)*29) shr 8}
            val board=requireNotNull(WbGridProposal.find(w,h,gray)).relative
            if(i<2)assertEquals(0L,WbBoardOccupancy.find(w,h,gray,board))
            assertEquals(expectedBoards[i],WbBoardRgb.find(w,h,rgb,board))
            val candidates=WbPieceDiscovery.find(w,h,rgb,board)
            assertEquals(expected,candidates.map{it.piece.shape.serial})
            val target=WbLiveTarget(WbGeometry("com.block.juggle",w,h,0,WbRect(0.0,0.0,1.0,1.0)),1)
            val frame=requireNotNull(WbAssistVision.capture(target,target.geometry.viewport,1000,w,h,rgb,gray,board,WbRect(.88,.03,.99,.10),candidates))
            // Unchanged board+tray can restore the exact hint on a new
            // timestamp even if a pixel in the score/header changes.
            val topChanged=rgb.copyOf();topChanged[0]=topChanged[0] xor 0x00010101
            val refresh=WbAssistVision.exactRefresh(frame,target,target.geometry.viewport,1200,w,h,topChanged,WbRect(.88,.03,.99,.10))
            assertNotNull(refresh);assertEquals(1200L,refresh!!.capturedAtMs);assertEquals(frame.board,refresh.board)
            val changed=rgb.copyOf();val cy=((board.top+board.bottom)*h/2).toInt();val cx=((board.left+board.right)*w/2).toInt()
            changed[cy*w+cx]=changed[cy*w+cx] xor 0x00010101
            assertNull(WbAssistVision.exactRefresh(frame,target,target.geometry.viewport,1300,w,h,changed,WbRect(.88,.03,.99,.10)))
            assertEquals(expectedBoards[i],frame.board)
            assertEquals(when(i){1,5->listOf(null,null,expected.single());4->listOf(expected[0],null,expected[1]);else->expected},frame.masks())
            val pieces=requireNotNull(frame.masks()).mapIndexedNotNull{slot,mask->mask?.let{SimPiece(slot,SimShape.parse(it))}}
            val plan=WbSolver.plan(SimBoard(expectedBoards[i]),pieces,SearchOptions(timeBudgetMs=2500,nodeBudget=500_000),pieces.map{it.shape})
            assertTrue("actual theme ${i+1} has a constructive complete plan",plan.completeBatch)
            assertEquals(plan.steps,WbBitboard.replay(SimBoard(expectedBoards[i]),pieces,plan.steps.map{it.action}))
            val first=plan.steps.first().action
            assertNotNull(WbAssistHint.from(frame,WbControlAction(first.slot,first.x,first.y,0),plan.emptyFinish))
            val full=plan.steps.map{WbControlAction(it.action.slot,it.action.x,it.action.y,it.result.board.bits)}
            val hint=requireNotNull(WbAssistHint.fromPlan(frame,full))
            assertEquals(full.take(hint.placements.size).map{it.slot},hint.placements.map{it.slot})
            assertEquals((1..hint.placements.size).toList(),hint.placements.map{it.order})
            val shown=hint.placements.flatMap{it.cells}
            assertEquals(shown.size,shown.distinct().size)
            assertTrue(shown.all{frame.boardBounds!!.contains(it)})

        }
        // The observed 2×2 placement after frame 6 matches frame 7.
        assertEquals(expectedBoards[6],WbControlRule.apply(expectedBoards[5],requireNotNull(WbControlShape.parse("11/11")),0,6)?.board)
    }
    @Test fun flatTileGeometryWorksWithoutFixedColor(){
        val w=400;val h=400;val board=WbRect(.1,.1,.9,.9)
        val occupied=0x0000060030000030L
        fun rgb(r:Int,g:Int,b:Int)=r shl 16 or (g shl 8) or b
        for((bg,colors) in listOf(rgb(33,51,74) to listOf(rgb(247,122,17),rgb(24,194,224)),
            rgb(215,248,245) to listOf(rgb(30,165,145),rgb(200,88,144)))){
            val p=IntArray(w*h){bg}
            for(y in 40 until 360)for(x in 40 until 360){
                val row=(y-40)/40;val col=(x-40)/40;val dx=(x-40)%40;val dy=(y-40)%40
                if(dx in 2..37&&dy in 2..37&&(occupied and (1L shl(row*8+col)))!=0L)p[y*w+x]=colors[(row+col)%2]
            }
            assertEquals(occupied,WbBoardRgb.find(w,h,p,board))
        }
    }
    @Test fun actualScreenReadAdvisoryFullAndPartialTray(){
        val dir=System.getenv("WB_PRIVATE_FIXTURES")?.let{File(it,"live-1657/frames")}?:return
        assumeTrue(File(dir,"0105.jpg").isFile)
        val target=WbLiveTarget(WbGeometry("com.block.juggle",576,1024,0,WbRect(0.0,0.0,1.0,1.0)),1)
        fun frame(name:String):WbLiveFrame?{
            val src=ImageIO.read(File(dir,name));val factor=minOf(1.0,720.0/max(src.width,src.height));val w=(src.width*factor).roundToInt();val h=(src.height*factor).roundToInt()
            val img=BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);val g=img.createGraphics();g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);g.drawImage(src,0,0,w,h,null);g.dispose()
            val rgb=img.getRGB(0,0,w,h,null,0,w);val gray=IntArray(rgb.size){i->val p=rgb[i];((p shr 16 and 255)*77+(p shr 8 and 255)*150+(p and 255)*29) shr 8}
            val board=requireNotNull(WbGridProposal.find(w,h,gray)).relative
            return WbAssistVision.capture(target,target.geometry.viewport,1000,w,h,rgb,gray,board,WbRect(.88,.03,.99,.10),WbPieceDiscovery.find(w,h,rgb,board))
        }
        val empty=requireNotNull(frame("0001.jpg"));assertEquals(0L,empty.board);assertEquals(listOf("11/10","01/10","11/10"),empty.masks())
        val before=requireNotNull(frame("0105.jpg"));val after=requireNotNull(frame("0108.jpg"));assertEquals("07070d0101010000",WbControlRule.hex(before.board!!));assertEquals("07070f0703010000",WbControlRule.hex(after.board!!))
        assertEquals(listOf("100/010/001","10/11/10","11/11"),before.masks());assertEquals(listOf("100/010/001",null,"11/11"),after.masks())
        assertEquals(after.board,WbControlRule.apply(before.board!!,requireNotNull(WbControlShape.parse("10/11/10")),1,3)?.board)
    }
    @Test fun actualUserStoppedAfterFirstPlacementScreenshot(){
        val dir=System.getenv("WB_PRIVATE_FIXTURES")?:return
        val path=File(dir,"assist-2107/IMG_4582-game.png")
        assumeTrue(path.isFile)
        val src=ImageIO.read(path)
        val factor=minOf(1.0,720.0/max(src.width,src.height));val w=(src.width*factor).roundToInt();val h=(src.height*factor).roundToInt()
        val img=BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);val painter=img.createGraphics()
        painter.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        painter.drawImage(src,0,0,w,h,null);painter.dispose()
        val rgb=img.getRGB(0,0,w,h,null,0,w);val gray=IntArray(rgb.size){j->val a=rgb[j];((a shr 16 and 255)*77+(a shr 8 and 255)*150+(a and 255)*29) shr 8}
        val board=requireNotNull(WbGridProposal.find(w,h,gray)).relative
        val target=WbLiveTarget(WbGeometry("com.block.juggle",w,h,0,WbRect(0.0,0.0,1.0,1.0)),1)
        val frame=requireNotNull(WbAssistVision.capture(target,target.geometry.viewport,1000,w,h,rgb,gray,board,WbRect(.025,.015,.16,.095),WbPieceDiscovery.find(w,h,rgb,board)))
        assertEquals("e0c08080c0c08000",WbControlRule.hex(frame.board!!))
        assertEquals(listOf("01/10",null,"11"),frame.masks())
        // Prior full-tray candidate received at 21:07:12, before the user
        // screenshot. Its middle shape exactly explains the observed board
        // delta; not evidence of a recorded score or a live session test.
        val before=SimBoard.fromHex("e0c0808080000000")
        assertEquals(frame.board,WbControlRule.apply(before.bits,WbControlShape.parse("01/11/10")!!,6,1)?.board)
        val pieces=frame.masks()!!.mapIndexedNotNull{slot,mask->mask?.let{SimPiece(slot,SimShape.parse(it))}}
        val plan=WbSolver.plan(SimBoard(frame.board!!),pieces,SearchOptions(timeBudgetMs=5000,nodeBudget=20000,comboPolicy=WbComboPolicy(2)),pieces.map{it.shape})
        assertTrue(plan.completeBatch)
        val hint=WbAssistHint.fromPlan(frame,plan.steps.map{WbControlAction(it.action.slot,it.action.x,it.action.y,it.result.board.bits)})
        assertNotNull(hint)
        assertEquals(2,hint!!.remainingSteps)
    }
}
