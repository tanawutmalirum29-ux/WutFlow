package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

/** Counts measured from the real 01:01.3 farm recording, not fabricated images.
 * Only aggregate counts are checked in; no video, screenshots or account metadata. */
class RedCropOccupancyTest {
    @Test fun measuredTomatoBudsRetainOccupancyWhileSoilDoesNot(){
        val tomato=listOf(37 to 37,42 to 40,39 to 34,17 to 48,36 to 46,47 to 29,
            30 to 39,19 to 57,29 to 57,29 to 56,27 to 50,17 to 63)
        assertEquals(2,tomato.count{it.first>=42})
        assertTrue(tomato.all{(green,red)->PlantingVision.foliageEvidence(green,red,7)})
        val soil=listOf(Triple(1,85,1),Triple(13,58,4),Triple(12,46,5),Triple(24,40,7),
            Triple(2,79,6),Triple(0,80,4),Triple(0,75,6),Triple(0,78,7),Triple(0,70,4),
            Triple(1,41,5),Triple(0,60,4))
        assertTrue(soil.none{(green,red,texture)->PlantingVision.foliageEvidence(green,red,texture)})
    }
}
