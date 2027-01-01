package com.wutflow.app.block.control

import org.junit.Assert.*
import org.junit.Test

class WbCaptureRunPolicyTest {
    @Test fun assistWithRecordingShowsGhostWithoutUnsafeRecoveryOrAuto(){
        val p=WbCaptureRunPolicy(recording=true,assist=true)
        assertTrue(p.displayAssist)
        assertFalse(p.recoverProjection)
        assertFalse(p.canStartAuto)
    }
    @Test fun existingAssistAndObserveRemainNonRecording(){
        val assist=WbCaptureRunPolicy(recording=false,assist=true)
        assertTrue(assist.displayAssist);assertTrue(assist.recoverProjection)
        val observe=WbCaptureRunPolicy(recording=false,assist=false)
        assertFalse(observe.displayAssist);assertFalse(observe.recoverProjection);assertTrue(observe.canStartAuto)
    }
    @Test fun closedCaptureHasNoPermission(){
        for(record in listOf(false,true))for(assist in listOf(false,true)){
            val p=WbCaptureRunPolicy(record,assist,true)
            assertFalse(p.displayAssist);assertFalse(p.recoverProjection);assertFalse(p.canStartAuto)
        }
    }
}
