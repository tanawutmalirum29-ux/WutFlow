package com.wutflow.app.pool

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.view.Surface
import com.wutflow.app.CaptureMovie
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue

/** One surface encoder with a short compressed pre-roll. Each shot is
 * muxed to its own private MP4 from an actual keyframe, without re-encoding.
 * Only this codec thread touches encoder buffers and muxers. */
internal interface WpShotSink {
    fun begin(at:Long)
    fun end(at:Long,report:JSONObject)
}

internal class WpShotRecorder(private val context:Context,private val w:Int,private val h:Int,
    private val publish:(File,JSONObject)->Unit={file,report->WpShotInbox.publish(context,file,report)}):CaptureMovie,WpShotSink {
    private data class Packet(val bytes:ByteArray,val pts:Long,val flags:Int,val tick:Long) {
        val key get()=flags and MediaCodec.BUFFER_FLAG_KEY_FRAME!=0
    }
    private sealed interface Command {
        data class Begin(val at:Long):Command
        data class End(val at:Long,val report:String):Command
        data object Stop:Command
    }
    private val queue=LinkedBlockingQueue<Command>()
    private lateinit var codec:MediaCodec
    private lateinit var input:Surface
    private var privacy:WpPrivacySurface?=null
    override val surface get()=requireNotNull(privacy).surface
    private lateinit var thread:Thread
    private val session=UUID.randomUUID().toString()
    private var sequence=0
    private val seal=java.util.concurrent.Executors.newSingleThreadExecutor()
    private var error:()->Unit={}
    private var format:MediaFormat?=null
    private val ring=ArrayDeque<Packet>()
    private var startedAt:Long?=null
    private var active:Clip?=null
    private var pending:Command.End?=null
    private var stop=false
    @Volatile private var unsafe=false
    private var firstPts:Long?=null
    private var firstTick=0L
    private class Clip(val file:File,val muxer:MediaMuxer,val track:Int,val first:Packet) {
        var count=0
        var last=first.pts-1
        fun add(packet:Packet) {
            if(packet.pts<=last)return
            val info=MediaCodec.BufferInfo().apply { set(0,packet.bytes.size,packet.pts-first.pts,packet.flags) }
            muxer.writeSampleData(track,ByteBuffer.wrap(packet.bytes),info)
            count++;last=packet.pts
        }
    }
    override fun start(onError:()->Unit) {
        error=onError
        codec=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            val f=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,w,h)
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            f.setInteger(MediaFormat.KEY_BIT_RATE,2_400_000)
            f.setInteger(MediaFormat.KEY_FRAME_RATE,15)
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
            codec.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
            input=codec.createInputSurface()
            codec.start()
        }catch(e:Exception){runCatching{codec.release()};throw e}
        thread=Thread {
            try { run() } catch(_:Exception) { onError() }
            finally {
                active?.let { runCatching{it.muxer.stop()};runCatching{it.muxer.release()} }
                runCatching{codec.stop()};runCatching{codec.release()};runCatching{input.release()}
            }
        }.apply { name="WP-shot-encoder";start() }
        try {
            privacy=WpPrivacySurface(w,h,input) {
                invalidate();onError()
            }
        }catch(e:Exception){
            invalidate()
            runCatching{finish()}
            throw e
        }
    }
    fun invalidate(){unsafe=true}
    override fun begin(at:Long){queue.offer(Command.Begin(at))}
    override fun end(at:Long,report:JSONObject){queue.offer(Command.End(at,report.toString()))}
    private fun open() {
        val at=startedAt ?: return
        val fmt=format ?: return
        if(active!=null)return
        val packets=ring.toList()
        val index=packets.indexOfLast{it.key && it.tick<=at-1500}.takeIf{it>=0}
            ?: packets.indexOfFirst{it.key}.takeIf{it>=0} ?: return
        val first=packets[index]
        val file=File.createTempFile("wp-shot-",".pending",WpShotInbox.folder(context))
        val mux=MediaMuxer(file.absolutePath,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val clip=Clip(file,mux,mux.addTrack(fmt),first)
            mux.start()
            active=clip
            packets.drop(index).forEach(clip::add)
        } catch(e:Exception){runCatching{mux.release()};file.delete();active=null;throw e}
    }
    private fun finishClip(end:Command.End) {
        open()
        val clip=active
        active=null;pending=null;startedAt=null
        if(clip==null)return
        val ok=runCatching { clip.muxer.stop();clip.count>1 }.getOrDefault(false)
        runCatching{clip.muxer.release()}
        if(!ok || unsafe){clip.file.delete();return}
        val number=sequence++
        // Closing and hashing an MP4 is IO, not encoder work. Continue
        // draining live frames while the finished pair is queued.
        seal.execute {
          runCatching {
          val verify=MediaMetadataRetriever()
          try {
            verify.setDataSource(clip.file.absolutePath)
            check(verify.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)=="yes")
            val duration=requireNotNull(verify.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()
            check(duration>0)
            val report=JSONObject(end.report).put("schema",1).put("game_id","pool")
                .put("source","real_screen").put("session_id",session).put("shot_id",UUID.randomUUID().toString())
                .put("sequence",number).put("video_start_elapsed_ms",clip.first.tick)
                .put("encoded_frames",clip.count).put("video_duration_ms",duration).put("video_end_elapsed_ms",clip.first.tick+(clip.last-clip.first.pts)/1000)
                .put("video_resolution",org.json.JSONArray(listOf(w,h)))
            publish(clip.file,report)
          } finally { verify.release() }
          }.onFailure { error() }
        }
    }
    private fun command(c:Command) {
        when(c) {
            is Command.Begin -> {
                pending?.let(::finishClip)
                if(startedAt==null)startedAt=c.at
                open()
            }
            is Command.End -> {
                if(startedAt==null)startedAt=c.at
                pending?.let(::finishClip)
                if(startedAt==null)startedAt=c.at
                pending=c
                open()
            }
            Command.Stop -> { stop=true }
        }
    }
    private fun run() {
        val info=MediaCodec.BufferInfo()
        var endSent=false
        var endAt=0L
        while(true) {
            while(true){ val c=queue.poll() ?: break;command(c) }
            if(stop && !endSent){codec.signalEndOfInputStream();endSent=true;endAt=SystemClock.elapsedRealtime()}
            val index=codec.dequeueOutputBuffer(info,10_000)
            if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){format=codec.outputFormat;open()}
            else if(index>=0){
                val eos=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                try {
                    if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0){
                        val buffer=requireNotNull(codec.getOutputBuffer(index))
                        buffer.position(info.offset);buffer.limit(info.offset+info.size)
                        val bytes=ByteArray(info.size);buffer.get(bytes)
                        if(firstPts==null){
                            firstPts=info.presentationTimeUs
                            val elapsed=SystemClock.elapsedRealtime()
                            val mono=System.nanoTime()/1_000_000
                            val t=info.presentationTimeUs/1000
                            firstTick=when {
                                kotlin.math.abs(t-mono)<1000 -> elapsed+(t-mono)
                                kotlin.math.abs(t-elapsed)<1000 -> t
                                else -> elapsed
                            }
                        }
                        val tick=firstTick+(info.presentationTimeUs-requireNotNull(firstPts))/1000
                        val packet=Packet(bytes,info.presentationTimeUs,info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv(),tick)
                        ring.addLast(packet)
                        // Keep the latest keyframe preceding the three-second window.
                        val obsolete=ring.indexOfLast{it.key && it.tick<tick-3000}
                        if(obsolete>0)repeat(obsolete){ring.removeFirst()}
                        open()
                        active?.add(packet)
                        pending?.takeIf{tick>=it.at+250}?.let(::finishClip)
                    }
                }finally{codec.releaseOutputBuffer(index,false)}
                if(eos)break
            }
            if(endSent && SystemClock.elapsedRealtime()-endAt>3000)break
        }
        pending?.let(::finishClip)
        // Incomplete shots remain local, do not advertise as reviewed evidence.
        active?.let {
            runCatching{it.muxer.stop()};runCatching{it.muxer.release()};it.file.delete();active=null
        }
    }
    override fun finish():Uri? {
        if(runCatching{privacy?.close()}.isFailure)invalidate()
        privacy=null
        queue.offer(Command.Stop)
        thread.join(8000)
        seal.shutdown()
        seal.awaitTermination(30,java.util.concurrent.TimeUnit.SECONDS)
        return null // there is no session movie, each pair was queued separately
    }
}
