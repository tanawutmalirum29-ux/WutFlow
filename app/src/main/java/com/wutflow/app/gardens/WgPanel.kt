package com.wutflow.app.gardens

import android.content.Context
import android.widget.LinearLayout
import android.widget.TextView
import com.wutflow.app.HarvestAccess
import com.wutflow.app.OverlayPanelViews
import com.wutflow.app.ScreenCaptureService

internal class WgPanel(private val context:Context,private val ui:OverlayPanelViews,
    private val refresh:()->Unit,private val collapse:()->Unit,private val consent:()->Unit){
    var runtime:WgRuntime?=null
        private set
    private val prefs=context.getSharedPreferences("wg-settings",Context.MODE_PRIVATE)
    private var journal=WgActionJournal()
    private var summary="ยังไม่เริ่ม"
    private var pendingMovie:WgRuntime?=null
    private var finishing=false
    private var current:WgDecision?=null
    private var observed:WgObservation?=null
    private var elapsedMs=0L
    private var status:TextView?=null
    fun detach(){status=null}
    fun close(){runtime?.close();runtime=null;detach()}
    fun end(message:String,fromCapture:Boolean=false){
        val owner=runtime ?: return
        runtime=null
        val willFinish=owner.record && (fromCapture || ScreenCaptureService.active)
        pendingMovie=owner.takeIf { willFinish }
        finishing=willFinish
        owner.close()
        summary=if(willFinish)"กำลังบันทึกวิดีโอและรายงาน…" else message
        refresh()
    }
    fun movieFinished(owner:WgRuntime,clip:com.wutflow.app.RecordedClip?):Boolean {
        if(pendingMovie!==owner)return false
        pendingMovie=null;finishing=false
        summary=if(clip==null)"ไม่มีวิดีโอที่บันทึกสำเร็จ • ไม่ส่งข้อมูล" else "บันทึกวิดีโอสำเร็จแล้ว"
        return true
    }
    fun uploadStatus(text:String) { summary=text;status?.text=details() }
    private fun update(message:String,decision:WgDecision?,observation:WgObservation?,elapsed:Long){
        summary=message;current=decision;observed=observation;elapsedMs=elapsed;status?.text=details()
    }
    private fun details():String{
        val stats=current?.stats
        val o=observed
        val unknown="—"
        val elapsed=elapsedMs/1000
        val played=(stats?.wins?:0)+(stats?.losses?:0)
        val rate=if(played>0) "${(stats!!.wins*100.0/played).toInt()}%" else unknown
        val goals=o?.targets?.entries?.joinToString(" • "){"${it.key} ${it.value}"}?.takeIf{it.isNotBlank()}?:unknown
        val action=when(val a=current?.action){
            is WgAction.Tap -> "${a.control?:"TARGET"} (${"%.2f".format(a.point.x)}, ${"%.2f".format(a.point.y)})"
            is WgAction.Swipe -> "SWIPE (${"%.2f".format(a.from.x)}, ${"%.2f".format(a.from.y)}) → (${"%.2f".format(a.to.x)}, ${"%.2f".format(a.to.y)})"
            null -> unknown
        }
        return listOf(summary,"ฉาก ${o?.scene?:unknown} • ด่าน ${o?.level?:unknown} • ความมั่นใจ ${o?.confidence?.let{if(it.isFinite()) "${(it*100).toInt()}%" else unknown}?:unknown}",
            "เป้าหมาย: $goals","เดิน ${o?.moves?:unknown} • เป้า ${o?.darts?:unknown} • เหรียญ ${o?.coins?:unknown}",
            "ล็อกจนชนะ: ${current?.victoryLocked?.let{if(it)"ใช่" else "ไม่"}?:unknown} • เวลา ${elapsed/60}:${(elapsed%60).toString().padStart(2,'0')}",
            "รอบ ${stats?.roundsStarted?:unknown} • ชนะ ${stats?.wins?:unknown} • แพ้ ${stats?.losses?:unknown} • อัตราชนะ $rate",
            "ซื้อที่ยืนยัน ${stats?.coinPurchases?:unknown} • เหรียญที่ใช้ ${stats?.coinsSpent?:unknown}",
            "เป้าใช้ ${stats?.dartsUsed?:unknown} • เดินสำรอง ${stats?.fallbackMoves?:unknown} • คำสั่ง ${stats?.actions?:unknown}",
            "คำสั่งล่าสุด: $action").joinToString("\n")

    }
    private fun start(observeOnly:Boolean) {
        if(finishing)return
        if(!HarvestAccess.wgForeground()){summary="เปิด Gardenscapes และสิทธิ์การช่วยเหลือก่อน";refresh();return}
        if(ScreenCaptureService.captureInProgress||ScreenCaptureService.active){summary="ปิดเซสชันอ่านภาพเดิมก่อน";refresh();return}
        journal=WgActionJournal()
        current=null;observed=null;elapsedMs=0
        runtime=WgRuntime(context.applicationContext,journal,observeOnly,prefs.getBoolean("record_game",false),::update)
        summary="รออนุญาตจับภาพ";consent()
    }
    fun body()=LinearLayout(context).apply{
        orientation=LinearLayout.VERTICAL
        addView(ui.note("WG • ใช้เฉพาะ Gardenscapes\nใช้เหรียญในเกมอัตโนมัติตามยอดที่ยืนยัน • ไม่ซื้อเงินจริง • ไม่ออกจากด่านเพื่อกู้เกม ต้องยืนยันภาพทุกคำสั่ง",true))
        addView(ui.note(details()).also{status=it})
        val owner=runtime
        if(owner==null){
            addView(ui.button("เริ่มอ่านภาพ WG (ไม่แตะเกม)",OverlayPanelViews.ACCENT){start(true)}.apply{isEnabled=!finishing})
            addView(ui.button("เริ่ม WG • อนุญาตใช้เหรียญเกม",OverlayPanelViews.SURFACE){start(false)}.apply{isEnabled=!finishing})
            if(!finishing)addView(ui.recordingCheckbox(prefs,refresh))
        }else{
            addView(ui.button("เริ่มต่อ",OverlayPanelViews.ACCENT){
                owner.resume()
                if(!owner.isPaused)collapse() else refresh()
            }.apply{isEnabled=!owner.isBlocked})
            addView(ui.button("พัก WG",OverlayPanelViews.SURFACE){owner.pause("พักโดยผู้ใช้");refresh()})
            addView(ui.button("หยุด WG",OverlayPanelViews.SURFACE){end("หยุดโดยผู้ใช้");ScreenCaptureService.stopSession(context)})
        }
        addView(ui.note("ติ๊กอัดหน้าจอเมื่อเริ่มฟังก์ชัน หากต้องการคลิปพร้อมรายงาน • เลือกส่งหลังหยุดเหมือน WF"))
        addView(ui.note("ลาก WG ให้พ้นช่องควบคุมเกม • หากพบภาพไม่แน่ชัด ให้ตรวจเองก่อนเริ่มใหม่"))
    }
}
