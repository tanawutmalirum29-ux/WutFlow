package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

class PoolPredictionLifecycleTest {
    @Test fun deniedConsentDoesNotLoop() {
        val policy=PoolPredictionLifecycle()
        assertTrue(policy.canStart())
        policy.starting()
        policy.captureEnded("ยังไม่ได้อนุญาตอ่านหน้าจอ",true)
        assertFalse(policy.canStart())
    }

    @Test fun explicitRevocationDoesNotReopen() {
        val policy=PoolPredictionLifecycle()
        policy.starting()
        policy.captureEnded("หยุดแคปภาพ: ถอนสิทธิ์",true)
        assertFalse(policy.canStart())
    }

    @Test fun unexpectedLossWhileEnabledRequestsOneOrdinaryRecovery() {
        val policy=PoolPredictionLifecycle()
        policy.starting()
        policy.captureEnded("ไม่พบเฟรมใหม่ • หยุดสังเกต",true)
        assertTrue(policy.canStart())
        policy.starting()
        policy.captureEnded("ไม่พบเฟรมใหม่ • หยุดสังเกต",true)
        assertFalse(policy.canStart())
    }

    @Test fun disabledPredictionDoesNotRestartFromCaptureLoss() {
        val policy=PoolPredictionLifecycle()
        policy.starting()
        policy.captureEnded("ไม่พบเฟรมใหม่ • หยุดสังเกต",false)
        assertFalse(policy.canStart())
        policy.explicitEnable()
        assertTrue(policy.canStart())
    }

    @Test fun trainingEndAllowsReturnToPassive() {
        val policy=PoolPredictionLifecycle()
        policy.starting()
        policy.trainingEnded()
        assertTrue(policy.canStart())
    }

    @Test fun enabledPassivePredictionContinuesBehindUploadOrSettings(){
        assertFalse(PoolPredictionLifecycle.visionPaused(false,false,true,true))
        assertFalse(PoolPredictionLifecycle.visionPaused(false,false,false,true))
        assertTrue(PoolPredictionLifecycle.visionPaused(false,false,true,false))
        assertTrue(PoolPredictionLifecycle.visionPaused(true,false,true,true))
        assertTrue(PoolPredictionLifecycle.visionPaused(false,true,true,true))
    }

    @Test fun stillScreenRetryContinuesWithBoundedDelayAndResets() {
        val retry=PoolFrameRecovery()
        assertEquals(200L,retry.retryDelay())
        assertEquals(400L,retry.retryDelay())
        repeat(100){assertTrue(retry.retryDelay()<=1600L)}
        retry.recovered()
        assertEquals(200L,retry.retryDelay())
    }
}
