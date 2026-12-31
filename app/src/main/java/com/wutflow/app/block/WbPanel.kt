package com.wutflow.app.block

import android.content.Context
import android.widget.LinearLayout
import android.widget.TextView
import com.wutflow.app.HarvestAccess
import com.wutflow.app.OverlayPanelViews
import com.wutflow.app.RecordedClip
import com.wutflow.app.ScreenCaptureService
import java.io.File
import org.json.JSONObject

internal class WbPanel(private val context:Context,private val ui:OverlayPanelViews,
                       private val refresh:()->Unit,private val collapse:()->Unit,private val consent:()->Unit,
                       private val showGuide:(WbPreview)->Boolean) {
    private val prefs=context.getSharedPreferences("wb-settings",Context.MODE_PRIVATE)
    private val store=WbCalibrationStore(context.applicationContext)
    var runtime:WbRuntime?=null
        private set
    private var summary="ยังไม่เริ่ม"
    private var status:TextView?=null
    private var bubble:TextView?=null
    private var pendingMovie:WbRuntime?=null
    private var finishing=false
    private var detailsOpen=false
    val compact get()=!detailsOpen
    private var manualOpen=false
    private var draftGeometry:WbGeometry?=null
    private val draft=linkedMapOf<WbRegion,WbRect>()
    private val core=listOf(WbRegion.BOARD,WbRegion.TRAY,WbRegion.SLOT_1,WbRegion.SLOT_2,WbRegion.SLOT_3)
    private var region=WbRegion.BOARD
    fun detach(){status=null;bubble=null}
    fun close(){runtime?.close();runtime=null;draft.clear();draftGeometry=null;detach()}
    fun pause(){detailsOpen=false;manualOpen=false;runtime?.pause()}
    fun end(message:String,fromCapture:Boolean=false){
        val owner=runtime?:return
        runtime=null
        finishing=owner.record && (fromCapture || ScreenCaptureService.active)
        pendingMovie=owner.takeIf{finishing}
        owner.close()
        draft.clear();draftGeometry=null;detailsOpen=false;manualOpen=false
        summary=if(finishing)"กำลังบันทึกคลิปในเครื่อง…" else message
        refresh()
    }
    fun movieFinished(owner:WbRuntime,clip:RecordedClip?):Boolean {
        if(pendingMovie!==owner)return false
        pendingMovie=null;finishing=false
        summary=if(clip==null)"ไม่มีคลิปที่ยืนยันได้ • ไม่เผยแพร่" else "คลิปและรายงานบันทึกในเครื่องแล้ว"
        return true
    }
    private fun update(message:String){summary=message;status?.text=message;refreshBubble()}
    private fun refreshBubble(){
        bubble?.apply {
            text=when {
                runtime==null -> "WB"
                runtime?.isPaused==true -> "WB ▶"
                runtime?.currentCalibration==true -> "WB ✓"
                else -> "WB …"
            }
            contentDescription=if(runtime?.isPaused==true) "WB • $summary • แตะเพื่อกลับไปเล่น" else "WB • $summary • แตะเพื่อดูสถานะ"
        }
    }
    fun bindBubble(view:TextView){
        bubble=view;view.textSize=12f;view.setPadding(0,0,0,0);refreshBubble()
    }
    private fun start(candidate:WbCaptureTarget?) {
        if(finishing || runtime!=null)return
        if(candidate==null){
            summary="เปิดเกม Block Puzzle และสิทธิ์ Accessibility ก่อน แล้วกดเริ่ม";refresh();return
        }
        val target=HarvestAccess.wbTarget(candidate.geometry.packageId)
        if(target==null || target.geometry!=candidate.geometry){
            summary="เกมด้านหน้าเปลี่ยน • ตรวจชื่อเกมแล้วกดเริ่มอีกครั้ง";refresh();return
        }
        if(ScreenCaptureService.captureInProgress || ScreenCaptureService.active){
            summary="ปิดการจับภาพของเกมเดิมก่อน";refresh();return
        }
        val record=prefs.getBoolean("record_game",false)
        if(record && target.geometry.viewport!=WbRect(0.0,0.0,1.0,1.0)){
            summary="ปิดติ๊กอัดคลิปก่อน • เกมไม่เต็มจอ";refresh();return
        }
        runtime=WbRuntime(context.applicationContext,target.geometry.packageId,record,::update)
        draft.clear();draftGeometry=null;region=WbRegion.BOARD
        detailsOpen=false;manualOpen=false
        summary="กำลังเปิดสิทธิ์อ่านภาพ…";consent()
    }
    private fun resume(owner:WbRuntime){
        if(owner.resume()) {detailsOpen=false;manualOpen=false;collapse()}
        else {summary="กลับเข้าเกมที่ยืนยันแล้วก่อน";refresh()}
    }
    private fun issueText(issue:String?)=when(issue){
        null->"กรอบหลักครบแล้ว"
        "core_regions_missing"->"ยังไม่ครบ: กระดาน ถาด และช่องบล็อก 3 ช่อง"
        "overlay_overlap"->"ย้ายปุ่ม WB ออกจากกรอบ แล้วอ่านภาพใหม่"
        "board_not_square"->"ปรับกระดานให้เป็นสี่เหลี่ยมจัตุรัส"
        "slot_outside_tray","slot_overlap"->"ช่องบล็อกต้องอยู่ในถาดและไม่ทับกัน"
        "board_tray_overlap"->"กระดานและถาดต้องไม่ทับกัน"
        else->"กรอบไม่ถูกต้อง • ตรวจภาพแล้วลากใหม่"
    }
    fun body()=LinearLayout(context).apply {
        orientation=LinearLayout.VERTICAL
        val owner=runtime
        addView(ui.note(summary,true).also{status=it})
        if(owner==null){
            val candidate=HarvestAccess.wbTarget(null)
            addView(ui.note(if(candidate==null)"เปิดเกม Block Puzzle และเปิดสิทธิ์ Accessibility"
                else "เกมด้านหน้า: ${candidate.geometry.packageId}\nอ่านภาพอย่างเดียว • ไม่แตะเกม"))
            addView(ui.button("เริ่มอ่านภาพ",OverlayPanelViews.ACCENT){start(candidate)}.apply{isEnabled=!finishing})
            if(!finishing)addView(ui.recordingCheckbox(prefs,refresh))
        }else{
            addView(ui.button("กลับไปเล่น",OverlayPanelViews.ACCENT){resume(owner)})
            addView(ui.button("หยุด WB",OverlayPanelViews.SURFACE){
                end("หยุดแล้ว");ScreenCaptureService.stopSession(context)
            })
            addView(ui.button(if(detailsOpen)"ซ่อนรายละเอียด" else "ดูกรอบ / รายละเอียด",OverlayPanelViews.SURFACE){
                detailsOpen=!detailsOpen;if(!detailsOpen)manualOpen=false;refresh()
            })
            if(detailsOpen){
                addView(ui.note("อ่านภาพ ${owner.frameCount} ภาพ • ภาพนิ่ง ${owner.acceptedCount} ภาพ"))
                val preview=owner.preview
                if(preview==null || owner.target()==null){
                    addView(ui.note("ยังไม่มีภาพที่ใช้ตรวจกรอบได้ • กลับไปเล่นให้เห็นกระดาน"))
                }else{
                    val geometry=preview.capture.geometry
                    if(draftGeometry!=geometry){
                        draftGeometry=geometry;draft.clear();draft.putAll(store.load(geometry)?.regions.orEmpty())
                    }
                    val observed=preview.regions.toMutableMap()
                    if(observed[WbRegion.BOARD]==null)preview.proposal?.let{observed[WbRegion.BOARD]=it}
                    if(!manualOpen){
                        // Display real detected regions without an editable multi-step wall.
                        if(observed.isNotEmpty())addView(ui.button("แสดงกรอบบนเกม",OverlayPanelViews.SURFACE){
                            if(!showGuide(preview)) {summary="แสดงกรอบไม่ได้ • กลับไปอ่านภาพใหม่";refresh()}
                        })
                        val canvas=WbCalibrationCanvas(context,preview,observed,{WbRegion.BOARD},{},editable=false)
                        addView(canvas,LinearLayout.LayoutParams(-1,(190*resources.displayMetrics.density).toInt()))
                        addView(ui.button("กำหนดกรอบเอง (เมื่อจำเป็น)",OverlayPanelViews.SURFACE){
                            if(draft.isEmpty())draft.putAll(observed)
                            region=core.firstOrNull{it !in draft}?:WbRegion.BOARD
                            manualOpen=true;refresh()
                        })
                        addView(ui.note("ถ้าเหลือบล็อกไม่ครบ 3 ชิ้น ให้เล่นชุดนั้นให้จบ • WB จะตรวจชุดใหม่เอง"))
                    }else{
                        val info=ui.note("").also{addView(it)}
                        fun explain(){
                            val issue=WbCalibration(geometry,1,draft).issue(preview.bubble)
                            info.text="ลากบนภาพ: ${region.label} • ${core.count{it in draft}}/5\n${issueText(issue)}"
                        }
                        val canvas=WbCalibrationCanvas(context,preview,draft,{region},::explain)
                        addView(canvas,LinearLayout.LayoutParams(-1,(220*resources.displayMetrics.density).toInt()))
                        addView(ui.button("กรอบถัดไป",OverlayPanelViews.SURFACE){
                            region=core[(core.indexOf(region)+1)%core.size];explain();canvas.invalidate()
                        })
                        addView(ui.button("บันทึกและกลับไปเล่น",OverlayPanelViews.ACCENT){
                            val issue=WbCalibration(geometry,1,draft).issue(preview.bubble)
                            val saved=if(issue==null && owner.isPaused && owner.target()!=null)store.save(geometry,draft)else null
                            if(saved==null){summary=issueText(issue?:"กลับเข้าเกม");status?.text=summary;explain()}
                            else {owner.logCalibration(saved);resume(owner)}
                        })
                        addView(ui.button("ยกเลิกการกำหนดเอง",OverlayPanelViews.SURFACE){
                            draft.clear();draft.putAll(store.load(geometry)?.regions.orEmpty());manualOpen=false;refresh()
                        })
                        explain()
                    }
                }
            }
        }
    }
}

/** Save only the paired trace of a finished playable WB clip. The existing
 * private recording provider remains its MP4 owner. No new network route. */
internal object WbClipStore {
    fun remember(context:Context,clip:RecordedClip):Boolean=runCatching {
        val dir=File(context.filesDir,"wb-clips").apply{mkdirs()}
        val name=clip.uri.lastPathSegment ?: return false
        require(name.matches(Regex("WutFlow-[0-9-]+\\.mp4")))
        val file=File(dir,"${name}.json")
        val tmp=File.createTempFile("trace-", ".pending",dir)
        try {
            tmp.writeText(JSONObject().put("schema_version",1).put("uri",clip.uri.toString())
                .put("bytes",clip.bytes).put("duration_ms",clip.duration).put("trace",JSONObject(clip.trace)).toString())
            require(!file.exists() && tmp.renameTo(file))
        }finally{if(tmp.exists())tmp.delete()}
        true
    }.getOrDefault(false)
}
