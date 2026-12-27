package com.wutflow.app

import android.content.Context
import android.graphics.BitmapFactory
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter

/** MediaPipe Image Embedder v1, float32 RGB 0..1, pooled features (not class scores). */
internal object MobileVision {
    const val VERSION = "1.0.0"
    const val SIZE = 4_117_670
    const val DIM = 1024
    const val SOURCE = "https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_small/float32/1/mobilenet_v3_small.tflite"
    val fingerprint = BuildConfig.EMBEDDER_SHA + "/rgb01-center224-v1"
    private const val ASSET = "vision/mobilenet-v3-small.tflite"
    fun enabled(context: Context) = context.getSharedPreferences("vision",0).getBoolean("enabled",true)
    fun enable(context: Context, value: Boolean) {
        context.getSharedPreferences("vision",0).edit().putBoolean("enabled",value).apply()
    }
    fun local(context: Context) = File(context.filesDir,"vision-${BuildConfig.EMBEDDER_SHA}.tflite")
    private fun valid(bytes: ByteArray) = bytes.size == SIZE &&
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            (it.toInt() and 255).toString(16).padStart(2,'0')
        } == BuildConfig.EMBEDDER_SHA

    fun open(context: Context): VisionEngine {
        val file = local(context)
        val manual = runCatching { if (file.length() == SIZE.toLong()) file.readBytes().takeIf(::valid) else null }.getOrNull()
        val bytes = manual ?: context.assets.open(ASSET).use { it.readBytes() }.also { require(valid(it)) }
        return VisionEngine(bytes)
    }

    /** Explicit repair only. The bundled copy and existing vectors remain usable after a failed fetch. */
    @Synchronized fun download(context: Context,progress: (Int)->Unit) {
        val file = local(context)
        val tmp = File(context.filesDir,file.name+".part")
        if (tmp.length() >= SIZE) tmp.delete()
        val offset = tmp.length()
        val http = URL(SOURCE).openConnection() as HttpURLConnection
        try {
            http.instanceFollowRedirects = false
            http.connectTimeout = 12_000
            http.readTimeout = 30_000
            http.setRequestProperty("Accept-Encoding","identity")
            if (offset > 0) http.setRequestProperty("Range","bytes=$offset-")
            val partial = http.responseCode == 206
            check(http.responseCode == 200 || (partial &&
                http.getHeaderField("Content-Range")?.startsWith("bytes $offset-") == true))
            var count = if (partial) offset else 0L
            http.inputStream.use { input ->
                java.io.FileOutputStream(tmp,partial).use { out ->
                    val block = ByteArray(32768)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val n = input.read(block)
                        if (n < 0) break
                        count += n
                        require(count <= SIZE)
                        out.write(block,0,n)
                        progress((100*count/SIZE).toInt())
                    }
                }
            }
            require(count == SIZE.toLong())
            if (!valid(tmp.readBytes())) {
                tmp.delete()
                error("Checksum")
            }
            check(tmp.renameTo(file))
        } finally { http.disconnect() }
    }
}

/** One interpreter per worker session. No screen capture, UI or networking. */
internal class VisionEngine(bytes: ByteArray) : AutoCloseable {
    private val weights = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
    private val interpreter = Interpreter(weights, Interpreter.Options().apply { setNumThreads(1) })
    private val rgb = ByteBuffer.allocateDirect(224*224*3*4).order(ByteOrder.nativeOrder())
    private val output = arrayOf(FloatArray(MobileVision.DIM))
    init {
        val input = interpreter.getInputTensor(0)
        val result = interpreter.getOutputTensor(0)
        require(input.dataType()==DataType.FLOAT32 && result.dataType()==DataType.FLOAT32)
        require(input.shape().contentEquals(intArrayOf(1,224,224,3)))
        require(result.shape().contentEquals(intArrayOf(1,MobileVision.DIM)))
    }

    fun read(file: File): FloatArray {
        val bitmap = requireNotNull(BitmapFactory.decodeFile(file.absolutePath))
        try {
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w*h)
            bitmap.getPixels(pixels,0,w,0,0,w,h)
            return encode(HarvestFrame(w,h,pixels),CropRegion(0,0,w,h))
        } finally { bitmap.recycle() }
    }

    fun encode(frame: HarvestFrame,box: CropRegion): FloatArray {
        require(box.x>=0 && box.y>=0 && box.width>0 && box.height>0 &&
            box.x+box.width<=frame.w && box.y+box.height<=frame.h)
        rgb.clear()
        for (j in 0 until 224) {
            val row = (box.y+(2*j+1)*box.height/448)*frame.w+box.x
            for (i in 0 until 224) {
                val c = frame.rgb[row+(2*i+1)*box.width/448]
                rgb.putFloat((c shr 16 and 255)/255f)
                rgb.putFloat((c shr 8 and 255)/255f)
                rgb.putFloat((c and 255)/255f)
            }
        }
        rgb.rewind()
        interpreter.run(rgb,output)
        return VectorMemory.unit(output[0])
    }
    override fun close() = interpreter.close()
}