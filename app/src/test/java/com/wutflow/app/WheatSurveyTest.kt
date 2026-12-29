package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class WheatSurveyTest {
    // The soil diamonds are four by three. Each column can ripen independently;
    // a high canopy occludes the rows behind it. No screenshot or fixed farm coordinates.
    private fun farm(pattern:String,width:Int=1024):HarvestFrame {
        val h=width*9/16
        val pixels=IntArray(width*h){0x72AD3C}
        val unit=width*.085
        for(y in 0 until h)for(x in 0 until width){
            for(above in 0..(unit*.24).roundToInt()) {
                val u=(x-width*.43+2*(y+above-h*.43))/unit
                val v=(width*.43-x+2*(y+above-h*.43))/unit
                if(u !in 0.0..<4.0 || v !in 0.0..<3.0)continue
                val tile=pattern[u.toInt()+4*v.toInt()]
                if(above>0 && tile!='R' && tile!='G')continue
                val dirt=if(((x-2*y)/(unit*.12)).toInt()%2==0)0xB95B21 else 0x903E16
                pixels[y*width+x]=when(tile){
                    'R'-> if((x+3*y)%5<2)0xFFC518 else 0xFFEA37
                    'S'-> if((x/2+y/3)%3==0)0x79AC2A else dirt
                    'G'-> if((x+3*y)%5<2)0x7D951C else 0xBAD637
                    else->dirt
                }
            }
        }
        return HarvestFrame(width,h,pixels)
    }

    @Test fun mixedStagesStayOneBedAndNeverAuthorizePlantingOrReapingOverShoots(){
        for(w in listOf(640,800,1024))for(pattern in listOf(
            "SSSRSSSESSSE","SSRRSSRRERRR","SSSRSSSRESSR","SSEESSEEESER",
            "GGGRGGGGGGGG","GGRRGGRRGGRR","SSSSSSSSSSSS")){
            val f=farm(pattern,w)
            val beds=WheatSurvey.read(f,null)
            val message="$w $pattern "+beds.map{it.summary(false)}
            assertEquals(message,1,beds.size)
            val b=beds.single()
            assertEquals(message,pattern.count{it=='R'},b.tiles.count{it==WheatTile.RIPE})
            assertTrue(message,b.tiles.any{it==WheatTile.SHOOT || it==WheatTile.GREEN})
            assertTrue(message,WheatProductionCycle().choices(f,null,beds).isEmpty())
            assertTrue(message,WheatSurvey.read(f,b.box).isEmpty())
        }
    }

    @Test fun partiallyHarvestedFieldRequiresRipePixelsAndNeverBecomesAnEmptyPlot(){
        for(w in listOf(640,800,1024))for(pattern in listOf("EEEREEEEEEEE","EEEEEEEEEEER","EERREERREERR")){
            val f=farm(pattern,w)
            val bed=WheatSurvey.read(f,null).single()
            assertEquals(pattern,pattern.count{it=='R'},bed.tiles.count{it==WheatTile.RIPE})
            assertEquals(pattern,false,bed.choice?.sowing)
            assertTrue(WheatProductionCycle(false,true).choices(f,null).isEmpty())
            assertEquals(VisibleWheatCycle.Step.Wait,VisibleWheatCycle(true).inspect(f))
            val crop=ReviewImageScan.crop(f,bed.box.crop())
            assertTrue("$w $pattern",WheatSurvey.mixedCrop(crop))
        }
    }

    @Test fun grassRoadAndPlainFieldsAreNotMixedCrops(){
        for(color in listOf(0x6CAA39,0xB55124,0xFFDE28,0xA7B62D)) {
            val f=HarvestFrame(640,360,IntArray(640*360){color})
            assertTrue(WheatSurvey.read(f,null).isEmpty())
            assertFalse(WheatSurvey.mixedCrop(f))
        }
        assertFalse(WheatSurvey.mixedCrop(farm("EEEEEEEEEEEE")))
        assertFalse(WheatSurvey.mixedCrop(farm("RRRRRRRRRRRR")))
    }
}
