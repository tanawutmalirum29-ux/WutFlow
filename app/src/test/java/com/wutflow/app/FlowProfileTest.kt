package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class FlowProfileTest {
    private fun profile(nodes:List<FlowNode>,mode:FlowMode=FlowMode.SANDBOX)=FlowProfile("flow-1","Test",mode,nodes)
    @Test fun nestedRepeatAndConditionExecuteInOrder(){
        val p=profile(listOf(
            FlowNode.Repeat(2,listOf(FlowNode.Detect("a"))),
            FlowNode.Wait(100),
            FlowNode.If(FlowPredicate("b"),listOf(FlowNode.Repeat(2,listOf(FlowNode.Detect("c")))))))
        val machine=FlowMachine(p)
        val ids=mutableListOf<String>()
        val result=machine.preview(machine.initial(),detect={ ids.add(it);true })
        assertEquals(FlowStatus.FINISHED,result.status)
        assertEquals(6,result.executed)
        assertEquals(listOf("a","a","b","c","c"),ids)
    }
    @Test fun falseConditionSkipsBodyAndContinues(){
        val machine=FlowMachine(profile(listOf(
            FlowNode.If(FlowPredicate("t-1"),listOf(FlowNode.Detect("t-2"))),
            FlowNode.Wait(120))))
        val next=machine.step(machine.initial()){false}
        assertEquals("CONDITION_FALSE",next.lastMessage);assertEquals(2,next.pc)
        assertEquals(120,machine.step(next).waitMs)
    }
    @Test fun unknownDetectionStopsEvenWhenExpectedFalse(){
        val machine=FlowMachine(profile(listOf(
            FlowNode.If(FlowPredicate("t-1",false),listOf(FlowNode.Wait(300))),
            FlowNode.Detect("t-2")),FlowMode.OBSERVE_ONLY))
        val next=machine.step(machine.initial()){null}
        assertEquals(FlowStatus.UNKNOWN,next.status)
        assertEquals(0,next.executed)
        assertSame(next,machine.step(next){true})
    }
    @Test fun observedDetectionAndWaitExposeDuration(){
        val machine=FlowMachine(profile(listOf(FlowNode.Detect("t-1"),FlowNode.Wait(750)),FlowMode.OBSERVE_ONLY))
        val next=machine.step(machine.initial()){true}
        assertEquals("TEMPLATE_FOUND",next.lastMessage)
        val last=machine.step(next)
        assertEquals(750,last.waitMs)
        assertEquals(FlowStatus.FINISHED,last.status)
    }
    @Test fun detectionFailureIsUnknown(){
        val machine=FlowMachine(profile(listOf(FlowNode.Detect("t-1"))))
        assertEquals(FlowStatus.UNKNOWN,machine.step(machine.initial()){error("Missing template")}.status)
    }
    @Test fun retiredActionsNeverPartiallyLoad(){
        val old="""{"version":1,"id":"old","name":"Old","mode":"SANDBOX","nodes":[{"type":"wait","ms":100},{"type":"action","action":"PLANT"}]}"""
        assertNull(FlowJson.decode(old))
    }
    @Test fun cancellationAndPreviewKeepLiveState(){
        val machine=FlowMachine(profile(listOf(FlowNode.Tap(22,33),FlowNode.Wait(100))))
        val initial=machine.initial()
        val result=machine.preview(initial)
        assertNull(initial.gesture);assertNotNull(result.gesture)
        val stop=machine.stop(machine.step(initial))
        assertEquals(FlowStatus.STOPPED,stop.status);assertSame(stop,machine.step(stop))
        assertEquals(FlowStatus.STOPPED,machine.preview(initial,cancelled={true}).status)
    }
    @Test fun normalizedGesturesStayInLocalTrace(){
        val machine=FlowMachine(profile(listOf(FlowNode.Tap(100,200),FlowNode.Swipe(0,1000,1000,0,200))))
        val start=machine.initial();val tap=machine.step(start);val swipe=machine.step(tap)
        assertEquals(GestureTrace(100,200,100,200,false),tap.gesture)
        assertEquals(GestureTrace(0,1000,1000,0,true),swipe.gesture)
        assertNull(start.gesture)
    }
    @Test fun validatesBoundsAndRejectsObservationActions(){
        assertFalse(FlowCompiler.validate(profile(listOf(FlowNode.Tap(1001,0)))).valid)
        assertFalse(FlowCompiler.validate(profile(listOf(FlowNode.Tap(10,20)),FlowMode.OBSERVE_ONLY)).valid)
        assertFalse(FlowCompiler.validate(profile(listOf(FlowNode.Repeat(5,listOf(FlowNode.Repeat(5,listOf(FlowNode.Wait(10_000)))))))).valid)
        assertFalse(FlowCompiler.validate(profile(List(49){FlowNode.Tap(10,20)})).valid)
        assertFalse(FlowCompiler.validate(profile(listOf(FlowNode.Repeat(6,emptyList())))).valid)
        assertFalse(FlowCompiler.validate(profile(listOf(FlowNode.Detect("https://external")))).valid)
    }
    @Test fun profileJsonRoundTripAndStrictValidation(){
        val p=profile(listOf(FlowNode.Repeat(3,listOf(FlowNode.Tap(10,20),FlowNode.Wait(100))),
            FlowNode.If(FlowPredicate("read-1",false),listOf(FlowNode.Detect("read-2"))),
            FlowNode.Tap(0,500),FlowNode.Swipe(0,0,1000,1000,200))).copy(name="ทดสอบ")
        val encoded=FlowJson.encode(p)
        assertEquals(p,FlowJson.decode(encoded))
        assertNull(FlowJson.decode(encoded+" garbage"))
        assertNull(FlowJson.decode(encoded.replace("\"version\": 1","\"version\": 9")))
        assertNull(FlowJson.decode(encoded.replace("\"tap\"","\"EXECUTE_SCRIPT\"")))
        assertNull(FlowJson.decode("[".repeat(100)+"]".repeat(100)))
        assertNull(FlowJson.decode(" ".repeat(65_537)))
    }
}
