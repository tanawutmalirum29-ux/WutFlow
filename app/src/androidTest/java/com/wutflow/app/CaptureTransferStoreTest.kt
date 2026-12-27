package com.wutflow.app

import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class CaptureTransferStoreTest {
    @Test fun roundTripCopiesAssetsAndRollsBackOnSettingsFailure() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(context.cacheDir,"transfer-test-${UUID.randomUUID()}").apply { mkdirs() }
        val isolated=object:ContextWrapper(context) { override fun getFilesDir():File=root }
        val store=CaptureStore(isolated)
        val bitmap=Bitmap.createBitmap(80,80,Bitmap.Config.ARGB_8888)
        try {
            bitmap.setPixels(IntArray(6400) { i->if((i%80)/10%2==(i/80)/10%2)0xff22aa33.toInt() else 0xffe6ba26.toInt() },0,80,0,0,80,80)
            val capture=store.publishCapture(store.prepareCapture(bitmap))
            val template=store.saveTemplate(capture,"Wheat","Hay Day",NormalizedRoi.FULL,NormalizedRoi.FULL,.95)
            val packageData=store.exportTransfer(setOf(template.id),setOf(capture.name))
            var callback=false
            val ids=store.importTransfer(packageData) {
                callback=true
                assertNotEquals(template.id,it.templateIds[template.id])
                assertNotEquals(capture.name,it.referenceIds[capture.name])
            }
            assertTrue(callback)
            val new=store.templates().single { it.id==ids.templateIds.getValue(template.id) }
            assertEquals(template.name,new.name)
            assertNotEquals(template.profile,new.profile)
            assertEquals(template.threshold,new.threshold,.001)
            val ref=store.captureFiles().single { it.name==ids.referenceIds.getValue(capture.name) }
            val image=store.decodeCapture(ref)!!
            try { assertEquals(80,image.width);assertEquals(80,image.height) } finally { image.recycle() }
            val originalTemplates=store.templates()
            val originalFiles=store.captureFiles(true).map { it.name }.toSet()
            assertTrue(runCatching {
                store.importTransfer(packageData) { error("simulated preference commit failure") }
            }.isFailure)
            assertEquals(originalTemplates,store.templates())
            assertEquals(originalFiles,store.captureFiles(true).map { it.name }.toSet())

            val debug=store.publishCapture(store.prepareCapture(bitmap,CaptureMode.DEBUG))
            assertTrue(runCatching { store.exportTransfer(emptySet(),setOf(debug.name)) }.isFailure)
        } finally { bitmap.recycle();root.deleteRecursively() }
    }
}
