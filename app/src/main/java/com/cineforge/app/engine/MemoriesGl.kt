package com.cineforge.app.engine

import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Two cut-outs (textures) and how the person moves from the first to the second ([scaleX]/[scaleY]: share of the picture for one step of [flow]); [f] = how far along. */
class MatteMix(val a: Int, val b: Int, val flow: Int, val f: Float, val scaleX: Float, val scaleY: Float, val w: Int, val h: Int)

/** Where the pictures of a [MemScene] come from. Texture 0 = not there (yet); pictures have their first row on top. */
interface MemPictures {
    /** [need] = how many pixels high the whole picture is shown. */
    fun picture(mem: Int, t: Float, big: Boolean, need: Float): Int
    /** Told before a frame is drawn: this will be needed. */
    fun want(mem: Int, t: Float, big: Boolean, need: Float) {}
    /** All [want]s are in: wait for them if the frame must be complete. */
    fun ready() {}
    /** Width / height. */
    fun aspect(mem: Int): Float
    /** The person's cut-out for this frame (alpha in every channel), 0 = none. */
    fun matte(): Int
    /** How wide the cut-out is, in pixels (0 = not known). */
    fun matteWidth(): Int = 0
    /** When the film shows a moment between two stored cut-outs. */
    fun between(): MatteMix? = null
    /** The still an eye is flown into. */
    fun eye(shot: EyeShot): EyeTex? = null
}

/**
 * Draws a [MemScene] over the clip's picture. Plain OpenGL ES 2, nothing else, so it can also run on a desk computer for
 * tests and previews. Everything happens in display colours; HDR frames are converted on the way in and out.
 */
class MemoryGl(private val makeTex: (w: Int, h: Int) -> Int) {
    internal class Prog(vs: String, fs: String) {
        val id: Int = GLES20.glCreateProgram()
        private val loc = HashMap<String, Int>()
        init {
            fun sh(type: Int, src: String): Int {
                val s = GLES20.glCreateShader(type); GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
                val ok = IntArray(1); GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
                if (ok[0] == 0) error("shader: " + GLES20.glGetShaderInfoLog(s)); return s
            }
            val v = sh(GLES20.GL_VERTEX_SHADER, vs); val f = sh(GLES20.GL_FRAGMENT_SHADER, fs)
            GLES20.glAttachShader(id, v); GLES20.glAttachShader(id, f); GLES20.glLinkProgram(id)
            val ok = IntArray(1); GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) error("program: " + GLES20.glGetProgramInfoLog(id))
            GLES20.glDeleteShader(v); GLES20.glDeleteShader(f)
        }
        fun at(n: String) = loc.getOrPut(n) { GLES20.glGetUniformLocation(id, n) }
        val aPos = GLES20.glGetAttribLocation(id, "aPos"); val aUv = GLES20.glGetAttribLocation(id, "aUv")
        fun use() = GLES20.glUseProgram(id)
        fun f(n: String, a: Float) { val l = at(n); if (l >= 0) GLES20.glUniform1f(l, a) }
        fun f(n: String, a: Float, b: Float) { val l = at(n); if (l >= 0) GLES20.glUniform2f(l, a, b) }
        fun f(n: String, a: Float, b: Float, c: Float) { val l = at(n); if (l >= 0) GLES20.glUniform3f(l, a, b, c) }
        fun f(n: String, a: Float, b: Float, c: Float, d: Float) { val l = at(n); if (l >= 0) GLES20.glUniform4f(l, a, b, c, d) }
        fun tex(n: String, unit: Int, t: Int) { val l = at(n); if (l < 0) return; GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t); GLES20.glUniform1i(l, unit) }
    }
    internal class Fbo(val tex: Int, val id: Int, val w: Int, val h: Int)

    private val progs = HashMap<String, Prog>()
    internal fun prog(n: String, fs: String) = progs.getOrPut(n) { Prog(MemShaders.VS, fs) }
    private val fbos = HashMap<String, Fbo>()
    private var blank = 0
    private val verts: FloatBuffer = ByteBuffer.allocateDirect(4 * 6 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    internal fun fbo(n: String, w: Int, h: Int): Fbo {
        fbos[n]?.let { if (it.w == w && it.h == h) return it; drop(it) }
        val t = makeTex(w, h); val id = IntArray(1); GLES20.glGenFramebuffers(1, id, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, id[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, t, 0)
        check(GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) { "memories: no frame buffer $w x $h" }
        return Fbo(t, id[0], w, h).also { fbos[n] = it }
    }
    private fun drop(f: Fbo) { GLES20.glDeleteFramebuffers(1, intArrayOf(f.id), 0); GLES20.glDeleteTextures(1, intArrayOf(f.tex), 0) }
    internal fun into(f: Fbo) { GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f.id); GLES20.glViewport(0, 0, f.w, f.h) }

    /** The whole frame; uv 0..1 with y down. */
    internal fun full(p: Prog) {
        verts.clear(); verts.put(FULL).flip(); draw(p)
    }
    private fun draw(p: Prog) {
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        verts.position(0); GLES20.glVertexAttribPointer(p.aPos, 4, GLES20.GL_FLOAT, false, 24, verts); GLES20.glEnableVertexAttribArray(p.aPos)
        if (p.aUv >= 0) { verts.position(4); GLES20.glVertexAttribPointer(p.aUv, 2, GLES20.GL_FLOAT, false, 24, verts); GLES20.glEnableVertexAttribArray(p.aUv) }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        if (p.aUv >= 0) GLES20.glDisableVertexAttribArray(p.aUv)
    }

    internal fun blur(src: Int, a: Fbo, b: Fbo, r: Float): Fbo {
        val p = prog("blur", MemShaders.BLUR)
        p.use(); into(a); p.tex("uTex", 0, src); p.f("uStep", r / a.w, 0f); full(p)
        into(b); p.tex("uTex", 0, a.tex); p.f("uStep", 0f, r / b.h); full(p)
        return b
    }

    private var w = 1; private var h = 1; private var asp = 1f
    private lateinit var sc: MemScene
    private lateinit var pics: MemPictures
    private var input = 0
    private var hdr = false; private var white = 1f
    /** The clip's own colours (see [HdrColor.from]), for its stills. */
    var clipFrom = 0f
    private val eyeGl by lazy { EyeGl(this) }; private var eyeUsed = false

    /**
     * Draws into the frame buffer that is bound now. [map] takes a place in the film's frame (0..1, y down) to the same place in
     * the clip's own picture, where the cut-out lives (row-major 3×3).
     */
    fun draw(scene: MemScene, pictures: MemPictures, inputTex: Int, width: Int, height: Int, map: FloatArray = IDENTITY, useHdr: Boolean = false, hdrWhite: Float = 1f) {
        val out = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, out, 0); val vp = IntArray(4); GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)
        w = width; h = height; asp = w.toFloat() / h; sc = scene; pics = pictures; input = inputTex; hdr = useHdr; white = hdrWhite
        GLES20.glDisable(GLES20.GL_BLEND); GLES20.glDisable(GLES20.GL_DEPTH_TEST); GLES20.glDisable(GLES20.GL_CULL_FACE); GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        if (blank == 0) { val id = IntArray(1); GLES20.glGenTextures(1, id, 0); blank = id[0]; GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, blank); nice(); GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, ByteBuffer.allocateDirect(4)) }
        if (offFrame(map)) surround(map)
        announce(scene, pics, w, h); pics.ready()
        val matte = pics.between()?.let { warp(it) } ?: pics.matte()
        val qw = max(2, w / 4); val qh = max(2, h / 4); val ew = max(2, w / 8); val eh = max(2, h / 8)
        // The place without the person, soft and softer (the person never ghosts into the blur).
        var soft = blank; var softer = blank; var far = blank; var all = blank
        if (scene.bg == MemScene.VIDEO && scene.bgBlur > 0.001f || scene.inside > 0f) {
            val p = prog("split", MemShaders.SPLIT); val q0 = fbo("q0", qw, qh); val q1 = fbo("q1", qw, qh); val q2 = fbo("q2", qw, qh)
            into(q0); p.use(); head(p); p.tex("uTex", 0, input); p.tex("uMatte", 1, if (matte != 0 && scene.person > 0f) matte else blank); map(p, map); p.f("uPerson", 0f); p.f("uStep", 0.5f / qw, 0.5f / qh); full(p)
            soft = blur(q0.tex, q1, q2, 1.6f).tex
            softer = blur(soft, fbo("e0", ew, eh), fbo("e1", ew, eh), 2.6f).tex
            softer = blur(softer, fbo("e0", ew, eh), fbo("e2", ew, eh), 3.4f).tex
            // Behind a big person there is nothing left to take from nearby: from further away, and at last one colour for all.
            val fw = max(2, w / 32); val fh = max(2, h / 32); far = blur(softer, fbo("g0", fw, fh), fbo("g1", fw, fh), 2.6f).tex; far = blur(far, fbo("g0", fw, fh), fbo("g2", fw, fh), 3.6f).tex; all = mean("ma", far)
        }
        // The person's own colours pulled over their edge: no seam of the old background around hair.
        val person = scene.person > 0f && matte != 0
        var pull = blank
        if (person) {
            val p = prog("split", MemShaders.SPLIT); val q0 = fbo("q0", qw, qh); val q1 = fbo("q1", qw, qh)
            into(q0); p.use(); head(p); p.tex("uTex", 0, input); p.tex("uMatte", 1, matte); map(p, map); p.f("uPerson", 1f); p.f("uStep", 0.5f / qw, 0.5f / qh); full(p)
            pull = blur(q0.tex, q1, fbo("p0", qw, qh), 1.5f).tex
        }
        // The person's true colours at the edge. A hair's pixel is part hair, part old background: what the person and the old background
        // look like around it (far, then near) tells how much of each, and the old background is taken out.
        var nearF = blank; var nearB = blank; var who = blank
        if (person) {
            fun part(mode: Float, to: Fbo, far: Int, farB: Int) { val p = prog("parts", MemShaders.PARTS); into(to); p.use(); head(p); p.tex("uTex", 0, input); p.tex("uMatte", 1, matte); p.tex("uFar", 2, far); p.tex("uFarB", 3, farB); map(p, map); p.f("uMode", mode); p.f("uStep", 0.25f / to.w, 0.25f / to.h); full(p) }
            val a0 = fbo("c0", ew, eh); val a1 = fbo("c1", ew, eh); part(0f, a0, blank, blank); val farF = blur(a0.tex, a1, fbo("cF", ew, eh), 3f).tex
            part(1f, a0, blank, blank); val farB = blur(a0.tex, a1, fbo("cB", ew, eh), 3f).tex
            val hw = max(2, w / 2); val hh = max(2, h / 2); val n0 = fbo("n0", hw, hh); val n1 = fbo("n1", hw, hh); val k = 1.15f * h / 1080f
            part(2f, n0, farF, farB); nearF = blur(n0.tex, n1, fbo("nF", hw, hh), k).tex; part(3f, n0, farF, farB); nearB = blur(n0.tex, n1, fbo("nB", hw, hh), k).tex
            who = mean("mp", farF)
        }
        val s0 = fbo("s0", w, h)
        val shot = scene.eye; if (shot != null) {
            // Into the eye: first what is seen through the pupil, then the eye around it.
            var mem = 0; if (shot.see > 0.001f && scene.back.isNotEmpty()) { val m = fbo("em", w, h); into(m); GLES20.glClearColor(0f, 0f, 0f, 1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT); GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA); for (s in scene.back) sprite(s, 0, map); GLES20.glDisable(GLES20.GL_BLEND); mem = m.tex }
            eyeUsed = true; eyeGl.draw(shot, pics.eye(shot), input, mem, blank, s0, w, h, clipFrom, if (hdr) 1f else 0f, white)
        } else {
        into(s0)
        // 1. What's behind.
        prog("back", MemShaders.BACK).let { p ->
            p.use(); head(p); p.tex("uTex", 0, input); p.tex("uSoft", 1, soft); p.tex("uSofter", 2, softer); p.tex("uMatte", 3, if (matte != 0) matte else blank); p.tex("uFar", 4, far); p.tex("uAll", 5, all); map(p, map)
            p.f("uMode", scene.bg.toFloat()); p.f("uBlur", scene.bgBlur); p.f("uLook", scene.bgSat, scene.bgGain, scene.bgFade); p.f("uTint", scene.bgR, scene.bgG, scene.bgB)
            p.f("uSun", scene.sunX, scene.sunY, scene.sun); p.f("uFall", scene.fallX, scene.fallY, scene.fall); p.f("uHas", if (matte != 0) 1f else 0f); p.f("uTime", scene.time); p.f("uAsp", asp); p.f("uStars", scene.stars, scene.starT); full(p)
        }
        GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        for (s in scene.back) sprite(s, matte, map)
        GLES20.glDisable(GLES20.GL_BLEND)
        // The lens: what isn't in focus melts into soft discs of light, each layer by itself (so nothing of one leaks into the other's edge).
        val softBack = if (person) scene.softBack else 0f; val softMe = if (person) scene.softMe else 0f
        if (softBack > 0.0004f) { val t = lens(s0.tex, softBack, "B"); into(s0); layer(t, softBack) }
        // 2. The person.
        if (person || scene.inside > 0f) {
            val e = fbo("d1", ew, eh); val light = blur(s0.tex, fbo("d0", ew, eh), e, 2.2f).tex; val place = if (person) mean("mb", light, 1f) else blank
            val apart = if (softMe > 0.0004f) fbo("me", w, h) else null
            if (apart != null) { into(apart); GLES20.glClearColor(0f, 0f, 0f, 0f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT) } else { into(s0); GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA) }
            val p = prog("person", MemShaders.PERSON); p.use(); head(p); p.tex("uTex", 0, input); p.tex("uMatte", 1, if (matte != 0) matte else blank); p.tex("uPull", 2, if (person) pull else blank); p.tex("uLight", 3, light); map(p, map)
            p.f("uHas", if (matte != 0) 1f else 0f); p.f("uAmount", if (person) scene.person else 1f); p.f("uPx", 1f / w, 1f / h); p.f("uAsp", asp)
            p.f("uDark", scene.dark); p.f("uRim", scene.rim); p.f("uWrap", scene.wrap); p.f("uCast", scene.cast); p.f("uLook", scene.pSat, scene.pGain, scene.spill)
            p.f("uSun", scene.sunX, scene.sunY, if (scene.bg == MemScene.SUNSET) 1f else if (scene.bg == MemScene.NIGHT) 2f else 0f)
            val a = scene.inA; val b = scene.inB
            p.f("uInside", if (b != null) scene.inside else 0f); p.f("uMix", scene.inMix)
            if (b != null) { one(p, "A", a ?: b, 4); one(p, "B", b, 5) } else { p.tex("uMemA", 4, blank); p.tex("uMemB", 5, blank) }
            p.tex("uNearF", 6, nearF); p.tex("uNearB", 7, nearB); p.tex("uWho", 8, who); p.tex("uPlace", 9, place); p.f("uMatch", if (person) scene.match else 0f); p.f("uClear", if (scene.dark > 0.5f) 0f else 1f); p.f("uThin", if (person && pics.matteWidth() > 0 && w > pics.matteWidth() * 1.15f) 0.4f else 0f)
            full(p); GLES20.glDisable(GLES20.GL_BLEND)
            if (apart != null) { val t = lens(apart.tex, softMe, "M"); into(s0); GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA); layer(t, softMe, apart.tex); GLES20.glDisable(GLES20.GL_BLEND) }
        }
        // 3. What's in front.
        if (scene.front.isNotEmpty() && softBack > 0.0004f) {
            val o = fbo("me", w, h); into(o); GLES20.glClearColor(0f, 0f, 0f, 0f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT); GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA); for (s in scene.front) sprite(s, matte, map); GLES20.glDisable(GLES20.GL_BLEND)
            val t = lens(o.tex, softBack, "M"); into(s0); GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA); layer(t, softBack, o.tex); GLES20.glDisable(GLES20.GL_BLEND)
        } else if (scene.front.isNotEmpty()) { into(s0); GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA); for (s in scene.front) sprite(s, matte, map); GLES20.glDisable(GLES20.GL_BLEND) }
        }
        val glow = if (scene.glow > 0.001f) blur(blur(s0.tex, fbo("d0", ew, eh), fbo("d1", ew, eh), 1.8f).tex, fbo("d0", ew, eh), fbo("d2", ew, eh), 3.6f).tex else blank
        // 4. The lens and the film.
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, out[0]); GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
        prog("post", MemShaders.POST).let { p ->
            p.use(); p.tex("uTex", 0, s0.tex); p.tex("uGlowTex", 1, glow); p.f("uHdr", if (hdr) 1f else 0f); p.f("uWhite", white); p.f("uAsp", asp); p.f("uPx", 1f / w, 1f / h); p.f("uTime", scene.time)
            p.f("uMove", scene.zoom, scene.dx, scene.dy, scene.rot); p.f("uHit", scene.flash, scene.black, scene.radial, scene.chroma)
            p.f("uFilm", scene.vignette, scene.grain, scene.glow, scene.scratch); p.f("uLeak", scene.leak, scene.leakT, scene.flicker); p.f("uSpeck", scene.speck); p.f("uAir", scene.beam, scene.dust); full(p)
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    /** The cut-out for a moment between two pictures: both moved along the person's own movement and mixed. Same way up as the stored ones. */
    private fun warp(m: MatteMix): Int {
        val o = fbo("mt", m.w, m.h); val p = prog("warp", MemShaders.WARP); into(o); p.use(); p.tex("uA", 0, m.a); p.tex("uB", 1, m.b); p.tex("uFlow", 2, m.flow); p.f("uF", m.f); p.f("uScale", m.scaleX, m.scaleY); full(p); return o.tex
    }

    /** [src] out of focus: discs of [r] (share of the frame's height), bright points stronger than the rest, as in a real lens. Half size. */
    private fun lens(src: Int, r: Float, n: String): Int {
        val hw = max(2, w / 2); val hh = max(2, h / 2); val p = prog("lens", MemShaders.LENS); val a = fbo("l1$n", hw, hh); val b = fbo("l2$n", hw, hh)
        into(a); p.use(); p.tex("uTex", 0, src); p.f("uR", r / asp, r); p.f("uSpin", 0f); p.f("uGlint", 1f); full(p)
        into(b); p.tex("uTex", 0, a.tex); p.f("uR", r * 0.3f / asp, r * 0.3f); p.f("uSpin", 0.9f); p.f("uGlint", 0f); full(p); return b.tex
    }
    /** Lays a soft layer down; while it is hardly soft yet, the sharp one ([sharp]) still shows through. */
    private fun layer(soft: Int, r: Float, sharp: Int = 0) {
        val p = prog("layer", MemShaders.LAYER); p.use(); p.tex("uTex", 0, soft); p.tex("uSharp", 1, if (sharp != 0) sharp else blank); val k = ((r * h - 0.3f) / 2.2f).coerceIn(0f, 1f); p.f("uK", k * k * (3 - 2 * k))
        if (sharp == 0) { GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA); p.f("uOver", 1f); full(p); GLES20.glDisable(GLES20.GL_BLEND) } else { p.f("uOver", 0f); full(p) }
    }

    /** One colour for a whole picture (weighted by its alpha), and how dark its darkest parts are. */
    internal fun mean(n: String, src: Int, low: Float = 0f): Int { val p = prog("mean", MemShaders.MEAN); val o = fbo(n, 1, 1); into(o); p.use(); p.tex("uTex", 0, src); p.f("uLow", low); full(p); return o.tex }
    internal fun head(p: Prog) { p.f("uHdr", if (hdr) 1f else 0f); p.f("uWhite", white) }
    /** The clip's picture doesn't reach all corners of the frame. */
    private fun offFrame(m: FloatArray): Boolean {
        for (i in 0 until 4) { val x = (i % 2).toFloat(); val y = (i / 2).toFloat(); val z = m[6] * x + m[7] * y + m[8]; val u = (m[0] * x + m[1] * y + m[2]) / z; val v = (m[3] * x + m[4] * y + m[5]) / z; if (u < -0.004f || u > 1.004f || v < -0.004f || v > 1.004f) return true }
        return false
    }

    /** Where the clip's picture ends it goes on mirrored, out of focus and darker, instead of black. */
    private fun surround(m: FloatArray) {
        val d = m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6]); if (abs(d) < 1e-9f) return
        val n = floatArrayOf(m[4] * m[8] - m[5] * m[7], m[2] * m[7] - m[1] * m[8], m[1] * m[5] - m[2] * m[4], m[5] * m[6] - m[3] * m[8], m[0] * m[8] - m[2] * m[6], m[2] * m[3] - m[0] * m[5], m[3] * m[7] - m[4] * m[6], m[1] * m[6] - m[0] * m[7], m[0] * m[4] - m[1] * m[3])
        for (i in 0 until 9) n[i] /= d
        val straight = abs(m[1]) < 1e-3f && abs(m[3]) < 1e-3f && abs(m[6]) < 1e-3f && abs(m[7]) < 1e-3f && m[0] > 0f && m[4] > 0f
        // Only edges that lie inside the frame melt into what's around them.
        val l = -m[2] / m[0]; val t = -m[5] / m[4]; val r = l + 1f / m[0]; val o = t + 1f / m[4]; fun inside(v: Float) = if (!straight || v in 0.004f..0.996f) 0f else 1e6f
        val p = prog("fill", MemShaders.FILL); val fw = max(2, w / 6); val fh = max(2, h / 6)
        fun go(mode: Float) { map(p, m); p.f("uN0", n[0], n[1], n[2]); p.f("uN1", n[3], n[4], n[5]); p.f("uN2", n[6], n[7], n[8]); p.f("uMode", mode) }
        val a = fbo("f0", fw, fh); into(a); p.use(); p.tex("uTex", 0, input); p.tex("uBack", 1, blank); go(0f); full(p)
        var b = blur(a.tex, fbo("f1", fw, fh), fbo("f2", fw, fh), 2f); b = blur(b.tex, fbo("f1", fw, fh), fbo("f3", fw, fh), 3.4f); b = blur(b.tex, fbo("f1", fw, fh), fbo("f2", fw, fh), 4.4f)
        val out = fbo("f9", w, h); into(out); p.use(); p.tex("uTex", 0, input); p.tex("uBack", 1, b.tex); go(1f); p.f("uPx", abs(m[0]) / w + abs(m[1]) / h, abs(m[3]) / w + abs(m[4]) / h); p.f("uSide", inside(l), inside(t), inside(r), inside(o))
        p.f("uSoft", if (straight) h * 0.07f else 1f); p.f("uSize", w.toFloat(), h.toFloat()); p.f("uDim", if (hdr) 0.28f else 0.56f); full(p)
        input = out.tex
    }

    private fun map(p: Prog, m: FloatArray) { p.f("uH0", m[0], m[1], m[2]); p.f("uH1", m[3], m[4], m[5]); p.f("uH2", m[6], m[7], m[8]) }

    /** How much of a picture (x, y) shows in a window of another shape. */
    private fun cover(pic: Float, win: Float): Pair<Float, Float> = if (pic > win) win / pic to 1f else 1f to pic / win

    /** Height in pixels of the whole picture behind sprite [s]. */
    private fun need(s: MemSprite): Float {
        val pa = pics.aspect(s.mem); if (s.pw > 0f) return s.ph / cover(pa, s.pw / s.ph).second * s.zoom * h / ((sc.camD - s.z) / sc.camD).coerceAtLeast(0.2f); val win = when (s.kind) { MemSprite.POLAROID -> 1f; MemSprite.FILM -> s.w * 0.93f / (s.h * 0.72f); else -> s.w / s.h }
        val hh = when (s.kind) { MemSprite.POLAROID -> s.w * 0.88f; MemSprite.FILM -> s.h * 0.72f; else -> s.h }
        return hh / cover(pa, win).second * s.zoom * h / ((sc.camD - s.z) / sc.camD).coerceAtLeast(0.2f)
    }

    /** Lets [pictures] load what [scene] shows, ahead of time. */
    fun announce(scene: MemScene, pictures: MemPictures, width: Int, height: Int) {
        sc = scene; pics = pictures; w = width; h = height; asp = w.toFloat() / h
        fun q(s: MemSprite) { if (s.mem >= 0 && s.alpha > 0.002f) pictures.want(s.mem, s.tm, s.big, need(s)) }
        scene.inA?.let { q(it) }; scene.inB?.let { q(it) }; scene.back.forEach { q(it) }; scene.front.forEach { q(it) }
    }

    private fun one(p: Prog, n: String, s: MemSprite, unit: Int) {
        val t = pics.picture(s.mem, s.tm, s.big, need(s)); val (cx, cy) = cover(pics.aspect(s.mem), asp)
        p.tex("uMem$n", unit, if (t != 0) t else blank); p.f("uCover$n", cx / s.zoom, cy / s.zoom, 0.5f + s.panX, 0.5f + s.panY - (1f - cy) * 0.12f); p.f("uLook$n", s.sat, s.gain)
    }

    private val c = FloatArray(16)
    private fun sprite(s: MemSprite, matte: Int, map: FloatArray) {
        if (s.alpha <= 0.002f || s.w <= 0f || s.h <= 0f) return
        var pic = 0; var heroPic = false; var pa = 1f
        if (s.mem != MemSprite.NONE) {
            if (s.mem == MemSprite.HERO) { pic = input; heroPic = true; pa = asp } else { pic = pics.picture(s.mem, s.tm, s.big, need(s)); pa = pics.aspect(s.mem) }
            if (pic == 0) return
        }
        val px = (sc.camD - s.z).coerceAtLeast(0.05f) / sc.camD / h
        if (s.shadow > 0.01f) { val g = s.shadowSoft * 2.2f + px * 2f; if (corners(s, g, s.shadowY)) { val p = prog("shadow", MemShaders.SHADOW); p.use(); p.f("uSize", s.w, s.h); p.f("uP", s.round, s.shadowSoft, s.shadow * min(1f, s.alpha * 1.2f), s.shadowY); draw(p) } }
        val out = if (s.kind == MemSprite.FILM) 0f else px * 2f + (if (s.kind == MemSprite.GLASS) s.blur else 0f)
        if (!corners(s, out, 0f, film = s.kind == MemSprite.FILM, filmPad = px * 2f)) return
        val p = prog("sprite", MemShaders.SPRITE); p.use(); head(p)
        p.tex("uPic", 0, if (pic != 0) pic else blank)
        p.f("uKind", s.kind.toFloat()); p.f("uSize", s.w, s.h); p.f("uPx", px); p.f("uEdge", s.round, s.border, s.borderCol, s.soft); p.f("uAlpha", s.alpha)
        val win = when (s.kind) { MemSprite.POLAROID -> 1f; MemSprite.FILM -> s.w * 0.93f / (s.h * 0.72f); else -> s.w / s.h }
        val (cx, cy) = cover(pa, if (s.pw > 0f) s.pw / s.ph else win); val kx = if (s.pw > 0f) s.w / s.pw else 1f; val ky = if (s.pw > 0f) s.h / s.ph else 1f
        p.f("uCover", cx * kx / s.zoom, cy * ky / s.zoom, 0.5f + s.panX + (if (s.pw > 0f) cx * s.px / s.pw / s.zoom else 0f), 0.5f + s.panY - (1f - cy) * 0.12f + (if (s.pw > 0f) cy * s.py / s.ph / s.zoom else 0f))
        p.f("uLook", s.sat, s.gain, s.fade, s.light); p.f("uTint", s.tr, s.tg, s.tb); p.f("uBlur", s.blur, s.mx, s.my); p.f("uFlip", if (heroPic) 1f else 0f); p.f("uNone", if (s.mem == MemSprite.NONE) 1f else 0f)
        p.f("uDev", s.dev); p.f("uGlare", s.glare); p.f("uTilt", sin(s.ry), -sin(s.rx)); p.f("uCut", s.cut, s.rough, s.clear)
        s.poly?.let { v -> for (i in 0 until 5) p.f("uV$i", v[i * 2] * s.w / 2f, v[i * 2 + 1] * s.h / 2f) }
        draw(p)
    }

    /** Projects the sprite (grown by [grow]) into [verts]. False when it's behind the camera. */
    private fun corners(s: MemSprite, grow: Float, down: Float, film: Boolean = false, filmPad: Float = 0f): Boolean {
        val cx = cos(s.rx); val sx = sin(s.rx); val cy = cos(s.ry); val sy = sin(s.ry); val cz = cos(s.rz); val sz = sin(s.rz); val ro = sc.roll; val cr = cos(ro); val sr = sin(ro)
        verts.clear()
        for (i in 0 until 4) {
            val u = if (i % 2 == 0) -1f else 1f; val v = if (i < 2) -1f else 1f
            val lx = u * (s.w / 2f + (if (film) 0f else grow)); val ly = v * (s.h / 2f + (if (film) filmPad else grow)) + down
            // Around z, then x, then y.
            val x1 = lx * cz - ly * sz; val y1 = lx * sz + ly * cz
            val y2 = y1 * cx; val z2 = y1 * sx
            val x3 = x1 * cy + z2 * sy; val z3 = -x1 * sy + z2 * cy
            val d = (sc.camD - (s.z + z3) + sc.camZ) / sc.camD
            if (d < 0.04f) return false
            val X = s.x + x3 - sc.camX; val Y = s.y + y2 - sc.camY
            val xx = X * cr - Y * sr; val yy = X * sr + Y * cr
            verts.put(xx / (asp / 2f)).put(-yy / 0.5f).put(0f).put(d).put(lx).put(ly)
        }
        verts.flip()
        return true
    }

    fun release() { if (eyeUsed) eyeGl.release(); eyeUsed = false; fbos.values.forEach { drop(it) }; fbos.clear(); progs.values.forEach { GLES20.glDeleteProgram(it.id) }; progs.clear(); if (blank != 0) { GLES20.glDeleteTextures(1, intArrayOf(blank), 0); blank = 0 } }

    companion object {
        val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        private val FULL = floatArrayOf(-1f, 1f, 0f, 1f, 0f, 0f, 1f, 1f, 0f, 1f, 1f, 0f, -1f, -1f, 0f, 1f, 0f, 1f, 1f, -1f, 0f, 1f, 1f, 1f)
        fun nice() {
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR); GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE); GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }
    }
}

internal object MemShaders {
    const val VS = """
attribute vec4 aPos;
attribute vec2 aUv;
varying vec2 vP;
void main() { gl_Position = vec4(aPos.xy, 0.0, aPos.w); vP = aUv; }
"""
    internal const val HEAD = """
precision highp float;
varying vec2 vP;
uniform float uHdr; uniform float uWhite;
// HDR films come in as light with BT.2020 colours; everything here is mixed like an ordinary screen shows it (colours outside it stay, as negative parts).
vec3 spow(vec3 c, float g) { return sign(c) * pow(abs(c), vec3(g)); }
vec3 toD(vec3 c) { return uHdr > 0.5 ? spow(vec3(dot(c, vec3(1.660491, -0.587641, -0.072850)), dot(c, vec3(-0.124550, 1.132900, -0.008349)), dot(c, vec3(-0.018151, -0.100579, 1.118730))) / uWhite, 1.0 / 2.2) : c; }
vec3 up(sampler2D t, vec2 q) { return toD(texture2D(t, vec2(q.x, 1.0 - q.y)).rgb); }
vec4 up4(sampler2D t, vec2 q) { return texture2D(t, vec2(q.x, 1.0 - q.y)); }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
float hash(vec2 p) { vec3 q = fract(vec3(p.xyx) * 0.1031); q += dot(q, q.yzx + 33.33); return fract((q.x + q.y) * q.z); }
float noise(vec2 p) { vec2 i = floor(p); vec2 f = fract(p); f = f * f * (3.0 - 2.0 * f); return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), f.x), f.y); }
"""
    private const val MAP = """
uniform vec3 uH0; uniform vec3 uH1; uniform vec3 uH2;
uniform sampler2D uMatte;
vec2 toClip(vec2 q) { vec3 f = vec3(dot(uH0, vec3(q, 1.0)), dot(uH1, vec3(q, 1.0)), dot(uH2, vec3(q, 1.0))); return f.xy / f.z; }
float matte(vec2 q) { vec2 c = toClip(q); vec2 o = step(vec2(-0.002), c) * step(c, vec2(1.002)); return texture2D(uMatte, c).r * o.x * o.y; }
"""
    const val BLUR = """
precision highp float;
varying vec2 vP;
uniform sampler2D uTex; uniform vec2 uStep;
void main() {
  vec2 q = vec2(vP.x, 1.0 - vP.y);
  vec4 s = texture2D(uTex, q) * 0.1964;
  s += (texture2D(uTex, q + uStep * 1.41) + texture2D(uTex, q - uStep * 1.41)) * 0.2969;
  s += (texture2D(uTex, q + uStep * 3.29) + texture2D(uTex, q - uStep * 3.29)) * 0.0945;
  s += (texture2D(uTex, q + uStep * 5.18) + texture2D(uTex, q - uStep * 5.18)) * 0.0104;
  gl_FragColor = s;
}
"""
    /** 0 = the clip's picture and, past its edges, its mirror image; 1 = the frame with that (blurred) where the clip doesn't reach. */
    const val FILL = """
precision highp float;
varying vec2 vP;
uniform sampler2D uTex; uniform sampler2D uBack; uniform vec3 uH0; uniform vec3 uH1; uniform vec3 uH2; uniform vec3 uN0; uniform vec3 uN1; uniform vec3 uN2;
uniform vec2 uPx; uniform vec2 uSize; uniform vec4 uSide; uniform float uSoft; uniform float uMode; uniform float uDim;
void main() {
  vec3 f = vec3(vP, 1.0); f = vec3(dot(uH0, f), dot(uH1, f), dot(uH2, f)); vec2 c = f.xy / f.z;
  if (uMode < 0.5) {
    vec2 r = mod(abs(c), 2.0); r = clamp(1.0 - abs(1.0 - r), 0.004, 0.996); vec3 g = vec3(r, 1.0); g = vec3(dot(uN0, g), dot(uN1, g), dot(uN2, g)); vec2 p = clamp(g.xy / g.z, 0.001, 0.999);
    gl_FragColor = vec4(texture2D(uTex, vec2(p.x, 1.0 - p.y)).rgb, 1.0); return;
  }
  vec2 k = max(uPx, vec2(1e-6)); vec2 lo = c / k + uSide.xy; vec2 hi = (1.0 - c) / k + uSide.zw; float e = min(min(lo.x, lo.y), min(hi.x, hi.y)); vec2 t = vec2(vP.x, 1.0 - vP.y);
  float away = smoothstep(0.0, 0.42, -e / uSize.y);
  gl_FragColor = vec4(mix(texture2D(uBack, t).rgb * mix(1.0, uDim, away), texture2D(uTex, t).rgb, smoothstep(1.0, 1.0 + uSoft, e)), 1.0);
}
"""
    /** The clip's picture times the person (or everything but the person), weight in alpha. */
    const val SPLIT = HEAD + MAP + """
uniform sampler2D uTex; uniform float uPerson; uniform vec2 uStep;
void main() {
  vec3 c = (up(uTex, vP + uStep * vec2(-1.0, -1.0)) + up(uTex, vP + uStep * vec2(1.0, -1.0)) + up(uTex, vP + uStep * vec2(-1.0, 1.0)) + up(uTex, vP + uStep * vec2(1.0, 1.0))) * 0.25;
  float m = matte(vP);
  float k = uPerson > 0.5 ? smoothstep(0.55, 0.98, m) : 1.0 - smoothstep(0.0, 0.22, m);
  gl_FragColor = vec4(min(c, vec3(1.0)) * k, k);
}
"""
    /** The person's share (0, 2) or the old background's (1, 3) of every pixel, far view first; 2 and 3 are already cleaned with the far view. */
    const val PARTS = HEAD + MAP + """
uniform sampler2D uTex; uniform sampler2D uFar; uniform sampler2D uFarB; uniform float uMode; uniform vec2 uStep;
void main() {
  vec3 c = vec3(0.0); float a = 0.0; for (int i = 0; i < 4; i++) { vec2 o = uStep * vec2(mod(float(i), 2.0) < 0.5 ? -1.0 : 1.0, i < 2 ? -1.0 : 1.0); c += min(up(uTex, vP + o), vec3(1.0)); a += matte(vP + o); } c *= 0.25; a *= 0.25;
  if (uMode < 0.5) { gl_FragColor = vec4(c * a, a); return; }
  if (uMode < 1.5) { gl_FragColor = vec4(c * (1.0 - a), 1.0 - a); return; }
  vec4 f = up4(uFar, vP); vec4 b = up4(uFarB, vP); vec3 F = f.a > 0.01 ? f.rgb / f.a : c; vec3 B = b.a > 0.01 ? b.rgb / b.a : c;
  if (uMode < 2.5) { F = clamp(F + a * (c - a * F - (1.0 - a) * B), 0.0, 1.0); gl_FragColor = vec4(F * a, a); } else gl_FragColor = vec4(B * (1.0 - a), 1.0 - a);
}
"""
    const val WARP = """
precision highp float;
uniform sampler2D uA; uniform sampler2D uB; uniform sampler2D uFlow; uniform float uF; uniform vec2 uScale;
varying vec2 vP;
void main() {
  vec2 q = vec2(vP.x, 1.0 - vP.y); vec2 d = (texture2D(uFlow, q).ra * 255.0 - 128.0) * uScale;
  float a = texture2D(uA, q - uF * d).r; float b = texture2D(uB, q + (1.0 - uF) * d).r; gl_FragColor = vec4(vec3(mix(a, b, uF)), 1.0);
}
"""
    const val LENS = """
precision highp float;
uniform sampler2D uTex; uniform vec2 uR; uniform float uSpin; uniform float uGlint;
varying vec2 vP;
void main() {
  vec2 q = vec2(vP.x, 1.0 - vP.y);
  vec4 s = vec4(0.0); float n = 0.0;
  for (int i = 0; i < 44; i++) {
    float k = float(i) + 0.5; float r = sqrt(k / 44.0); float a = k * 2.3999632 + uSpin; vec4 c = texture2D(uTex, q + uR * r * vec2(cos(a), sin(a)));
    float l = dot(c.rgb, vec3(0.2126, 0.7152, 0.0722)); float g = 1.0 + uGlint * 5.0 * l * l * l; s += c * g; n += g;
  }
  // (The bright ones count more for the colour, not for how much is covered.)
  gl_FragColor = s / n;
}
"""
    const val LAYER = """
precision highp float;
uniform sampler2D uTex; uniform sampler2D uSharp; uniform float uK; uniform float uOver;
varying vec2 vP;
void main() { vec2 q = vec2(vP.x, 1.0 - vP.y); vec4 c = texture2D(uTex, q); gl_FragColor = uOver > 0.5 ? vec4(c.rgb, uK) : mix(texture2D(uSharp, q), c, uK); }
"""
    const val MEAN = """
precision highp float;
uniform sampler2D uTex; uniform float uLow;   // 1 = the lower part counts more: that's where things stand, not the sky
void main() {
  vec4 s = vec4(0.0); float lo = 1.0; float lo2 = 1.0;
  for (int j = 0; j < 12; j++) for (int i = 0; i < 12; i++) { vec4 c = texture2D(uTex, (vec2(float(i), float(j)) + 0.5) / 12.0); s += c * mix(1.0, j < 7 ? 1.0 : 0.3, uLow); float l = dot(c.rgb, vec3(0.2126, 0.7152, 0.0722)); if (l < lo) { lo2 = lo; lo = l; } else lo2 = min(lo2, l); }
  gl_FragColor = vec4(s.rgb / max(s.a, 0.01), lo2);
}
"""
    const val BACK = HEAD + MAP + """
uniform sampler2D uTex; uniform sampler2D uSoft; uniform sampler2D uSofter; uniform sampler2D uFar; uniform sampler2D uAll;
uniform float uMode; uniform float uBlur; uniform vec3 uLook; uniform vec3 uTint; uniform vec3 uSun; uniform float uHas; uniform float uTime; uniform vec2 uStars;
uniform vec3 uFall; uniform float uAsp;
// The place, where enough of it was seen; else what is known from further away.
vec3 open(vec4 c, vec3 else_) { return mix(else_, c.rgb / max(c.a, 0.02), smoothstep(0.04, 0.4, c.a)); }
float stars(vec2 p, float z) {
  // A few rings of specks that fly towards the viewer.
  float s = 0.0; float an = atan(p.y, p.x); float r = length(p) + 0.0001;
  for (int i = 0; i < 4; i++) {
    float fi = float(i); float k = 46.0 + 22.0 * fi; float d = 0.35 / r + z * (0.35 + 0.1 * fi) + fi * 3.7;
    vec2 g = vec2(an * k / 6.2831853, d * 1.5); vec2 id = floor(g); float h = hash(id + fi * 17.0);
    vec2 f = fract(g) - 0.5; f.x *= 6.2831853 * r / k * 52.0; f.y *= 1.55;
    s += step(0.86, h) * smoothstep(0.34, 0.0, length(f)) * smoothstep(0.05, 0.6, r) * (0.4 + 0.6 * hash(id + 3.1));
  }
  return s;
}
void main() {
  vec2 q = vP; vec3 c;
  if (uMode < 0.5) {
    vec3 s0 = up(uTex, q);
    if (uBlur > 0.001) { vec3 s3 = open(up4(uFar, q), texture2D(uAll, vec2(0.5)).rgb); vec3 s2 = open(up4(uSofter, q), s3); vec3 s1 = open(up4(uSoft, q), s2); c = uBlur < 0.4 ? mix(s0, s1, uBlur / 0.4) : mix(s1, s2, (uBlur - 0.4) / 0.6); } else c = s0;
    c = mix(vec3(luma(c)), c, uLook.x) * uLook.y * uTint; c = c * (1.0 - uLook.z) + uLook.z;
    if (uFall.z > 0.001) { float fr = length((q - uFall.xy) * vec2(mix(1.0, uAsp, 0.55), 0.9)); c *= mix(1.0, 1.12 - 1.0 * smoothstep(0.10, 0.92, fr), uFall.z); }
  } else if (uMode < 2.5) {
    float night = step(1.5, uMode); vec2 p = q; vec2 d = (q - uSun.xy) * vec2(uAsp, 1.0) * mix(1.25, 1.0, step(1.0, uAsp)); float r = length(d);
    vec3 top = mix(vec3(0.3, 0.145, 0.07), vec3(0.015, 0.025, 0.07), night), mid = mix(vec3(0.66, 0.33, 0.15), vec3(0.05, 0.09, 0.2), night), low = mix(vec3(0.46, 0.225, 0.11), vec3(0.03, 0.045, 0.1), night);
    c = mix(top, mid, smoothstep(-0.25, 0.52, p.y)); c = mix(c, low, smoothstep(0.55, 1.15, p.y));
    float haze = noise(vec2(p.x * 2.2 + uTime * 0.02, p.y * 5.0)) * 0.6 + noise(vec2(p.x * 5.0 - uTime * 0.03, p.y * 11.0)) * 0.4;
    c *= 0.93 + 0.14 * haze;
    vec3 warm = mix(vec3(1.0, 0.56, 0.22), vec3(0.42, 0.55, 0.85), night);
    if (uHas < 0.5) { vec3 s = up(uTex, q); float l = luma(s); vec3 tone = mix(vec3(0.05, 0.02, 0.015), c * 1.25, smoothstep(0.02, 0.75, l)); c = mix(tone, s * c * 1.5, 0.25); }
    c += warm * (0.6 * exp(-r * 6.5) + 0.2 * exp(-r * 2.6)) * uSun.z;
    c = mix(c, mix(vec3(1.0, 0.93, 0.78), vec3(0.93, 0.95, 1.0), night), smoothstep(0.05, 0.039, r) * uSun.z * (uHas > 0.5 ? 1.0 : 0.8));
    // Far lights out of focus along the ground.
    float nb = 6.0 * uAsp; vec2 g = vec2(q.x * nb, 0.0); float id = floor(g.x); float h = hash(vec2(id, 7.0)); vec2 b = vec2((id + 0.3 + 0.4 * h) / nb, 0.97 - 0.07 * hash(vec2(id, 9.0)));
    float br = length((q - b) * vec2(uAsp, 1.0)); c += mix(vec3(0.5, 0.2, 0.08), vec3(0.45, 0.36, 0.2), night) * smoothstep(0.026, 0.014, br) * 0.17 * step(0.5, h);
  } else if (uMode < 3.5) {
    float r = length((q - 0.5) * vec2(1.3, 1.0)); c = mix(vec3(0.055, 0.06, 0.075), vec3(0.008, 0.009, 0.014), smoothstep(0.0, 0.75, r));
    c += vec3(0.75, 0.85, 1.0) * stars((q - 0.5) * vec2(uAsp, 1.0), uStars.y) * uStars.x * 0.8; c += vec3(0.35, 0.42, 0.55) * exp(-r * 7.0) * uStars.x * 0.55;
  } else if (uMode < 4.5) {
    float r = length((q - vec2(0.45, 0.42)) * vec2(1.2, 1.0)); c = mix(vec3(0.965, 0.96, 0.95), vec3(0.86, 0.855, 0.845), smoothstep(0.15, 0.95, r)); c *= 0.985 + 0.03 * noise(q * vec2(620.0, 420.0));
  } else if (uMode > 5.5) {
    // A table of dark wood, lit from the upper left.
    vec2 w = q * vec2(uAsp, 1.0) * 3.2; float pl = floor(w.y * 1.15); w.x += hash(vec2(pl, 3.0)) * 9.0; float gr = noise(vec2(w.x * 0.9, w.y * 17.0 + 2.2 * noise(w * vec2(0.8, 2.4)))) * 0.6 + noise(vec2(w.x * 3.0, w.y * 70.0)) * 0.4;
    c = mix(vec3(0.085, 0.05, 0.03), vec3(0.24, 0.145, 0.085), gr) * (0.82 + 0.36 * hash(vec2(pl, 8.0))); float ga = abs(fract(w.y * 1.15) - 0.5); c *= 1.0 - 0.75 * smoothstep(0.488, 0.499, ga);
    c *= 0.3 + 1.15 * exp(-length((q - vec2(0.38, 0.3)) * vec2(1.2, 1.0)) * 1.35);
  } else {
    float r = length((q - vec2(0.5, 0.42)) * vec2(1.1, 1.0)); c = mix(vec3(0.085, 0.072, 0.06), vec3(0.016, 0.014, 0.014), smoothstep(0.1, 0.8, r)); c *= 0.86 + 0.28 * noise(q * vec2(9.0, 7.0)) * noise(q * vec2(150.0, 110.0)) + 0.05;
  }
  gl_FragColor = vec4(c, 1.0);
}
"""
    const val SHADOW = """
precision highp float;
varying vec2 vP;
uniform vec2 uSize; uniform vec4 uP;
void main() {
  vec2 d = abs(vP - vec2(0.0, uP.w)) - uSize * 0.5 + uP.x; float s = length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - uP.x;
  float k = 1.0 - smoothstep(-uP.y, uP.y * 1.7, s); gl_FragColor = vec4(0.0, 0.0, 0.0, k * k * uP.z);
}
"""
    const val SPRITE = HEAD + """
uniform sampler2D uPic;
uniform float uKind; uniform vec2 uSize; uniform float uPx; uniform vec4 uEdge; uniform float uAlpha; uniform vec4 uCover; uniform vec4 uLook; uniform vec3 uTint; uniform vec3 uBlur; uniform float uFlip; uniform float uNone; uniform float uDev; uniform float uGlare;
uniform vec2 uV0; uniform vec2 uV1; uniform vec2 uV2; uniform vec2 uV3; uniform vec2 uV4;
vec3 tap(vec2 t) { t = clamp(t, vec2(0.002), vec2(0.998)); return uFlip > 0.5 ? toD(texture2D(uPic, vec2(t.x, 1.0 - t.y)).rgb) : texture2D(uPic, t).rgb; }
// [p] in the window of size [win], middle 0,0.
vec3 pic(vec2 p, vec2 win) {
  if (uNone > 0.5) return vec3(1.0);
  vec2 k = uCover.xy / win; vec2 t = p * k + uCover.zw; vec3 c;
  float b = uBlur.x + length(uBlur.yz);
  if (b < uPx * 0.6) { vec2 f = uPx * k * 0.27; c = (tap(t + f * vec2(1.0, 0.4)) + tap(t + f * vec2(-0.4, 1.0)) + tap(t - f * vec2(1.0, 0.4)) + tap(t - f * vec2(-0.4, 1.0))) * 0.25; }
  else {
    c = vec3(0.0); float an = hash(gl_FragCoord.xy) * 6.2831853;
    for (int i = 0; i < 14; i++) { float r = sqrt((float(i) + 0.5) / 14.0) * uBlur.x; float f = float(i) * 2.399963 + an; vec2 m = uBlur.yz * ((float(i) + 0.5) / 14.0 - 0.5); c += tap(t + (vec2(cos(f), sin(f)) * r + m) * k); }
    c /= 14.0;
  }
  c = mix(vec3(luma(c)), c, uLook.x) * uLook.y * uTint; c = c * (1.0 - uLook.z) + uLook.z;
  return c + uLook.w * (1.0 - c * 0.4);
}
float box(vec2 p, vec2 b, float r) { vec2 d = abs(p) - b + r; return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - r; }
float cov(float d) { return uEdge.w > 0.0 ? smoothstep(0.0, uEdge.w, -d) : clamp(0.5 - d / uPx, 0.0, 1.0); }
float side(vec2 p, vec2 a, vec2 b) { vec2 e = b - a; float l = length(e); return l < 1e-4 ? -10.0 : dot(p - a, vec2(e.y, -e.x)) / l; }
uniform vec2 uTilt; uniform vec3 uCut;
// A thin rod of clear glass seen from the side: [v] across it (0..1), [run] along it. Two light lines, darker between, bright and warm in places.
vec4 rod(float v, float run, float lit, float T) {
  float w = uPx / T; float l = smoothstep(-0.7, 0.95, lit); float wr = run + 0.05 * noise(vec2(run * 7.0, 21.0)) + 0.02 * noise(vec2(run * 23.0, 27.0)); float n3 = noise(vec2(wr * 11.0, 9.0)); float n1 = noise(vec2(wr * 24.0, 1.0)); float n2 = mix(noise(vec2(wr * 46.0, 4.0)), noise(vec2(wr * 105.0, 6.0)), 0.25 + 0.5 * n3);
  float a1 = exp(-pow((v - 0.14) / max(0.15, w * 0.75), 2.0)); float a2 = exp(-pow((v - 0.84) / max(0.13, w * 0.75), 2.0));
  float lines = a1 * (0.52 + 0.5 * l) * (0.65 + 0.5 * n3) + a2 * (0.36 + 0.35 * (1.0 - l)) * (0.5 + 0.7 * n1);
  float patch_ = smoothstep(0.52, 0.74, n1 * 0.62 + n2 * 0.38 + 0.10 * l); float hot = smoothstep(0.62, 0.80, n2 * 0.55 + n3 * 0.5); float gap = smoothstep(0.34, 0.16, n2) * n3;
  vec3 cool = vec3(0.90, 0.94, 0.98); vec3 amber = vec3(1.0, 0.74, 0.50); vec3 tone = mix(cool, amber, smoothstep(0.50, 0.72, noise(vec2(run * 47.0, 12.0))));
  vec3 c = vec3(0.34, 0.34, 0.345) * 0.6 + cool * lines * 0.95 + tone * (patch_ * (0.42 + 0.45 * l) + hot * 1.35); c *= 1.0 - 0.3 * gap;
  return vec4(c, clamp(0.40 + lines * 0.6 + patch_ * 0.4 + hot, 0.0, 1.0));
}
// One side of a broken piece: how far outside it [p] is, which way it looks, how far along it. No break is a ruler's line.
void edge(vec2 p, vec2 a, vec2 b, float sd, inout float d, inout vec2 n, inout float run, inout float cor) {
  vec2 e = b - a; float l = length(e); if (l < 1e-4) return; vec2 m = vec2(e.y, -e.x) / l; float s = dot(p - a, e) / l; float q = dot(p - a, m); float id = sd * 7.3 + uV0.x * 31.0 + uV2.y * 17.0; float ends = smoothstep(0.0, 0.03, min(s, l - s));
  q += uCut.y * ends * (0.010 * min(l, 0.5) * noise(vec2(s * 7.0, id)) + 0.0030 * noise(vec2(s * 42.0, id + 3.0)) + 0.0011 * noise(vec2(s * 190.0, id + 9.0)));
  if (q > d) { d = q; n = m; run = s + sd; cor = max(min(s, l - s), 0.0); }
}
void main() {
  vec2 p = vP; vec2 hs = uSize * 0.5; vec3 c; float a;
  if (uKind < 0.5) {
    float d = box(p, hs, min(uEdge.x, min(hs.x, hs.y))); a = cov(d); c = uNone > 0.5 ? uTint * uLook.y : pic(p, uSize);
    if (uEdge.y > 0.0) c = mix(c, vec3(uEdge.z) * min(1.0, uLook.y + 0.15), clamp(0.5 + (d + uEdge.y) / uPx, 0.0, 1.0));
  } else if (uKind < 1.5) {
    float d = box(p, hs, uEdge.x); a = clamp(0.5 - d / uPx, 0.0, 1.0);
    vec2 win = vec2(uSize.x * 0.88); vec2 w = p - vec2(0.0, -hs.y + uSize.x * 0.06 + win.y * 0.5);
    vec3 paper = vec3(0.945, 0.932, 0.902) * (0.97 + 0.04 * noise(p * 260.0) - 0.05 * (p.y / uSize.y)); float e = box(w, win * 0.5, 0.002);
    vec3 im = pic(w, win); vec3 raw = vec3(0.235, 0.205, 0.165) + 0.05 * noise(w * 26.0);
    im = mix(raw, im, smoothstep(0.0, 1.0, uDev)); im = mix(im, vec3(luma(im)) * vec3(1.05, 1.0, 0.9), (1.0 - uDev) * 0.5); im *= 1.0 - 0.35 * smoothstep(-0.02, 0.0, e);
    c = mix(paper * (1.0 - 0.16 * smoothstep(0.006, 0.0, e)), im, clamp(0.5 - e / uPx, 0.0, 1.0)); c += uLook.w;
  } else if (uKind < 2.5) {
    float d = abs(p.y) - hs.y; a = clamp(0.5 - d / uPx, 0.0, 1.0); vec2 win = vec2(uSize.x * 0.93, uSize.y * 0.72);
    c = vec3(0.045, 0.03, 0.022) * uLook.y; float e = box(p, win * 0.5, uSize.y * 0.02); c = mix(c, pic(p, win), clamp(0.5 - e / max(uPx, uBlur.x), 0.0, 1.0));
    float n = 6.0; vec2 g = vec2((fract(p.x / uSize.x * n + 0.5) - 0.5) * uSize.x / n, abs(p.y) - uSize.y * 0.43); float ho = box(g, vec2(uSize.y * 0.034, uSize.y * 0.03), uSize.y * 0.01);
    float hole = clamp(0.5 - ho / max(uPx, uBlur.x * 1.2), 0.0, 1.0); c = mix(c, vec3(0.9, 0.72, 0.5) * uLook.y * 0.55, hole * 0.9); c += vec3(0.16, 0.08, 0.03) * smoothstep(uSize.y * 0.035, 0.0, abs(abs(p.y) - hs.y)) * uLook.y * 0.5;
    if (uBlur.x > 0.004) a = smoothstep(uBlur.x, -uBlur.x, d);
  } else if (uKind > 4.5) {
    // The first glass: coloured at the rim, bent there, with a soft light over it.
    float d = max(max(max(side(p, uV0, uV1), side(p, uV1, uV2)), max(side(p, uV2, uV3), side(p, uV3, uV4))), side(p, uV4, uV0)); a = clamp(0.5 - d / max(uPx, uBlur.x), 0.0, 1.0);
    if (a <= 0.0) { gl_FragColor = vec4(0.0); return; }
    float rim = smoothstep(0.03, 0.0, -d); vec2 bend = normalize(p + 1e-5) * rim * 0.03; c = pic(p - bend, uSize); c.r = mix(c.r, pic(p - bend * 1.6, uSize).r, rim);
    float band = (p.x + p.y * 0.6) / uSize.x + 0.5; float g = smoothstep(0.1, 0.0, abs(fract(band * 0.5 - uGlare) - 0.5) - 0.03); c += vec3(0.85, 0.93, 1.0) * g * 0.16 * uLook.y;
    c += vec3(0.8, 0.9, 1.0) * (smoothstep(0.007, 0.0, -d) * 0.75 + rim * 0.1) * uLook.y; a *= 0.97;
  } else {
    // Broken glass: every edge is a thin rod of clear glass that catches the light, the face between them nearly nothing.
    float px = max(uPx, uBlur.x); float soft = uPx / px;
    if (uKind > 3.5) {
      // A crack: along x from one end to the other, uneven, in places wider, in places nearly gone.
      float along = p.x + hs.x; if (along > uDev * uSize.x + 0.004) { gl_FragColor = vec4(0.0); return; }
      float ends = smoothstep(0.0, 0.02, min(along, uSize.x - along)); float id = uGlare * 91.0; float y = p.y + ends * ((noise(vec2(along * 15.0, id)) - 0.5) * 0.0042 + (abs(fract(along * 23.0 + id) - 0.5) - 0.25) * 0.0022 * step(0.45, noise(vec2(floor(along * 23.0 + id), 3.0))) + (noise(vec2(along * 140.0, id + 4.0)) - 0.5) * 0.0016);
      float T = uEdge.x * (0.55 + 0.6 * noise(vec2(along * 26.0, id + 2.0)) + 0.55 * (1.0 - smoothstep(0.0, 0.014, min(along, uSize.x - along))));
      float e = abs(y) - T * 0.5; if (e > px * 1.5) { gl_FragColor = vec4(0.0); return; }
      vec4 g = rod(clamp(y / T + 0.5, 0.0, 1.0), along + id, uGlare * 1.7 - 0.6, T); a = clamp(0.5 - e / px, 0.0, 1.0) * mix(1.0, 0.15 + 1.1 * smoothstep(0.3, 0.6, noise(vec2(along * 34.0, id + 7.0))), uCut.y) * uCut.x * uAlpha;
      gl_FragColor = vec4(g.rgb * a, min(g.a * a, 1.0)); return;
    }
    float d = max(max(max(side(p, uV0, uV1), side(p, uV1, uV2)), max(side(p, uV2, uV3), side(p, uV3, uV4))), side(p, uV4, uV0));
    if (d > px) { gl_FragColor = vec4(0.0); return; }
    vec2 n = vec2(0.0, 1.0); float run = 0.0; float cor = 1.0;
    if (d > -0.05) { d = -9.0; edge(p, uV0, uV1, 1.0, d, n, run, cor); edge(p, uV1, uV2, 2.0, d, n, run, cor); edge(p, uV2, uV3, 3.0, d, n, run, cor); edge(p, uV3, uV4, 4.0, d, n, run, cor); edge(p, uV4, uV0, 5.0, d, n, run, cor); }
    a = clamp(0.5 - d / px, 0.0, 1.0); if (a <= 0.0) { gl_FragColor = vec4(0.0); return; }
    float size = min(uSize.x, uSize.y); float lit = dot(n, normalize(vec2(-0.45, -0.89))); vec2 q = p / uSize; float u = dot(q, vec2(0.62, 0.78)) + 0.5; float body;
    float gem = uNone > 0.5 ? smoothstep(0.10, 0.045, size) : 0.0;
    // The rod is thicker where the piece turns its cut side to us.
    float open = smoothstep(0.0, 0.4, uDev); float T = 0.0066 * mix(0.34, 1.0, open) * mix(1.0, 0.75, gem) * (0.72 + 0.28 * noise(vec2(run * 6.0, n.x * 5.0)) + 2.2 * max(0.0, dot(n, uTilt)));
    float sh = fract(u * 0.5 + uGlare + dot(uTilt, vec2(0.9, 0.7))); float shine = smoothstep(0.0, 0.05, sh - 0.25) * smoothstep(0.34, 0.0, sh - 0.30);
    float smear = noise(vec2(dot(p, vec2(0.8, 0.6)) * 9.0, dot(p, vec2(-0.6, 0.8)) * 70.0) + uV0 * 7.0);
    if (uNone > 0.5) {
      float veil = 0.15 + 0.27 * smoothstep(0.95, 0.05, u) + 0.07 * smear + 0.18 * shine; c = mix(vec3(0.70, 0.72, 0.76), vec3(0.86, 0.84, 0.81), smoothstep(0.2, 1.0, u));
      // Splinters: every side of them throws the light another way.
      float f = smoothstep(-0.5, 0.85, lit); veil = mix(veil, 0.50 + 0.5 * f * f + 0.22 * noise(p * 130.0), gem); c = mix(c, mix(vec3(0.72, 0.75, 0.80), vec3(1.0, 0.95, 0.89), f), gem); body = veil * uCut.z;
    } else { c = pic(p, uSize); c += vec3(0.95, 0.93, 0.90) * (0.05 * shine + 0.025 * smoothstep(0.8, 0.0, u) * smear); body = 0.97; }
    if (soft < 0.45 && uNone > 0.5) {
      // Close to the lens and out of focus: a soft shape with soft light along its rim.
      a = smoothstep(px * 0.95, -px * 0.95, d); float rim = exp(-pow((d + px * 0.6) / (px * 0.8), 2.0)) * (0.3 + 0.7 * smoothstep(-0.7, 0.9, lit)) * (0.35 + 0.9 * noise(vec2(run * 5.0, 7.0))); float spot = exp(-pow((d + px * 0.5) / (px * 0.9), 2.0)) * smoothstep(0.58, 0.8, noise(vec2(run * 9.0, uV0.x * 9.0 + 3.0)));
      float al = clamp(0.16 * uCut.z + 0.20 * uCut.z * smoothstep(0.9, 0.1, u) + 0.85 * rim * uCut.x + 0.75 * spot, 0.0, 0.95) * a * uAlpha; gl_FragColor = vec4(mix(vec3(0.84, 0.84, 0.84), vec3(1.0, 0.86, 0.72), clamp(spot * 1.2 + rim * 0.25, 0.0, 1.0)) * al, al); return;
    }
    float v = -d / T; float inside = clamp((-d - T) / px + 0.5, 0.0, 1.0);
    vec4 g = rod(clamp(v, 0.0, 1.0), run, lit, T); float near = exp(-cor / 0.008) * open; g = mix(vec4(0.62, 0.64, 0.66, 0.72) * (0.35 + 0.9 * noise(vec2(run * 15.0, 3.0))), g, 0.3 + 0.7 * open); g.rgb += vec3(1.0, 0.93, 0.84) * near * 0.8; g.a = min(1.0, g.a + near * 0.6); g *= uCut.x;
    if (uNone < 0.5) { vec3 deep = pic(p - n * (0.03 + 1.6 * (T + d)), uSize) * 0.8; g.rgb += deep * (1.0 - min(g.a, 1.0)); g.a = 1.0; }
    vec4 f4 = vec4(c * min(body, 1.0), min(body, 1.0)); g = mix(g, max(g, f4 * 0.9), gem); vec4 o = mix(g, f4, inside); a *= uAlpha; gl_FragColor = vec4(o.rgb * a, min(o.a, 1.0) * a); return;
  }
  a *= uAlpha; gl_FragColor = vec4(c * a, a);
}
"""
    const val PERSON = HEAD + MAP + """
uniform sampler2D uTex; uniform sampler2D uPull; uniform sampler2D uLight; uniform sampler2D uMemA; uniform sampler2D uMemB; uniform sampler2D uNearF; uniform sampler2D uNearB; uniform sampler2D uWho; uniform sampler2D uPlace; uniform float uMatch; uniform float uClear;
uniform float uHas; uniform float uAmount; uniform vec2 uPx; uniform float uAsp; uniform float uDark; uniform float uRim; uniform float uWrap; uniform float uCast; uniform vec3 uLook; uniform vec3 uSun;
uniform float uInside; uniform float uMix; uniform vec4 uCoverA; uniform vec4 uCoverB; uniform vec2 uLookA; uniform vec2 uLookB; uniform float uThin;   // (the film is finer than the cut-out: its outline is made as thin as the film can show)
vec3 look(vec3 c, vec2 k) { return mix(vec3(luma(c)), c, k.x) * k.y; }
void main() {
  vec2 q = vP; vec3 src = up(uTex, q); float m = uHas > 0.5 ? matte(q) : 1.0; if (uThin > 0.01) m = smoothstep(0.5 - uThin, 0.5 + uThin, m); float a = clamp((m - 0.1) / 0.85, 0.0, 1.0);
  vec4 pu = up4(uPull, q); vec3 own = pu.rgb / max(pu.a, 0.004);
  float shade = uCast > 0.0 ? uCast * 0.5 * smoothstep(0.0, 1.0, up4(uPull, q - vec2(0.0, 0.008)).a) * (1.0 - a) : 0.0;
  if (a <= 0.002 && shade <= 0.002) { gl_FragColor = vec4(0.0); return; }
  vec3 c = src;
  if (uHas > 0.5 && m < 0.995) {
    vec4 f = up4(uNearF, q); vec4 b = up4(uNearB, q); vec3 F = f.a > 0.012 ? f.rgb / f.a : own; vec3 B = b.a > 0.012 ? b.rgb / b.a : src;
    vec3 k = max(F + m * (src - m * F - (1.0 - m) * B), 0.0); k = mix(min(k, F * 1.2 + 0.03), k, smoothstep(0.6, 0.97, m));   // no pale veil of the old background
    c = mix(F, k, smoothstep(0.05, 0.7, m));
  }
  // Clear and crisp: fine detail, texture and depth of the person, measured against the person only (so nothing shines at the edge).
  if (uHas > 0.5 && uInside <= 0.0 && m > 0.8) {
    vec2 o = uPx * max(1.0, 0.0007 / uPx.y) * 1.1; float l = luma(src); float l1 = (luma(up(uTex, q + vec2(o.x, o.y))) + luma(up(uTex, q + vec2(-o.x, o.y))) + luma(up(uTex, q + vec2(o.x, -o.y))) + luma(up(uTex, q - o))) * 0.25;
    vec4 f = up4(uNearF, q); float l2 = f.a > 0.1 ? luma(f.rgb / f.a) : l; float l3 = pu.a > 0.1 ? luma(own) : l;
    float hf = l - l1; hf = sign(hf) * max(abs(hf) - 0.005, 0.0);   // (noise and the blocks of a packed video stay as they are)
    float d = clamp(hf * 0.5, -0.045, 0.045) + clamp((l - l2) * 0.3, -0.06, 0.05) + clamp((l - l3) * 0.16, -0.05, 0.04);
    c = max(c + d * uClear * smoothstep(0.8, 0.99, m) * smoothstep(0.0, 0.12, l), 0.0);
  }
  c = mix(vec3(luma(c)), c, uLook.x) * uLook.y;
  // The light of the place they are in now: as bright as it is there, and a little of its colour.
  if (uMatch > 0.0) {
    vec4 pv = texture2D(uPlace, vec2(0.5)); vec3 pl = pv.rgb; vec3 wh = texture2D(uWho, vec2(0.5)).rgb; float lb = luma(pl); float lp = luma(wh);
    float g = clamp(pow((lb + 0.06) / (lp + 0.06), 0.7), uMatch > 0.9 ? 0.7 : 0.88, 1.15); float y = luma(c);
    // Its colour: a little less of their own, and the light's colour on everything that is lit.
    vec3 d = mix(vec3(y), c, uMatch > 0.9 ? 0.86 : 0.96) * mix(vec3(1.0), (pl + 0.04) / (lb + 0.04), 0.6) * g;
    // Where the place has no real black, the air is bright: the person stands in the same air.
    d = mix(d, pl, clamp((pv.a - 0.05) * 0.6, 0.0, 0.13)); c = mix(c, d, uMatch);
  }
  vec3 li = min(up4(uLight, q).rgb, vec3(0.62));
  if (uInside > 0.0) {
    vec3 ma = look(texture2D(uMemA, (q - 0.5) * uCoverA.xy + uCoverA.zw).rgb, uLookA); vec3 mb = look(texture2D(uMemB, (q - 0.5) * uCoverB.xy + uCoverB.zw).rgb, uLookB); vec3 me = mix(ma, mb, uMix);
    // Folds and features of the person stay as light and shade in the memories.
    float l = luma(c); float av = uHas > 0.5 ? luma(own) : 0.4; float de = clamp((l + 0.05) / (av + 0.05), 0.35, 1.22);
    vec3 x = me * mix(1.0, de, 0.5); x = mix(x, 1.0 - (1.0 - x) * (1.0 - c * 0.35), 0.35);
    if (uHas < 0.5) x = 1.0 - (1.0 - me * 0.75) * (1.0 - c * 0.7);
    if (uHas > 0.5) x *= 1.0 - 0.34 * smoothstep(0.5, 1.0, luma(x));   // a bright sky must not melt into the white paper
    c = mix(c, x, uInside);
  }
  if (uDark > 0.0) { vec3 night = uSun.z > 1.5 ? vec3(0.02, 0.028, 0.05) : vec3(0.05, 0.022, 0.018); c = mix(c, night + c * vec3(0.2, 0.15, 0.17), uDark); }
  if (uLook.z > 0.0) { vec3 on = up4(uLight, q).rgb; c += on * (0.12 + luma(src) * 1.1) * uLook.z * 0.8; }
  if (uHas > 0.5 && (uRim > 0.0 || uWrap > 0.0)) {
    vec2 dir = uSun.z > 0.5 ? normalize((uSun.xy - q) * vec2(uAsp, 1.0) + 1e-4) : normalize(vec2(-0.35, -1.0));
    float away = up4(uPull, q + dir * vec2(0.014 / uAsp, 0.014)).a; float near = uSun.z > 0.5 ? 0.35 + 1.1 * exp(-length((uSun.xy - q) * vec2(uAsp, 1.0)) * 3.2) : 0.8;
    vec3 col = uSun.z > 1.5 ? vec3(0.55, 0.68, 1.0) : uSun.z > 0.5 ? vec3(1.0, 0.56, 0.24) : mix(vec3(0.75, 0.85, 1.0), li * 2.0, 0.5);
    c += col * clamp(a - smoothstep(0.1, 1.0, away), 0.0, 1.0) * uRim * near * 0.8;
    c = mix(c, 1.0 - (1.0 - c) * (1.0 - li), uWrap * (1.0 - smoothstep(0.25, 0.95, pu.a)) * a);
  }
  a *= uAmount; gl_FragColor = vec4(c * a, a + (1.0 - a) * shade);
}
"""
    const val POST = HEAD + """
uniform sampler2D uTex; uniform sampler2D uGlowTex; uniform float uAsp; uniform vec2 uPx; uniform float uTime;
uniform vec4 uMove; uniform vec4 uHit; uniform vec4 uFilm; uniform vec3 uLeak; uniform vec2 uAir; uniform float uSpeck;
vec3 sam(vec2 q) { q = abs(q); q = 1.0 - abs(1.0 - q); return up4(uTex, q).rgb; }   // mirrored past the edge, so a shake never shows a border
// The same without the softness of plain scaling (Catmull-Rom, 5 reads): a slow zoom keeps every detail.
vec3 crisp(vec2 q) {
  vec2 t = q / uPx - 0.5; vec2 i = floor(t); vec2 f = t - i; if (min(f.x, 1.0 - f.x) + min(f.y, 1.0 - f.y) < 0.02) return sam(q);
  vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f)); vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f); vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f)); vec2 w3 = f * f * (-0.5 + 0.5 * f);
  vec2 w12 = w1 + w2; vec2 p0 = (i - 0.5) * uPx; vec2 p12 = (i + 0.5 + w2 / w12) * uPx; vec2 p3 = (i + 2.5) * uPx;
  vec3 s = sam(p12) * (w12.x * w12.y); s += sam(vec2(p0.x, p12.y)) * (w0.x * w12.y) + sam(vec2(p3.x, p12.y)) * (w3.x * w12.y) + sam(vec2(p12.x, p0.y)) * (w12.x * w0.y) + sam(vec2(p12.x, p3.y)) * (w12.x * w3.y);
  float w = w12.x * w12.y + w0.x * w12.y + w3.x * w12.y + w12.x * w0.y + w12.x * w3.y; return max(s / w, 0.0);
}
void main() {
  vec2 p = (vP - 0.5) * vec2(uAsp, 1.0); float cr = cos(uMove.w); float sr = sin(uMove.w); p = vec2(p.x * cr - p.y * sr, p.x * sr + p.y * cr) / uMove.x + uMove.yz; vec2 q = p / vec2(uAsp, 1.0) + 0.5; vec3 c;
  vec2 to = q - 0.5;
  if (uHit.z > 0.004) { c = vec3(0.0); float an = hash(gl_FragCoord.xy); for (int i = 0; i < 12; i++) c += sam(q - to * ((float(i) + an) / 12.0) * 0.16 * uHit.z); c /= 12.0; } else c = crisp(q);
  if (uHit.w > 0.004) { vec2 o = to * 0.018 * uHit.w; c.r = mix(c.r, sam(q - o).r, 0.9); c.b = mix(c.b, sam(q + o).b, 0.9); }
  if (uFilm.z > 0.001) { vec3 g = up4(uGlowTex, clamp(q, 0.0, 1.0)).rgb; vec3 h = max(g - 0.32, 0.0) * 1.25; c = 1.0 - (1.0 - min(c, 1.0)) * (1.0 - min(h * uFilm.z, 1.0)) + max(c - 1.0, 0.0); }
  if (uAir.x > 0.001) {
    // The projector stands behind us, top right.
    vec2 s = vec2(uAsp * 0.5 + 0.18, -0.62); vec2 d = p - s; float l = length(d); float an = atan(d.y, d.x); float w = smoothstep(1.62, 1.86, an) * smoothstep(2.98, 2.7, an); float ray = 0.72 + 0.28 * noise(vec2(an * 26.0, uTime * 0.7));
    float sm = noise(vec2(l * 5.0 - uTime * 0.25, an * 7.0 + uTime * 0.1)); c += vec3(1.0, 0.88, 0.68) * w * ray * (0.55 + 0.6 * sm) * uAir.x * 0.16 * exp(-l * 0.75) * uLeak.z * 1.6;
  }
  if (uSpeck > 0.001) {
    // Glass dust: fine strokes and grains that glitter, moving slowly outwards.
    for (int i = 0; i < 4; i++) {
      float f = float(i); float k = i == 0 ? 9.0 : i == 1 ? 17.0 : i == 2 ? 29.0 : 47.0; vec2 g = (p / (1.0 + 0.02 * uTime) + vec2(f * 3.7, f * 1.9) + vec2(0.006 * sin(uTime * 0.3 + f), -0.004 * uTime)) * k; vec2 id = floor(g); float h = hash(id + f * 13.7); if (h > 0.40) continue;
      vec2 o = fract(g) - 0.2 - 0.6 * vec2(hash(id + 5.1 + f), hash(id + 9.3 + f)); float an = (hash(id + 2.7) - 0.5) * 2.2 + atan(p.y, p.x) + uTime * (hash(id + 6.6) - 0.5) * 0.5; vec2 e = vec2(cos(an), sin(an)); float big = hash(id + 1.3); float len = k * mix(0.0004, 0.0042, pow(big, 3.0)); float wd = max(uPx.y * k * 0.55, k * (0.00045 + 0.00045 * hash(id + 8.8)));
      float al = abs(dot(o, e)) - len; float ac = abs(dot(o, vec2(-e.y, e.x))); float m = smoothstep(wd * 1.2, -wd * 0.4, al) * exp(-pow(ac / wd, 2.0)); float tw = 0.35 + 0.65 * pow(0.5 + 0.5 * sin(uTime * (1.2 + 2.0 * h) + h * 90.0), 2.0);
      c += mix(vec3(0.95, 0.96, 1.0), vec3(1.0, 0.72, 0.48), step(0.5, hash(id + 4.4))) * m * tw * uSpeck * (i == 0 ? 0.9 : i == 1 ? 0.8 : 0.65);
    }
  }
  if (uAir.y > 0.001) {
    float s = 0.0;
    for (int i = 0; i < 3; i++) { float f = float(i); float k = 5.0 + 4.0 * f; vec2 g = vec2(p.x + sin(uTime * 0.13 + f) * 0.2 + uTime * 0.012 * (f + 1.0), p.y - uTime * 0.016 * (f + 1.0)) * k; vec2 id = floor(g); vec2 o = vec2(hash(id + f * 9.1), hash(id + f * 5.7 + 2.0)); float h = hash(id + f * 3.3 + 7.0); s += step(0.62, h) * smoothstep(0.055 - 0.012 * f, 0.0, length(fract(g) - 0.15 - 0.7 * o)) * (0.35 + 0.65 * sin(uTime * (0.6 + h) + h * 30.0) * sin(uTime * (0.6 + h) + h * 30.0)); }
    c += vec3(1.0, 0.93, 0.8) * s * uAir.y * 0.34;
  }
  if (uLeak.x > 0.001) { float t = uLeak.y; float l1 = exp(-length((vP - vec2(0.02 + 0.1 * sin(t * 2.1), 0.25 + 0.5 * fract(t))) * vec2(1.6, 1.0)) * 3.4); float l2 = exp(-length((vP - vec2(1.02, 0.5 + 0.45 * sin(t * 3.0))) * vec2(1.8, 0.9)) * 4.2); vec3 lk = vec3(1.0, 0.42, 0.14) * l1 + vec3(1.0, 0.6, 0.26) * l2 * 0.7; c = 1.0 - (1.0 - min(c, 1.0)) * (1.0 - lk * uLeak.x * 0.75) + max(c - 1.0, 0.0); }
  if (uFilm.w > 0.01) {
    float f = floor(uTime * 14.0); float x = vP.x; float l = 0.0;
    for (int i = 0; i < 3; i++) { float fi = float(i); float on = step(0.72, hash(vec2(f * 0.37 + fi, 4.0 + fi))); float sx = hash(vec2(floor(f / 5.0) + fi * 3.0, 11.0)) + 0.004 * hash(vec2(f, fi)); l += on * smoothstep(0.0011, 0.0, abs(x - sx)) * (0.5 + 0.5 * noise(vec2(vP.y * 9.0, f))); }
    c += l * 0.28 * uFilm.w; vec2 g = vP * vec2(13.0 * uAsp, 13.0); vec2 id = floor(g); float h = hash(id + f * 1.7); vec2 o = fract(g) - vec2(hash(id + f), hash(id + f + 5.0)); float sp = step(0.986, h) * smoothstep(0.11 + 0.1 * hash(id + 2.0), 0.0, length(o * vec2(1.0, 0.6 + hash(id + 8.0)))); c = mix(c, vec3(h > 0.993 ? 0.92 : 0.03), sp * 0.75 * min(1.0, uFilm.w));
  }
  c *= uLeak.z; vec2 v = (vP - 0.5) * vec2(mix(1.0, uAsp, 0.35), 1.0); c *= 1.0 - uFilm.x * smoothstep(0.25, 0.95, length(v) * 1.15);
  c = mix(c, vec3(1.0, 0.985, 0.96), clamp(uHit.x, 0.0, 1.0)); c *= 1.0 - clamp(uHit.y, 0.0, 1.0);
  float n = hash(gl_FragCoord.xy + fract(uTime * 7.13) * 611.0) - 0.5; c += n * (uFilm.y * 0.075 * (1.0 - 0.6 * luma(min(c, 1.0))) + 0.004);
  if (uHdr > 0.5) { c = spow(c, 2.2); c = max(vec3(dot(c, vec3(0.6274, 0.3293, 0.0433)), dot(c, vec3(0.0691, 0.9195, 0.0114)), dot(c, vec3(0.0164, 0.0880, 0.8956))), 0.0) * uWhite; }
  gl_FragColor = vec4(uHdr > 0.5 ? c : clamp(c, 0.0, 1.0), 1.0);
}
"""
}
