package com.wutflow.app.block

import android.content.Context
import android.content.Intent
import com.wutflow.app.Game
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.wutflow.app.HarvestAccess
import com.wutflow.app.OverlayPanelViews
import com.wutflow.app.RecordedClip
import com.wutflow.app.RecordingTrace
import com.wutflow.app.ScreenCaptureService
import com.wutflow.app.block.control.WbLiveMode
import com.wutflow.app.block.control.WbControlState
import com.wutflow.app.block.control.WbAssistPace
import java.io.File
import org.json.JSONObject

internal class WbPanel(private val context:Context,private val ui:OverlayPanelViews,
                       private val refresh:()->Unit,private val collapse:()->Unit,private val consent:()->Unit,
                       private val showGuide:(WbPreview)->Boolean,private val requestReview:()->Unit,private val offerClip:(RecordedClip)->Unit) {
    private val prefs=context.getSharedPreferences("wb-settings",Context.MODE_PRIVATE).also{p->
        // Existing video setting was used for diagnosis. Migrate once to the
        // requested image-only default; future explicit video choices persist.
        if(!p.getBoolean("image_discovery_v1",false))p.edit().putBoolean("record_game",false)
            .putBoolean("image_discovery_v1",true).apply()
    }
    private val store=WbCalibrationStore(context.applicationContext)
    private fun pace()=WbAssistPace.load(prefs.getString("assist_pace",null))
    private fun paceControl(owner:WbRuntime?)=ui.button("ความเร็วคิด: ${pace().label} • แตะเปลี่ยน",OverlayPanelViews.SURFACE){
        val next=pace().next();prefs.edit().putString("assist_pace",next.name).apply();owner?.setAssistPace(next);refresh()
    }
    var runtime:WbRuntime?=null
        private set
    private var summary="ยังไม่เริ่ม"
    private var status:TextView?=null
    private var bubble:TextView?=null
    private var pendingMovie:WbRuntime?=null
    private var finishing=false
    private var switchingAuto=false
    private var switchTicket=0L
    private val main=android.os.Handler(android.os.Looper.getMainLooper())
    private var detailsOpen=false
    val compact get()=!detailsOpen
    private var manualOpen=false
    private var review:WbShapeReview?=null
    private var idleReview:WbShapeReview?=null
    private var idleReviewProfile:String?=null
    private val presented=mutableSetOf<String>()
    val isReviewing get()=review!=null || idleReview!=null
    fun dismissReview(){review=null;idleReview=null;idleReviewProfile=null}
    fun beginReview(manual:Boolean=false):Boolean {
        val owner=runtime?:return false
        if(review!=null || owner.record || owner.target()==null)return false
        val next=owner.pendingReview(if(manual)emptySet()else presented,automatic=!manual)?:return false
        if(!owner.markShapePrompted(next.record.shape.id))return false
        review=next;presented+=next.record.shape.id
        detailsOpen=false;manualOpen=false
        owner.pause()
        return true
    }

    private var draftGeometry:WbGeometry?=null
    private val draft=linkedMapOf<WbRegion,WbRect>()
    private val core=listOf(WbRegion.BOARD,WbRegion.TRAY,WbRegion.SLOT_1,WbRegion.SLOT_2,WbRegion.SLOT_3)
    private var region=WbRegion.BOARD
    fun detach(){status=null;bubble=null}
    fun close(){switchTicket++;switchingAuto=false;runtime?.close();runtime=null;dismissReview();presented.clear();draft.clear();draftGeometry=null;detach()}
    fun pause(){detailsOpen=false;manualOpen=false;review=null;runtime?.pause()}
    fun end(message:String,fromCapture:Boolean=false){
        val owner=runtime?:return
        runtime=null
        finishing=owner.record && (fromCapture || ScreenCaptureService.active)
        pendingMovie=owner.takeIf{finishing}
        owner.close()
        draft.clear();draftGeometry=null;detailsOpen=false;manualOpen=false;review=null;presented.clear()
        summary=if(finishing)"กำลังบันทึกคลิปในเครื่อง…" else message
        refresh()
    }
    fun movieFinished(owner:WbRuntime,clip:RecordedClip?):Boolean {
        if(pendingMovie!==owner)return false
        pendingMovie=null;finishing=false
        summary=if(clip==null)owner.captureFailure?.let{"คลิปหยุด • "+it}?:"ไม่มีคลิปที่ยืนยันได้ • ไม่เผยแพร่" else "คลิปและรายงานพร้อมส่ง"
        return true
    }
    fun uploadStatus(message:String){summary=message;status?.text=message}
    private fun update(message:String){
        summary=message;status?.text=message;refreshBubble()
        // Image discovery is continuous; never interrupt normal play with a shape prompt.
        // The manual review button and idle review retain the confirmation path.
    }
    private fun refreshBubble(){
        bubble?.apply {
            text=when {
                runtime==null -> "WB"
                runtime?.isPaused==true -> "WB ▶"
                runtime?.controlStatus?.state==WbControlState.SAFE_PAUSE -> "WB !"
                runtime?.awaitingAutoStart==true -> "WB A…"
                runtime?.controlStatus?.mode==WbLiveMode.AUTO_PLAY -> "WB A"
                runtime?.controlStatus?.mode==WbLiveMode.ASSIST -> runtime?.controlStatus?.suggestion?.let{a->"${a.slot+1} ▷\n${a.y+1},${a.x+1}"}?:if(summary.contains("กำลังอ่าน"))"WB\nอ่าน" else when(runtime?.controlStatus?.state){WbControlState.PLANNING->"WB\nคิด";WbControlState.WAIT_REFILL->"WB\nรอชุด";else->"WB\nอ่าน"}
                (runtime?.pendingShapes?:0)>0 -> "WB +${runtime?.pendingShapes}"
                runtime?.currentCalibration==true -> "WB ✓"
                else -> "WB …"
            }
            contentDescription=if(runtime?.isPaused==true) "WB • $summary • แตะเพื่อกลับไปเล่น" else "WB • $summary • แตะเพื่อดูสถานะ"
        }
    }
    fun bindBubble(view:TextView){
        bubble=view;view.textSize=12f;view.setPadding(0,0,0,0);refreshBubble()
    }
    private fun start(candidate:WbCaptureTarget?,assist:Boolean=false,auto:Boolean=false) {
        if(finishing || switchingAuto || runtime!=null)return
        if(candidate==null){
            val launched=runCatching{
                val intent=context.packageManager.getLaunchIntentForPackage(Game.BLOCK.packageName)?:return@runCatching false
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));true
            }.getOrDefault(false)
            if(launched){summary="เปิด Block Blast! แล้ว • แตะ WB เพื่อเริ่มเก็บ";collapse()}
            else{summary="ไม่พบ Block Blast! (com.block.juggle) • เปิดเกมและสิทธิ์ Accessibility ก่อน";refresh()}
            return
        }
        val target=HarvestAccess.wbTarget(candidate.geometry.packageId)
        if(target==null || target.geometry!=candidate.geometry){
            summary="เกมด้านหน้าเปลี่ยน • ตรวจชื่อเกมแล้วกดเริ่มอีกครั้ง";refresh();return
        }
        if(ScreenCaptureService.captureInProgress || ScreenCaptureService.active){
            summary="ปิดการจับภาพของเกมเดิมก่อน";refresh();return
        }
        // The shared recording checkbox is explicit for all modes.
        // Auto always collects full-board photos, even if video is off.
        val record=prefs.getBoolean("record_game",false)
        if(record && target.geometry.viewport!=WbRect(0.0,0.0,1.0,1.0)){
            summary="ปิดติ๊กอัดคลิปก่อน • เกมไม่เต็มจอ";refresh();return
        }
        runtime=WbRuntime(context.applicationContext,target.geometry.packageId,record,::update,
            fullBoardPhotos=auto||prefs.getBoolean("full_board_photos",false))
        runtime?.setAssistPace(pace())
        if(auto){
            if(runtime?.armResearchAuto(target.geometry,prefs.getInt("research_lift_trim_v2",0)/2.0)!=true){
                runtime?.close();runtime=null;summary="เริ่ม Auto ไม่ได้ • ตรวจสิทธิ์และหน้าต่างเกม";refresh();return
            }
        }else if(assist)runtime?.startAssist()
        WbCloudQueue.reconcileConfirmed(context)
        draft.clear();draftGeometry=null;region=WbRegion.BOARD
        detailsOpen=false;manualOpen=false;review=null;presented.clear()
        summary=if(auto)"Auto • ขอสิทธิ์จับภาพเกม "+(if(record)"(อัดคลิป+รายงาน)" else "(ภาพ+รายงาน)") else "กำลังเปิดสิทธิ์อ่านภาพ…";consent()
    }
    /** Reuse a strict image-only capture only when it already collects full
     * board/tray photos. Otherwise stop the old non-video session before
     * requesting new Android projection consent, without arming any input.
     * Explicit button request is not persisted and cannot survive stop/close. */
    private fun startAutoFromActive(owner:WbRuntime){
        if(owner!==runtime||owner.record||switchingAuto)return
        val target=HarvestAccess.wbTarget(Game.BLOCK.packageName)?:run{
            summary="กลับเข้าเกมที่ยืนยันก่อนเริ่ม Auto";refresh();return
        }
        if(owner.fullBoardPhotos&&!ScreenCaptureService.cleanObservation){
            if(owner.resume()&&owner.armResearchAuto(target.geometry,prefs.getInt("research_lift_trim_v2",0)/2.0)){
                detailsOpen=false;collapse()
            }else{summary="เริ่ม Auto ไม่ได้ • กลับเข้าเกมก่อน";refresh()}
            return
        }
        end("กำลังขอสิทธิ์ Auto ใหม่…")
        switchingAuto=true
        val ticket=++switchTicket
        refresh()
        ScreenCaptureService.stopSession(context)
        fun awaitStopped(attempt:Int){
            if(ticket!=switchTicket||!switchingAuto||runtime!=null||Game.selected(context)!=Game.BLOCK)return
            if(ScreenCaptureService.active||ScreenCaptureService.captureInProgress||ScreenCaptureService.cleanObservation){
                if(attempt<20)main.postDelayed({awaitStopped(attempt+1)},150)
                else {switchingAuto=false;summary="ปิดจับภาพเดิมไม่สำเร็จ • กดเริ่ม Auto ใหม่";refresh()}
                return
            }
            switchingAuto=false
            val current=HarvestAccess.wbTarget(Game.BLOCK.packageName)
            if(current?.geometry!=target.geometry){summary="หน้าต่างเกมเปลี่ยน • กดเริ่ม Auto ใหม่";refresh();return}
            start(current,auto=true)
        }
        main.postDelayed({awaitStopped(0)},200)
    }
    private fun resume(owner:WbRuntime){
        if(owner.resume()) {detailsOpen=false;manualOpen=false;review=null;collapse()}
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
        val item=review
        if(owner!=null&&item!=null){
            if(owner.target()!=null)addView(reviewCard(owner,item))
            else addView(ui.note("กลับเข้าเกมที่ยืนยันแล้วก่อน • ยังไม่ตัดสินรูปร่าง"))
            return@apply
        }
        addView(ui.note(summary,true).also{status=it})
        if(owner==null){
            if(switchingAuto){
                addView(ui.button("ยกเลิกเริ่ม Auto",OverlayPanelViews.SURFACE){
                    switchTicket++;switchingAuto=false;summary="ยกเลิกเริ่ม Auto แล้ว";refresh()
                })
                return@apply
            }
            val candidate=HarvestAccess.wbTarget(null)
            val profile=candidate?.geometry?.packageId
            val local=profile?.let{WbShapeRegistryStore(context.applicationContext,it)}
            val snapshot=local?.snapshot()
            if(!finishing){WbClipStore.latestUnsent(context)?.let{clip->addView(ui.button("ส่งคลิปและรายงานล่าสุด",OverlayPanelViews.SURFACE){offerClip(clip)})}}
            if(!finishing && local!=null && profile!=null){
                val item=idleReview?.takeIf{idleReviewProfile==profile}
                if(item!=null){
                    idleReview=item;idleReviewProfile=profile
                    addView(shapeCard(item){choice->
                        if(HarvestAccess.wbTarget(profile)!=null && local.review(item.record.shape.id,choice,System.currentTimeMillis())!=null){
                            idleReview=null;idleReviewProfile=null
                            if(choice==WbShapeStatus.CONFIRMED)WbCloudQueue.reconcileConfirmed(context)
                            refresh()
                        }else{summary="บันทึกไม่ได้ • กลับเข้าเกมเดิม";refresh()}
                    })
                    return@apply
                }
                addView(ui.note("ยืนยัน ${snapshot?.confirmedCount?:0} แบบ • รอตรวจ ${snapshot?.pendingCount?:0} แบบ"))
                if((snapshot?.pendingCount?:0)>0)addView(ui.button("ตรวจรูปร่างที่รอ",OverlayPanelViews.ACCENT){
                    idleReview=local.pendingReview(emptySet(),false)?.takeIf{local.markPrompted(it.record.shape.id,System.currentTimeMillis())!=null}
                    idleReviewProfile=profile;refresh()
                })
            }
            addView(ui.note(if(candidate==null)"เปิดเกม Block Puzzle และเปิดสิทธิ์ Accessibility"
                else "เกมด้านหน้า: ${candidate.geometry.packageId}\nเลือกเล่นเองหรือให้ WB ช่วย"))
            if(!finishing&&candidate!=null){
                addView(ui.recordingCheckbox(prefs,refresh))
                addView(ui.button("เริ่มเล่นอัตโนมัติ • Auto",OverlayPanelViews.ACCENT){start(candidate,auto=true)})
                addView(ui.note("ลากเมื่อยืนยันแผนครบ • เก็บภาพ+รายงาน Auto ทุกครั้ง • ติ๊กอัดคลิปหากต้องการวิดีโอ • แตะ WB เพื่อหยุด"))
                addView(android.widget.CheckBox(context).apply{
                    text="แคปกระดาน + ถาดครบ 3 ชิ้น อัตโนมัติ"
                    setTextColor(android.graphics.Color.WHITE);textSize=14f
                    buttonTintList=android.content.res.ColorStateList.valueOf(OverlayPanelViews.ACCENT)
                    isChecked=prefs.getBoolean("full_board_photos",false)
                    setOnCheckedChangeListener{_,value->prefs.edit().putBoolean("full_board_photos",value).apply();refresh()}
                })
                addView(ui.note("ถ้าเลือก จะเก็บภาพเฉพาะถาดเต็มที่อ่านได้พร้อมกระดาน และส่ง Cloud อัตโนมัติเมื่อเปิดซิงก์ • ไม่ต้องอัดคลิป"))
                addView(ui.note("ติ๊กอัดคลิปก่อนเริ่มได้ทุกโหมด รวม Auto • ถ้าไม่ติ๊ก Auto ยังส่งภาพและรายงานการทำงาน"))
            }
            addView(ui.button(if(candidate==null)"เปิด Block Blast!" else "เริ่มช่วยวาง (เงา)",OverlayPanelViews.ACCENT){start(candidate,assist=true)}.apply{isEnabled=!finishing})
            if(candidate!=null)addView(paceControl(null))
            if(candidate!=null)addView(ui.button("เริ่มเก็บบล็อกอย่างเดียว",OverlayPanelViews.SURFACE){start(candidate)}.apply{isEnabled=!finishing})
            if(!finishing){
                addView(WbCloudQueue.controls(context,ui,refresh))
                addView(ui.note("เก็บบล็อก กระดานและผลการวางที่ยืนยันได้อัตโนมัติ • ส่ง Cloud เมื่อเปิดซิงก์ • ไม่ต้องอัดคลิป"))
            }
        }else{
            if(owner.fullBoardPhotos)addView(ui.note("แคปกระดาน + ถาดครบ 3 ชิ้น • เปิดใช้งาน"))
            addView(ui.button("กลับไปเล่น",OverlayPanelViews.ACCENT){resume(owner)})
            if(owner.record)addView(ui.note("กำลังอัดคลิป • ถ้าต้องการเปลี่ยนโหมด ให้หยุดคลิปก่อนแล้วเริ่ม Auto ใหม่"))
            if(!owner.record){
                val freshConsent=!owner.fullBoardPhotos||ScreenCaptureService.cleanObservation
                addView(ui.button(if(freshConsent)"เริ่ม Auto • ขอสิทธิ์ใหม่" else "เริ่มเล่นอัตโนมัติ • Auto",OverlayPanelViews.ACCENT){
                    startAutoFromActive(owner)
                })
                addView(ui.note("Auto เก็บภาพทุกชุด • หยุดเมื่อยืนยันผลไม่ได้ • ไม่ซื้อหรือกดโฆษณา"))
            }
            run {
                addView(paceControl(owner))
                if(owner.controlStatus.mode!=WbLiveMode.ASSIST)addView(ui.button("ช่วยวาง (เงา)",OverlayPanelViews.ACCENT){
                    if(owner.resume() && owner.startAssist()) {detailsOpen=false;collapse()}
                    else {summary="กลับเข้าเกมก่อน";refresh()}
                })else addView(ui.button("เก็บข้อมูลอย่างเดียว",OverlayPanelViews.SURFACE){owner.stopInput();resume(owner)})
            }
            addView(ui.button("หยุด WB",OverlayPanelViews.SURFACE){
                end("หยุดแล้ว");ScreenCaptureService.stopSession(context)
            })
            addView(ui.button(if(detailsOpen)"ซ่อนรายละเอียด" else "ดูกรอบ / รายละเอียด",OverlayPanelViews.SURFACE){
                detailsOpen=!detailsOpen;if(!detailsOpen)manualOpen=false;refresh()
            })
            if(detailsOpen){
                addView(ui.note("อ่านภาพ ${owner.frameCount} ภาพ • "+if(owner.fullBoardPhotos)
                    "ภาพกระดาน+ถาด ${owner.fullBoardPhotoCount} ภาพ (บันทึกในเครื่อง)" else "ภาพถาดที่บันทึก ${owner.traySnapshotCount}"))
                addView(ui.note(if(owner.shapeStoreAvailable)
                    "ยืนยัน ${owner.confirmedShapes} แบบ • รอตรวจ ${owner.pendingShapes} แบบ • พบชุดต่างกัน ${owner.observedShapeBatches} ครั้ง"
                    else "เปิดคลังรูปร่างไม่ได้ • ไม่บันทึกทับข้อมูลเดิม"))
                addView(WbCloudQueue.controls(context,ui,refresh))
                addView(ui.note("สมอง: "+(owner.activeModelVersion?.let{"รุ่น $it"}?:"รอข้อมูลและการตรวจสอบ")+" • "+owner.controlStatus.message))
                addView(ui.note("Cloud ยืนยัน "+owner.cloudShapeCount+" แบบ • "+owner.knowledgeStatus))
                addView(ui.button("ซิงก์ชุดข้อมูล / สมอง",OverlayPanelViews.SURFACE){owner.refreshKnowledge()})
                addView(ui.button("นำเข้าชุดข้อมูลที่ลงนาม",OverlayPanelViews.SURFACE){
                    if(!owner.importKnowledge(false)){summary="เปิดไฟล์ไม่ได้";refresh()}
                })
                if(owner.corpusReady)addView(ui.button("นำเข้าใบอนุญาต Auto",OverlayPanelViews.SURFACE){
                    if(!owner.importKnowledge(true)){summary="ต้องยืนยันหน้าต่างเกมก่อน";refresh()}
                })
                owner.latestSearchTrace()?.let{trace->
                    addView(ui.button("คัดลอกแผนที่คิดจริง",OverlayPanelViews.SURFACE){
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                            .setPrimaryClip(ClipData.newPlainText("WB search trace",trace))
                        status?.text="คัดลอกผลค้นหาจริงแล้ว • เปิดใน WB Research Center"
                    })
                }

                owner.controlStatus.suggestion?.let { a->
                    addView(ui.note("แนะนำบล็อก "+(a.slot+1)+" ไปคอลัมน์ "+(a.x+1)+" แถว "+(a.y+1)))
                }
                addView(ui.note("เล่นเองเพื่อเก็บคะแนนเป็นโหมดทดลอง ใช้กติกาที่เจ้าของยืนยัน • หากลากไม่ตรงจะหยุด ไม่ลองซ้ำ"))
                if(!owner.record)addView(ui.button("ยกบล็อกอัตโนมัติ • ปรับเพิ่ม/ลด ${prefs.getInt("research_lift_trim_v2",0)/2.0} ช่อง",OverlayPanelViews.SURFACE){
                    val old=prefs.getInt("research_lift_trim_v2",0)
                    prefs.edit().putInt("research_lift_trim_v2",if(old>=4)-4 else old+1).apply();refresh()
                })
                addView(ui.note("ช่วยวางเป็นคำแนะนำตามกติกาที่เจ้าของระบุ • ไม่ลากแทน • หยุดเงาเมื่อภาพไม่ชัด"))
                if(owner.corpusReady && !owner.record){
                    if(owner.fieldGateReady)addView(ui.button("Auto แบบใบอนุญาตอุปกรณ์",OverlayPanelViews.ACCENT){
                        if(owner.resume()) {detailsOpen=false;collapse();owner.startAuto()}
                        else {summary="กลับเข้าเกมก่อน";refresh()}
                    })
                    addView(ui.button("กลับโหมดเก็บข้อมูล",OverlayPanelViews.SURFACE){
                        owner.stopInput();resume(owner)
                    })
                }else addView(ui.note("โหมด Auto ที่ผ่านใบอนุญาตยังล็อก • โหมดทดลอง Auto ด้านบนใช้สิทธิ์เริ่มของคุณและตรวจการลากทุกครั้ง"))
                if(owner.pendingShapes>0 && !owner.record)addView(ui.button("ตรวจรูปร่างที่รอ",OverlayPanelViews.ACCENT){
                    if(beginReview(manual=true))refresh()
                })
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
                        addView(ui.note("WB เก็บรูปร่างแต่ละชิ้นที่เห็นได้แม้ถาดไม่ครบ 3 ชิ้น"))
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
    /** One compact decision at a time, using only the private observed piece crop
     * and the orientation-preserving mask. Reading is paused while the overlay
     * is visible. Skip/reject are durable and never prompt again automatically. */
    private fun reviewCard(owner:WbRuntime,item:WbShapeReview)=shapeCard(item){choice->
        if(owner.reviewShape(item.record.shape.id,choice)){
            review=null;resume(owner)
        }else{summary="บันทึกไม่ได้ • ตรวจว่าอยู่ในเกมเดิม";refresh()}
    }
    private fun shapeCard(item:WbShapeReview,choose:(WbShapeStatus)->Unit)=LinearLayout(context).apply {
        orientation=LinearLayout.VERTICAL
        val record=item.record
        addView(ui.note(if(summary.startsWith("บันทึกไม่ได้"))summary else "รูปร่างใหม่ • ตรวจให้ตรงกับภาพจริง",true))
        val visual=LinearLayout(context).apply{
            orientation=LinearLayout.HORIZONTAL
            gravity=Gravity.CENTER
            val dp=resources.displayMetrics.density
            val crop=ImageView(context).apply{
                scaleType=ImageView.ScaleType.FIT_CENTER
                setImageBitmap(BitmapFactory.decodeFile(item.crop.path))
                contentDescription="ภาพบล็อกที่เห็นจริง"
            }
            addView(crop,LinearLayout.LayoutParams(0,(94*dp).toInt(),1f))
            val mask=ui.note(record.shape.rows.joinToString("\n"){row->row.map{if(it=='1')"■"else"·"}.joinToString(" ")},true)
            mask.typeface=Typeface.MONOSPACE;mask.textSize=11f;mask.gravity=Gravity.CENTER
            addView(mask,LinearLayout.LayoutParams(0,(94*dp).toInt(),1f))
        }
        addView(visual)
        val decisions=LinearLayout(context).apply{
            orientation=LinearLayout.HORIZONTAL
            fun decide(label:String,color:Int,choice:WbShapeStatus){
                val button=ui.button(label,color){
                    choose(choice)
                }
                addView(button,LinearLayout.LayoutParams(0,-2,1f))
            }
            decide("ยืนยัน",OverlayPanelViews.ACCENT,WbShapeStatus.CONFIRMED)
            decide("ไม่ตรง",OverlayPanelViews.SURFACE,WbShapeStatus.REJECTED)
            decide("ข้าม",OverlayPanelViews.SURFACE,WbShapeStatus.SKIPPED)
        }
        addView(decisions)
    }
}

/** Save only the paired trace of a finished playable WB clip. The existing
 * private recording provider remains its MP4 owner. No new network route. */
internal object WbClipStore {
    private fun dir(context:Context)=File(context.filesDir,"wb-clips")
    private fun sidecar(context:Context,clip:RecordedClip):File? {
        val name=clip.uri.lastPathSegment?:return null
        if(!name.matches(Regex("WutFlow-[0-9-]+\\.mp4")))return null
        return File(dir(context),"${name}.json")
    }
    fun latestUnsent(context:Context):RecordedClip?=dir(context).listFiles()?.asSequence()
        ?.filter{it.isFile&&it.name.endsWith(".mp4.json") && !File(it.path+".submitted").exists()}
        ?.sortedByDescending{it.lastModified()}?.take(20)?.firstNotNullOfOrNull{f->runCatching{
            require(f.length() in 1..(RecordingTrace.MAX_BYTES.toLong()+4096))
            val j=JSONObject(f.readText());require(j.getInt("schema_version")==1)
            val trace=j.getJSONObject("trace");val settings=trace.getJSONObject("settings")
            require(settings.getString("game_id")=="wb" && settings.getString("mode")=="OBSERVE")
            val uri=android.net.Uri.parse(j.getString("uri"))
            val clip=requireNotNull(RecordedClip.inspect(context,uri,trace.toString()))
            require(sidecar(context,clip)==f && clip.bytes==j.getLong("bytes") && clip.duration==j.getLong("duration_ms"))
            clip
        }.getOrNull()}
    fun markSubmitted(context:Context,clip:RecordedClip){
        sidecar(context,clip)?.let{runCatching{File(it.path+".submitted").writeText("accepted")}}
    }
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
