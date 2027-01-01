package com.wutflow.app.block.control

import org.junit.Assert.*
import org.junit.Test

class WbCaptureRunPolicyTest {
    @Test fun assistWithRecordingShowsGhostWithoutUnsafeRecoveryOrAuto(){
        val p=WbCaptureRunPolicy(recording=true,assist=true)
        assertTrue(p.displayAssist)
        assertFalse(p.recoverProjection)
        assertFalse(p.canStartAuto)
        assertTrue(p.canStartResearchAuto)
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
            assertFalse(p.canStartResearchAuto)
        }
    }
    @Test fun existingMovieMayRetryAnalyzerOnlyWithSameVerifiedWindowAndNoBlock(){
        val p=WbCaptureRunPolicy(recording=true,assist=true)
        assertTrue(p.recoverRecordingAnalysis(true,true,false,0))
        assertTrue(p.recoverRecordingAnalysis(true,true,false,2))
        assertFalse(p.recoverRecordingAnalysis(true,true,false,3))
        assertFalse(p.recoverRecordingAnalysis(false,true,false,0))
        assertFalse(p.recoverRecordingAnalysis(true,false,false,0))
        assertFalse(p.recoverRecordingAnalysis(true,true,true,0))
        assertFalse(p.copy(assist=false).recoverRecordingAnalysis(true,true,false,0))
        assertFalse(p.copy(closed=true).recoverRecordingAnalysis(true,true,false,0))
    }
}
