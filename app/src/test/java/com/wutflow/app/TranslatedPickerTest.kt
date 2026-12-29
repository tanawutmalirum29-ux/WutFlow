package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class TranslatedPickerTest {
    @Test fun cameraRecenterMustMatchTextureOutsideNewFan() {
        val w=640;val h=360
        val old=HarvestFrame(w,h,IntArray(w*h){i->
            val x=i%w/3;val y=i/w/3
            ((x*1103515245+y*7919) xor (y*92821+x*17749)) ushr 8
        })
        val dx=92;val dy=12
        val tool=ScanBox(10,40,270,250)
        val fresh=HarvestFrame(w,h,IntArray(w*h){i->
            val x=i%w;val y=i/w
            if(x in tool.x until tool.right && y in tool.y until tool.bottom)0xf9d491
            else if(x-dx in 0 until w && y-dy in 0 until h)old.rgb[(y-dy)*w+x-dx] else 0x6caa39
        })
        assertTrue(ScreenCameraMotion.translatedOutsideTool(old,fresh,null,tool,ScreenPan(dx,dy,.8),4))
        assertFalse(ScreenCameraMotion.translatedOutsideTool(old,fresh,null,tool,ScreenPan(-dx,dy,.8),4))
        assertFalse(ScreenCameraMotion.translatedOutsideTool(old,fresh,null,ScanBox(0,0,w,h),ScreenPan(dx,dy,.8),4))
    }
}
