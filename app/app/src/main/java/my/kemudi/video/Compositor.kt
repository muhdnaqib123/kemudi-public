package my.kemudi.video

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import my.kemudi.session.Diag
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch

/**
 * Builds each car frame from two parts: the phone apps' virtual display on top,
 * and Kemudi's own dock drawn underneath. The dock stays visible whatever app is open.
 *
 * Output is any Surface: the video encoder in the car, or a SurfaceView in the on-phone preview.
 */
class Compositor(
    private val w: Int,
    private val h: Int,
    private val dockH: Int,
    /** Size of the incoming picture, when it differs from the area it is drawn into. */
    private val inW: Int = w,
    private val inH: Int = h - dockH,
    /** Fraction cut from each side of the incoming picture (Android Auto margins). */
    cropX: Float = 0f,
    cropY: Float = 0f,
) {
    private val texIn = buf(cropX, cropY, 1f - cropX, cropY, cropX, 1f - cropY, 1f - cropX, 1f - cropY)
    private val appH = h - dockH
    // Display priority: this thread feeds the encoder, and the encoder starves if it is late.
    private val thread = HandlerThread("kemudi-gl", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)

    private var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var cfg: EGLConfig? = null
    private var pbuf: EGLSurface = EGL14.EGL_NO_SURFACE
    private var out: EGLSurface = EGL14.EGL_NO_SURFACE

    private var oesTex = 0
    private var dockTex = 0
    private var progOes = 0
    private var prog2d = 0
    private lateinit var st: SurfaceTexture
    private val stMatrix = FloatArray(16)
    private val identity = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }

    @Volatile private var dock: Bitmap? = null
    @Volatile private var dockDirty = false
    @Volatile private var released = false
    private var hasFrame = false
    private var lastDrawAt = 0L
    /** The newest picture was skipped by the gate and still has to reach the car. */
    private var owed = false

    /**
     * Asked before every draw. When it returns false the frame is dropped instead of drawn.
     *
     * Drawing is what makes the encoder produce a frame, so this is the only place the pipeline can
     * be throttled without breaking a GOP: dropping a decoded frame costs one update, while
     * overflowing the encoder costs the whole backlog and a wait for the next key frame.
     */
    @Volatile var gate: (() -> Boolean)? = null
    /** Frames thrown away because the car was behind. */
    @Volatile var skipped = 0L
        private set

    /** Surface the virtual display draws into. Valid after [start]. */
    lateinit var input: Surface
        private set

    fun start(output: Surface) = sync {
        initEgl()
        initGl()
        st = SurfaceTexture(oesTex)
        st.setDefaultBufferSize(inW, inH)
        st.setOnFrameAvailableListener({ onFrame() }, handler)
        input = Surface(st)
        attach(output)
        draw()
        handler.postDelayed(tick, 250)
    }

    /** Points the output at a new surface, for example after the encoder was rebuilt. */
    fun setOutput(output: Surface) = sync {
        attach(output)
        draw()
    }

    fun setDock(b: Bitmap) {
        dock = b
        dockDirty = true
        handler.post { draw() }
    }

    fun release() {
        if (released) return
        released = true
        sync {
            handler.removeCallbacks(tick)
            runCatching { st.release() }
            runCatching { input.release() }
            if (out != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, out)
            if (pbuf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, pbuf)
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroyContext(dpy, ctx)
            EGL14.eglTerminate(dpy)
        }
        thread.quitSafely()
    }

    // Redraws a few times a second even when apps are idle, so the test screen and the dock never
    // stall. With a gate, only when nothing was drawn for a while and the car has room: a still
    // picture gives the encoder no input, and the session watchdog would take that for a dead
    // encoder and rebuild it every 1.5 s.
    private val tick = object : Runnable {
        override fun run() {
            if (released) return
            val g = gate
            if (g == null || dockDirty) draw()
            else if (android.os.SystemClock.uptimeMillis() - lastDrawAt >= IDLE_REDRAW_MS && g()) draw()
            handler.postDelayed(this, 250)
        }
    }

    /** Draws a skipped picture as soon as the car has room, so the last one of an animation is not lost. */
    private val catchUp = object : Runnable {
        override fun run() {
            if (released || !owed) return
            if (gate?.invoke() == false) handler.postDelayed(this, CATCH_UP_MS) else draw()
        }
    }

    private fun onFrame() {
        if (released) return
        // The buffer must always be released back to the producer, even when the draw is skipped.
        runCatching { st.updateTexImage() }
        hasFrame = true
        if (gate?.invoke() == false) {
            skipped++
            if (!owed) {
                owed = true
                handler.postDelayed(catchUp, CATCH_UP_MS)
            }
            return
        }
        draw()
    }

    private fun sync(block: () -> Unit) {
        if (Thread.currentThread() == thread) { block(); return }
        val done = CountDownLatch(1)
        var err: Throwable? = null
        // A compositor that was already released runs nothing: do not wait for it forever.
        val posted = handler.post {
            try { block() } catch (t: Throwable) { err = t } finally { done.countDown() }
        }
        if (!posted) return
        done.await()
        err?.let { throw it }
    }

    private fun initEgl() {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        check(EGL14.eglInitialize(dpy, v, 0, v, 1)) { "eglInitialize failed" }
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        check(EGL14.eglChooseConfig(dpy, attrs, 0, configs, 0, 1, n, 0) && n[0] > 0) { "no EGL config" }
        cfg = configs[0]
        ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        pbuf = EGL14.eglCreatePbufferSurface(dpy, cfg, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(dpy, pbuf, pbuf, ctx)
    }

    private fun attach(output: Surface) {
        if (out != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(dpy, pbuf, pbuf, ctx)
            EGL14.eglDestroySurface(dpy, out)
            out = EGL14.EGL_NO_SURFACE
        }
        out = EGL14.eglCreateWindowSurface(dpy, cfg, output, intArrayOf(EGL14.EGL_NONE), 0)
        if (out == EGL14.EGL_NO_SURFACE) Diag.log("compositor: output surface failed (${EGL14.eglGetError()})")
    }

    private fun initGl() {
        val t = IntArray(2)
        GLES20.glGenTextures(2, t, 0)
        oesTex = t[0]
        dockTex = t[1]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        params(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dockTex)
        params(GLES20.GL_TEXTURE_2D)
        progOes = program(VS, FS_OES)
        prog2d = program(VS, FS_2D)
    }

    private fun params(target: Int) {
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun draw() {
        if (released || out == EGL14.EGL_NO_SURFACE) return
        owed = false
        handler.removeCallbacks(catchUp)
        lastDrawAt = android.os.SystemClock.uptimeMillis()
        if (!EGL14.eglMakeCurrent(dpy, out, out, ctx)) return
        GLES20.glViewport(0, 0, w, h)
        GLES20.glClearColor(0.04f, 0.05f, 0.07f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        if (hasFrame) {
            st.getTransformMatrix(stMatrix)
            GLES20.glViewport(0, dockH, w, appH)
            quad(progOes, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex, stMatrix, texIn)
        }

        val b = dock
        if (b != null) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dockTex)
            if (dockDirty) {
                dockDirty = false
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0)
            }
            GLES20.glViewport(0, 0, w, dockH)
            quad(prog2d, GLES20.GL_TEXTURE_2D, dockTex, identity, QUAD_TEX_FLIP)
        }
        EGLExt.eglPresentationTimeANDROID(dpy, out, System.nanoTime())
        EGL14.eglSwapBuffers(dpy, out)
    }

    private fun quad(prog: Int, target: Int, tex: Int, m: FloatArray, texCoords: FloatBuffer) {
        GLES20.glUseProgram(prog)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(target, tex)
        val aPos = GLES20.glGetAttribLocation(prog, "aPos")
        val aTex = GLES20.glGetAttribLocation(prog, "aTex")
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uTex"), 1, false, m, 0)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "s"), 0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, QUAD_POS)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texCoords)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun program(vs: String, fs: String): Int {
        fun shader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + GLES20.glGetShaderInfoLog(s) }
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        return p
    }

    companion object {
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private const val IDLE_REDRAW_MS = 250L
        private const val CATCH_UP_MS = 15L

        internal fun buf(vararg f: Float): FloatBuffer =
            ByteBuffer.allocateDirect(f.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(f); position(0) }

        private val QUAD_POS = buf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        private val QUAD_TEX = buf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
        // Bitmaps upload top row first, so flip them vertically.
        private val QUAD_TEX_FLIP = buf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)

        private const val VS = """
            attribute vec4 aPos;
            attribute vec4 aTex;
            uniform mat4 uTex;
            varying vec2 v;
            void main() { gl_Position = aPos; v = (uTex * aTex).xy; }
        """
        private const val FS_OES = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 v;
            uniform samplerExternalOES s;
            void main() { gl_FragColor = texture2D(s, v); }
        """
        private const val FS_2D = """
            precision mediump float;
            varying vec2 v;
            uniform sampler2D s;
            void main() { gl_FragColor = texture2D(s, v); }
        """
    }
}
