package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

/** Synthetic striped stand, empty side recess and a sign over the center. */
internal fun drawStand(f:HarvestFrame,b:ScanBox,open:Boolean=true) {
    val cx=b.x+b.w/2
    val cy=b.y+b.h*55/100
    val cell=cx+b.w*16/100
    for(y in b.y until b.bottom) for(x in b.x until b.right) {
        val dx=kotlin.math.abs(x-cell)
        val dy=kotlin.math.abs(y-cy)
        f.rgb[y*f.w+x]=when {
            y < b.y+b.h/3 -> if (x/12%2==0) 0xf8839a else 0xf2df76
            kotlin.math.abs(x-cx)<b.w/10 -> 0xffea24
            open && dx<=b.w/16 && dy<=b.h/25 -> 0x9f5f2b
            dx<=b.w/12 && dy<=b.h/14 -> 0xd28d4a
            else -> 0x739547
        }
    }
}

class ShopTrayTest {
    @Test fun leftEdgeStandUsesVisibleTrayNotSignOrAwning() {
        val f=HarvestFrame(1024,576,IntArray(1024*576){0x63ae32})
        for (b in listOf(ScanBox(56,294,144,154),ScanBox(67,292,133,153),ScanBox(400,130,205,210))) {
            drawStand(f,b)
            val p=ShopTray.locate(f,b,null)!!
            assertEquals(0x9f5f2b,f.rgb[p.y*f.w+p.x])
            assertTrue(p.x>b.x+b.w/2 && p.y>b.y+b.h/2)
            assertNull(ShopTray.locate(f,b,ScanBox(p.x-10,p.y-10,20,20)))
            drawStand(f,b,false)
            assertNull(ShopTray.locate(f,b,null))
        }
    }
}
