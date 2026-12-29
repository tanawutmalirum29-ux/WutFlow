package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class ScreenInferencePoolTest {
    @Test fun capacityUsesAvailableResources() {
        val mib=1024L*1024
        assertEquals(4,ScanCapacity.workers(8,256*mib,1600*mib,false))
        assertEquals(1,ScanCapacity.workers(8,256*mib,48*mib,false))
        assertEquals(1,ScanCapacity.workers(8,256*mib,1600*mib,true))
        assertTrue(ScanCapacity.cacheBytes(256*mib,1600*mib)>=32*mib)
    }

    @Test fun exactPixelCacheDoesNotConfuseChangedOrOtherShapedCrops() {
        val cache=PixelVectorCache(1024*1024)
        val vector=FloatArray(DIM){it.toFloat()}
        val first=PixelVectorCache.Key(2,2,intArrayOf(1,2,3,4))
        cache.put(first,vector)
        assertSame(vector,cache.get(PixelVectorCache.Key(2,2,intArrayOf(1,2,3,4))))
        assertNull(cache.get(PixelVectorCache.Key(2,2,intArrayOf(1,2,3,5))))
        assertNull(cache.get(PixelVectorCache.Key(1,4,intArrayOf(1,2,3,4))))
        // Arrays.hashCode collides for [0,31] and [1,0]; equality still rejects.
        val collision=PixelVectorCache.Key(2,1,intArrayOf(0,31))
        cache.put(collision,vector)
        assertNull(cache.get(PixelVectorCache.Key(2,1,intArrayOf(1,0))))
    }

    @Test fun cacheEvictsOldPixelsRatherThanGrowingForever() {
        val cache=PixelVectorCache(4000)
        val a=PixelVectorCache.Key(2,2,intArrayOf(1,2,3,4))
        val b=PixelVectorCache.Key(2,2,intArrayOf(4,3,2,1))
        cache.put(a,FloatArray(DIM))
        cache.put(b,FloatArray(DIM))
        assertNull(cache.get(a))
        assertNotNull(cache.get(b))
    }
}
