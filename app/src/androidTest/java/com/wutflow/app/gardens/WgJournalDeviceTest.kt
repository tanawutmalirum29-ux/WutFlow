package com.wutflow.app.gardens

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class WgJournalDeviceTest {
    @Test fun privateReportLabelsActualDispatchedPixelsAndOptOutRemovesPictures() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val folder=File(context.filesDir,"recordings/wg-reports")
        val before=folder.listFiles()?.toSet().orEmpty()
        val journal=WgActionJournal(context)
        assertFalse(journal.includeImages)
        journal.includeImages=true
        val p=WgPoint(.5,.6)
        val bounds=WgBounds(.4,.5,.6,.7)
        val first=WgObservation(1,WgEngine.PACKAGE,WgScene.HOME,.99,
            mapOf(WgControl.START to p),stable=true,controlBounds=mapOf(WgControl.START to bounds))
        val pixels=IntArray(128*128){Color.GREEN}
        journal.recordObservation(first,128,128,pixels)
        journal.recordDispatch(first,WgAction.Tap(p,WgControl.START),listOf(WgPixel(64,76)),128,128)
        journal.recordResult(true,"Android callback completed")
        journal.recordObservation(first.copy(frameId=2,scene=WgScene.LEVEL_PREP),128,128,pixels)
        assertNotNull(journal.shareIntent())
        val report=folder.listFiles()!!.single{it !in before && it.extension=="zip"}
        try {
            ZipFile(report).use { zip ->
                assertNotNull(zip.getEntry("before-1.jpg"))
                assertNotNull(zip.getEntry("after-1.jpg"))
                val json=JSONObject(zip.getInputStream(zip.getEntry("report.json")).bufferedReader().readText())
                val entry=json.getJSONArray("entries").getJSONObject(0)
                assertEquals(64,entry.getJSONArray("completedDispatchPixels").getJSONObject(0).getInt("x"))
                assertEquals(2,entry.getJSONObject("nextObservation").getLong("frameId"))
            }
            journal.includeImages=false
            assertNotNull(journal.shareIntent())
            ZipFile(report).use { zip ->
                assertEquals(1,zip.size())
                assertNotNull(zip.getEntry("report.json"))
            }
        } finally { report.delete() }
    }
}
