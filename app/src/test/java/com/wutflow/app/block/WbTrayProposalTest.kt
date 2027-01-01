package com.wutflow.app.block

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class WbTrayProposalTest {
    private val w=420;private val h=700
    private val board=WbRect(30.0/w,90.0/h,390.0/w,450.0/h)
    private val geometry=WbGeometry("example.block.test",w,h,0,WbRect(0.0,0.0,1.0,1.0))
    private fun scene(count:Int=3):IntArray {
        val p=IntArray(w*h){80}
        for(y in 90 until 450)for(x in 30 until 390)p[y*w+x]=if((x-30)%45==0 || (y-90)%45==0)48 else 56
        // Synthetic extents only, not real game or shape registry examples.
        for((i,d) in listOf(22 to 44,66 to 44,44 to 66).take(count).withIndex()){
            val cx=90+i*120;val cy=550
            for(y in cy-d.second/2 until cy+d.second/2)for(x in cx-d.first/2 until cx+d.first/2)p[y*w+x]=140+i*25
        }
        return p
    }
    @Test fun threeMeasuredObjectsFitCommonTrayAndSlots(){
        val c=requireNotNull(WbTrayProposal.find(w,h,scene(),board))
        assertEquals(3,c.slots.size)
        assertTrue(c.pieces.indices.all{c.slots[it].contains(c.pieces[it])})
        assertNull(WbCalibration(geometry,1,c.regions(board)).issue())
        assertEquals(90.0/w,(c.pieces[0].left+c.pieces[0].right)/2,.02)
        assertEquals(550.0/h,(c.pieces[2].top+c.pieces[2].bottom)/2,.02)
    }
    @Test fun partialTrayAndNoisyFieldAbstain(){
        assertNull(WbTrayProposal.find(w,h,scene(2),board))
        assertNull(WbTrayProposal.find(w,h,scene(0),board))
        val random=Random(59)
        assertNull(WbTrayProposal.find(w,h,IntArray(w*h){random.nextInt(256)},board))
    }
    @Test fun rotatedViewportPreservesMeasuredSlots(){
        val src=scene();val cw=h;val ch=w;val rot=IntArray(src.size)
        for(y in 0 until h)for(x in 0 until w)rot[x*cw+h-1-y]=src[y*w+x]
        val b=WbRect(1-board.bottom,board.left,1-board.top,board.right)
        val c=requireNotNull(WbTrayProposal.find(cw,ch,rot,b))
        assertEquals(3,c.slots.size)
        assertTrue(c.pieces.indices.all{c.slots[it].contains(c.pieces[it])})
        assertNull(WbCalibration(geometry.copy(screenWidth=cw,screenHeight=ch,rotation=1),1,c.regions(b)).issue())
    }
    @Test fun confirmationNeedsTwoDistinctMatchingCompleteObservations(){
        val c=requireNotNull(WbTrayProposal.find(w,h,scene(),board))
        val regions=c.regions(board)
        val proof=WbAutoCalibration()
        assertNull(proof.offer(geometry,regions,null,100L))
        assertNull(proof.offer(geometry,regions,null,100L))
        assertNotNull(proof.offer(geometry,regions,null,400L))
        proof.reset()
        assertNull(proof.offer(geometry,regions,null,500L))
        assertNull(proof.offer(geometry,regions-WbRegion.SLOT_3,null,900L))
        assertNull(proof.offer(geometry,regions,null,1000L))
        assertNull(proof.offer(geometry,regions,board,1500L)) // bubble obscures board
        assertNull(proof.offer(geometry,regions,null,1600L))
        assertNotNull(proof.offer(geometry,regions,null,2100L))
    }
}
