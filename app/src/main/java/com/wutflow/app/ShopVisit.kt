package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot

/** A single roadside-shop visit. A gesture is never repeated just because
 * its outcome is uncertain. The scheduler calls this only between crop visits. */
internal class ShopVisit(
    private val template:FarmLayoutTemplate,
    private val adReadyAt:()->Long,
    private val calibration:CameraPanCalibration=CameraPanCalibration(),
    private val panReport:(ShopPanVerifier.Result)->Unit={},
    private val scan:(HarvestFrame,ScanBox?,OverlayPoint?)->List<ScanMatch>
) {
    enum class Kind { FIND_PAN, FIND_ZOOM, DISMISS_PICKER, OPEN_SHOP, RESET_LEFT, NEXT_PAGE, COLLECT,
        OPEN_EMPTY, SILO, INVENTORY_TOP, FIRST_ITEM, DECREASE_QUANTITY, SELL, OPEN_AD,
        FREE_PAPER, CREATE_AD, CLOSE_NEW, CLOSE_EDIT, CLOSE_BOARD }
    sealed class Step {
        data class Act(val kind:Kind,val path:List<OverlayPoint>,val pinch:Pinch?=null,val markCooldown:Boolean=false):Step()
        data class Again(val status:String):Step()
        data class End(val message:String,val recheckMs:Long=60_000L,val halt:Boolean=false,val needsView:Boolean=false):Step()
    }
    private enum class Phase { FIND, RESET_LEFT, SWEEP, INVENTORY, SELECTED, AD, AD_DIALOG, CLOSING, ABORT }
    private data class Pending(val kind:Kind,val reading:ShopVision.Reading,val at:Long,val slot:OverlayPoint?=null)
    private var phase=Phase.FIND
    private var pending:Pending?=null
    private var lastReading:ShopVision.Reading?=null
    private var stableKey:String?=null
    private var stable=0
    private var begun=0L
    private var unknownSince=0L
    private var noExcess=false
    private var topReady=false
    private var expectedStock:Int?=null
    private var selectedSlot:OverlayPoint?=null
    private val attemptedAds=mutableSetOf<Pair<Int,Int>>()
    private var retryOtherAd=false
    private var hasListings=false
    private var sold=0
    private var collected=0
    private var navigated=0
    private var noMotion=0
    private val panVerifier=ShopPanVerifier()
    private var scanCount=0
    private var oldFarm:HarvestFrame?=null
    private var lastPanStart:OverlayPoint?=null
    private var expectedDrag:OverlayPoint?=null
    private var returnMessage:String?=null
    private var deferAd=false
    private var leftForAd=false
    private var adBacktracked=false
    private var lastAction:Step.Act?=null
    private var adDone=false
    @Volatile private var yieldRequested=false
    private var yielded=false
    fun requestYield(){yieldRequested=true}
    private fun finish(message:String=returnMessage?:summary,halt:Boolean=false)=Step.End(message,if(yielded&&!halt)0L else 60_000L,halt)
    private var candidateTarget:ScanMatch?=null
    private var candidateTray: OverlayPoint? = null
    private val lawn = calibration.lawn
    private var beforeZoom:HarvestFrame?=null
    private var matched=0
    private val target=template.points.singleOrNull{it.id=="building.shop"&&!it.field}
    var nextAdAt:Long?=null
        private set
    val summary get()="ขาย $sold ช่อง • รับเงิน $collected ช่อง"
    /** No price/type rule: the user's regular game price is left untouched. */
    companion object {
        fun quantity(stock:Int?):Int?=stock?.takeIf{it>=0}?.let{(it-ShopVision.RESERVE).coerceIn(0,10)}
        fun canAdvertise(now:Long,readyAt:Long,read:ShopVision.Reading)=now>=readyAt&&read.screen==ShopVision.Screen.EDIT&&!read.premium&&!read.advertised&&read.freePaper
    }
    private fun resetStability(){stableKey=null;stable=0}
    private fun stable(r:ShopVision.Reading):Boolean {
        val key=when(r.screen){
            ShopVision.Screen.BOARD->"B:${r.slots.map{Triple(it.center.x/3,it.row,it.state)}}:${r.end}"
            ShopVision.Screen.NEW->"N:${r.stock}:${r.quantity}:${r.silo}:${r.sellEnabled}"
            ShopVision.Screen.EDIT->"E:${r.freePaper}:${r.adEnabled}:${r.advertised}:${r.premium}"
            else->"U"
        }
        if(key==stableKey)stable++ else{stableKey=key;stable=1}
        return stable>=2
    }
    private fun retry(status:String)=Step.Again(status)
    private fun abort(reason:String):Step {returnMessage=reason;phase=Phase.ABORT;pending=null;resetStability();return retry(reason)}
    private fun tap(v:ShopVision.Frame,x:Int,y:Int,kind:Kind,cooldown:Boolean=false):Step =
        if(v.safe(x,y,18)) Step.Act(kind,listOf(v.point(x,y)),markCooldown=cooldown) else retry("เลื่อน W ให้พ้นปุ่ม")
    private fun swipe(v:ShopVision.Frame,right:Boolean,kind:Kind):Step {
        val a=v.point(if(right)240 else 786,303);val b=v.point(if(right)786 else 240,303)
        val corridor=ScanBox(minOf(a.x,b.x)-4,minOf(a.y,b.y)-5,abs(a.x-b.x)+9,11)
        return if(v.safe(if(right)240 else 786,303,12)&&v.safe(if(right)786 else 240,303,12)&&v.mask?.overlaps(corridor)!=true)Step.Act(kind,listOf(a,b)) else retry("เลื่อน W ให้พ้นหน้าร้าน")
    }
    private fun slotTap(v:ShopVision.Frame,s:ShopVision.Slot,kind:Kind):Step {
        val b=ScanBox(s.center.x-12,s.center.y-12,25,25)
        if(!b.fits(v.f.w,v.f.h)||v.mask?.overlaps(b)==true)return retry("เลื่อน W ให้พ้นช่องขาย")
        return Step.Act(kind,listOf(s.center))
    }
    /** Call only after accepted native gesture. A failed/incomplete gesture is
     * handled by the runner; no second click is authorized by a stale result. */
    fun completed(act:Step.Act,now:Long) {
        lastAction=act;resetStability()
        when(act.kind){
            Kind.FIND_PAN,Kind.FIND_ZOOM,Kind.DISMISS_PICKER->{navigated++;scanCount=0;panVerifier.reset();expectedDrag=if(act.kind==Kind.FIND_PAN)OverlayPoint(act.path.last().x-act.path.first().x,act.path.last().y-act.path.first().y) else null;candidateTarget=null;candidateTray=null;matched=0}
            else->{val before=lastReading?:ShopVision.Reading(ShopVision.Screen.UNKNOWN);pending=Pending(act.kind,before,now,act.path.firstOrNull());if(act.kind==Kind.OPEN_EMPTY||act.kind==Kind.COLLECT)selectedSlot=act.path.firstOrNull()}
        }
    }
    /** Recheck UI transition with a newly observed frame before permitting
     * another action. Unknown transitions are not interpreted as success. */
    private fun resolve(r:ShopVision.Reading,p:Pending,now:Long):Step? {
        val old=p.reading
        val changedSlot=p.slot?.let{q->r.slots.minByOrNull { abs(it.center.x-q.x)+abs(it.center.y-q.y) }?.takeIf { abs(it.center.x-q.x)+abs(it.center.y-q.y)<22 }}
        val ok=when(p.kind){
            Kind.OPEN_SHOP->r.screen==ShopVision.Screen.BOARD&&r.slots.isNotEmpty()
            Kind.RESET_LEFT,Kind.NEXT_PAGE->r.screen==ShopVision.Screen.BOARD&&r.slots.isNotEmpty()
            Kind.COLLECT->r.screen==ShopVision.Screen.BOARD&&changedSlot?.state==ShopVision.SlotState.EMPTY
            Kind.OPEN_EMPTY->r.screen==ShopVision.Screen.NEW&&r.quantity==0&&!r.sellEnabled
            Kind.SILO->r.screen==ShopVision.Screen.NEW&&r.silo
            Kind.INVENTORY_TOP->r.screen==ShopVision.Screen.NEW&&r.silo
            Kind.FIRST_ITEM->r.screen==ShopVision.Screen.NEW&&r.quantity?.let{it in 1..10}==true&&r.sellEnabled&&r.stock==expectedStock
            Kind.DECREASE_QUANTITY->r.screen==ShopVision.Screen.NEW&&r.quantity==old.quantity?.minus(1)&&r.stock==expectedStock
            Kind.SELL->r.screen==ShopVision.Screen.BOARD&&selectedSlot?.let{q->r.slots.any{abs(it.center.x-q.x)+abs(it.center.y-q.y)<22&&it.state in setOf(ShopVision.SlotState.LISTED,ShopVision.SlotState.SOLD)}}==true
            Kind.OPEN_AD->r.screen==ShopVision.Screen.EDIT
            Kind.FREE_PAPER->r.screen==ShopVision.Screen.EDIT&&(r.adEnabled||r.premium||r.advertised)
            Kind.CREATE_AD->r.screen==ShopVision.Screen.EDIT&&r.advertised || r.screen==ShopVision.Screen.BOARD
            Kind.CLOSE_NEW,Kind.CLOSE_EDIT->r.screen==ShopVision.Screen.BOARD
            Kind.CLOSE_BOARD->r.screen==ShopVision.Screen.UNKNOWN
            else->false
        }
        if(!ok){if(now-p.at<=3500)return retry("ตรวจผล ${p.kind.name}");return abort("ยืนยันผลไม่ได้ ไม่แตะซ้ำ")}
        pending=null;resetStability()
        when(p.kind){
            Kind.OPEN_SHOP->phase=Phase.RESET_LEFT
            Kind.RESET_LEFT->{phase=if(r.signature==old.signature)Phase.SWEEP else Phase.RESET_LEFT; if(leftForAd&&r.signature==old.signature){phase=Phase.AD;leftForAd=false}}
            Kind.NEXT_PAGE->{phase=if(r.signature==old.signature)Phase.AD else Phase.SWEEP}
            Kind.COLLECT->{collected++;phase=Phase.SWEEP}
            Kind.OPEN_EMPTY->{phase=Phase.INVENTORY;topReady=false;expectedStock=null}
            Kind.SILO->{phase=Phase.INVENTORY;topReady=false}
            Kind.INVENTORY_TOP->{phase=Phase.INVENTORY;topReady=r.signature==old.signature}
            Kind.FIRST_ITEM,Kind.DECREASE_QUANTITY->phase=Phase.SELECTED
            Kind.SELL->{sold++;hasListings=true;phase=Phase.SWEEP;expectedStock=null}
            Kind.OPEN_AD->{phase=Phase.AD_DIALOG;p.slot?.let{attemptedAds+=it.x/10 to it.y/10}}
            Kind.FREE_PAPER->{if(r.premium){deferAd=true;nextAdAt=now+ShopVision.FREE_AD_MS};phase=Phase.AD_DIALOG}
            Kind.CREATE_AD->{adDone=true;phase=if(r.screen==ShopVision.Screen.BOARD)Phase.CLOSING else Phase.AD_DIALOG}
            Kind.CLOSE_NEW->phase=if(returnMessage!=null)Phase.CLOSING else Phase.SWEEP
            Kind.CLOSE_EDIT->{phase=if(retryOtherAd)Phase.AD else Phase.CLOSING;retryOtherAd=false}
            Kind.CLOSE_BOARD->{phase=Phase.CLOSING;return finish()}
            else->Unit
        }
        return retry("ตรวจภาพใหม่")
    }
    fun inspect(f:HarvestFrame,mask:ScanBox?,now:Long):Step = inspectReading(f,mask,now,ShopVision.inspect(f,mask))
    internal fun inspectReading(f:HarvestFrame,mask:ScanBox?,now:Long,r:ShopVision.Reading):Step {
        if(begun==0L)begun=now
        val v=ShopVision.Frame(f,mask)
        lastReading=r
        if(!v.supported)return Step.End("ขนาดภาพร้านไม่รองรับ",120_000L,true)
        if(!stable(r)) {
            candidateTarget=null;candidateTray=null;matched=0
            return retry("ยืนยันหน้าจอ")
        }
        pending?.let{ if(it.kind==Kind.CLOSE_BOARD&&r.screen==ShopVision.Screen.UNKNOWN&&PlantingVision.covered(f)) {if(now-it.at>3500)return Step.End("หน้าต่างยังบังเกม • หยุด",120_000L,true);return retry("รอปิดหน้าร้าน")};return resolve(r,it,now)?:retry("ตรวจผล")}
        if(yieldRequested&&phase !in setOf(Phase.CLOSING,Phase.ABORT)){
            yielded=true;phase=Phase.CLOSING;returnMessage="ถึงเวลาตรวจแปลง • พักงานร้าน"
        }
        if(now-begun>180_000L&&phase !in setOf(Phase.CLOSING,Phase.ABORT)){phase=Phase.ABORT;returnMessage="ร้านยังตรวจไม่ครบ • กลับเข้าคิว"}
        if(phase==Phase.ABORT||phase==Phase.CLOSING){return when(r.screen){
            ShopVision.Screen.NEW->tap(v,870,60,Kind.CLOSE_NEW)
            ShopVision.Screen.EDIT->tap(v,657,68,Kind.CLOSE_EDIT)
            ShopVision.Screen.BOARD->tap(v,863,56,Kind.CLOSE_BOARD)
            ShopVision.Screen.UNKNOWN->finish(halt=PlantingVision.covered(f))
        }}
        if(phase==Phase.FIND){
            // A shop already open when this visit starts has no trusted owner
            // context. Never click stock or a listing. Close it and navigate.
            if(r.screen!=ShopVision.Screen.UNKNOWN)return when(r.screen){
                ShopVision.Screen.BOARD->tap(v,863,56,Kind.CLOSE_BOARD).let{if(it is Step.Act) it.copy(kind=Kind.DISMISS_PICKER) else it}
                ShopVision.Screen.NEW->tap(v,870,60,Kind.DISMISS_PICKER)
                ShopVision.Screen.EDIT->tap(v,657,68,Kind.DISMISS_PICKER)
                else->retry("ตรวจจอ")
            }
            return findShop(f,mask,now)
        }
        if(r.screen==ShopVision.Screen.UNKNOWN){if(unknownSince==0L)unknownSince=now;return if(now-unknownSince>3500)Step.End("หน้าร้านไม่ชัด • ไม่แตะต่อ",90_000L,true)else retry("รอหน้าร้าน")}
        unknownSince=0
        when(phase){
            Phase.RESET_LEFT->{if(r.screen!=ShopVision.Screen.BOARD)return abort("หน้าร้านเปลี่ยน");return swipe(v,true,Kind.RESET_LEFT)}
            Phase.SWEEP->{
                if(r.screen!=ShopVision.Screen.BOARD)return abort("หน้าร้านเปลี่ยน")
                if(r.slots.isEmpty())return abort("ยังอ่านช่องร้านไม่ได้")
                val order=r.slots.sortedWith(compareBy<ShopVision.Slot>{it.column}.thenBy{it.row})
                order.firstOrNull{it.state==ShopVision.SlotState.SOLD}?.let{return slotTap(v,it,Kind.COLLECT)}
                if(!noExcess)order.firstOrNull{it.state==ShopVision.SlotState.EMPTY}?.let{return slotTap(v,it,Kind.OPEN_EMPTY)}
                hasListings=hasListings||order.any{it.state==ShopVision.SlotState.LISTED}
                if(!r.end)return swipe(v,false,Kind.NEXT_PAGE)
                phase=Phase.AD;return retry("ตรวจโฆษณา")
            }
            Phase.INVENTORY->{
                if(r.screen!=ShopVision.Screen.NEW||r.quantity!=0||r.sellEnabled)return abort("เมนูสร้างรายการไม่ตรง")
                if(!r.silo){if(r.siloTab)return tap(v,130,180,Kind.SILO);return abort("ยังยืนยันยุ้งฉางไม่ได้")}
                if(!topReady){val a=v.point(330,172);val b=v.point(330,506);if(v.safe(330,172,20)&&v.safe(330,506,20)&&mask?.overlaps(ScanBox(a.x-8,a.y,17,b.y-a.y+1))!=true)return Step.Act(Kind.INVENTORY_TOP,listOf(a,b));return retry("เลื่อน W ให้พ้นรายการ")}
                val stock=r.stock?:return abort("อ่านจำนวนชิ้นแรกไม่ชัด • ไม่ขาย")
                val qty=quantity(stock)?:return abort("อ่านจำนวนไม่ชัด")
                if(qty==0){noExcess=true;return tap(v,870,60,Kind.CLOSE_NEW)}
                expectedStock=stock
                return tap(v,254,148,Kind.FIRST_ITEM)
            }
            Phase.SELECTED->{
                if(r.screen!=ShopVision.Screen.NEW||!r.silo||r.stock!=expectedStock||!r.sellEnabled||!r.listingSafe)return abort("จำนวนหรือเมนูเปลี่ยน • ไม่ขาย")
                val desired=quantity(expectedStock)?.takeIf{it>0}?:return abort("เหลือสินค้าไม่พอ")
                val q=r.quantity?:return abort("อ่านจำนวนที่จะขายไม่ชัด")
                if(q>desired)return tap(v,637,162,Kind.DECREASE_QUANTITY)
                if(q!=desired)return abort("จำนวนขายไม่ตรง")
                // Price remains untouched; native enabled sell button, verified
                // first item, quantity and stock all agree on a fresh screen.
                return tap(v,728,539,Kind.SELL)
            }
            Phase.AD->{
                if(r.screen!=ShopVision.Screen.BOARD)return abort("หน้าร้านเปลี่ยน")
                if(now<adReadyAt()||adDone){phase=Phase.CLOSING;return retry("กลับเข้าคิว")}
                val listed=r.slots.firstOrNull{it.state==ShopVision.SlotState.LISTED&&(it.center.x/10 to it.center.y/10) !in attemptedAds}
                if(listed!=null){return slotTap(v,listed,Kind.OPEN_AD)}
                if(hasListings&&!adBacktracked&&r.end){adBacktracked=true;leftForAd=true;attemptedAds.clear();phase=Phase.RESET_LEFT;return swipe(v,true,Kind.RESET_LEFT)}
                phase=Phase.CLOSING;return retry("ไม่มีสินค้าที่ลงโฆษณาได้")
            }
            Phase.AD_DIALOG->{
                if(r.screen!=ShopVision.Screen.EDIT){if(r.screen==ShopVision.Screen.BOARD&&adDone){phase=Phase.CLOSING;return retry("กลับเข้าคิว")};return abort("หน้าโฆษณาเปลี่ยน")}
                if(r.premium){nextAdAt=now+ShopVision.FREE_AD_MS;deferAd=true;return tap(v,657,68,Kind.CLOSE_EDIT)}
                if(r.advertised||adDone||deferAd||now<adReadyAt()){retryOtherAd=r.advertised&&!adDone&&!deferAd&&now>=adReadyAt();return tap(v,657,68,Kind.CLOSE_EDIT)}
                // Only after positively verified free newspaper was selected can
                // the enabled create button be clicked. Never the cost badge.
                if(lastAction?.kind==Kind.FREE_PAPER&&r.adEnabled&&!r.premium&&!r.advertised)return tap(v,504,387,Kind.CREATE_AD,true)
                if(canAdvertise(now,adReadyAt(),r))return tap(v,590,284,Kind.FREE_PAPER)
                return tap(v,657,68,Kind.CLOSE_EDIT)
            }
            else->return retry("ตรวจร้าน")
        }
    }
    private fun findShop(f:HarvestFrame,mask:ScanBox?,now:Long):Step {
        if(target==null)return Step.End("ยังไม่มีร้านริมทางในผัง AI",120_000L,true)
        if(PlantingVision.covered(f))return if(now-begun>5000)Step.End("มีหน้าต่างบัง • ไม่แตะ",120_000L,true)else retry("รอภาพเกม")
        val picker=CameraPanSafety.picker(f,mask)?:SowResultEvidence.growthPanel(f)
        if(picker!=null){val p=CameraPanSafety.dismissPoint(f,mask,emptyList(),picker);return if(p!=null)Step.Act(Kind.DISMISS_PICKER,listOf(p))else retry("รอปิดเมนู")}
        if (SeedMenuPager.panelVisible(f)) return Step.End("ยังมีเมนูเมล็ดบังฟาร์ม",60_000L)
        var zoomAt:OverlayPoint?=null
        if(expectedDrag!=null&&oldFarm!=null){
            val evidence=panVerifier.observe(requireNotNull(oldFarm),f,mask,requireNotNull(expectedDrag))
            if(evidence != ShopPanVerifier.Result.Waiting) panReport(evidence)
            when(evidence) {
                ShopPanVerifier.Result.Waiting -> return retry("ตรวจว่ากล้องหยุดเลื่อนแล้ว")
                ShopPanVerifier.Result.Unverified -> return Step.End("ยืนยันการเลื่อนหาร้านไม่ได้ • จัดมุมมองใหม่",60_000L,needsView=true)
                ShopPanVerifier.Result.Stationary -> { noMotion++;zoomAt=lastPanStart }
                is ShopPanVerifier.Result.Confirmed -> {
                    calibration.observe(requireNotNull(expectedDrag),evidence.motion,evidence.extended)
                    noMotion=0
                }
            }
            expectedDrag=null
            if(noMotion>=3)return Step.End("เลื่อนหาร้านไม่สำเร็จ • จัดมุมมองใหม่",60_000L,needsView=true)
        }
        beforeZoom?.let { prior ->
            if (ScreenCameraMotion.stationary(prior,f,mask)) lawn.reject(f,false)
            beforeZoom=null
        }
        val hits=scan(f,mask,null)
        val fit=WheatMapNavigator.readyFit(template,hits.filter{it.label.id!="building.shop"},f)
        val direct=hits.singleOrNull { it.label.id=="building.shop"&&it.score>=.90&&it.box.hint==ScanHint.OBJECT&&it.box.expectedId=="building.shop"&&it.box.fits(f.w,f.h)&&mask?.overlaps(it.box)!=true }
        val obstacles=hits.map{it.box}+CameraPanSafety.mappedObstacles(template,fit,f)
        fun zoom(at:OverlayPoint?):Step {
            val pinch=FarmCamera.pinch(f,mask,obstacles,false,at,fit,lawn)
                ?:return Step.End("ไม่มีแนวซูมปลอดภัย • ซูมออกเองก่อนเริ่มใหม่",60_000L,needsView=true)
            oldFarm=null
            beforeZoom=f
            return Step.Act(Kind.FIND_ZOOM,emptyList(),pinch)
        }
        // The current shop must agree with multiple observed anchors in the
        // owner's permanent map. The center of its box can be a floating sign.
        val own = direct != null && fit != null && fit.anchors>=2 &&
            hypot(direct.box.x+direct.box.w*.5-fit.x(target),direct.box.y+direct.box.h*.5-fit.y(target))<=fit.scale*.32
        if (own) {
            val tray = ShopTray.locate(f,direct.box,mask)
            val last = candidateTray
            if (tray != null) {
                val tolerance=maxOf(3,direct.box.w/22)
                val steady=last!=null && abs(tray.x-last.x)<=tolerance && abs(tray.y-last.y)<=tolerance &&
                    candidateTarget?.box?.iou(direct.box)?.let{it>=.70}==true
                matched=if(steady)matched+1 else 1
                candidateTarget=direct
                candidateTray=tray
                if(matched>=2)return Step.Act(Kind.OPEN_SHOP,listOf(tray))
                return retry("ยืนยันถาดร้านริมทาง")
            }
            if (now-begun>45_000L || navigated>=8) return Step.End("ยังไม่เห็นช่องถาดร้านชัดเจน",60_000L)
        }
        candidateTarget=null;candidateTray=null;matched=0
        if(zoomAt!=null && navigated<8)return zoom(zoomAt)
        scanCount++
        if(scanCount<(if(fit!=null)2 else 3) && !own)return retry("หาร้านริมทางจากผัง")
        val pose=fit?:FarmCamera.bearing(template,hits,f)
        if(pose!=null && navigated<12) {
            val goal=CameraGoal.of(f,target,pose)
            if(hypot(goal.dx,goal.dy)>f.h*.10) {
                val path=WheatMapNavigator.cameraDrag(f,mask,obstacles,emptyList(),hits,emptyList(),-goal.dx,-goal.dy,maxOf(CameraPanCalibration.FIRST_GAIN,calibration.gain))
                if(path!=null){oldFarm=f;lastPanStart=path.first();return Step.Act(Kind.FIND_PAN,path)}
            }
        }
        if (own) return Step.End("ถาดร้านยังถูกบัง • ไม่แตะ",60_000L)
        if(hits.any{it.label.category!="product"} && navigated<8)return zoom(null)
        if(now-begun>45_000L||navigated>=12)return Step.End("ยังหาตำแหน่งร้านไม่เจอ • ตรวจใหม่",60_000L)
        return retry("หาจุดอ้างอิงร้านริมทาง")
    }
}
