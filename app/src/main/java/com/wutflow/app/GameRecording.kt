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
import androidx.core.content.FileProvider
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
    private var started = false
    private var done = false
    private var input: Surface? = null
    val surface: Surface get() = requireNotNull(input)

    @Suppress("DEPRECATION")
    fun start(onError: () -> Unit) {
        check(!started && !done)
        try {
            val name = "WutFlow-" + SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date()) + ".mp4"
            val uri = if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/WutFlow")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                requireNotNull(context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
            } else {
                val folder = File(requireNotNull(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)), "WutFlow")
                check(folder.isDirectory || folder.mkdirs())
                val file = File(folder, name)
                legacy = file
                check(file.createNewFile())
                FileProvider.getUriForFile(context, context.packageName + ".movies", file)
            }
            destination = uri
            val descriptor = requireNotNull(context.contentResolver.openFileDescriptor(uri, "rw"))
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
        val uri = destination
        val published = ok && uri != null && runCatching {
            val checkVideo = MediaMetadataRetriever()
            try {
                checkVideo.setDataSource(context, uri)
                check(checkVideo.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes")
            } finally { checkVideo.release() }
            if (Build.VERSION.SDK_INT >= 29) {
                val ready = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                check(context.contentResolver.update(uri, ready, null, null) == 1)
            }
        }.isSuccess
        if (!published) {
            runCatching {
                if (legacy != null) legacy?.delete()
                else if (uri != null) context.contentResolver.delete(uri,null,null)
            }
            return null
        }
        return uri
    }

    companion object {
        private const val PREFS = "local-movies"
        fun remember(context: Context, uri: Uri) {
            context.getSharedPreferences(PREFS,0).edit().putString("last",uri.toString()).apply()
        }
        fun last(context: Context): Uri? = context.getSharedPreferences(PREFS,0).getString("last",null)
            ?.let(Uri::parse)?.takeIf { it.scheme=="content" &&
                (it.authority=="media" || it.authority==context.packageName+".movies") }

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

/** Separate from the APK update provider. Only used on API 26–28. */
class MovieFileProvider : FileProvider()
