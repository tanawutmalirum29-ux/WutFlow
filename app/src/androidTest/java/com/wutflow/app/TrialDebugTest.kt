package com.wutflow.app

import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Disposable, side-by-side test install only. No projection, accessibility or game needed. */
@RunWith(AndroidJUnit4::class)
class TrialDebugTest {
    @Test fun sideBySideLauncherAndFloatingPanelShareModeAndLanguage() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(context.packageName in listOf("com.wutflow.app.gridtest","com.wutflow.app.visiontest"))
        val prefs = context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE)
        val legacy = context.getSharedPreferences(MainActivity::class.java.name,Context.MODE_PRIVATE)
        val device = UiDevice.getInstance(instrumentation)
        val debug = FloatingOverlayService.DEBUG_MODE
        val before = listOf(legacy,prefs).associateWith { it.all }
        try {
            device.setOrientationNatural()
            prefs.edit().remove(debug).remove("thai").apply()
            legacy.edit().putBoolean(debug,true).putBoolean("thai",true).apply()
            context.startActivity(Intent(context,MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            val launch = requireNotNull(device.wait(Until.findObject(By.text("เปิดหน้าต่างลอย")),30_000))
            assertTrue(prefs.getBoolean(debug,false) && prefs.getBoolean("thai",false))
            assertTrue(FloatingOverlayService.hasPermission(context))
            launch.click()
            requireNotNull(device.wait(Until.findObject(By.descContains("WutFlow เปิดแผงควบคุม")),15_000)).click()
            assertTrue(device.wait(Until.hasObject(By.text("เทียบซูม 2 ภาพ")),15_000))
            assertTrue(device.hasObject(By.text("กรอบแปลงใหญ่")))
        } finally {
            instrumentation.runOnMainSync { FloatingOverlayService.stop(context) }
            for ((store,old) in before) {
                val editor = store.edit()
                for (key in listOf(debug,"thai")) {
                    val value = old[key]
                    if (value is Boolean) editor.putBoolean(key,value) else editor.remove(key)
                }
                editor.apply()
            }
            device.unfreezeRotation()
        }
    }
}
