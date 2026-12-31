package com.wutflow.app.block

import android.content.Context
import android.widget.LinearLayout
import android.widget.TextView
import com.wutflow.app.HarvestAccess
import com.wutflow.app.OverlayPanelViews
import com.wutflow.app.RecordedClip
import com.wutflow.app.ScreenCaptureService
import com.wutflow.app.GameRecording
import java.io.File
import org.json.JSONObject

internal class WbPanel(private val context:Context,private val ui:OverlayPanelViews,
                       private val refresh:()->Unit,private val collapse:()->Unit,private val consent:()->Unit) {
    private val prefs=context.getSharedPreferences("wb-settings",Context.MODE_PRIVATE)
    private val store=WbCalibrationStore(context.applicationContext)
    var runtime:WbRuntime?=null
        private set
    private var summary="ยังไม่เริ่ม"
    private var status:TextView?=null
    private var pendingMovie:WbRuntime?=null
    private var finishing=false
    private var draftGeometry:WbGeometry?=null
    private val draft=linkedMapOf<WbRegion,WbRect>()
    private var region=WbRegion.BOARD
    fun detach(){status=null}
    fun close(){runtime?.close();runtime=null;draft.clear();draftGeometry=null;detach()}
    fun pause(){runtime?.pause()}
    fun end(message:String,fromCapture:Boolean=false){
        val owner=runtime?:return
        runtime=null
        finishing=owner.record && (fromCapture || ScreenCaptureService.active)
        pendingMovie=owner.takeIf{finishing}
        owner.close()
        draft.clear();draftGeometry=null
        summary=if(finishing)"กำลังตรวจคลิปและรายงานในเครื่อง…" else message
        refresh()
    }
    fun movieFinished(owner:WbRuntime,clip:RecordedClip?):Boolean {
        if(pendingMovie!==owner)return false
        pendingMovie=null;finishing=false
        summary=if(clip==null)"ไม่มีคลิปที่ยืนยันได้ • ไม่เผยแพร่" else "คลิปและรายงานบันทึกในเครื่องแล้ว"
        return true
    }
    private fun update(message:String){summary=message;status?.text=message}
    private fun start(candidate:WbCaptureTarget) {
        if(finishing || runtime!=null)return
        val target=HarvestAccess.wbTarget(candidate.geometry.packageId)
        if(target==null || target.geometry!=candidate.geometry){
            summary="หน้าต่างเปลี่ยน • เปิดเกมแล้วตรวจแพ็กเกจอีกครั้ง";refresh();return
        }
        if(ScreenCaptureService.captureInProgress || ScreenCaptureService.active){
            summary="ปิดเซสชันจับภาพเดิมก่อน";refresh();return
        }
        val record=prefs.getBoolean("record_game",false)
        if(record && target.geometry.viewport!=WbRect(0.0,0.0,1.0,1.0)){
            summary="อัดคลิปต้องเป็นเกมเต็มจอเท่านั้น • ปิดอัดเพื่ออ่านภาพในเครื่อง";refresh();return
        }
        runtime=WbRuntime(context.applicationContext,target.geometry.packageId,record,::update)
        draft.clear();draftGeometry=null;region=WbRegion.BOARD
        summary="รออนุญาตจับภาพ WB";consent()
    }
    fun body()=LinearLayout(context).apply {
        orientation=LinearLayout.VERTICAL
        addView(ui.note("WB 0.1 • Observe / Calibration เท่านั้น\nไม่แตะ ลาก ซื้อสินค้า กดโฆษณา หรือเริ่มเกมให้ ไม่ส่งข้อมูล Cloud",true))
        addView(ui.note(summary).also{status=it})
        val owner=runtime
        if(owner==null){
            val candidate=HarvestAccess.wbTarget(null)
            addView(ui.note(if(candidate==null)"เปิดเกม Block Puzzle ที่ต้องการเองและเปิดสิทธิ์ Accessibility ให้ WutFlow ก่อน"
                else "เกมด้านหน้า: ${candidate.geometry.packageId}\nยืนยันเฉพาะเมื่อเป็นเกม 8×8 ที่คุณอนุญาต"))
            addView(ui.button("ยืนยันเกมที่แสดง • เริ่มอ่านภาพ",OverlayPanelViews.ACCENT){
                if(candidate!=null)start(candidate)
            }.apply{isEnabled=candidate!=null && !finishing})
            addView(ui.button("ตรวจเกมด้านหน้าอีกครั้ง",OverlayPanelViews.SURFACE){refresh()})
            if(!finishing)addView(ui.recordingCheckbox(prefs,refresh))
            addView(ui.note("อัดคลิปเป็นตัวเลือก ปิดเป็นค่าเริ่มต้น • WB ยังไม่เชื่อม Cloud; คลิปที่ออกนอกเกมจะถูกทิ้ง"))
        }else{
            addView(ui.button("อ่านภาพต่อ",OverlayPanelViews.ACCENT){
                if(owner.resume())collapse() else {summary="กลับเข้าเกมที่ยืนยันแล้วก่อน";refresh()}
            })
            addView(ui.button("หยุด WB",OverlayPanelViews.SURFACE){
                end("หยุดโดยผู้ใช้");ScreenCaptureService.stopSession(context)
            })
            val preview=owner.preview
            if(preview==null || owner.target()==null){
                addView(ui.note("ยังไม่มีภาพเกมคงที่ที่ยืนยันหน้าต่างได้ • ย่อ WB แล้วรอภาพใหม่"))
            }else {
                val geometry=preview.capture.geometry
                if(draftGeometry!=geometry){
                    draftGeometry=geometry;draft.clear();draft.putAll(store.load(geometry)?.regions.orEmpty())
                }
                val info=ui.note("").also{addView(it)}
                fun details(){
                    val profile=WbCalibration(geometry,1,draft)
                    val issue=profile.issue(preview.bubble)
                    info.text="ภาพนิ่งก่อนเปิดแผง • ไม่ใช่ผลการเล่น\nกำหนด: ${region.label} • ${draft.size}/9 กรอบ\n"+
                        if(issue==null)"กรอบหลักตรวจรูปทรงผ่าน • กดบันทึกเพื่อยืนยันด้วยตนเอง"
                        else "ยังบันทึกกรอบหลักไม่ได้: $issue"
                }
                val canvas=WbCalibrationCanvas(context,preview,draft,{region},::details)
                addView(canvas,LinearLayout.LayoutParams(-1,(260*resources.displayMetrics.density).toInt()))
                val select=ui.button("เลือกพื้นที่ถัดไป",OverlayPanelViews.SURFACE){
                    region=WbRegion.entries[(region.ordinal+1)%WbRegion.entries.size]
                    details();canvas.invalidate()
                }
                addView(select)
                if(preview.proposal!=null)addView(ui.button("ใช้กรอบกระดานที่เสนอ (ยังต้องตรวจ)",OverlayPanelViews.SURFACE){
                    draft[WbRegion.BOARD]=preview.proposal;details();canvas.invalidate()
                })
                addView(ui.button("ล้างกรอบที่เลือก",OverlayPanelViews.SURFACE){
                    draft.remove(region);details();canvas.invalidate()
                })
                addView(ui.button("ลืม calibration ของจอนี้",OverlayPanelViews.SURFACE){
                    store.forget(geometry);draft.clear();details();canvas.invalidate()
                })
                addView(ui.button("บันทึกกรอบหลักที่ตรวจเอง",OverlayPanelViews.ACCENT){
                    val profile=WbCalibration(geometry,1,draft)
                    val issue=profile.issue(preview.bubble)
                    val saved=if(issue==null && owner.isPaused && owner.target()!=null)store.save(geometry,draft) else null
                    if(saved==null){summary="ไม่บันทึก • ${issue?:"กลับเกมแล้วตรวจภาพใหม่"}";status?.text=summary}
                    else{owner.logCalibration(saved);summary="บันทึก calibration revision ${saved.layoutRevision} แล้ว • ยังไม่ใช่การอ่านกระดาน";status?.text=summary}
                    details()
                })
                addView(ui.note("ลากกรอบบนภาพ: BOARD, TRAY, SLOT 1–3 ต้องครบ; SCORE/HIGH SCORE/GAME OVER/RESTART กำหนดเมื่อปรากฏ ไม่ลากเกมจริง\nกรอบแดงคือปุ่มลอยในภาพ • ย้ายปุ่มออกจากพื้นที่ก่อนอ่านใหม่"))
                details()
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
