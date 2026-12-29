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
                duration(temp)
                check(temp.renameTo(movie))
            } finally { temp.delete() }
        }
        return duration(movie)
    }
    private fun duration(movie: File): Long {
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
        val format=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,WIDTH,HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_FRAME_RATE,FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
            setInteger(MediaFormat.KEY_BIT_RATE,160_000)
        }
        val codec=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val mux=MediaMuxer(file.absolutePath,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                var track=-1
                var index=0
                val info=MediaCodec.BufferInfo()
                var idle=0
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    check(++idle<500)
                    if (index<=frames.count) {
                        val input=codec.dequeueInputBuffer(10_000)
                        if (input>=0) {
                            val end=index==frames.count
                            if (!end) fill(requireNotNull(codec.getInputImage(input)),frames.frame(index))
                            codec.queueInputBuffer(input,0,if (end) 0 else WIDTH*HEIGHT*3/2,
                                index*1_000_000L/FPS,if (end) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                            index++
                            idle=0
                        }
                    }
                    val output=codec.dequeueOutputBuffer(info,10_000)
                    if (output==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track=mux.addTrack(codec.outputFormat)
                        mux.start()
                    } else if (output>=0) {
                        idle=0
                        if (info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) {
                            mux.writeSampleData(track,requireNotNull(codec.getOutputBuffer(output)),info)
                        }
                        codec.releaseOutputBuffer(output,false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0) break
                    }
                }
                mux.stop()
            } finally { mux.release() }
        } finally { codec.release() }
    }
    private fun fill(image: Image,f: Pixels) {
        require(f.w==WIDTH && f.h==HEIGHT)
        val planes=image.planes
        for (i in 0..2) {
            val plane=planes[i]
            val buffer=plane.buffer
            val step=if (i==0) 1 else 2
            for (y in 0 until HEIGHT step step) for (x in 0 until WIDTH step step) {
                val c=f[x,y]
                val r=c shr 16
                val g=c shr 8 and 255
                val b=c and 255
                val value=when (i) {
                    0 -> 16+((66*r+129*g+25*b+128) shr 8)
                    1 -> 128+((-38*r-74*g+112*b+128) shr 8)
                    else -> 128+((112*r-94*g-18*b+128) shr 8)
                }
                buffer.put(y/step*plane.rowStride+x/step*plane.pixelStride,value.toByte())
            }
        }
    }
}
