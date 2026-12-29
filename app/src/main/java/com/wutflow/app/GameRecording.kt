package com.wutflow.app

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.Surface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Silent H.264 using the same consent and VirtualDisplay as vision. Only the
 * recorder owns the output descriptor. Publish a playable clip after stop(). */
internal class GameRecording(private val context: Context, private val width: Int, private val height: Int) {
    private var encoder: MediaRecorder? = null
    private var output: ParcelFileDescriptor? = null
    private var destination: Uri? = null
    private var legacy: File? = null
    private var name = ""
    private var started = false
    private var done = false
    private var input: Surface? = null
    val surface: Surface get() = requireNotNull(input)

    @Suppress("DEPRECATION")
    fun start(onError: () -> Unit) {
        check(!started && !done)
        try {
            name = "WutFlow-" + SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date()) + ".mp4"
            val descriptor = if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/WutFlow")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val uri = requireNotNull(context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
                destination = uri
                requireNotNull(context.contentResolver.openFileDescriptor(uri, "rw"))
            } else {
                // API 26–28 has no IS_PENDING. Hide the incomplete file from
                // gallery scanners until stop() and metadata validation succeed.
                check(missingGalleryPermissions(context).isEmpty())
                val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "WutFlow")
                if (!folder.isDirectory) {
                    // Preserve the filesystem error on an unavailable or read-only volume.
                    java.nio.file.Files.createDirectories(folder.toPath())
                }
                val file = File.createTempFile(".wutflow-", ".pending", folder)
                legacy = file
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
            }
            output = descriptor
            val recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
            encoder = recorder
            recorder.apply {
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoSize(width, height)
                setVideoFrameRate(15)
                setVideoEncodingBitRate(2_400_000)
                setOutputFile(descriptor.fileDescriptor)
                setOnErrorListener { _, _, _ -> onError() }
                setOnInfoListener { _, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED ||
                        what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) onError()
                }
                prepare()
                input = recorder.surface
                start()
            }
            started = true
        } catch (e: Exception) {
            finish()
            throw e
        }
    }

    /** Called after detaching the display. No external upload or audio channel. */
    fun finish(): Uri? {
        if (done) return null
        done = true
        val recorder = encoder
        encoder = null
        val ok = runCatching {
            check(started && recorder != null)
            recorder.stop()
        }.isSuccess
        runCatching { input?.release() }
        input = null
        runCatching { recorder?.release() }
        runCatching { output?.close() }
        output = null
        val published = if (ok) runCatching { publishToGallery() }.getOrNull() else null
        if (published == null) {
            runCatching {
                legacy?.delete()
                destination?.let { context.contentResolver.delete(it,null,null) }
            }
        }
        return published
    }

    @Suppress("DEPRECATION")
    private fun publishToGallery(): Uri {
        val reader = MediaMetadataRetriever()
        val duration = try {
            if (Build.VERSION.SDK_INT >= 29) reader.setDataSource(context, requireNotNull(destination))
            else reader.setDataSource(requireNotNull(legacy).absolutePath)
            check(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes")
            requireNotNull(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()
        } finally { reader.release() }
        check(duration > 0)
        if (Build.VERSION.SDK_INT >= 29) {
            val uri = requireNotNull(destination)
            val ready = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            check(context.contentResolver.update(uri, ready, null, null) == 1)
            return uri
        }
        val staged = requireNotNull(legacy)
        val clip = File(staged.parentFile, name)
        check(!clip.exists() && staged.renameTo(clip))
        legacy = clip
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DATA, clip.absolutePath)
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.TITLE, name.removeSuffix(".mp4"))
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.SIZE, clip.length())
            put(MediaStore.Video.Media.DATE_TAKEN, clip.lastModified())
            put(MediaStore.Video.Media.DURATION, duration)
            put(MediaStore.Video.Media.WIDTH, width)
            put(MediaStore.Video.Media.HEIGHT, height)
        }
        return requireNotNull(context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
    }

    companion object {
        private const val PREFS = "local-movies"
        // The legacy emulated volume needs the read mount as well as write
        // permission. No storage permission is requested on Android 10+.
        fun missingGalleryPermissions(context: Context): Array<String> {
            if (Build.VERSION.SDK_INT >= 29) return emptyArray()
            return listOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                .filter { context.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
                .toTypedArray()
        }
        fun remember(context: Context, uri: Uri) {
            context.getSharedPreferences(PREFS,0).edit().putString("last",uri.toString()).apply()
        }
        fun last(context: Context): Uri? = context.getSharedPreferences(PREFS,0).getString("last",null)
            ?.let(Uri::parse)?.takeIf { it.scheme=="content" && it.authority=="media" }

        /** Only opens the Android chooser after a user taps Share. */
        fun chooser(uri: Uri, title: String): Intent {
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM,uri)
                clipData = ClipData.newRawUri(title,uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            return Intent.createChooser(share,title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
