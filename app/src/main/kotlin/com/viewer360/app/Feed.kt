package com.viewer360.app

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicInteger

/**
 * A stream of pictures that outlives the views showing it: it is attached to one GL context at a time.
 * [attach], [update] and [detach] belong on the thread of that context.
 */
class Feed(width: Int, height: Int, handler: Handler) {
    val texture = SurfaceTexture(false).apply { setDefaultBufferSize(width, height) }

    /** Told about every picture, on the thread of the handler. */
    @Volatile
    var onPicture: (() -> Unit)? = null

    /** Told about the first picture after [restart], with the time it came. */
    @Volatile
    var onFirst: ((Long) -> Unit)? = null

    /** False until something has arrived since [restart]: never show an old picture as the present surroundings. */
    @Volatile
    private var live = false

    /** The context it was attached to is gone; the texture cannot be used again. */
    @Volatile
    var broken = false
        private set

    @Volatile
    var lastArrival = 0L
        private set

    private val pending = AtomicInteger()
    private var name = 0

    init {
        texture.setOnFrameAvailableListener({
            lastArrival = SystemClock.uptimeMillis()
            pending.incrementAndGet()
            val first = !live
            live = true
            if (first) onFirst?.invoke(lastArrival)
            onPicture?.invoke()
        }, handler)
    }

    fun restart() {
        live = false
    }

    fun attach(): Boolean {
        if (broken) return false
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0)
        try {
            texture.attachToGLContext(id[0])
        } catch (e: RuntimeException) {
            Log.w(TAG, "Pictures cannot be attached", e)
            GLES20.glDeleteTextures(1, id, 0)
            broken = true
            return false
        }
        name = id[0]
        bind()
        for ((k, v) in listOf(
            GLES20.GL_TEXTURE_MIN_FILTER to GLES20.GL_LINEAR, GLES20.GL_TEXTURE_MAG_FILTER to GLES20.GL_LINEAR,
            GLES20.GL_TEXTURE_WRAP_S to GLES20.GL_CLAMP_TO_EDGE, GLES20.GL_TEXTURE_WRAP_T to GLES20.GL_CLAMP_TO_EDGE,
        )) GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, k, v)
        return true
    }

    /** Moves on to the latest picture. Returns whether there is one worth showing. */
    fun update(): Boolean {
        // In this order: what made it live is then among the pending ones.
        val showable = live
        // They queue up. Taking just one would leave the view behind for good after every hiccup.
        repeat(pending.getAndSet(0)) { texture.updateTexImage() }
        bind()
        return showable
    }

    private fun bind() = GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, name)

    fun detach() {
        try {
            if (EGL14.eglGetCurrentContext() == EGL14.EGL_NO_CONTEXT) {
                Log.i(TAG, "Context was gone before the pictures")
                broken = true
            } else texture.detachFromGLContext() // deletes the GL texture, too
        } catch (e: RuntimeException) {
            Log.w(TAG, "Pictures cannot be detached", e)
            broken = true
        }
    }

    /** The context vanished without a chance to [detach]. */
    fun contextLost() {
        broken = true
    }

    fun release() {
        texture.setOnFrameAvailableListener(null)
        texture.release()
    }
}
