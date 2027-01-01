package com.wutflow.app.pool

import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLDisplay
import android.opengl.EGLContext
import android.opengl.EGLSurface
import android.opengl.EGLExt
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * Recording-only input surface. MediaProjection's one VirtualDisplay
 * alternates between its original analysis ImageReader and THIS reader,
 * never between analysis and an unmasked WP encoder surface.
 *
 * Read and mask each fresh frame before it reaches the codec. A missing
 * table, foreground signal or failed format check becomes full black;
 * no cached table, no raw fallback and no overlay on the user's display.
 */
internal class WpPrivacySurface(
    private val w:Int,private val h:Int,private val encoder:Surface,
    private val foreground:()->Boolean={ PoolPowerAccess.researchForeground()==true },
    private val onError:()->Unit
):AutoCloseable {
    private val reader=ImageReader.newInstance(w,h,PixelFormat.RGBA_8888,2)
    private val thread=HandlerThread("WP-recording-mask").apply{start()}
    private val handler=Handler(thread.looper)
    private val sampleW=max(1,w/2)
    private val sampleH=max(1,h/2)
    private val sample=IntArray(sampleW*sampleH)
    private val rgba=ByteBuffer.allocateDirect(w*h*4).order(ByteOrder.LITTLE_ENDIAN)
    private val blackRow=ByteArray(w*4)
    private val started=CountDownLatch(1)
    @Volatile private var closing=false
    @Volatile private var error:Throwable?=null
    private var egl=EGL14.EGL_NO_DISPLAY
    private var context=EGL14.EGL_NO_CONTEXT
    private var target=EGL14.EGL_NO_SURFACE
    private var program=0
    private var texture=0
    private var last=0L
    private var vertices:java.nio.FloatBuffer?=null
    private val released=java.util.concurrent.atomic.AtomicBoolean(false)

    val surface:Surface get()=reader.surface

    init {
        handler.post {
            try{ initGl() }catch(t:Throwable){ error=t }
            finally{started.countDown()}
            if(error==null && !closing) reader.setOnImageAvailableListener({ source ->
                try {
                    source.acquireLatestImage()?.use { if(!closing) render(it) }
                }catch(t:Throwable) {
                    if (!closing) {error=t; closing=true; onError()}
                }
            },handler)
        }
        if(!started.await(5,TimeUnit.SECONDS) || error!=null) {
            close()
            throw IllegalStateException("WP privacy encoder is unavailable",error)
        }
    }

    private fun initGl() {
        egl=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(egl!=EGL14.EGL_NO_DISPLAY)
        check(EGL14.eglInitialize(egl,IntArray(2),0,IntArray(2),0))
        val options=intArrayOf(EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,
            EGL14.EGL_ALPHA_SIZE,8,EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE,EGL14.EGL_WINDOW_BIT,0x3142,1,EGL14.EGL_NONE)
        val configs=arrayOfNulls<EGLConfig>(1)
        val count=IntArray(1)
        check(EGL14.eglChooseConfig(egl,options,0,configs,0,1,count,0) && count[0]>0)
        val config=requireNotNull(configs[0])
        context=EGL14.eglCreateContext(egl,config,EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE),0)
        check(context!=EGL14.EGL_NO_CONTEXT)
        target=EGL14.eglCreateWindowSurface(egl,config,encoder,intArrayOf(EGL14.EGL_NONE),0)
        check(target!=EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(egl,target,target,context))
        val vs=shader(GLES20.GL_VERTEX_SHADER,
            "attribute vec2 position; attribute vec2 uv; varying vec2 tex; void main(){gl_Position=vec4(position,0.0,1.0);tex=uv;}")
        val fs=shader(GLES20.GL_FRAGMENT_SHADER,
            "precision mediump float; varying vec2 tex; uniform sampler2D frame; void main(){gl_FragColor=vec4(texture2D(frame,tex).rgb,1.0);}")
        program=GLES20.glCreateProgram()
        GLES20.glAttachShader(program,vs);GLES20.glAttachShader(program,fs);GLES20.glLinkProgram(program)
        val status=IntArray(1)
        GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,status,0);check(status[0]==GLES20.GL_TRUE)
        GLES20.glDeleteShader(vs);GLES20.glDeleteShader(fs)
        GLES20.glUseProgram(program)
        val quad=ByteBuffer.allocateDirect(16*4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        quad.put(floatArrayOf(-1f,-1f,0f,1f, 1f,-1f,1f,1f, -1f,1f,0f,0f, 1f,1f,1f,0f));quad.position(0)
        val a=GLES20.glGetAttribLocation(program,"position");val uv=GLES20.glGetAttribLocation(program,"uv")
        check(a>=0 && uv>=0)
        GLES20.glVertexAttribPointer(a,2,GLES20.GL_FLOAT,false,16,quad)
        quad.position(2);GLES20.glVertexAttribPointer(uv,2,GLES20.GL_FLOAT,false,16,quad)
        // Keep a direct vertex buffer alive for the lifetime of these pointers.
        vertices=quad
        GLES20.glEnableVertexAttribArray(a);GLES20.glEnableVertexAttribArray(uv)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program,"frame"),0)
        val tex=IntArray(1);GLES20.glGenTextures(1,tex,0);texture=tex[0]
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,texture)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glViewport(0,0,w,h)
        GLES20.glClearColor(0f,0f,0f,1f)
        check(GLES20.glGetError()==GLES20.GL_NO_ERROR)
    }
    private fun shader(type:Int,code:String):Int {
        val s=GLES20.glCreateShader(type)
        GLES20.glShaderSource(s,code);GLES20.glCompileShader(s)
        val status=IntArray(1);GLES20.glGetShaderiv(s,GLES20.GL_COMPILE_STATUS,status,0)
        check(status[0]==GLES20.GL_TRUE);return s
    }

    private fun render(image:Image) {
        val at=image.timestamp
        if(at<=last)return
        last=at
        val p=image.planes.singleOrNull()
        val data=p?.buffer
        val stride=p?.rowStride ?: 0
        // The ImageReader buffer can include padding, never upload padding.
        val valid=image.width==w && image.height==h && p?.pixelStride==4 &&
            stride>=w*4 && data!=null && data.limit()>=(h-1L)*stride+w*4
        val plan=if(valid && runCatching(foreground).getOrDefault(false)) {
            val raw=requireNotNull(data)
            for(y in 0 until sampleH)for(x in 0 until sampleW){
                val i=(y*h/sampleH)*stride+(x*w/sampleW)*4
                sample[y*sampleW+x]=((raw.get(i).toInt() and 255) shl 16) or
                    ((raw.get(i+1).toInt() and 255) shl 8) or (raw.get(i+2).toInt() and 255)
            }
            runCatching{WpRecordingPrivacy.plan(Pixels(sampleW,sampleH,sample),true)}.getOrNull()
        }else null
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if(plan!=null && runCatching(foreground).getOrDefault(false)) {
            WpRecordingPrivacy.copyMaskedRgba(requireNotNull(data),stride,w,h,sampleW,sampleH,plan,rgba,blackRow)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D,0,GLES20.GL_RGBA,w,h,0,GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,rgba)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4)
            // If upload/draw fails do not submit any texture from a prior frame.
            check(GLES20.glGetError()==GLES20.GL_NO_ERROR)
        }
        check(EGLExt.eglPresentationTimeANDROID(egl,target,at))
        check(EGL14.eglSwapBuffers(egl,target))
    }

    private fun disposeGl() {
        if(egl==EGL14.EGL_NO_DISPLAY)return
        if(program!=0)GLES20.glDeleteProgram(program)
        if(texture!=0)GLES20.glDeleteTextures(1,intArrayOf(texture),0)
        EGL14.eglMakeCurrent(egl,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)
        if(target!=EGL14.EGL_NO_SURFACE)EGL14.eglDestroySurface(egl,target)
        if(context!=EGL14.EGL_NO_CONTEXT)EGL14.eglDestroyContext(egl,context)
        EGL14.eglReleaseThread();EGL14.eglTerminate(egl)
    }
    override fun close() {
        if(!released.compareAndSet(false,true))return
        closing=true
        val done=CountDownLatch(1)
        handler.post {
            try {reader.setOnImageAvailableListener(null,null);reader.close();disposeGl()}
            finally {done.countDown();thread.quitSafely()}
        }
        check(done.await(5,TimeUnit.SECONDS)) {"WP privacy surface did not close"}
    }
}
