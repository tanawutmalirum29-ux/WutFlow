package com.wutflow.app

import java.util.concurrent.Executors
import java.util.concurrent.Callable

/** Memory-aware throughput policy. No changes to the signed model or its thresholds. */
internal object ScanCapacity {
    private const val MIB=1024L*1024
    fun workers(cores:Int,heap:Long,available:Long,lowRam:Boolean):Int {
        if(lowRam || available<=0)return 1
        // Leave headroom for the game, capture and native tensor arenas.
        return minOf((cores/2).coerceAtLeast(1),(heap/(24*MIB)).toInt().coerceAtLeast(1),
            (available/(96*MIB)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1))
    }
    fun cacheBytes(heap:Long,available:Long):Int =
        minOf(heap/8,if(available>0)available/16 else 4*MIB,Int.MAX_VALUE.toLong()).coerceAtLeast(0).toInt()
}

/** Exact RGB equality, not perceptual similarity. Negative results and model
 * vectors are safe to reuse only for identical input pixels on this release.
 * No labels or action decisions are cached; shifted crops can reuse evidence. */
internal class PixelVectorCache(private val budget:Int) {
    data class Key(val w:Int,val h:Int,private val rgb:IntArray) {
        private val hash=31*(31*w+h)+rgb.contentHashCode()
        val bytes get()=rgb.size.toLong()*4+DIM*4+128
        override fun hashCode()=hash
        override fun equals(other:Any?)=other is Key && w==other.w && h==other.h && rgb.contentEquals(other.rgb)
    }
    private val data=LinkedHashMap<Key,FloatArray>(16,.75f,true)
    private var used=0L
    @Synchronized fun get(key:Key)=data[key]
    @Synchronized fun put(key:Key,vector:FloatArray) {
        if(key.bytes>budget)return
        if(data.put(key,vector)==null)used+=key.bytes
        while(used>budget && data.isNotEmpty()) {
            val it=data.entries.iterator()
            used-=it.next().key.bytes
            it.remove()
        }
    }
}

/** Each wave assigns at most one crop to each independent interpreter.
 * Results are returned in submission order even when workers finish out of order.
 * The VisionBrain release lock prevents swapping/closing interpreters mid-wave. */
internal class ScreenInferencePool(private val primary:Embedder,desired:Int,budget:Int):AutoCloseable {
    private val engines=buildList {
        add(primary)
        repeat((desired-1).coerceAtLeast(0)) {
            val next=runCatching { primary.fork() }.getOrNull() ?: return@buildList
            add(next)
        }
    }
    val parallelism get()=engines.size
    private val workers=if(parallelism>1)Executors.newFixedThreadPool(parallelism) else null
    private val cache=PixelVectorCache(budget)

    fun <T> classify(frame:HarvestFrame,boxes:List<ScanBox>,interpret:(ScanBox,FloatArray)->T):List<T?> {
        require(boxes.size<=parallelism)
        fun classifyOne(i:Int):T? {
            val box=boxes[i]
            if(!box.fits(frame.w,frame.h))return null
            // Row copies avoid a divide/modulo for every crop pixel.
            val pixels=IntArray(box.w*box.h)
            for(y in 0 until box.h){
                val from=(box.y+y)*frame.w+box.x
                frame.rgb.copyInto(pixels,y*box.w,from,from+box.w)
            }
            for(j in pixels.indices)pixels[j]=pixels[j] and 0xffffff
            val key=PixelVectorCache.Key(box.w,box.h,pixels)
            val vector=cache.get(key) ?: engines[i].extract(frame,box.crop()).also { cache.put(key,it) }
            return interpret(box,vector)
        }
        val executor=workers ?: return boxes.indices.map(::classifyOne)
        return executor.invokeAll(boxes.indices.map { i -> Callable { classifyOne(i) } }).map { it.get() }
    }
    override fun close() {
        workers?.shutdown()
        engines.drop(1).forEach { it.close() }
    }
}
