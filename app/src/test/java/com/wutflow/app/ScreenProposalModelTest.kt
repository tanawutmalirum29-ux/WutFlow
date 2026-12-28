package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class ScreenProposalModelTest {
    @Test fun separatedCoopsNeverCollapseToOneProposal() {
        val a=ScreenProposalModel.project(102,103,37,36,ScanHint.COOP,960,540).first()
        val b=ScreenProposalModel.project(193,151,37,33,ScanHint.COOP,960,540).first()
        val c=ScreenProposalModel.project(283,204,38,26,ScanHint.COOP,960,540).first()
        assertFalse(a.sameObject(b))
        assertFalse(b.sameObject(c))
        assertTrue(listOf(a,b,c).all { it.fits(960,540) })
    }
    @Test fun borderProposalClipsAndProductProposalIsSmall() {
        val clipped=ScreenProposalModel.project(48,100,36,28,ScanHint.COOP,640,360).first()
        assertEquals(0,clipped.x)
        assertTrue(clipped.fits(640,360))
        val icon=ScreenProposalModel.project(151,56,47,25,ScanHint.PRODUCT,640,360).first()
        assertTrue(icon.w<75 && icon.h<75)
        assertEquals(ScanHint.PRODUCT,icon.hint)
    }
    @Test fun syntheticThreeRoofAnchorsAndEmptyField() {
        val pixels=IntArray(640*360){0x65ad36}
        for((x,y) in listOf(110 to 75,235 to 120,360 to 165)) {
            for(yy in y until y+30)for(xx in x until x+37) pixels[yy*640+xx]=0x202020
            for(yy in y+30 until y+52)for(xx in x until x+36) pixels[yy*640+xx]=0xd22020
            for(yy in y+30 until y+52)for(xx in x+36 until x+42) pixels[yy*640+xx]=0xf6f6e9
        }
        val results=ScreenProposalModel.propose(HarvestFrame(640,360,pixels)).filter{it.hint==ScanHint.COOP}
        assertTrue(results.size>=3)
        val distinct=mutableListOf<ScanBox>()
        for(box in results)if(distinct.none{it.sameObject(box)})distinct+=box
        assertEquals(3,distinct.size)
        assertTrue(ScreenProposalModel.propose(HarvestFrame(640,360,IntArray(640*360){0x65ad36})).isEmpty())
    }

    @Test fun siloRoofAndTallRedBodyProposeOneFullBuilding() {
        val pixels=IntArray(640*360){0x65ad36}
        for(y in 90 until 130)for(x in 320 until 400) {
            val dx=(x-360)/40.0;val dy=(y-110)/20.0
            if(dx*dx+dy*dy<1)pixels[y*640+x]=0x302d2a
        }
        for(y in 130 until 230)for(x in 326 until 394)pixels[y*640+x]=
            if(x in 354..365)0xeed19b else 0xa82018
        val boxes=ScreenProposalModel.propose(HarvestFrame(640,360,pixels)).filter { it.hint==ScanHint.SILO }
        assertTrue(boxes.isNotEmpty())
        assertTrue(boxes.any { it.x<326 && it.y<=90 && it.bottom>=220 && it.right>394 })
    }

    @Test fun clippedBakeryUsesAlternateCropBeforeWholeObjectCrop() {
        val frame=HarvestFrame(960,540,IntArray(960*540))
        val edge=ScreenProposalModel.bakeryCandidates(77,285,27,frame)
        assertEquals(2,edge.size)
        assertEquals(540,edge.first().bottom)
        assertTrue(edge.first().x>edge.last().x)
        assertTrue(edge.all { it.hint==ScanHint.BAKERY && it.fits(960,540) })
        assertEquals(1,ScreenProposalModel.bakeryCandidates(350,119,24,frame).size)
    }

    @Test fun distinctFieldsProposedFromColoredAndFurrowedGroups() {
        val pixels=IntArray(640*360){0x65ad36}
        for((cx,cy) in listOf(125 to 100,350 to 220)) {
            for(y in cy-45..cy+45)for(x in cx-80..cx+80) {
                if(kotlin.math.abs(x-cx)/80.0+kotlin.math.abs(y-cy)/45.0<=1) {
                    pixels[y*640+x]=if(((x+2*y)/4)%2==0)0xb5622a else 0x994819
                }
            }
        }
        val frame=HarvestFrame(640,360,pixels)
        val fields=ScreenProposalModel.propose(frame).filter { it.hint==ScanHint.FIELD && it.expectedId=="crop.field_empty" }
        assertTrue(fields.any { it.x<125 && it.right>125 && it.y<100 && it.bottom>100 })
        assertTrue(fields.any { it.x<350 && it.right>350 && it.y<220 && it.bottom>220 })
        assertTrue(fields.all { it.fits(640,360) })
    }
    @Test fun topClippedSiloUsesGoldWindowAndWhiteTrim() {
        val pixels=IntArray(640*360){0x65ad36}
        for(y in 4 until 105)for(x in 495 until 555) {
            pixels[y*640+x]=when(x){521,523->0xf1ead5;522->0xd8ae41;else->0xba1b18}
        }
        val hits=ScreenProposalModel.propose(HarvestFrame(640,360,pixels)).filter{it.hint==ScanHint.SILO}
        assertTrue(hits.any { it.x<525 && it.right>525 && it.y<35 && it.bottom>=100 })
    }
    @Test fun sixBedsWithOrthogonalFurrowsAndLocalObstructionStayDistinct() {
        val pixels=IntArray(640*360){0x65ad36}
        val centers=listOf(135 to 78,315 to 78,495 to 78,135 to 223,315 to 223,495 to 223)
        for((cx,cy) in centers)for(y in cy-43..cy+43)for(x in cx-84..cx+84) {
            if(kotlin.math.abs(x-cx)/84.0+kotlin.math.abs(y-cy)/43.0<=1)
                pixels[y*640+x]=if(((x+2*y)/4)%2==0)0xb5622a else 0x994819
        }
        // Green ornament and a bright overlay across one bed, with furrows still visible.
        for(y in 70..82)for(x in 103..115)pixels[y*640+x]=0x65ad36
        val boxes=ScreenProposalModel.propose(HarvestFrame(640,360,pixels)).filter {
            it.hint==ScanHint.FIELD && it.expectedId=="crop.field_empty"
        }
        for((x,y) in centers)assertTrue("Visible bed at $x,$y",boxes.any { b ->
            x in b.x until b.right && y in b.y until b.bottom && b.w in 110..200 && b.h in 55..110
        })
    }
    @Test fun partialLShapedBedAndSmallBakeryStillProposed() {
        val pixels=IntArray(640*360){0x65ad36}
        for(y in 130..250)for(x in 180..420) {
            val u=x-300+2*(y-190);val v=x-300-2*(y-190)
            if(u in -95..95 && v in -95..95 && (u< -20 || v>20))
                pixels[y*640+x]=if(((x+2*y)/4)%2==0)0xb5622a else 0x994819
        }
        for(y in 12 until 30)for(x in 391 until 404)pixels[y*640+x]=0x286496
        val frame=HarvestFrame(640,360,pixels)
        val boxes=ScreenProposalModel.propose(frame)
        assertTrue(boxes.any { it.hint==ScanHint.FIELD && it.expectedId=="crop.field_empty" &&
            it.x<300 && it.right>300 && it.y<190 && it.bottom>190 })
        assertTrue(boxes.any { it.hint==ScanHint.BAKERY && it.y==0 && it.x<391 && it.right>404 })
    }
    @Test fun distinctSugarAndPopcornMachineProposals() {
        val pixels=IntArray(640*360){0x65ad36}
        for(y in 114 until 139)for(x in 251 until 287)pixels[y*640+x]=0x286496
        for(y in 96 until 114)for(x in 254 until 284)pixels[y*640+x]=0xb92620
        for(y in 102 until 111)for(x in 261 until 278)pixels[y*640+x]=0x464646
        for(y in 174 until 212)for(x in 414 until 452)pixels[y*640+x]=0x64676b
        val hits=ScreenProposalModel.propose(HarvestFrame(640,360,pixels))
        assertTrue(hits.any{it.hint==ScanHint.SUGAR && it.x<251 && it.y<114 && it.right>287})
        assertTrue(hits.any{it.hint==ScanHint.POPCORN && it.x<414 && it.y<=174 && it.bottom>212})
    }
    @Test fun sugarMillCloseZoomStillProposesWholeMachine() {
        val pixels=IntArray(640*360){0x65ad36}
        // Rounded roller/body component in the closest view spans ~140x147.
        for(y in 85 until 232)for(x in 268 until 408)pixels[y*640+x]=0x286496
        for(y in 60 until 85)for(x in 284 until 392)pixels[y*640+x]=0xb92620
        for(y in 85 until 115)for(x in 293 until 383)pixels[y*640+x]=0x484848
        val hits=ScreenProposalModel.propose(HarvestFrame(640,360,pixels))
        assertTrue(hits.any{it.hint==ScanHint.SUGAR && it.x<=268 && it.right>=408 &&
            it.y<=60 && it.y>=45 && it.bottom>=232 && it.bottom<=260})
    }

    @Test fun popcornPotCloseZoomSupportsPartialBodyAtEdge() {
        val pixels=IntArray(640*360){0x65ad36}
        for(y in 210 until 315)for(x in 33 until 137)pixels[y*640+x]=0x64676b
        val hits=ScreenProposalModel.propose(HarvestFrame(640,360,pixels))
        assertTrue(hits.any{it.hint==ScanHint.POPCORN && it.x<=33 && it.right>=137 &&
            it.y>=195 && it.y<=210 && it.bottom>=315 && it.bottom<350})
    }

    @Test fun siloAtMaximumZoomIncludesRoofAndBase() {
        val pixels=IntArray(640*360){0x65ad36}
        for(y in 157 until 214)for(x in 156 until 262)pixels[y*640+x]=0x302d2a
        for(y in 214 until 352)for(x in 162 until 256)pixels[y*640+x]=
            if(x in 199..212)0xeed19b else 0xa82018
        val hits=ScreenProposalModel.propose(HarvestFrame(640,360,pixels))
        assertTrue(hits.any{it.hint==ScanHint.SILO && it.x<=156 && it.right>=262 &&
            it.y<=157 && it.bottom>=352})
    }

    @Test fun dairyRoofAndPaleWallProposeBothOrientations() {
        val pixels=IntArray(640*360){0x65ad36}
        for(y in 80 until 140)for(x in 270 until 360)pixels[y*640+x]=0xc66c36
        for(y in 140 until 207)for(x in 280 until 350)pixels[y*640+x]=0xe3d5c9
        val hits=ScreenProposalModel.propose(HarvestFrame(640,360,pixels)).filter{it.hint==ScanHint.DAIRY}
        assertTrue(hits.any{it.x<270 && it.right>380 && it.y<80 && it.bottom>=175})
        assertTrue(hits.any{it.x<240 && it.right>=360 && it.y<80 && it.bottom>=175})
    }

    @Test fun cornLeafDensityFindsBedWithoutCallingGoldenWheatCorn() {
        val pixels=IntArray(640*360){0x65ad36}
        for(y in 120 until 255)for(x in 210 until 430) {
            val inBed=kotlin.math.abs(x-320)/110.0+kotlin.math.abs(y-187)/68.0<=1
            if(inBed)pixels[y*640+x]=if((x+y)%3==0)0xe6d41b else 0xada820
        }
        for(y in 20 until 90)for(x in 60 until 210)pixels[y*640+x]=0xf9d116
        val hits=ScreenProposalModel.propose(HarvestFrame(640,360,pixels))
        assertTrue(hits.any{it.expectedId=="crop.corn" && it.x<320 && it.right>320 && it.y<187 && it.bottom>187})
        assertFalse(hits.any{it.expectedId=="crop.corn" && it.x<135 && it.right>135 && it.y<55 && it.bottom>55})
    }

    @Test fun tinyRedBlueHudBadgeIsNotSugarMill() {
        val pixels=IntArray(640*360){0x65ad36}
        for(y in 36 until 45)for(x in 569 until 580)pixels[y*640+x]=0x286496
        for(y in 28 until 36)for(x in 569 until 580)pixels[y*640+x]=0xb92620
        val hits=ScreenProposalModel.propose(HarvestFrame(640,360,pixels))
        assertFalse(hits.any{it.hint==ScanHint.SUGAR})
    }
    @Test fun wheatAndAdjacentCornUseSeparateComponents(){
        val pixels=IntArray(640*360){0x65ad36}
        for(y in 65 until 150)for(x in 205 until 400)pixels[y*640+x]=0xf7d21b
        for(y in 151 until 255)for(x in 205 until 400)pixels[y*640+x]=if((x+y)%3==0)0xe6d41b else 0xada820
        val hits=ScreenProposalModel.propose(HarvestFrame(640,360,pixels))
        assertTrue(hits.any{it.expectedId=="crop.wheat" && it.y<90 && it.bottom<180})
        assertTrue(hits.any{it.expectedId=="crop.corn" && it.y>125 && it.bottom>220})
    }

}
