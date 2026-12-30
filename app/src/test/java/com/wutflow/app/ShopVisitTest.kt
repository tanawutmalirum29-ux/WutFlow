package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class ShopVisitTest {
    @Test fun reserveIsStrictAndNeverSellsBelow120(){
        assertNull(ShopVisit.quantity(null));assertNull(ShopVisit.quantity(-1))
        for(n in 0..120)assertEquals(0,ShopVisit.quantity(n))
        for(n in 121..129)assertEquals(n-120,ShopVisit.quantity(n))
        for(n in listOf(130,175,172,9999))assertEquals(10,ShopVisit.quantity(n))
    }
    @Test fun freeAdvertisementRequiresVisibleFreeControlAndCooldown(){
        val free=ShopVision.Reading(ShopVision.Screen.EDIT,freePaper=true)
        assertTrue(ShopVisit.canAdvertise(300000,300000,free))
        assertFalse(ShopVisit.canAdvertise(299999,300000,free))
        assertFalse(ShopVisit.canAdvertise(300000,300000,free.copy(premium=true)))
        assertFalse(ShopVisit.canAdvertise(300000,300000,free.copy(advertised=true)))
        assertFalse(ShopVisit.canAdvertise(300000,300000,free.copy(freePaper=false)))
        assertFalse(ShopVisit.canAdvertise(300000,300000,free.copy(screen=ShopVision.Screen.NEW)))
    }
    @Test fun unknownOrCoveredUiDoesNotProvideSaleOrAdActions(){
        val rgb=IntArray(640*360){0x65ad36}
        val f=HarvestFrame(640,360,rgb)
        val r=ShopVision.inspect(f)
        assertEquals(ShopVision.Screen.UNKNOWN,r.screen)
        assertTrue(r.slots.isEmpty());assertNull(r.stock);assertFalse(r.freePaper);assertFalse(r.sellEnabled)
        assertFalse(ShopVision.Frame(f,ScanBox(100,80,200,200)).safe(280,171,40))
    }
    @Test fun lockedSlotsAreNotEmptyOrListed(){
        val s=ShopVision.Slot(OverlayPoint(100,100),ShopVision.SlotState.LOCKED,0,0)
        assertFalse(s.state in setOf(ShopVision.SlotState.EMPTY,ShopVision.SlotState.SOLD,ShopVision.SlotState.LISTED))
    }
    private class VisitHarness {
        val f=HarvestFrame(1024,576,IntArray(1024*576){0x63ae32})
        val point=LayoutPoint("roadside-shop","building.shop","ร้านค้าริมทาง",-5.03,.47,1.24,1.27)
        val cows=listOf(LayoutPoint("cow-1","animal.cow","วัว 1",-4.93,-.48,2.44,1.45),
            LayoutPoint("cow-2","animal.cow","วัว 2",-3.75,.13,2.52,1.43),LayoutPoint("cow-3","animal.cow","วัว 3",-2.58,-.44,2.49,1.46))
        val template=FarmLayoutTemplate("1.7.11",FarmLayoutTemplate.starter.points+cows+point)
        val fit=LayoutFit(900.0,250.0,130.0,4,0.0,true)
        val hits=(cows+point).map{p->val w=(p.w*fit.scale).roundToInt();val h=(p.h*fit.scale).roundToInt()
            val shop=p.id=="building.shop";val id=Identity(p.id,p.name,p.name,if(shop)"building" else "animal",if(shop)Place.SHOP else Place.COW_PEN)
            ScanMatch(ScanBox((fit.x(p)-w*.5).roundToInt(),(fit.y(p)-h*.5).roundToInt(),w,h,if(shop)ScanHint.OBJECT else ScanHint.COW,p.id),id,.96)}
        init { drawStand(f,hits.single{it.label.id=="building.shop"}.box) }
        var now=1_000_000L;var adAt=0L
        val v=ShopVisit(template,{adAt}){_,_,_->hits}
        fun board(vararg states:ShopVision.SlotState,end:Boolean=true,signature:Long=1):ShopVision.Reading {
            val slots=states.mapIndexed{i,state->ShopVision.Slot(OverlayPoint(201+(i/2)*152,224+(i%2)*165),state,i/2,i%2)}
            return ShopVision.Reading(ShopVision.Screen.BOARD,slots,end,signature=signature)
        }
        fun new(stock:Int?,qty:Int=0)=ShopVision.Reading(ShopVision.Screen.NEW,stock=stock,quantity=qty,sellEnabled=qty>0,silo=true,siloTab=true,listingSafe=true,signature=5)
        val world=ShopVision.Reading(ShopVision.Screen.UNKNOWN)
        fun step(r:ShopVision.Reading):ShopVisit.Step {repeat(20){now+=250;val s=v.inspectReading(f,null,now,r);if(s !is ShopVisit.Step.Again)return s};error("No eligible action")}
        fun act(r:ShopVision.Reading,kind:ShopVisit.Kind):ShopVisit.Step.Act {
            val s=step(r);assertTrue(s is ShopVisit.Step.Act);s as ShopVisit.Step.Act;assertEquals(kind,s.kind)
            if(s.markCooldown)adAt=now+ShopVision.FREE_AD_MS
            v.completed(s,now);now+=500;return s
        }
        fun open(b:ShopVision.Reading){act(world,ShopVisit.Kind.OPEN_SHOP);act(b,ShopVisit.Kind.RESET_LEFT)}
    }
    @Test fun collectsSoldThenListsOnlySurplusAndVisitsNextPage(){
        val h=VisitHarness();val first=h.board(ShopVision.SlotState.SOLD,ShopVision.SlotState.EMPTY,end=false)
        h.open(first);h.act(first,ShopVisit.Kind.COLLECT)
        val empty=h.board(ShopVision.SlotState.EMPTY,ShopVision.SlotState.EMPTY,end=false)
        h.act(empty,ShopVisit.Kind.OPEN_EMPTY);h.act(h.new(121),ShopVisit.Kind.INVENTORY_TOP);h.act(h.new(121),ShopVisit.Kind.FIRST_ITEM)
        for(q in 10 downTo 2)h.act(h.new(121,q),ShopVisit.Kind.DECREASE_QUANTITY)
        h.act(h.new(121,1),ShopVisit.Kind.SELL)
        val listed=h.board(ShopVision.SlotState.LISTED,ShopVision.SlotState.EMPTY,end=false)
        h.act(listed,ShopVisit.Kind.OPEN_EMPTY);h.act(h.new(120),ShopVisit.Kind.INVENTORY_TOP)
        h.act(h.new(120),ShopVisit.Kind.CLOSE_NEW);h.act(listed,ShopVisit.Kind.NEXT_PAGE)
        val second=h.board(ShopVision.SlotState.LISTED,ShopVision.SlotState.LOCKED,signature=2)
        h.act(second,ShopVisit.Kind.OPEN_AD)
        val paid=ShopVision.Reading(ShopVision.Screen.EDIT,freePaper=false,premium=true)
        h.act(paid,ShopVisit.Kind.CLOSE_EDIT);h.act(second,ShopVisit.Kind.CLOSE_BOARD)
        val end=h.step(h.world) as ShopVisit.Step.End;assertFalse(end.halt);assertEquals(60000L,end.recheckMs);assertTrue(end.message.contains("ขาย 1 ช่อง"));assertTrue(end.message.contains("รับเงิน 1 ช่อง"));assertNotNull(h.v.nextAdAt)
    }
    @Test fun freePaperThenCreateReservesCooldownBeforeGesture(){
        val h=VisitHarness();val full=h.board(ShopVision.SlotState.LISTED,ShopVision.SlotState.LOCKED)
        h.open(full);h.act(full,ShopVisit.Kind.OPEN_AD)
        h.act(ShopVision.Reading(ShopVision.Screen.EDIT,freePaper=true),ShopVisit.Kind.FREE_PAPER)
        val create=h.act(ShopVision.Reading(ShopVision.Screen.EDIT,freePaper=true,adEnabled=true),ShopVisit.Kind.CREATE_AD)
        assertTrue(create.markCooldown);assertTrue(h.adAt>h.now)
        h.act(ShopVision.Reading(ShopVision.Screen.EDIT,advertised=true),ShopVisit.Kind.CLOSE_EDIT)
        h.act(full,ShopVisit.Kind.CLOSE_BOARD);assertTrue(h.step(h.world) is ShopVisit.Step.End)
    }
    @Test fun alreadyInAnUntrustedShopOnlyClosesIt(){
        val h=VisitHarness();val b=h.board(ShopVision.SlotState.LISTED,ShopVision.SlotState.EMPTY)
        val a=h.act(b,ShopVisit.Kind.DISMISS_PICKER);assertEquals(OverlayPoint(863,56),a.path.single())
    }
    @Test fun cropDueInterruptsShopOnlyAfterConfirmedActionThenClosesBothMenus(){
        val h=VisitHarness();val empty=h.board(ShopVision.SlotState.EMPTY,ShopVision.SlotState.EMPTY)
        h.open(empty);h.act(empty,ShopVisit.Kind.OPEN_EMPTY)
        h.v.requestYield()
        // OPEN_EMPTY is in flight: its native result must be verified before
        // yielding, and not a single item/price/ad click may be emitted.
        h.act(h.new(175),ShopVisit.Kind.CLOSE_NEW)
        h.act(empty,ShopVisit.Kind.CLOSE_BOARD)
        val end=h.step(h.world) as ShopVisit.Step.End
        assertFalse(end.halt);assertEquals(0L,end.recheckMs);assertTrue(end.message.contains("ตรวจแปลง"))
    }
}
