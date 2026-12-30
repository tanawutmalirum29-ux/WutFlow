package com.wutflow.app.pool

import com.wutflow.app.UploadMeter
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Process-local view only. Durable queue state lives in PoolStore. No View,
 * Context, identifiers, video data or credentials are retained here. */
internal class PoolTransfer(val kind:String,val records:Int,val jsonBytes:Int,val queuedAtStart:Int,
                            private val cancelled:AtomicBoolean,val screenId:String?=null) {
    @Volatile var meter:UploadMeter?=null
    @Volatile private var finished:Long?=null
    val active get()=finished==null && !cancelled.get()
    fun cancelScreen(id:String) { if (screenId==id) cancelled.set(true) }
    fun finish() { meter?.pause(); finished=System.nanoTime() }
    fun visible()=finished?.let { System.nanoTime()-it<5_000_000_000L } ?: true
    fun display():Display {
        val m=meter?.snapshot
        val done=m?.stage==UploadMeter.Stage.DONE
        val paused=!done && !active
        val verb=when {
            paused -> "รอลองส่งใหม่"
            m==null -> if(kind=="คลิปจอ") "ตรวจคลิป" else "สร้าง MP4"
            else -> when (m.stage) {
                UploadMeter.Stage.CHECK -> "ตรวจไฟล์"
                UploadMeter.Stage.SEND -> "กำลังส่ง"
                UploadMeter.Stage.RETRY -> "ส่งชิ้นเดิมใหม่"
                UploadMeter.Stage.WAIT -> "รอใบรับ"
                UploadMeter.Stage.DONE -> "ส่งถึง Cloudflare"
                UploadMeter.Stage.PAUSED -> "รอลองส่งใหม่"
            }
        }
        val percent=if(paused) null else m?.percent
        val tag=when {
            paused -> "รอส่ง"
            m==null -> "เตรียมส่ง"
            m.stage==UploadMeter.Stage.WAIT -> "รอใบรับ 99%"
            done -> "ส่งแล้ว 100%"
            else -> "ส่ง $percent%"
        }
        val value=if (percent==null) "" else " $percent%"
        val bytes=when {
            m==null -> ""
            paused -> "MP4 "+amount(m.size,m.size)+" • "
            else -> "MP4 "+amount(m.sent,m.size,false)+" / "+amount(m.size,m.size)+" • "
        }
        val queue=if (done) (queuedAtStart-records).coerceAtLeast(0) else queuedAtStart
        val title="$verb$value • $kind $records รายการ"
        return Display(tag,"$title\n${bytes}JSON "+amount(jsonBytes.toLong(),jsonBytes.toLong())+
            "\nคิวตอนเริ่ม $queuedAtStart รายการ"+(if (done) " • เหลือจากชุดเดิม $queue" else " (รวมที่ส่งอยู่)"),percent)
    }
    data class Display(val tag:String,val detail:String,val percent:Int?)
    companion object {
        @Volatile var current:PoolTransfer?=null
        fun amount(bytes:Long,scale:Long,unit:Boolean=true):String {
            val divisor=if (scale>=1_000_000) 1_000_000 else if (scale>=1_000) 1000 else 1
            val text=if (divisor==1) bytes.toString() else String.format(Locale.US,"%.2f",bytes.toDouble()/divisor)
            return text+if (!unit) "" else when(divisor) { 1 -> " B"; 1000 -> " kB"; else -> " MB" }
        }
    }
}
