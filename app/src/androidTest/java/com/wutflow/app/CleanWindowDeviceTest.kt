package com.wutflow.app

import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Device-only fixture. No external app, game gesture or production entitlement.
 * Exercise the exact Android screenshot source while a real overlay remains visible. */
@RunWith(AndroidJUnit4::class)
class CleanWindowDeviceTest {
    @Test @androidx.test.filters.SdkSuppress(minSdkVersion=34)
    @Suppress("DEPRECATION")
    fun realWindowScreenshotExcludesOverlay() {
        assertTrue(Build.VERSION.SDK_INT>=34)
        val i=InstrumentationRegistry.getInstrumentation()
        val context=i.targetContext
        val ui=i.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun shell(command:String):String=android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).bufferedReader().use{it.readText().trim()}
        val oldEnabled=shell("settings get secure accessibility_enabled")
        val oldServices=shell("settings get secure enabled_accessibility_services")
        val component=context.packageName+"/"+HarvestAccess::class.java.name
        val worker=Executors.newSingleThreadExecutor()
        var activity:android.app.Activity?=null
        var overlay:View?=null
        val wm=context.getSystemService(WindowManager::class.java)!!
        val metrics=DisplayMetrics();wm.defaultDisplay.getRealMetrics(metrics)
        val directory=File(context.filesDir,"qa-device").apply{mkdirs()}
        val screenX=metrics.widthPixels/2;val screenY=metrics.heightPixels/2
        fun target():CleanWindowCapture.Target?{
            var found:CleanWindowCapture.Target?=null
            i.runOnMainSync {
                val access=HarvestAccess.windowCaptureService() ?: return@runOnMainSync
                val root=access.rootInActiveWindow ?: return@runOnMainSync
                if(root.packageName?.toString()!=context.packageName)return@runOnMainSync
                val window=access.windows.firstOrNull { it.id==root.windowId &&
                    it.type==AccessibilityWindowInfo.TYPE_APPLICATION } ?: return@runOnMainSync
                val bounds=Rect();window.getBoundsInScreen(bounds)
                val g=CleanWindowPolicy.Geometry(bounds.left,bounds.top,bounds.right,bounds.bottom,
                    metrics.widthPixels,metrics.heightPixels)
                if(g.valid)found=CleanWindowCapture.Target(window.id,g,wm.defaultDisplay.rotation,0L)
            }
            return found
        }
        fun eventuallyTarget():CleanWindowCapture.Target {
            repeat(60){target()?.let{return it};SystemClock.sleep(250)}
            var details=""
            i.runOnMainSync {
                val access=HarvestAccess.windowCaptureService()
                details="connected=${access!=null}; root=${access?.rootInActiveWindow?.packageName}; windows=${access?.windows?.map{w->"${w.id}:${w.type}:${Rect().also{w.getBoundsInScreen(it)}}"} }; screen=${metrics.widthPixels}x${metrics.heightPixels}"
            }
            val settings="enabled="+shell("settings get secure accessibility_enabled")+
                "; services="+shell("settings get secure enabled_accessibility_services")
            File(directory,"window-accessibility-details.txt").writeText(details+"\n"+settings+"\n"+shell("dumpsys accessibility"))
            error("Fixture accessibility window unavailable: $details; $settings")
        }
        fun sample():Bitmap {
            var lastError:String?=null
            repeat(5) {
                val owner=eventuallyTarget()
                val ready=CountDownLatch(1)
                var image:CleanWindowCapture.Frame?=null
                i.runOnMainSync {
                    val access=requireNotNull(HarvestAccess.windowCaptureService())
                    // Production target selector correctly refuses our own
                    // fixture as the currently selected real game.
                    assertNull(CleanWindowCapture.target(access,Game.selected(context),0))
                    CleanWindowCapture.request(access,owner,metrics.widthPixels/2,metrics.heightPixels/2,worker){frame,error->
                        image=frame;lastError=error;ready.countDown()
                    }
                }
                assertTrue("Window screenshot callback",ready.await(5,TimeUnit.SECONDS))
                image?.let{return it.bitmap}
                SystemClock.sleep(450)
            }
            error("Native window screenshot failed: $lastError")
        }
        fun save(bitmap:Bitmap,name:String) {File(directory,name).outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}}
        fun difference(a:Int,b:Int)=abs(Color.red(a)-Color.red(b))+abs(Color.green(a)-Color.green(b))+abs(Color.blue(a)-Color.blue(b))
        try{
            activity=i.startActivitySync(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val fixture=requireNotNull(activity)
            i.runOnMainSync {
                fixture.setContentView(android.widget.TextView(fixture).apply {
                    text="Native window fixture";setTextColor(Color.GREEN);setBackgroundColor(Color.GREEN)
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
                })
            }
            // Start the fixture activity first: a freshly installed/stopped
            // package may not bind its service until the user opens it.
            SystemClock.sleep(700)
            val services=(oldServices.takeUnless{it=="null"||it.isBlank()}?.split(":").orEmpty()+component).distinct().joinToString(":")
            shell("settings put secure enabled_accessibility_services $services")
            shell("settings put secure accessibility_enabled 1")
            assertTrue("Fixture service grant persisted",shell("settings get secure enabled_accessibility_services").contains(component))
            eventuallyTarget()
            SystemClock.sleep(600)
            val baseline=sample()
            try {
                save(baseline,"window-clean-before.png")
                i.runOnMainSync {
                    val mark=View(context).apply{setBackgroundColor(Color.MAGENTA)}
                    wm.addView(mark,WindowManager.LayoutParams(180,180,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT).apply{
                        gravity=Gravity.TOP or Gravity.LEFT;x=screenX-90;y=screenY-90;alpha=.8f
                        title="Clean capture test overlay"
                    })
                    overlay=mark
                }
                SystemClock.sleep(700)
                val composite=requireNotNull(ui.takeScreenshot())
                val after=sample()
                try{
                    save(composite,"window-composite-overlay.png");save(after,"window-clean-after.png")
                    val centerX=baseline.width/2;val centerY=baseline.height/2
                    val base=baseline.getPixel(centerX,centerY);val clean=after.getPixel(centerX,centerY)
                    val drawn=composite.getPixel(screenX,screenY)
                    assertTrue("Overlay really visible on composited display",difference(base,drawn)>80)
                    assertTrue("Native analysis still sees underlying window",difference(base,clean)<30)
                    assertTrue("No overlay pixels in native analysis",difference(clean,drawn)>80)
                    assertNotNull("Overlay remains mounted while capturing",overlay)
                }finally{composite.recycle();after.recycle()}
            }finally{baseline.recycle()}
        }finally{
            i.runOnMainSync{overlay?.let{wm.removeViewImmediate(it)};activity?.finish()}
            if(oldServices=="null")shell("settings delete secure enabled_accessibility_services")
            else shell("settings put secure enabled_accessibility_services $oldServices")
            if(oldEnabled=="null")shell("settings delete secure accessibility_enabled")
            else shell("settings put secure accessibility_enabled $oldEnabled")
            worker.shutdown()
        }
    }
}
