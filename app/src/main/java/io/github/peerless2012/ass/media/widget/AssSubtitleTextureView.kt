package io.github.peerless2012.ass.media.widget

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Message
import android.util.AttributeSet
import android.util.Log
import android.view.TextureView
import androidx.annotation.WorkerThread
import androidx.media3.common.C
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import io.github.peerless2012.ass.AssTexType
import io.github.peerless2012.ass.media.AssHandler
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * @Author peerless2012
 * @Email peerless2012@126.com
 * @DateTime 12/02/25 9:59 PM
 * @Version V1.0
 * @Description
 */
@UnstableApi
class AssSubtitleTextureView : TextureView, AssSubtitleRender, TextureView.SurfaceTextureListener {

    private val assHandler: AssHandler

    constructor(context: Context, assHandler: AssHandler) : this(context, null, assHandler)

    constructor(context: Context, attrs: AttributeSet?, assHandler: AssHandler) : this(
        context,
        attrs,
        0,
        assHandler
    )

    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int, assHandler: AssHandler) :
            super(context, attrs, defStyleAttr) {
        this.assHandler = assHandler
        isOpaque = false
        surfaceTextureListener = this
    }

    interface Renderer {
        @WorkerThread
        fun onSurfaceCreated()
        @WorkerThread
        fun onSurfaceChanged(width: Int, height: Int)
        @WorkerThread
        fun onDrawFrame(timestampNanos: Long): Boolean
        @WorkerThread
        fun onSurfaceDestroyed()
    }

    private var renderThread: AssRenderThread? = null

    override fun requestRender(timestampNanos: Long) {
        renderThread?.requestRender(timestampNanos)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        AssRenderThread(surface, width, height, AssRender(assHandler)).also {
            renderThread = it
            it.start()
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        renderThread?.onSurfaceSizeChanged(width, height)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        renderThread?.release()
        renderThread = null
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
    }

    companion object {

    }

    private class AssRenderThread(
        private val surfaceTexture: SurfaceTexture,
        private var width: Int,
        private var height: Int,
        private val render: Renderer
    ) : HandlerThread("AssTexRenderThread"), Handler.Callback {

        private val TAG = "AssTexRenderThread"

        private val MSG_INIT = 1
        private val MSG_DRAW = 2
        private val MSG_SURFACE_SIZE_CHANGED = 3
        private val MSG_RELEASE = 4

        @Volatile private var stopping = false
        private lateinit var handler: Handler

        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var lastDrawTimestampNanos: Long = 0L

        override fun start() {
            super.start()
            handler = Handler(looper, this)
            handler.sendEmptyMessage(MSG_INIT)
        }

        fun requestRender(timestampNanos: Long) {
            if (!isAlive || stopping) return
            handler.removeMessages(MSG_DRAW)
            handler.obtainMessage(MSG_DRAW, timestampNanos).sendToTarget()
        }

        fun onSurfaceSizeChanged(width: Int, height: Int) {
            this.width = width
            this.height = height
            handler.sendEmptyMessage(MSG_SURFACE_SIZE_CHANGED)
        }

        fun release() {
            handler.sendEmptyMessage(MSG_RELEASE)
        }

        override fun handleMessage(msg: Message): Boolean {
            try {
                when (msg.what) {
                    MSG_INIT -> initInternal()
                    MSG_DRAW -> drawInternal(msg.obj as Long)
                    MSG_SURFACE_SIZE_CHANGED -> sizeChangedInternal(width, height)
                    MSG_RELEASE -> releaseInternal()
                }
            } catch (e: Exception) {
                Log.e(TAG, "GL thread error", e)
                releaseInternal()
            }
            return true
        }

        private fun initInternal() {
            try {
                eglDisplay = GlUtil.getDefaultEglDisplay()
                eglContext = GlUtil.createEglContext(eglDisplay)
                eglSurface = GlUtil.createEglSurface(eglDisplay, surfaceTexture, C.COLOR_TRANSFER_SDR, false)
                EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
                render.onSurfaceCreated()
                this.sizeChangedInternal(width, height)
            } catch (e: GlUtil.GlException) {
                Log.e(TAG, "Failed to initialize EGL", e)
                throw IllegalStateException("EGL initialization failed", e)
            }
        }

        private fun sizeChangedInternal(width: Int, height: Int) {
            render.onSurfaceChanged(width, height)
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                GlUtil.clearFocusedBuffers()
                EGL14.eglSwapBuffers(eglDisplay, eglSurface)
            }
            if (lastDrawTimestampNanos != 0L) {
                drawInternal(lastDrawTimestampNanos)
            }
        }

        private fun drawInternal(timestampNanos: Long) {
            lastDrawTimestampNanos = timestampNanos
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return
            if (render.onDrawFrame(timestampNanos)) {
                EGL14.eglSwapBuffers(eglDisplay, eglSurface)
            }
        }

        private fun releaseInternal() {
            stopping = true
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                try {
                    render.onSurfaceDestroyed()
                    GlUtil.destroyEglSurface(eglDisplay, eglSurface)
                    GlUtil.destroyEglContext(eglDisplay, eglContext)
                } catch (e: GlUtil.GlException) {
                    Log.e(TAG, "Failed to release EGL resources", e)
                } finally {
                    eglDisplay = EGL14.EGL_NO_DISPLAY
                    eglContext = EGL14.EGL_NO_CONTEXT
                    eglSurface = EGL14.EGL_NO_SURFACE
                }
            }
            quit()
        }
    }

    private class AssRender(private val assHandler: AssHandler) : Renderer {

        private val textureCoords = floatArrayOf(
            0f, 0f,  // Top left
            1f, 0f,  // Top right
            0f, 1f,  // Bottom left
            1f, 1f   // Bottom right
        )

        private var surfaceDirty = true

        private var forceNextRender = false

        private var surfaceSize = Size.ZERO

        private var renderSize = Size.ZERO

        private var texCoordBufferId = 0
        private var boxLocation = -1

        override fun onSurfaceCreated() {
            // The shader derives positions directly from the texture corners. An unused
            // position attribute is optimized out and enabling location -1 kills the GL thread.
            val program = GlProgram(partVertex, rgbaFragment)
            rgbaProgram = program
            program.use()
            boxLocation = program.getUniformLocation("u_Box")
            val corners = program.getAttributeArrayLocationAndEnable("a_TexCoord")
            val texCordBuffer = ByteBuffer.allocateDirect(textureCoords.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .put(textureCoords)
            texCordBuffer.position(0)

            val buffers = IntArray(1)
            GLES20.glGenBuffers(1, buffers, 0)
            texCoordBufferId = buffers[0]
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, texCoordBufferId)
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, textureCoords.size * 4, texCordBuffer, GLES20.GL_STATIC_DRAW)
            GlUtil.checkGlError()
            GLES20.glVertexAttribPointer(corners, 2, GLES20.GL_FLOAT, false, 0, 0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GlUtil.checkGlError()
        }

        override fun onSurfaceChanged(width: Int, height: Int) {
            surfaceSize = Size(width, height)
            renderSize = assHandler.computeRenderSize(width, height)
            assHandler.render?.setFrameSize(renderSize.width, renderSize.height)
            GLES20.glViewport(0, 0, width, height)
            forceNextRender = true
        }

        /** (Encore) The last frame drawn, so an unchanged frame isn't uploaded and drawn again. */
        private var lastFrame: io.github.peerless2012.ass.media.ParallelAssPool.Composite? = null

        // (Encore) One texture the size of the picture, reused: each part goes in at its own place, with a single call.
        private var frameTex = 0
        private var frameTexW = 0
        private var frameTexH = 0
        private var rgbaProgram: GlProgram? = null

        /** u_Box: a part's left, top, right and bottom, as fractions of the picture. */
        private val partVertex = """
            attribute vec2 a_TexCoord;
            uniform vec4 u_Box;
            varying vec2 v_TexCoord;
            void main() {
                v_TexCoord = mix(u_Box.xy, u_Box.zw, a_TexCoord);
                gl_Position = vec4(v_TexCoord.x * 2.0 - 1.0, 1.0 - v_TexCoord.y * 2.0, 0.0, 1.0);
            }
        """.trimIndent()

        // Full precision where there is some: with less, pixels at the far side of a 1920 wide texture blur.
        private val rgbaFragment = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec2 v_TexCoord;
            uniform sampler2D u_Texture;
            void main() { gl_FragColor = texture2D(u_Texture, v_TexCoord); }
        """.trimIndent()

        private fun useTexture(w: Int, h: Int) {
            if (frameTex == 0 || frameTexW != w || frameTexH != h) {
                if (frameTex != 0) GlUtil.deleteTexture(frameTex)
                val ids = IntArray(1)
                GLES20.glGenTextures(1, ids, 0)
                frameTex = ids[0]
                // Glyph edges already have antialiasing from libass. Avoid a second pass at 1:1.
                val sampleFilter = if (surfaceSize.width == w && surfaceSize.height == h)
                    GLES20.GL_NEAREST else GLES20.GL_LINEAR
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, frameTex)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, sampleFilter)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, sampleFilter)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
                frameTexW = w; frameTexH = h
            } else GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, frameTex)
        }

        override fun onDrawFrame(timestampNanos: Long): Boolean {
            val pool = assHandler.pool
            val pooled = pool.frameFor(timestampNanos / 1000)
            val force = forceNextRender
            forceNextRender = false
            if (pooled == null && !force) return false
            // The same picture, maybe drawn by another worker: it's on screen already.
            if (pooled != null && pooled.looksLike(lastFrame) && !force) return false
            lastFrame = pooled
            pool.markDisplayed(pooled)
            val parts = pooled?.parts.orEmpty().filter { !it.bitmap.isRecycled }

            // no content && surface already clean
            if (parts.isEmpty() && !surfaceDirty) return false

            val drawStart = System.nanoTime()
            var uploadNs = 0L
            GlUtil.clearFocusedBuffers()
            GLES20.glViewport(0, 0, surfaceSize.width, surfaceSize.height)
            surfaceDirty = parts.isNotEmpty()
            if (parts.isNotEmpty()) {
                val w = pool.renderWidth; val h = pool.renderHeight
                useTexture(w, h)
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
                for (p in parts) {
                    val r = p.x + p.bitmap.width; val b = p.y + p.bitmap.height
                    if (r > w || b > h) continue // drawn before the screen's size changed
                    val u = System.nanoTime()
                    android.opengl.GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, p.x, p.y, p.bitmap)
                    uploadNs += System.nanoTime() - u
                    GLES20.glUniform4f(boxLocation, p.x.toFloat() / w, p.y.toFloat() / h, r.toFloat() / w, b.toFloat() / h)
                    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                }
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
                GlUtil.checkGlError()
            }
            pool.statDraws++
            pool.statDrawNs += System.nanoTime() - drawStart
            pool.statUploadNs += uploadNs
            return true
        }

        override fun onSurfaceDestroyed() {
            if (frameTex != 0) { GlUtil.deleteTexture(frameTex); frameTex = 0 }
            rgbaProgram?.delete(); rgbaProgram = null
            assHandler.pool.markDisplayed(null)
            GlUtil.deleteBuffer(texCoordBufferId)

        }

    }
}