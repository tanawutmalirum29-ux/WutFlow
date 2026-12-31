package com.wutflow.app.pool.research

import android.media.MediaExtractor
import com.wutflow.app.pool.Bounds
import com.wutflow.app.pool.Pixels
import com.wutflow.app.pool.PoolEncoder
import com.wutflow.app.pool.PoolReplay
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.abs

/** Real camera samples only. Mask the HUD before feeding the existing WP AVC encoder. */
internal class EvidenceVideo(private val log:ResearchLog,private val fps:Int) {
    private val staged=File(log.dir,"capture.pending")
    private val timestamps=File(log.dir,"timestamps.pending")
    private var encoder:PoolEncoder?=null
    private var pts:DataOutputStream?=null
    private var first=0L
    private var last=0L
    private var count=0L
    var failed=false
        private set

    fun write(frame:Pixels,table:Bounds,t:Long):Long? {
        if (failed) return null
        return try {
            if (encoder==null) {
                first=t
                // Some encoders reject a high nominal format rate even though
                // they support variable input PTS. Never resample the source.
                for (rate in listOf(120,90,60,30).filter { it<=fps }) {
                    try {
                        encoder=PoolEncoder(staged,frame.w,frame.h,rate,3_000_000)
                        log.line(Stream.RAW,json("kind" to "encoder","t_us" to t,"nominal_fps" to rate))
                        break
                    } catch (e:Exception) {
                        log.line(Stream.ERRORS,"$t avc_format_$rate ${e.javaClass.simpleName}")
                    }
                }
                check(encoder!=null)
                pts=DataOutputStream(timestamps.outputStream().buffered())
            }
            mask(frame,table)
            last=t-first
            requireNotNull(encoder).write(frame,last)
            requireNotNull(pts).writeLong(last)
            count++
            last
        } catch (e:Exception) {
            failed=true
            cleanup()
            log.line(Stream.ERRORS,"$t video_write ${e.javaClass.simpleName}")
            null
        }
    }
    private fun cleanup() {
        runCatching { encoder?.close() }
        encoder=null
        runCatching { pts?.close() }
        pts=null
    }
    fun finish(t:Long):Boolean {
        try {
            if (failed || count<2) {
                log.line(Stream.ERRORS,"$t video_unavailable samples=$count")
                return false
            }
            requireNotNull(encoder).finish(last+1_000_000L/fps)
            cleanup()
            PoolReplay.duration(staged)
            val extractor=MediaExtractor()
            try {
                extractor.setDataSource(staged.absolutePath)
                check(extractor.trackCount==1)
                extractor.selectTrack(0)
                DataInputStream(timestamps.inputStream().buffered()).use { expected ->
                    var i=0L
                    while (i++<count) {
                        val actual=extractor.sampleTime
                        check(actual>=0 && abs(actual-expected.readLong())<=1000)
                        extractor.advance()
                    }
                    check(extractor.sampleTime<0)
                }
            } finally { extractor.release() }
            check(staged.renameTo(File(log.dir,"capture.mp4")))
            return true
        } catch (e:Exception) {
            log.line(Stream.ERRORS,"$t video_verification ${e.javaClass.simpleName}")
            return false
        } finally {
            cleanup()
            staged.delete()
            timestamps.delete()
        }
    }
    companion object {
        fun mask(frame:Pixels,box:Bounds) {
            val w=frame.w
            frame.rgb.fill(0,0,box.t*w)
            for (y in box.t until box.b) {
                frame.rgb.fill(0,y*w,y*w+box.l)
                frame.rgb.fill(0,y*w+box.r,(y+1)*w)
            }
            frame.rgb.fill(0,box.b*w)
        }
    }
}
