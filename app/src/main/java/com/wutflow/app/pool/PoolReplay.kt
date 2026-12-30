package com.wutflow.app.pool

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.media.Image
import java.io.File
import com.wutflow.app.pool.ReplayFrames.Companion.FPS
import com.wutflow.app.pool.ReplayFrames.Companion.HEIGHT
import com.wutflow.app.pool.ReplayFrames.Companion.WIDTH

/** Produce a real, playable MP4 for the existing /v2/video path. The private
 * staging file and the exact trace survive job cancellation and restarts. */
internal object PoolReplay {
    fun prepare(movie: File,trace: String): Long {
        if (!movie.exists()) {
            val temp=File(movie.parentFile,movie.name+".part")
            try {
                encode(temp,ReplayFrames(trace))
                val ms=duration(temp)
                check(temp.renameTo(movie))
                return ms
            } finally { temp.delete() }
        }
        return duration(movie)
    }
    fun duration(movie: File): Long {
        val r=MediaMetadataRetriever()
        return try {
            r.setDataSource(movie.absolutePath)
            check(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)=="yes")
            requireNotNull(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong().also {
                require(it>0)
            }
        } finally { r.release() }
    }
    private fun encode(file: File,frames: ReplayFrames) {
        PoolEncoder(file,WIDTH,HEIGHT,FPS,160_000).use { encoder ->
            var last:Pixels?=null
            for (i in 0 until frames.count) {
                val f=frames.frame(i)
                // Keep precise timestamps and the last sample on a still table.
                // MediaMuxer can infer the last duration from the previous
                // PTS gap. Keep the final two ticks even on a static replay.
                if (i>=frames.count-2 || last?.rgb?.contentEquals(f.rgb)!=true) {
                    encoder.write(f,i*1_000_000L/FPS)
                    last=f
                }
            }
            encoder.finish(frames.count*1_000_000L/FPS)
        }
    }
}

/** One bounded input at a time, shared by synthetic replays and explicitly
 * enabled full-display observation. MediaCodec buffers never escape this thread. */
internal class PoolEncoder(file:File,private val w:Int,private val h:Int,fps:Int,rate:Int):java.io.Closeable {
    private val codec=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val mux:MediaMuxer
    private val info=MediaCodec.BufferInfo()
    private var track=-1
    init {
        try {
            val format=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,w,h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_FRAME_RATE,fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
                setInteger(MediaFormat.KEY_BIT_RATE,rate)
            }
            codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            mux=MediaMuxer(file.absolutePath,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } catch (e:Throwable) { codec.release(); throw e }
    }
    override fun close() { try { mux.release() } finally { codec.release() } }
    private fun drain(timeout:Long):Boolean {
        val output=codec.dequeueOutputBuffer(info,timeout)
        if (output==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            track=mux.addTrack(codec.outputFormat)
            mux.start()
        } else if (output>=0) {
            try {
                if (info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0)
                    mux.writeSampleData(track,requireNotNull(codec.getOutputBuffer(output)),info)
            } finally { codec.releaseOutputBuffer(output,false) }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0) return true
        }
        return false
    }
    fun write(frame:Pixels?,us:Long) {
        var input=-1
        var idle=0
        while (input<0) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            check(++idle<500)
            input=codec.dequeueInputBuffer(10_000)
            if (input<0) drain(0)
        }
        if (frame!=null) fill(requireNotNull(codec.getInputImage(input)),frame)
        codec.queueInputBuffer(input,0,if (frame==null) 0 else w*h*3/2,us,
            if (frame==null) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
        if (frame!=null) drain(0)
    }
    fun finish(us:Long) {
        write(null,us)
        var idle=0
        while (!drain(10_000)) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            check(++idle<500)
        }
        mux.stop()
    }
    private fun fill(image: Image,f: Pixels) {
        require(f.w==w && f.h==h)
        val planes=image.planes
        for (i in 0..2) {
            val plane=planes[i]
            val buffer=plane.buffer
            val step=if (i==0) 1 else 2
            for (y in 0 until h step step) for (x in 0 until w step step) {
                val c=f.rgb[y*w+x] and 0xffffff
                val r=c shr 16
                val g=c shr 8 and 255
                val b=c and 255
                val value=when (i) {
                    0 -> 16+((66*r+129*g+25*b+128) shr 8)
                    1 -> 128+((-38*r-74*g+112*b+128) shr 8)
                    else -> 128+((112*r-94*g-18*b+128) shr 8)
                }
                buffer.put(y/step*plane.rowStride+x/step*plane.pixelStride,value.coerceIn(0,255).toByte())
            }
        }
    }
}
