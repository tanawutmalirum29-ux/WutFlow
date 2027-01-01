package com.wutflow.app.block
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class WbGridProposalTest {
    private fun drawGrid(p:IntArray,w:Int,h:Int,left:Int,top:Int,side:Int,fill:Int,seam:Int){
        for(y in top until top+side)for(x in left until left+side){
            require(x in 0 until w && y in 0 until h)
            p[y*w+x]=if((x-left)%(side/8)<2||(y-top)%(side/8)<2)seam else fill
        }
    }
    @Test fun lowContrastLatticeFromGeometry(){
        val w=420;val h=600;val p=IntArray(w*h){110}
        drawGrid(p,w,h,50,90,320,56,48)
        val r=requireNotNull(WbGridProposal.find(w,h,p)).relative
        assertEquals(50.0/w,r.left,.02);assertEquals(90.0/h,r.top,.02)
        assertEquals(320.0/w,r.width,.025)
    }
    @Test fun inverseLatticeAndRotatedGeometry(){
        val w=600;val h=420;val p=IntArray(w*h){35}
        drawGrid(p,w,h,90,50,320,175,184)
        val r=requireNotNull(WbGridProposal.find(w,h,p)).relative
        assertEquals(90.0/w,r.left,.02);assertEquals(50.0/h,r.top,.02)
        assertEquals(320.0/h,r.height,.025)
    }
    @Test fun abstainsOnFlatSolidAndNoise(){
        val w=300;val h=480
        assertNull(WbGridProposal.find(w,h,IntArray(w*h){64}))
        val solid=IntArray(w*h){110}
        for(y in 80 until 320)for(x in 30 until 270)solid[y*w+x]=45
        assertNull(WbGridProposal.find(w,h,solid))
        val rng=Random(17)
        assertNull(WbGridProposal.find(w,h,IntArray(w*h){rng.nextInt(256)}))
    }
    @Test fun abstainsOnDisjointCompetingLattices(){
        val w=720;val h=420;val p=IntArray(w*h){110}
        drawGrid(p,w,h,10,80,256,56,48);drawGrid(p,w,h,400,80,256,56,48)
        assertNull(WbGridProposal.find(w,h,p))
    }
    @Test fun rejectsUnknownSizeAndInvalidIntensity(){
        assertNull(WbGridProposal.find(800,800,IntArray(800*800)))
        assertNull(WbGridProposal.find(200,200,IntArray(200*200){-1}))
        assertNull(WbGridProposal.find(200,200,IntArray(10)))
    }
    @Test fun exactFrameCacheNeverReusesChangedPixels(){
        var calls=0
        val c=WbAssistGridCache{_,_,_->calls++;WbBoardProposal.Candidate(WbRect(.1,.1,.9,.9),20.0)}
        val p=IntArray(200*200){42}
        c.find(200,200,p);c.find(200,200,p.copyOf());assertEquals(1,calls)
        p[777]=43;c.find(200,200,p);assertEquals(2,calls)
        c.reset();c.find(200,200,p);assertEquals(3,calls)
    }
}
