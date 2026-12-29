package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class RoadsideShopProposalTest {
    private val shop=Identity("building.shop","ร้านค้าริมทาง","Roadside shop","building",Place.SHOP)
    private val other=Identity("building.farmhouse","บ้านกลาง","Farmhouse","building",Place.HOUSE)
    private val thresholds=Thresholds(.85,.66,.07)
    private fun scene(scale:Int=1,x:Int=180,striped:Boolean=true):HarvestFrame {
        val rgb=IntArray(640*360){0x65ad36}
        // Isometric stripes: three pink strips, separated by warm yellow.
        val y0=65
        for(y in 0 until 34*scale)for(k in 0 until 62*scale){
            val u=k-y/2
            if(u<0||u>=49*scale)continue
            val y1=y0+y+(k/5)
            val x1=x+k
            if(x1 !in 0..639||y1 !in 0..359)continue
            rgb[y1*640+x1]=if(striped && (u/(9*scale))%2==0)0xd76b85 else 0xe6d46d
        }
        // Body below and separate golden crop nearby; yellow alone is not a shop.
        for(y in y0+34*scale until minOf(360,y0+85*scale))for(xx in x-10*scale until x+55*scale)
            if(xx in 0..639)rgb[y*640+xx]=0xa67849
        for(y in 250..300)for(xx in 405..535)rgb[y*640+xx]=0xe6d46d
        return HarvestFrame(640,360,rgb)
    }
    @Test fun awningProposesEarlyAtDifferentScalesAndPositions(){
        for((s,x) in listOf(1 to 170,1 to 45,2 to 280)){
            val hits=ScreenProposalModel.propose(scene(s,x));val first=hits.firstOrNull{it.expectedId==shop.id}
            assertNotNull("size $s x $x",first);assertTrue(hits.indexOf(first)<14)
            assertTrue(first!!.x<=x+12*s);assertTrue(first.right>=x+45*s);assertTrue(first.bottom>=65+65*s)
        }
        assertTrue(ScreenProposalModel.propose(scene(striped=false)).none{it.expectedId==shop.id})
    }
    @Test fun directShopRequiresHighConfidenceAndIndependentLabel(){
        val b=ScanBox(60,70,120,120,ScanHint.OBJECT,shop.id)
        fun check(box:ScanBox,vararg c:Candidate)=ScanEvidencePolicy.verify(box,VectorIndex.rank(c.toList(),thresholds),thresholds)
        assertNotNull(check(b,Candidate(shop,.96),Candidate(other,.79)))
        assertNull(check(b,Candidate(other,.97),Candidate(shop,.80)))
        assertNull(check(b,Candidate(shop,.94),Candidate(other,.86)))
        assertNull(check(b,Candidate(shop,.89),Candidate(other,.71)))
        assertNull(check(b.copy(expectedId=null),Candidate(shop,.98),Candidate(other,.75)))
        assertNotNull(check(b.copy(hint=ScanHint.LAYOUT,strongLayout=true),Candidate(shop,.95),Candidate(other,.83)))
    }
}
