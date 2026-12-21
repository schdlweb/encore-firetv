package app.encore.tv.player

import android.util.Log
import io.github.peerless2012.ass.Ass
import io.github.peerless2012.ass.AssTexType
import kotlin.concurrent.thread

/**
 * Times libass on this device with an effects-heavy karaoke script (glow, outlines, colour
 * sweeps, moving heart sprites), at a few render sizes and cache limits.
 * Debug only: adb shell am start -n app.encore.tv/.MainActivity --ez benchmark_ass true
 */
object AssBenchmark {
    private fun script(heavy: Boolean = true): String {
        val sb = StringBuilder()
        sb.append("""
            [Script Info]
            ScriptType: v4.00+
            PlayResX: 1920
            PlayResY: 1080

            [V4+ Styles]
            Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
            Style: Kara,Arial,72,&H00FFFFFF,&H00FF88CC,&H00FFE0F0,&H80000000,1,0,0,0,100,100,0,0,1,5,2,8,40,40,60,1
            Style: Heart,Arial,40,&H00B469FF,&H00B469FF,&H00FFFFFF,&H00000000,0,0,0,0,100,100,0,0,1,2,0,7,0,0,0,1

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
        """.trimIndent()).append('\n')
        val words = listOf("jundo", "hyaku", "paa", "no", "omoi", "wo", "ishin", "denshin", "sasetai", "na")
        // Two glowing karaoke lines with per-syllable colour sweeps.
        for (line in 0..1) {
            val text = words.joinToString(" ") { "{\\kf40}$it" }
            sb.append("Dialogue: 0,0:00:00.00,0:00:06.00,Kara,,0,0,${60 + line * 90},,{\\blur4\\bord5\\t(0,6000,\\fscx105)}$text\n")
            if (heavy) sb.append("Dialogue: 1,0:00:00.00,0:00:06.00,Kara,,0,0,${60 + line * 90},,{\\blur10\\alpha&HA0&\\bord8}$text\n")
        }
        // 60 heart sprites drifting, spinning and fading.
        val heart = "m 0 10 b 0 0 15 0 15 10 b 15 0 30 0 30 10 b 30 20 15 28 15 32 b 15 28 0 20 0 10"
        for (i in 0 until if (heavy) 60 else 15) {
            val x = 300 + (i * 97) % 1300
            val start = (i * 90) % 5000
            sb.append("Dialogue: 2,0:00:0${start / 1000}.${"%02d".format((start % 1000) / 10)},0:00:06.00,Heart,,0,0,0,," +
                "{\\move($x,150,${x + 40},40)\\blur2\\t(\\frz${(i % 7) * 20 - 60})\\fad(200,400)\\p1}$heart{\\p0}\n")
        }
        return sb.toString()
    }

    /** An offscreen GL context, so the TEXTURE path (what the player uses on this GPU) can be timed. */
    private fun makeGlCurrent(): Boolean = runCatching {
        val d = android.opengl.EGL14.eglGetDisplay(android.opengl.EGL14.EGL_DEFAULT_DISPLAY)
        android.opengl.EGL14.eglInitialize(d, IntArray(1), 0, IntArray(1), 0)
        val cfgs = arrayOfNulls<android.opengl.EGLConfig>(1); val n = IntArray(1)
        android.opengl.EGL14.eglChooseConfig(d, intArrayOf(android.opengl.EGL14.EGL_RENDERABLE_TYPE, 4, android.opengl.EGL14.EGL_SURFACE_TYPE,
            android.opengl.EGL14.EGL_PBUFFER_BIT, android.opengl.EGL14.EGL_NONE), 0, cfgs, 0, 1, n, 0)
        val ctx = android.opengl.EGL14.eglCreateContext(d, cfgs[0], android.opengl.EGL14.EGL_NO_CONTEXT,
            intArrayOf(android.opengl.EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, android.opengl.EGL14.EGL_NONE), 0)
        val surf = android.opengl.EGL14.eglCreatePbufferSurface(d, cfgs[0], intArrayOf(android.opengl.EGL14.EGL_WIDTH, 16,
            android.opengl.EGL14.EGL_HEIGHT, 16, android.opengl.EGL14.EGL_NONE), 0)
        android.opengl.EGL14.eglMakeCurrent(d, surf, surf, ctx)
    }.getOrDefault(false)

    fun run() = thread(name = "AssBenchmark") {
        val gl = makeGlCurrent()
        Log.i("EncoreBench", "GL context for TEXTURE path: $gl")
        data class C(val w: Int, val h: Int, val heavy: Boolean, val type: AssTexType)
        val configs = buildList {
            for (heavy in listOf(true, false)) for ((w, h) in listOf(1920 to 1080, 1280 to 720, 960 to 540)) {
                add(C(w, h, heavy, AssTexType.BITMAP_ALPHA))
                if (gl) add(C(w, h, heavy, AssTexType.TEXTURE))
            }
        }
        for (c in configs) {
            val ass = Ass()
            val track = ass.createTrack().apply { readBuffer(script(c.heavy).toByteArray()) }
            val render = ass.createRender().apply {
                setStorageSize(1920, 1080); setFrameSize(c.w, c.h); setCacheLimit(2000, 64); setTrack(track)
            }
            render.renderFrame(0, c.type)
            val times = ArrayList<Long>()
            var t = 0L
            while (t < 5000) {
                val s = System.nanoTime()
                val f = render.renderFrame(t, c.type)
                if (c.type == AssTexType.TEXTURE) f?.images?.forEach { img -> if (img.tex > 0) android.opengl.GLES20.glDeleteTextures(1, intArrayOf(img.tex), 0) }
                times += (System.nanoTime() - s) / 1_000_000
                t += 42
            }
            times.sort()
            Log.i("EncoreBench", "${if (c.heavy) "heavy" else "typical"} ${c.w}x${c.h} ${c.type}: avg %.1f ms, median ${times[times.size / 2]}, p90 ${times[times.size * 9 / 10]} (budget 42)".format(times.average()))
            render.release(); track.release(); ass.release()
        }
        Log.i("EncoreBench", "done")
    }
}
