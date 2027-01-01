package com.wutflow.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import java.util.concurrent.Executor

/** Captures the foreground application window, never the composited display.
 * No hidden APIs, screen-protection overrides, root, or injected touches. */
@RequiresApi(34)
internal object CleanWindowCapture {
    data class Target(val id:Int,val geometry:CleanWindowPolicy.Geometry,val rotation:Int,val generation:Long)
    class Frame(val bitmap:Bitmap,val capturedUptime:Long)

    @Suppress("DEPRECATION")
    fun target(service:AccessibilityService, game:Game, generation:Long):Target? = runCatching {
        if(GameSession.switching || Game.selected(service)!=game)return null
        val root=service.rootInActiveWindow ?: return null
        if(root.packageName?.toString()!=game.packageName)return null
        val active=service.windows.firstOrNull{it.type==AccessibilityWindowInfo.TYPE_APPLICATION &&
            it.id==root.windowId && it.displayId==android.view.Display.DEFAULT_DISPLAY} ?: return null
        val bounds=Rect();active.getBoundsInScreen(bounds)
        val manager=service.getSystemService(WindowManager::class.java)?:return null
        val metrics=DisplayMetrics();manager.defaultDisplay.getRealMetrics(metrics)
        val geometry=CleanWindowPolicy.Geometry(bounds.left,bounds.top,bounds.right,bounds.bottom,
            metrics.widthPixels,metrics.heightPixels)
        if(!geometry.valid)return null
        Target(active.id,geometry,manager.defaultDisplay.rotation,generation)
    }.getOrNull()

    /** Callback executor may be off the UI thread. The caller revalidates the
     * target and consent on the main looper before passing any pixels to vision. */
    fun request(service:AccessibilityService,target:Target,width:Int,height:Int,executor:Executor,
                result:(Frame?,String?)->Unit) {
        val requested=SystemClock.uptimeMillis()
        service.takeScreenshotOfWindow(target.id,executor,object:AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(screenshot:AccessibilityService.ScreenshotResult) {
                val buffer=screenshot.hardwareBuffer
                var hardware:Bitmap?=null
                var software:Bitmap?=null
                var output:Bitmap?=null
                try {
                    val g=target.geometry
                    if(!CleanWindowPolicy.fresh(requested,screenshot.timestamp,SystemClock.uptimeMillis()) ||
                        !g.accepts(buffer.width,buffer.height)) {
                        result(null,"ขนาดหรือเวลาภาพหน้าต่างเกมเปลี่ยน");return
                    }
                    hardware=Bitmap.wrapHardwareBuffer(buffer,screenshot.colorSpace)
                    software=hardware?.copy(Bitmap.Config.ARGB_8888,false)
                    val image=software ?: run {result(null,"อ่านภาพหน้าต่างไม่ได้");return}
                    // Preserve the actual screen coordinate system. Insets outside
                    // the verified game window remain black, never fabricated imagery.
                    val out=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                    output=out
                    out.eraseColor(Color.BLACK)
                    val dst=Rect((g.left.toLong()*width/g.screenW).toInt(),(g.top.toLong()*height/g.screenH).toInt(),
                        (g.right.toLong()*width/g.screenW).toInt(),(g.bottom.toLong()*height/g.screenH).toInt())
                    Canvas(out).drawBitmap(image,null,dst,Paint(Paint.FILTER_BITMAP_FLAG))
                    // A protected/blank window is not analysis input.
                    val visible=(0..8).any { y -> (0..8).any { x ->
                        val rgb=out.getPixel((dst.left+(dst.width()-1)*(.1+.8*x/8)).toInt(),
                            (dst.top+(dst.height()-1)*(.1+.8*y/8)).toInt())
                        Color.alpha(rgb)>16 && maxOf(Color.red(rgb),Color.green(rgb),Color.blue(rgb))>8
                    } }
                    if(!visible) {result(null,"ภาพหน้าต่างดำหรือว่าง");return}
                    if(!CleanWindowPolicy.fresh(requested,screenshot.timestamp,SystemClock.uptimeMillis())) {
                        result(null,"ภาพหน้าต่างหมดอายุ");return
                    }
                    output=null
                    result(Frame(out,screenshot.timestamp),null)
                } catch(_:RuntimeException) {
                    result(null,"อ่านภาพหน้าต่างไม่สำเร็จ")
                } catch(_:OutOfMemoryError) {
                    result(null,"หน่วยความจำไม่พอ")
                } finally {
                    output?.recycle();software?.recycle();hardware?.recycle();buffer.close()
                }
            }
            override fun onFailure(errorCode:Int) {
                result(null,"Android ไม่อนุญาตภาพหน้าต่าง ($errorCode)")
            }
        })
    }
}
