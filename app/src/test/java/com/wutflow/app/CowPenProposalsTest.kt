package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class CowPenProposalsTest {
    // Artificial 12x9 colour geometry, not a game screenshot.
    private val feed=listOf(8 to 2,9 to 2,6 to 3,7 to 3,4 to 4,5 to 4,3 to 5)
    private val rim=listOf(10 to 4,9 to 5,2 to 7,3 to 7,2 to 6,4 to 8)
    private val shade=listOf(9 to 0,10 to 0,6 to 1,4 to 2,2 to 4)
    private fun scene(dx:Int=0,dy:Int=0,scale:Double=1.0):HarvestFrame {
        val w=640;val h=360;val pixels=IntArray(w*h){0x79B339}
        for((x,y) in listOf(142 to 124,242 to 174,342 to 124)){
            val tw=(28*scale).roundToInt();val th=(tw*.73).roundToInt()
            val xx=(x*scale).roundToInt()+dx;val yy=(y*scale).roundToInt()+dy
            fun patch(points:List<Pair<Int,Int>>,c:Int){
                for((i,j) in points){
                    val sx=xx+((i+.5)*tw/12).toInt();val sy=yy+((j+.5)*th/9).toInt()
                    for(a in sx-1..sx+1)for(b in sy-1..sy+1)if(a in 0 until w && b in 0 until h)pixels[b*w+a]=c
                }
            }
            patch(feed,0xE6C24C);patch(rim,0x999999);patch(shade,0x555555)
        }
        return HarvestFrame(w,h,pixels)
    }
    private val cow=Identity("animal.cow","คอกวัว","Cow pen","animal",Place.CHICKEN_PEN)
    private fun map()=FarmLayoutTemplate("1.6.3", FarmLayoutTemplate.starter.points+listOf(
        LayoutPoint("cow-1",cow.id,"คอกวัว 1",-4.93,-.48,2.44,1.45),
        LayoutPoint("cow-2",cow.id,"คอกวัว 2",-3.75,.13,2.52,1.43),
        LayoutPoint("cow-3",cow.id,"คอกวัว 3",-2.58,-.44,2.49,1.46)))
    @Test fun troughProposalsSeparateTouchingPensAndMapTheirSlots(){
        for(f in listOf(scene(),scene(-10,12,.8))){
            val boxes=CowPenProposals.propose(f)
            assertEquals(3,boxes.size)
            assertTrue(boxes.all{it.hint==ScanHint.COW && it.expectedId==cow.id})
            val ordered=boxes.sortedBy{it.x}
            assertFalse(ordered[0].sameObject(ordered[1]))
            assertFalse(ordered[1].sameObject(ordered[2]))
            val hits=boxes.map{ScanMatch(it,cow,.95)}
            val grouped=ScanMatch(ScanBox(ordered[0].x+40,ordered[0].y+20,ordered[0].w,ordered[0].h),cow,.99)
            val t=map()
            val fit=StandardFarmLayout.fit(t,hits+grouped,f.w,f.h)
            assertTrue(fit?.stable==true)
            assertEquals(setOf("cow-1","cow-2","cow-3"),StandardFarmLayout.assign(t,hits+grouped,f.w,f.h,fit).mapNotNull{it.layoutPoint?.slot}.toSet())
            assertEquals(3,StandardFarmLayout.assign(t,hits+grouped,f.w,f.h,fit).count{it.label.id==cow.id})
            val sugar=Identity("machine.sugar_mill","เครื่องคั้นอ้อย","Sugar mill","machine",Place.BAKERY)
            val stray=ScanMatch(ScanBox(280,20,55,70,ScanHint.SUGAR),sugar,.95)
            assertFalse(StandardFarmLayout.assign(t,hits+stray,f.w,f.h,fit).any{it.label.id==sugar.id})
        }
    }
    @Test fun uniformGrassAndGoldenSoilDoNotCreatePens(){
        for(color in listOf(0x79B339,0xE6C24C,0x999999)){
            val f=HarvestFrame(640,360,IntArray(640*360){color})
            assertTrue(CowPenProposals.propose(f).isEmpty())
        }
    }
}
