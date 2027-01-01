package com.wutflow.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.view.Surface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal interface CaptureMovie {
    val surface:Surface
    fun start(onError:()->Unit)
    fun finish():Uri?
}

/** Silent H.264 using the same consent and VirtualDisplay as vision. Only the
 * recorder owns the output descriptor. Publish a playable clip after stop(). */
internal class GameRecording(private val context: Context, private val width: Int, private val height: Int,
    private val poolPrivacy:Boolean=false):CaptureMovie {
    private var encoder: MediaRecorder? = null
    private var output: ParcelFileDescriptor? = null
    private var staged: File? = null
    private var name = ""
    private var started = false
    private var done = false
    @Volatile private var discardOutput = false
    /** WB privacy guard invalidates a recording before finalization. */
    fun discard(){discardOutput=true}
    private var input: Surface? = null
    private var privacy:com.wutflow.app.pool.WpPrivacySurface?=null
    override val surface: Surface get() = if(poolPrivacy)requireNotNull(privacy).surface else requireNotNull(input)

    @Suppress("DEPRECATION")
    override fun start(onError: () -> Unit) {
        check(!started && !done)
        try {
            name = "WutFlow-" + SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date()) + ".mp4"
            // The incomplete file lives in a private, non-shareable staging
            // directory. No MediaStore output or storage permissions needed.
            val folder=File(context.filesDir,"recording-pending").apply{mkdirs()}
            val file=File.createTempFile("wutflow-", ".pending",folder)
            staged=file
            val descriptor=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_WRITE)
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
            if(poolPrivacy)privacy=com.wutflow.app.pool.WpPrivacySurface(width,height,requireNotNull(input)) {
                discard();onError()
            }
        } catch (e: Exception) {
            if(poolPrivacy)discard()
            finish()
            throw e
        }
    }

    /** Called after detaching the display. No external upload or audio channel. */
    override fun finish(): Uri? {
        if (done) return null
        done = true
        if(runCatching{privacy?.close()}.isFailure)discard()
        privacy=null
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
        val published = if (ok && !discardOutput) runCatching { publishPrivate() }.getOrNull() else null
        if (published == null) runCatching { staged?.delete() }
        return published
    }

    private fun publishPrivate(): Uri {
        val source=requireNotNull(staged)
        val reader=MediaMetadataRetriever()
        try {
            reader.setDataSource(source.absolutePath)
            check(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)=="yes")
            check(requireNotNull(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()>0)
        } finally { reader.release() }
        val folder=File(context.filesDir,"recordings").apply{mkdirs()}
        val finished=File(folder,name)
        check(!finished.exists() && source.renameTo(finished))
        staged=finished
        return androidx.core.content.FileProvider.getUriForFile(context,context.packageName+".recordings",finished)
    }

    companion object {
        private const val PREFS = "local-movies"
        fun remember(context: Context, uri: Uri) {
            context.getSharedPreferences(PREFS,0).edit().putString("last",uri.toString()).apply()
        }
        fun last(context: Context): Uri? = context.getSharedPreferences(PREFS,0).getString("last",null)
            ?.let(Uri::parse)?.takeIf { it.scheme=="content" && (it.authority==context.packageName+".recordings" || it.authority=="media") }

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

/** Only completed private recordings are available for explicit sharing. */
class RecordingFileProvider : androidx.core.content.FileProvider()
