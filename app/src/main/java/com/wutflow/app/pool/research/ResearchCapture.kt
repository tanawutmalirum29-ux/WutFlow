package com.wutflow.app.pool.research

import android.content.Context
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import com.wutflow.app.Game
import com.wutflow.app.pool.FrameAudit
import com.wutflow.app.pool.Pixels
import com.wutflow.app.pool.PoolStore
import com.wutflow.app.pool.PoolPowerAccess
import com.wutflow.app.pool.PoolVision
import org.json.JSONObject
import java.io.File
import java.nio.ByteOrder
import java.util.UUID

internal data class ResearchRequest(val scan:JSONObject,val settings:RunSettings)

/** Owned by the same single-use projection lease as other modes, on its own worker.
 * No queue of bitmaps: acquireLatest discards stale compositor buffers. */
internal class ResearchCapture(private val app:Context,private val width:Int,private val height:Int,
                              private val request:ResearchRequest,private val stop:(String)->Unit) {
    companion object {
        @Volatile var pending:ResearchRequest?=null
        @Volatile var active=false
            private set
        @Volatile var finalizing=false
            private set
        @Volatile var status=""
            private set
        @Volatile var latest:String?=null
            private set
        private const val RESERVE=128L*1024*1024
        fun profile(context:Context)=runCatching { PoolStore(context).use { it.model() } }.getOrNull()
    }
    private val main=Handler(Looper.getMainLooper())
    private val reader=ImageReader.newInstance(width,height,PixelFormat.RGBA_8888,3)
    private val thread=HandlerThread("WP optical research").apply { start() }
    private val worker=Handler(thread.looper)
    private val scratch=PoolVision.Scratch()
    private val pixels=Pixels(width,height,IntArray(width*height))
    private var run:ResearchSession?=null
    private var video:EvidenceVideo?=null
    private val metrics=RuntimeMetrics(app)
    private var state="UNKNOWN"
    private var foreground:Boolean?=null
    private var metricTime=-1_000_000L
    private var lastTable=SystemClock.elapsedRealtime()
    private var seen=false
    @Volatile private var closing=false
    private var stopping=false
    private var reason="STOP"
    val surface get()=reader.surface

    fun start() {
        active=true
        status="กำลังรอภาพโต๊ะ"
        worker.post {
            try {
                val dir=File(DeviceAudit.root(app),UUID.randomUUID().toString())
                val log=ResearchLog(dir)
                check(DeviceAudit.isCurrent(app,request.scan))
                DeviceAudit.snapshot(app,dir,request.scan,true)
                run=ResearchSession(log,request.settings,width,height)
                if (request.settings.record) video=EvidenceVideo(log,request.settings.fps)
                if (!closing) {
                    reader.setOnImageAvailableListener({ receive() },worker)
                    worker.post(watchdog)
                }
            } catch (e:Exception) { fail("INIT_${e.javaClass.simpleName}") }
        }
    }
    private val watchdog=object:Runnable {
        override fun run() {
            if (closing || stopping) return
            if (Game.selected(app)!=Game.POOL) fail("GAME_CHANGED")
            else if (SystemClock.elapsedRealtime()-lastTable>(if (seen) 15_000 else 90_000)) fail("TABLE_TIMEOUT")
            else worker.postDelayed(this,1000)
        }
    }
    private fun fail(code:String) {
        if (closing || stopping) return
        stopping=true
        reason=code
        main.post { if (!closing) stop("WP Research • $code") }
    }
    private fun receive() {
        if (closing || stopping) return
        try {
            val session=requireNotNull(run)
            val begin=System.nanoTime()
            val ns:Long
            val tick:FrameClock.Tick
            (reader.acquireLatestImage() ?: return).use { image ->
                ns=image.timestamp
                val accepted=session.clock.accept(ns)
                if (accepted==null) {
                    session.log.line(Stream.RAW,json("kind" to "skipped_timestamp","image_ns" to ns,
                        "t_us" to session.clock.elapsed,"reason" to "INVALID_DUPLICATE_OR_RATE_LIMIT"))
                    return
                }
                tick=accepted
                copy(image)
            }
            val t=tick.us
            if (t-metricTime>=1_000_000L) {
                foreground=PoolPowerAccess.researchForeground()
                state=metrics.sample(session.log,t,session.clock.rate,tick.deltaUs,foreground)
                metricTime=t
                if (session.log.dir.usableSpace<RESERVE) { fail("LOW_SPACE"); return }
            }
            val audit=FrameAudit()
            val d=if (foreground==false) null else try { PoolVision.detect(pixels,audit,scratch,opticalOnly=true) }
                catch (e:Exception) {
                    session.log.line(Stream.ERRORS,"$t detector ${e.javaClass.simpleName}")
                    audit.reject(com.wutflow.app.pool.FrameIssue.DETECTOR)
                }
            val valid=d?.takeIf { it.pockets.size==6 && it.balls.isNotEmpty() }
            if (valid!=null) {
                lastTable=SystemClock.elapsedRealtime()
                seen=true
            }
            val pts=valid?.let { video?.write(pixels,it.table,t) }
            session.frame(tick,ns,d,if (foreground==false) "FOREGROUND_UNCONFIRMED" else audit.issue.name,pts,(System.nanoTime()-begin)/1000)
            if (t==metricTime) {
                val movie=if (video?.failed==true) " • วิดีโอขัดข้อง" else ""
                val issue=if (foreground==false) "รอเกมอยู่หน้าจอ" else audit.issue.label
                status=describe(session.summary())+"\nProcess $state • $issue$movie"
            }
        } catch (e:Exception) { fail("FRAME_${e.javaClass.simpleName}") }
    }
    private fun copy(image:Image) {
        val plane=image.planes[0]
        check(plane.pixelStride==4 && plane.rowStride%4==0 && image.width==width && image.height==height)
        val words=plane.buffer.order(ByteOrder.BIG_ENDIAN).asIntBuffer()
        val data=pixels.rgb
        for (y in 0 until height) {
            words.position(y*(plane.rowStride/4))
            words.get(data,y*width,width)
        }
        for (i in data.indices) data[i]=data[i] ushr 8
    }

    /** Detach the virtual display first. Reader and encoder close behind the last callback. */
    fun close(cause:String) {
        if (closing) return
        closing=true
        if (reason=="STOP") reason=cause
        finalizing=true
        active=false
        status="กำลังตรวจเวลาและปิดรายงาน"
        worker.post {
            try {
                reader.setOnImageAvailableListener(null,null)
                reader.close()
                val session=requireNotNull(run)
                val verified=video?.finish(session.clock.elapsed)==true
                if (reason!="STOP") session.log.line(Stream.ERRORS,"${session.clock.elapsed} $reason")
                session.finish(verified,reason,profile(app))
                latest=session.log.dir.name
                status="เสร็จแล้ว • $reason"
            } catch (e:Exception) {
                runCatching { run?.log?.close() }
                status="บันทึกไม่สำเร็จ • $reason • ${e.javaClass.simpleName}"
            } finally {
                finalizing=false
                thread.quitSafely()
            }
        }
    }
}

internal fun describe(s:JSONObject):String {
    val rate=s.optDouble("capture_fps").takeIf { it.isFinite() }?.let { "%.1f".format(it) } ?: "–"
    return "ภาพ $rate / ${s.getInt("requested_fps")} FPS • ${s.getLong("duration_us")/1000000} s • ${s.getLong("frames")} เฟรม • ส่งเข้า AVC ${s.getLong("encoder_inputs")}"+
        "\nเห็นโต๊ะ ${s.getLong("table_frames")} • ขาดช่วง ${s.getLong("cadence_gaps")} • ตัวอย่าง ${s.getLong("samples")}"+
        "\nชน ${s.getLong("collisions")} • ชิ่ง ${s.getLong("cushions")} • ช็อต ${s.getInt("shots")}"
}
