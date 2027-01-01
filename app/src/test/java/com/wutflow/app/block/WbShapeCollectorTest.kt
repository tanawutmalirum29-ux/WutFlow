package com.wutflow.app.block

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class WbShapeCollectorTest {
    private val w=420;private val h=700
    private val board=WbRect(30.0/w,90.0/h,390.0/w,450.0/h)
    private val profile="example.wb.test"
    private val geometry=WbGeometry(profile,w,h,0,WbRect(0.0,0.0,1.0,1.0))
    private val masks=listOf("1/1/1/1","111/001/001","11/10")
    private fun scene(palette:List<Int>,count:Int=3,flat:Boolean=false):IntArray {
        val p=IntArray(w*h){80}
        for(y in 90 until 450)for(x in 30 until 390)p[y*w+x]=if((x-30)%45==0 || (y-90)%45==0)48 else 56
        val pitch=22
        for((i,mask) in masks.take(count).withIndex()){
            val rows=mask.split("/");val ox=90+i*120-rows[0].length*pitch/2
            val oy=550-rows.size*pitch/2
            for((y,row) in rows.withIndex())for((x,c) in row.withIndex())if(c=='1'){
                val color=palette[(i+x+y)%palette.size]
                for(yy in 0 until pitch)for(xx in 0 until pitch){
                    val value=when{
                        flat->color
                        xx>=pitch-4 || yy>=pitch-4->color-35
                        xx<4 || yy<4->color+28
                        else->color
                    }.coerceIn(0,255)
                    p[(oy+y*pitch+yy)*w+ox+x*pitch+xx]=value
                }
            }
        }
        return p
    }
    private fun detect(p:IntArray):WbFullTray? {
        val t=WbTrayProposal.find(w,h,p,board)?:return null
        return WbShapeVision.find(w,h,p,board,t)
    }
    @Test fun syntheticBeveledMasksIndependentOfBrightnessPalette(){
        val a=requireNotNull(detect(scene(listOf(130,160,190))))
        val b=requireNotNull(detect(scene(listOf(150,130,180))))
        assertEquals(masks,a.pieces.map{it.shape.serial})
        assertEquals(a.pieces.map{it.shape.id},b.pieces.map{it.shape.id})
    }
    @Test fun syntheticPartialFlatAndNoiseAbstain(){
        assertNull(detect(scene(listOf(120,150,180),2)))
        // A low-contrast palette which obscures the actual component boundary
        // must abstain rather than fabricate a shape.
        assertNull(detect(scene(listOf(150,110,180))))
        assertNull(detect(scene(listOf(120,150,180),3,true)))
        val rnd=Random(171)
        assertNull(detect(IntArray(w*h){rnd.nextInt(256)}))
    }
    @Test fun normalizedMaskIdentityPreservesOrientation(){
        val mask=requireNotNull(WbShapeMask.parse(listOf("0000","0110","0100","0000")))
        assertEquals("11/10",mask.serial)
        assertEquals(mask.id,WbShapeMask.parse(listOf("11","10"))!!.id)
        assertNotEquals(mask.id,WbShapeMask.parse(listOf("01","11"))!!.id)
        assertNull(WbShapeMask.parse(listOf("10","01")))
        for(mask in listOf("01/10","100/010/001","001/010/100")){
            val shape=requireNotNull(WbShapeMask.parse(mask.split("/")))
            assertEquals(mask,shape.serial)
            val sim=com.wutflow.app.block.simulator.SimShape.parse(mask)
            assertEquals(shape.cells,sim.cellCount)
            assertEquals(shape.cells,com.wutflow.app.block.simulator.WbBitboard.apply(com.wutflow.app.block.simulator.SimBoard.EMPTY,sim,0,0)!!.board.occupiedCells)
        }
        assertNull(WbShapeMask.parse(listOf("0")))
        assertNull(WbShapeMask.parse(listOf("1","11")))
    }
    @Test fun fullTrayProofRequiresDistinctStableCompatibleCaptures(){
        val p=scene(listOf(130,160,190))
        val candidate=requireNotNull(WbTrayProposal.find(w,h,p,board))
        val tray=requireNotNull(WbShapeVision.find(w,h,p,board,candidate))
        val calibration=WbCalibration(geometry,1,candidate.regions(board))
        val proof=WbShapeProof()
        assertFalse(proof.offer(calibration,tray,100L,null))
        assertFalse(proof.offer(calibration,tray,100L,null))
        assertTrue(proof.offer(calibration,tray,900L,null))
        assertFalse(proof.offer(calibration,null,1000L,null))
        assertFalse(proof.offer(calibration,tray,1200L,null))
        assertFalse(proof.offer(calibration,tray,6500L,null))
        assertFalse(proof.offer(calibration,tray,7000L,board))
        assertFalse(proof.offer(calibration,tray,7200L,null))
        assertTrue(proof.offer(calibration,tray,7900L,null))
    }
    @Test fun shapeOnlyProofAllowsPreviouslyMeasuredBoardCoveredButRequiresClearTray(){
        val pixels=scene(listOf(130,160,190))
        val proposal=requireNotNull(WbTrayProposal.find(w,h,pixels,board))
        val tray=requireNotNull(WbShapeVision.find(w,h,pixels,board,proposal))
        val calibration=WbCalibration(geometry,1,proposal.regions(board))
        val proof=WbShapeProof()
        assertNotNull(calibration.issue(board))
        assertNull(calibration.shapeIssue(board))
        assertFalse(proof.offer(calibration,tray,100L,board,shapeOnly=true))
        assertTrue(proof.offer(calibration,tray,800L,board,shapeOnly=true))
        assertFalse(proof.offer(calibration,tray,1200L,proposal.tray,shapeOnly=true))
    }
    private fun tray(mask:List<String>):WbFullTray {
        require(mask.size==3)
        return WbFullTray(mask.map{WbPieceCandidate(requireNotNull(WbShapeMask.parse(it.split("/"))),WbRect(.1,.2,.3,.4),0)})
    }
    @Test fun independentDiscoveryNeedsActualBevelGeometryAndRejectsFlatBackground(){
        // Synthetic fixture: no real shape-library records are seeded.
        val pixels=IntArray(w*h){0xff507090.toInt()}
        val pitch=20;val startX=80;val startY=535
        fun paint(flat:Boolean){
            for(y in startY until startY+pitch*3)for(x in startX until startX+pitch){
                val xx=(x-startX)%pitch;val yy=(y-startY)%pitch
                val v=if(flat)160 else if(xx<3||yy<3)200 else if(xx>=pitch-3||yy>=pitch-3)110 else 160
                pixels[y*w+x]=(0xff000000L or (v.toLong() shl 16) or (v.toLong() shl 8) or (v/2).toLong()).toInt()
            }
        }
        assertTrue(WbPieceDiscovery.find(w,h,pixels,board).isEmpty())
        paint(true)
        assertTrue("A uniform flat rectangle is not a beveled block",WbPieceDiscovery.find(w,h,pixels,board).isEmpty())
        paint(false)
        assertEquals(listOf("1/1/1"),WbPieceDiscovery.find(w,h,pixels,board).map{it.piece.shape.serial})
    }
    @Test fun independentPiecesDoNotFabricateFullTrayObservations(){
        val pieces=tray(masks).pieces
        val a=WbShapeLedger.empty(profile).observeCandidates(pieces.take(2),1000)
        assertEquals(2,a.pendingCount);assertEquals(0L,a.batchObservations)
        assertSame(a,a.observeCandidates(pieces.take(2),1200))
        val restored=WbShapeLedger.parse(JSONObject(a.json().toString()),profile)
        val id=pieces[0].shape.id
        assertEquals(0L,restored.records.getValue(id).observedBatches)
        assertEquals(1L,restored.records.getValue(id).candidateObservations)
        val approved=restored.markPrompted(id,1300).review(id,WbShapeStatus.CONFIRMED,1400)
        val full=approved.observe(WbFullTray(pieces),1500)
        assertEquals(1L,full.batchObservations); assertEquals(1L,full.records.getValue(id).observedBatches)
        assertEquals(WbShapeStatus.CONFIRMED,full.records.getValue(id).status)
        assertEquals(full.records,WbShapeLedger.parse(full.json(),profile).records)
    }
    @Test fun independentProofDoesNotRequireOtherSlotsOrWholeBoard(){
        val pieces=tray(masks).pieces
        val p=WbPieceProof()
        val a=WbPieceDiscovery.Candidate(0,pieces[0]);val b=WbPieceDiscovery.Candidate(1,pieces[1])
        assertTrue(p.offer(listOf(a,b),1000).isEmpty())
        assertEquals(listOf(a.piece),p.offer(listOf(a),1400))
        assertTrue(p.offer(listOf(b),1700).isEmpty())
        assertEquals(listOf(b.piece),p.offer(listOf(b),2000))
        assertTrue(p.offer(listOf(b),4500).isEmpty())
        p.reset();assertTrue(p.offer(listOf(b),4900).isEmpty())
    }
    @Test fun persistentLedgerDedupReviewAndDistinctObservationCounts(){
        val a=tray(masks)
        val duplicateOrder=tray(masks.reversed())
        val shapeId=a.pieces[0].shape.id
        val first=WbShapeLedger.empty(profile).observe(a,1000)
        assertEquals(3,first.pendingCount);assertEquals(1L,first.batchObservations)
        assertSame(first,first.observe(a,1100))
        assertSame(first,first.observe(duplicateOrder,1200))
        val loaded=WbShapeLedger.parse(JSONObject(first.json().toString()),profile)
        assertSame(loaded,loaded.observe(a,1300))
        assertThrows(IllegalArgumentException::class.java){loaded.review(shapeId,WbShapeStatus.CONFIRMED,1350L)}
        val shown=loaded.markPrompted(shapeId,1350L)
        val restarted=WbShapeLedger.parse(JSONObject(shown.json().toString()),profile)
        assertEquals(1350L,restarted.records.getValue(shapeId).promptedAtMs)
        assertSame(restarted,restarted.markPrompted(shapeId,1380L))
        val approved=restarted.review(shapeId,WbShapeStatus.CONFIRMED,1400L)
            .markPrompted(a.pieces[1].shape.id,1450L).review(a.pieces[1].shape.id,WbShapeStatus.REJECTED,1500L)
            .markPrompted(a.pieces[2].shape.id,1550L).review(a.pieces[2].shape.id,WbShapeStatus.SKIPPED,1600L)
        assertEquals(0,approved.pendingCount);assertEquals(1,approved.confirmedCount)
        val repeat=approved.observe(tray(listOf(masks[0],masks[0],"1/1")),1700L)
        assertEquals(2L,repeat.records.getValue(shapeId).observedBatches)
        assertEquals(1,repeat.pendingCount);assertEquals(2L,repeat.batchObservations)
        val next=repeat.observe(a,1800L)
        assertEquals(3L,next.records.getValue(shapeId).observedBatches)
        assertEquals(WbShapeStatus.REJECTED,next.records.getValue(a.pieces[1].shape.id).status)
        assertEquals(WbShapeStatus.SKIPPED,next.records.getValue(a.pieces[2].shape.id).status)
        assertEquals(3L,next.batchObservations)
        val roundTrip=WbShapeLedger.parse(JSONObject(next.json().toString()),profile)
        assertEquals(next.records,roundTrip.records)
        assertThrows(IllegalArgumentException::class.java){roundTrip.review(shapeId,WbShapeStatus.CONFIRMED,1900L)}
        val corrupt=JSONObject(next.json().toString())
        corrupt.getJSONArray("shapes").getJSONObject(0).put("mask","10/01")
        assertThrows(IllegalArgumentException::class.java){WbShapeLedger.parse(corrupt,profile)}
    }
    @Test fun syntheticBoardUnknownDoesNotBecomeEmpty(){
        val p=scene(listOf(120,150,180))
        assertEquals(0L,WbBoardOccupancy.find(w,h,p,board))
        // Flat contrasting square with no raised edges is ambiguous, not empty.
        for(y in 93 until 132)for(x in 33 until 72)p[y*w+x]=72
        assertNull(WbBoardOccupancy.find(w,h,p,board))
    }
    @Test fun snapshotsSuppressDuplicateFullTraysAndRetryFailedStorage(){
        val gate=WbTraySnapshotGate()
        assertTrue(gate.reserve("mask:1|11|01/10"))
        assertFalse(gate.reserve("mask:1|11|01/10"))
        gate.finish("mask:1|11|01/10",false)
        assertTrue(gate.reserve("mask:1|11|01/10"))
        gate.finish("mask:1|11|01/10",true)
        assertFalse(gate.reserve("mask:1|11|01/10"))
        assertTrue(gate.reserve("mask:11|1|01/10"))
        gate.finish("mask:11|1|01/10",true)
        assertFalse(gate.reserve("mask:1|11|01/10"))
        assertEquals(2,gate.saved)
    }

    @Test fun snapshotPngPreservesColorAndFitsTransportLimit(){
        val pixels=IntArray(80*40){i->if(i%80<40)0xff22aa44.toInt() else 0xffee7711.toInt()}
        val png=requireNotNull(com.wutflow.app.block.control.WbTrayPng.encode(80,40,pixels))
        val img=javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(png))
        assertEquals(80,img.width);assertEquals(40,img.height)
        assertEquals(pixels[0],img.getRGB(0,0));assertEquals(pixels[79],img.getRGB(79,0))
        val r=java.util.Random(71);val noisy=IntArray(720*200){r.nextInt()}
        val bounded=requireNotNull(com.wutflow.app.block.control.WbTrayPng.encode(720,200,noisy))
        assertTrue(bounded.size<=65536)
        val smaller=javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(bounded));assertTrue(smaller.width<=512&&smaller.height>=8)
    }

}
