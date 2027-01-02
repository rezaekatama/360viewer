package com.viewer360.app

import android.content.Context
import android.opengl.EGL14
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.viewer360.core.Blend
import com.viewer360.core.Draw
import com.viewer360.core.GridLayout
import com.viewer360.core.Mat4
import com.viewer360.core.Mesh
import com.viewer360.core.PaneScene
import com.viewer360.core.VertexFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10

/** Shows the scenes produced by the core module, textured with whatever [source] delivers. */
class SurroundView(context: Context) : GLSurfaceView(context) {
    private val main = Handler(Looper.getMainLooper())
    private val renderer = Renderer()
    private var resumed = false

    /** What [source] delivers while it is running. Set on the main thread. */
    @Volatile
    private var feed: Feed? = null

    /** Set on the main thread; replaces the running source immediately. */
    @Volatile
    var source: FrameSource? = null
        set(value) {
            disconnect()
            field = value
            if (resumed) connect()
        }

    /** Produces the draw calls for a view of the given size. Runs on the GL thread. */
    @Volatile
    var scene: ((width: Int, height: Int) -> List<PaneScene>)? = null

    @Volatile
    var grid = GridLayout()

    /**
     * While set, receives the combined picture as packed RGB, about ten times a second, on the GL thread.
     * The array belongs to the receiver.
     */
    @Volatile
    var grab: ((rgb: IntArray, width: Int, height: Int) -> Unit)? = null

    /** Size of the picture for [grab]. Half the usual resolution is plenty for calibrating, and quick to read back. */
    @Volatile
    var grabSize = GRAB_SIZE

    /** Asked before a picture for [grab] is read back, which is a waste of time while the last one is being worked on. */
    @Volatile
    var grabReady: () -> Boolean = { true }

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(::chooseConfig)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        // Compiling shaders and uploading the car again would delay every opening.
        preserveEGLContextOnPause = true
    }

    /** Smooth edges if possible, and as much depth precision as there is: the parts of the car lie millimetres apart. */
    private fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
        for ((samples, depth) in listOf(4 to 24, 4 to 16, 2 to 16, 0 to 24, 0 to 16)) {
            val wanted = intArrayOf(
                EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_DEPTH_SIZE, depth,
                EGL10.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0, EGL10.EGL_SAMPLES, samples,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL10.EGL_NONE,
            )
            val found = arrayOfNulls<EGLConfig>(64)
            val count = IntArray(1)
            if (!egl.eglChooseConfig(display, wanted, found, found.size, count)) continue
            val value = IntArray(1)
            // The surface is opaque: a configuration with alpha would let whatever lies behind shine through.
            found.take(count[0]).firstOrNull {
                egl.eglGetConfigAttrib(display, it, EGL10.EGL_RED_SIZE, value) && value[0] == 8 &&
                    egl.eglGetConfigAttrib(display, it, EGL10.EGL_ALPHA_SIZE, value) && value[0] == 0
            }?.let { return it }
        }
        error("No suitable EGL configuration")
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // Without waiting for the surface: both take their time.
        if (feed == null) connect()
    }

    override fun onPause() {
        resumed = false
        disconnect { super.onPause() }
    }

    private fun connect() {
        feed = source?.start()?.also { it.onPicture = ::requestRender }
        requestRender()
    }

    /** [wait] has to return only after the GL thread has done what was queued before. */
    private fun disconnect(wait: () -> Unit = ::finishQueue) {
        val f = feed
        feed = null
        if (f != null) queueEvent(renderer::detach)
        wait()
        if (f == null) return
        f.onPicture = null
        source?.stop()
    }

    private fun finishQueue() {
        if (!resumed) return
        val done = CountDownLatch(1)
        queueEvent(done::countDown)
        if (!done.await(2, TimeUnit.SECONDS)) Log.w(TAG, "GL thread is stuck")
    }

    /** The pictures went to a context that no longer exists, or cannot be had for another reason. */
    private fun reconnect(lost: Feed) {
        if (!resumed || feed !== lost) return
        disconnect()
        connect()
    }

    private inner class Renderer : GLSurfaceView.Renderer {
        private var width = 1
        private var height = 1
        private var attached: Feed? = null

        /** Whether there is a present picture to texture with. */
        private var live = false
        private val painter = Painter()

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            // It belonged to the previous context.
            frameBuffer = 0
            painter.onContext()

            attached?.let {
                it.contextLost()
                main.post { reconnect(it) }
            }
            attached = null
        }

        fun detach() {
            attached?.detach()
            attached = null
        }

        private fun attach(f: Feed?) {
            detach()
            if (f == null) return
            blackSince = 0
            if (f.attach()) attached = f else main.postDelayed({ reconnect(f) }, RECONNECT_MS)
            grabbed = 0
        }

        override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
            width = w
            height = h
        }

        override fun onDrawFrame(gl: GL10?) {
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glDepthMask(true)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            val f = feed
            if (f !== attached && f?.broken != true) attach(f)
            live = attached?.update() ?: false
            if (live) {
                if (blackSince > 0) Log.i(TAG, "Without picture for ${SystemClock.uptimeMillis() - blackSince} ms")
                blackSince = -1
            }
            attached?.texture?.getTransformMatrix(painter.texMatrix)
            if (live) grab?.let {
                val t = attached?.texture ?: return@let
                val now = SystemClock.uptimeMillis()
                // The timestamp stays 0 until the source has delivered something.
                if (t.timestamp != grabbed && now - grabbedAt >= GRAB_INTERVAL_MS && grabReady()) {
                    grabbed = t.timestamp
                    grabbedAt = now
                    val (w, h) = grabSize
                    it(readPicture(w, h), w, h)
                }
            }
            val panes = scene?.invoke(width, height) ?: return
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
            for (p in panes) painter.draw(p, grid, live)
            // Presenting the picture must not be limited to the last pane; some drivers do that.
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            painter.endFrame()
            // Counted from the end, because the first frame may take a while itself.
            if (blackSince == 0L) blackSince = SystemClock.uptimeMillis()
            val error = GLES20.glGetError()
            if (error != GLES20.GL_NO_ERROR) Log.w(TAG, "GL error $error")
        }

        private var grabbed = 0L

        /** When the first frame without a picture was drawn, 0 before the first frame, -1 as soon as there is one. */
        private var blackSince = 0L
        private var grabbedAt = 0L
        private var frameBuffer = 0
        private var frameTexture = 0
        private var pixels = ByteBuffer.allocateDirect(0)

        /** Upside down in GL's eyes, so that the rows come out from top to bottom. */
        private val upright = Mesh(
            VertexFormat.TEXTURED,
            floatArrayOf(-1f, -1f, 0f, 0f, 0f, 1f, 1f, -1f, 0f, 1f, 0f, 1f, 1f, 1f, 0f, 1f, 1f, 1f, -1f, 1f, 0f, 0f, 1f, 1f),
            shortArrayOf(0, 1, 2, 0, 2, 3),
        )

        private fun createFrameBuffer(w: Int, h: Int): Int {
            val id = IntArray(2)
            GLES20.glGenTextures(1, id, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0])
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
            GLES20.glGenFramebuffers(1, id, 1)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, id[1])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, id[0], 0)
            val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
            if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) Log.e(TAG, "Frame buffer incomplete: $status")
            frameTexture = id[0]
            pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            return id[1]
        }

        private fun readPicture(w: Int, h: Int): IntArray {
            if (frameBuffer != 0 && pixels.capacity() != w * h * 4) {
                GLES20.glDeleteFramebuffers(1, intArrayOf(frameBuffer), 0)
                GLES20.glDeleteTextures(1, intArrayOf(frameTexture), 0)
                frameBuffer = 0
            }
            if (frameBuffer == 0) frameBuffer = createFrameBuffer(w, h)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, frameBuffer)
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            GLES20.glViewport(0, 0, w, h)
            painter.drawMesh(Draw(upright, Mat4.IDENTITY, Blend.NONE), floatArrayOf(0f, 0f, 1f, 1f))
            pixels.position(0)
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            val out = IntArray(w * h)
            val rgba = pixels.asIntBuffer()
            rgba.get(out)
            // Little endian: red is the lowest byte.
            for (i in out.indices) out[i].let { c -> out[i] = (c and 255 shl 16) or (c and 0xff00) or (c shr 16 and 255) }
            return out
        }
    }

    private companion object {
        val GRAB_SIZE = 1280 to 720
        const val GRAB_INTERVAL_MS = 80L
        const val RECONNECT_MS = 300L
    }
}
