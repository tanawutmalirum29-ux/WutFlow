package com.wutflow.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File

/** Publishes only an explicitly requested screenshot, never a live stream.
 * Android 29+ own MediaStore row requires no broad storage permission.
 */
object GalleryPublisher {
    class Pending(private val context: Context, private val uri: Uri) {
        fun publish(): Boolean {
            if(Build.VERSION.SDK_INT < 29) return false
            return context.contentResolver.update(uri,ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING,0)
            },null,null) == 1
        }
        fun discard() { runCatching { context.contentResolver.delete(uri,null,null) } }
    }
    fun stage(context: Context, prepared: File): Pending? {
        if(Build.VERSION.SDK_INT < 29) return null
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME,"WutFlow-"+prepared.name.removeSuffix(".pending"))
            put(MediaStore.Images.Media.MIME_TYPE,"image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/WutFlow")
            put(MediaStore.Images.Media.IS_PENDING,1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values) ?: return null
        val pending = Pending(context,uri)
        try {
            requireNotNull(resolver.openOutputStream(uri,"w")).use { out ->
                prepared.inputStream().use { input -> input.copyTo(out) }
            }
            return pending
        } catch(e: Exception) {
            pending.discard()
            throw e
        }
    }
}
