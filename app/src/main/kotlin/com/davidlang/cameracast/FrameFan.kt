package com.davidlang.cameracast

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.GLUtils
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class PreviewSink(val surface: Surface, val width: Int, val height: Int)

/**
 * One camera surface, drawn to the phone and to the encoder.
 * The encoder keeps the camera's size. The phone view is a smaller copy of that frame.
 */
class FrameFan {
    private var thread = HandlerThread("CameraCastFan")
    private var handler: Handler? = null
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var copySurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var copyReader: ImageReader? = null
    private var copyW = 0
    private var copyH = 0
    private var textureId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var cameraSurface: Surface? = null
    private var program = 0
    private var program2d = 0
    private var aPos2 = 0
    private var aTex2 = 0
    private var uTex2 = 0
    private var uTurns2 = 0
    private var uBlack2 = 0
    private var bitmapTex = 0
    @Volatile private var bitmapPending = false
    private var aPos = 0
    private var aTex = 0
    private var uTex = 0
    private var uTurns = 0
    private var uBlack = 0
    private val texMatrix = FloatArray(16)
    private var previewW = 1
    private var previewH = 1
    private var encoderW = 1
    private var encoderH = 1
    private var previewTurns = 0
    private var encoderTurns = 0
    private var coverBlack = false
    private var encoderHold = false
    private var coverFps = 30
    private var ready = false
    private val coverTick = Runnable { coverFrame() }

    fun start(): Boolean {
        if (thread.isAlive && ready) return true
        if (!thread.isAlive) {
            thread = HandlerThread("CameraCastFan")
            thread.start()
        } else if (thread.state == Thread.State.NEW) {
            thread.start()
        }
        val created = Handler(thread.looper)
        handler = created
        val latch = CountDownLatch(1)
        var ok = false
        created.post {
            ok = initGl()
            ready = ok
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
        return ok
    }

    fun openInput(width: Int, height: Int): Surface? {
        val created = handler ?: return null
        val latch = CountDownLatch(1)
        var surface: Surface? = null
        created.post {
            surface = input(width, height)
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
        return surface
    }

    fun attachPreview(sink: PreviewSink) {
        postAndWait {
            previewW = sink.width.coerceAtLeast(1)
            previewH = sink.height.coerceAtLeast(1)
            previewSurface = replaceWindow(previewSurface, sink.surface)
        }
    }

    fun detachPreview() {
        postAndWait {
            destroyWindow(previewSurface)
            previewSurface = EGL14.EGL_NO_SURFACE
        }
    }

    fun attachEncoder(surface: Surface, width: Int, height: Int) {
        postAndWait {
            encoderW = width.coerceAtLeast(1)
            encoderH = height.coerceAtLeast(1)
            encoderSurface = replaceWindow(encoderSurface, surface)
        }
    }

    fun detachEncoder() {
        postAndWait {
            destroyWindow(encoderSurface)
            encoderSurface = EGL14.EGL_NO_SURFACE
        }
    }

    fun attachCopy(width: Int, height: Int) {
        postAndWait {
            val w = width.coerceAtLeast(2)
            val h = height.coerceAtLeast(2)
            if (copyReader != null && copyW == w && copyH == h && copySurface != EGL14.EGL_NO_SURFACE) {
                return@postAndWait
            }
            releaseCopyLocked()
            val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            copyReader = reader
            copyW = w
            copyH = h
            copySurface = replaceWindow(copySurface, reader.surface)
        }
    }

    fun detachCopy() {
        postAndWait { releaseCopyLocked() }
    }

    fun copyLatest(): Bitmap? {
        val reader = copyReader ?: return null
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride.coerceAtLeast(1)
            val rowStride = plane.rowStride
            val width = image.width
            val height = image.height
            val padded = if (pixelStride == 0) width else rowStride / pixelStride
            val bitmap = Bitmap.createBitmap(padded.coerceAtLeast(width), height, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(buffer)
            if (padded == width) bitmap
            else {
                val cropped = Bitmap.createBitmap(bitmap, 0, 0, width, height)
                bitmap.recycle()
                cropped
            }
        } catch (_: Exception) {
            null
        } finally {
            try {
                image.close()
            } catch (_: Exception) {
            }
        }
    }

    fun setTurns(preview: Int, encoder: Int) {
        postAndWait {
            previewTurns = ((preview % 4) + 4) % 4
            encoderTurns = if (encoder % 2 == 0) ((encoder % 4) + 4) % 4 else encoderTurns
        }
    }

    fun setCoverBlack(on: Boolean, fps: Int = 30) {
        postAndWait {
            coverBlack = on
            coverFps = fps.coerceAtLeast(1)
            handler?.removeCallbacks(coverTick)
            if (on) handler?.post(coverTick)
        }
    }

    fun setEncoderHold(on: Boolean) {
        postAndWait { encoderHold = on }
    }

    /** A USB frame, drawn to the phone and the encoder on this fan. */
    fun drawBitmap(bitmap: Bitmap) {
        val created = handler
        if (created == null || !ready || bitmapPending) {
            bitmap.recycle()
            return
        }
        bitmapPending = true
        created.post {
            bitmapPending = false
            try {
                if (ready && !coverBlack && !bitmap.isRecycled) uploadBitmap(bitmap)
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
    }

    fun renderBlackOnce() {
        postAndWait { draw(black = true, preview = false, encoder = true) }
    }

    /** One black encoder frame, then hold, with no camera frame between them. */
    fun blackThenHold() {
        postAndWait {
            draw(black = true, preview = false, encoder = true)
            encoderHold = true
        }
    }

    private fun postAndWait(block: () -> Unit) {
        val created = handler ?: return
        val latch = CountDownLatch(1)
        created.post {
            try {
                block()
            } finally {
                latch.countDown()
            }
        }
        latch.await(1, TimeUnit.SECONDS)
    }

    fun release() {
        val created = handler ?: return
        val latch = CountDownLatch(1)
        created.post {
            releaseGl()
            latch.countDown()
        }
        latch.await(1, TimeUnit.SECONDS)
        thread.quitSafely()
        handler = null
        ready = false
    }

    private fun initGl(): Boolean {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return false
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return false
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) || count[0] < 1) return false
        config = configs[0]
        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        if (context == EGL14.EGL_NO_CONTEXT) return false
        val pb = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
        pbuffer = EGL14.eglCreatePbufferSurface(display, config, pb, 0)
        if (pbuffer == EGL14.EGL_NO_SURFACE) return false
        if (!EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)) return false
        program = program(VERTEX, FRAGMENT)
        if (program == 0) return false
        program2d = program(VERTEX, FRAGMENT_2D)
        if (program2d == 0) return false
        aPos2 = GLES20.glGetAttribLocation(program2d, "aPosition")
        aTex2 = GLES20.glGetAttribLocation(program2d, "aTexCoord")
        uTex2 = GLES20.glGetUniformLocation(program2d, "uTexMatrix")
        uTurns2 = GLES20.glGetUniformLocation(program2d, "uTurns")
        uBlack2 = GLES20.glGetUniformLocation(program2d, "uBlack")
        val bitmapTextures = IntArray(1)
        GLES20.glGenTextures(1, bitmapTextures, 0)
        bitmapTex = bitmapTextures[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bitmapTex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        aPos = GLES20.glGetAttribLocation(program, "aPosition")
        aTex = GLES20.glGetAttribLocation(program, "aTexCoord")
        uTex = GLES20.glGetUniformLocation(program, "uTexMatrix")
        uTurns = GLES20.glGetUniformLocation(program, "uTurns")
        uBlack = GLES20.glGetUniformLocation(program, "uBlack")
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        textureId = textures[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return true
    }

    private fun input(width: Int, height: Int): Surface? {
        if (!ready) return null
        val existing = cameraSurface
        val texture = surfaceTexture
        if (existing != null && texture != null) {
            texture.setDefaultBufferSize(width, height)
            return existing
        }
        val created = SurfaceTexture(textureId)
        created.setDefaultBufferSize(width, height)
        val loop = handler ?: return null
        created.setOnFrameAvailableListener({ loop.post { onFrame() } }, loop)
        surfaceTexture = created
        val surface = Surface(created)
        cameraSurface = surface
        return surface
    }

    private fun coverFrame() {
        if (!coverBlack) return
        draw(black = true, preview = true, encoder = !encoderHold)
        handler?.postDelayed(coverTick, (1000L / coverFps).coerceAtLeast(1L))
    }

    private fun onFrame() {
        val texture = surfaceTexture ?: return
        try {
            texture.updateTexImage()
            texture.getTransformMatrix(texMatrix)
        } catch (_: Exception) {
            return
        }
        if (coverBlack) {
            draw(black = true, preview = true, encoder = !encoderHold)
            return
        }
        draw(black = false, preview = true, encoder = !encoderHold)
    }

    private fun uploadBitmap(bitmap: Bitmap) {
        if (display == EGL14.EGL_NO_DISPLAY || bitmapTex == 0) return
        if (!EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)) return
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bitmapTex)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        draw2d(preview = true, encoder = !encoderHold)
    }

    private fun draw2d(preview: Boolean, encoder: Boolean) {
        if (preview && previewSurface != EGL14.EGL_NO_SURFACE) {
            draw2dTo(previewSurface, previewW, previewH, previewTurns)
        }
        if (encoder && encoderSurface != EGL14.EGL_NO_SURFACE) {
            draw2dTo(encoderSurface, encoderW, encoderH, encoderTurns)
        }
        if (copySurface != EGL14.EGL_NO_SURFACE) {
            draw2dTo(copySurface, copyW, copyH, previewTurns)
        }
    }

    private fun draw2dTo(surface: EGLSurface, width: Int, height: Int, turns: Int) {
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(program2d)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bitmapTex)
        GLES20.glUniformMatrix4fv(uTex2, 1, false, BITMAP_UPRIGHT, 0)
        GLES20.glUniform1f(uTurns2, turns.toFloat())
        GLES20.glUniform1f(uBlack2, 0f)
        val buffer = vertexBuffer
        buffer.position(0)
        GLES20.glVertexAttribPointer(aPos2, 2, GLES20.GL_FLOAT, false, 16, buffer)
        buffer.position(2)
        GLES20.glVertexAttribPointer(aTex2, 2, GLES20.GL_FLOAT, false, 16, buffer)
        GLES20.glEnableVertexAttribArray(aPos2)
        GLES20.glEnableVertexAttribArray(aTex2)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        EGL14.eglSwapBuffers(display, surface)
    }

    private fun draw(black: Boolean, preview: Boolean, encoder: Boolean) {
        if (display == EGL14.EGL_NO_DISPLAY) return
        if (preview && previewSurface != EGL14.EGL_NO_SURFACE) {
            drawTo(previewSurface, previewW, previewH, if (black) 0 else previewTurns, black)
        }
        if (encoder && encoderSurface != EGL14.EGL_NO_SURFACE) {
            drawTo(encoderSurface, encoderW, encoderH, if (black) 0 else encoderTurns, black)
        }
        if (copySurface != EGL14.EGL_NO_SURFACE) {
            drawTo(copySurface, copyW, copyH, if (black) 0 else previewTurns, black)
        }
    }

    private fun drawTo(surface: EGLSurface, width: Int, height: Int, turns: Int, black: Boolean) {
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(program)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (!black) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glUniformMatrix4fv(uTex, 1, false, texMatrix, 0)
        }
        GLES20.glUniform1f(uTurns, turns.toFloat())
        GLES20.glUniform1f(uBlack, if (black) 1f else 0f)
        val buffer = vertexBuffer
        buffer.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, buffer)
        buffer.position(2)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, buffer)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        EGL14.eglSwapBuffers(display, surface)
    }

    private fun replaceWindow(previous: EGLSurface, surface: Surface): EGLSurface {
        destroyWindow(previous)
        val created = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        return if (created == null || created == EGL14.EGL_NO_SURFACE) EGL14.EGL_NO_SURFACE else created
    }

    private fun destroyWindow(surface: EGLSurface) {
        if (surface == EGL14.EGL_NO_SURFACE || display == EGL14.EGL_NO_DISPLAY) return
        if (EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW) == surface) {
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
        }
        EGL14.eglDestroySurface(display, surface)
    }

    private fun releaseCopyLocked() {
        destroyWindow(copySurface)
        copySurface = EGL14.EGL_NO_SURFACE
        try {
            copyReader?.close()
        } catch (_: Exception) {
        }
        copyReader = null
        copyW = 0
        copyH = 0
    }

    private fun releaseGl() {
        destroyWindow(previewSurface)
        destroyWindow(encoderSurface)
        releaseCopyLocked()
        previewSurface = EGL14.EGL_NO_SURFACE
        encoderSurface = EGL14.EGL_NO_SURFACE
        cameraSurface?.release()
        cameraSurface = null
        surfaceTexture?.release()
        surfaceTexture = null
        if (display != EGL14.EGL_NO_DISPLAY) {
            if (bitmapTex != 0) GLES20.glDeleteTextures(1, intArrayOf(bitmapTex), 0)
            bitmapTex = 0
            if (program2d != 0) GLES20.glDeleteProgram(program2d)
            program2d = 0
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, pbuffer)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }
        display = EGL14.EGL_NO_DISPLAY
        context = EGL14.EGL_NO_CONTEXT
        pbuffer = EGL14.EGL_NO_SURFACE
        if (program != 0) GLES20.glDeleteProgram(program)
        program = 0
    }

    private fun program(vertex: String, fragment: String): Int {
        val vs = shader(GLES20.GL_VERTEX_SHADER, vertex)
        val fs = shader(GLES20.GL_FRAGMENT_SHADER, fragment)
        if (vs == 0 || fs == 0) return 0
        val id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, vs)
        GLES20.glAttachShader(id, fs)
        GLES20.glLinkProgram(id)
        val link = IntArray(1)
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, link, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return if (link[0] == 0) 0 else id
    }

    private fun shader(type: Int, source: String): Int {
        val id = GLES20.glCreateShader(type)
        GLES20.glShaderSource(id, source)
        GLES20.glCompileShader(id)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, ok, 0)
        return if (ok[0] == 0) 0 else id
    }

    private companion object {
        const val EGL_RECORDABLE = 0x3142
        val vertexBuffer = java.nio.ByteBuffer.allocateDirect(16 * 4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(
                floatArrayOf(
                    -1f, -1f, 0f, 0f,
                    1f, -1f, 1f, 0f,
                    -1f, 1f, 0f, 1f,
                    1f, 1f, 1f, 1f,
                ),
            )
            position(0)
        }
        const val VERTEX = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            uniform mat4 uTexMatrix;
            varying vec2 vTex;
            void main() {
              gl_Position = aPosition;
              vTex = (uTexMatrix * aTexCoord).xy;
            }
        """
        const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES sTex;
            uniform float uTurns;
            uniform float uBlack;
            void main() {
              if (uBlack > 0.5) {
                gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
              } else {
                vec2 uv = vTex;
                if (uTurns > 2.5) uv = vec2(1.0 - uv.y, uv.x);
                else if (uTurns > 1.5) uv = vec2(1.0 - uv.x, 1.0 - uv.y);
                else if (uTurns > 0.5) uv = vec2(uv.y, 1.0 - uv.x);
                gl_FragColor = texture2D(sTex, uv);
              }
            }
        """
        const val FRAGMENT_2D = """
            precision mediump float;
            varying vec2 vTex;
            uniform sampler2D sTex;
            uniform float uTurns;
            uniform float uBlack;
            void main() {
              if (uBlack > 0.5) {
                gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
              } else {
                vec2 uv = vTex;
                if (uTurns > 2.5) uv = vec2(1.0 - uv.y, uv.x);
                else if (uTurns > 1.5) uv = vec2(1.0 - uv.x, 1.0 - uv.y);
                else if (uTurns > 0.5) uv = vec2(uv.y, 1.0 - uv.x);
                gl_FragColor = texture2D(sTex, uv);
              }
            }
        """
        /** Bitmap row 0 is the top. Texture v=0 is the bottom, so the 2D draw flips V. */
        val BITMAP_UPRIGHT = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, -1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 1f, 0f, 1f,
        )
    }
}
