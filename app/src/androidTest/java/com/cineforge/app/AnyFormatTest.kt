package com.cineforge.app

import android.app.Application
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cineforge.app.engine.MediaImport
import com.cineforge.app.model.MediaProbe
import com.cineforge.app.model.Project
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File

/** Files of kinds the phone doesn't know: opened from a folder and from another app's storage, used in a film and exported. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class AnyFormatTest {
    private val ctx = TestKit.ctx
    private val problems = ArrayList<String>()
    private fun check(ok: Boolean, what: String) { TestKit.log("${if (ok) "OK  " else "FAIL"} $what"); if (!ok) problems += what }
    private fun done() = assertTrue(problems.joinToString("; "), problems.isEmpty())

    /** The file as another app would hand it over: a content address, no path. */
    private fun shared(name: String): Uri {
        val v = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, "t${System.nanoTime() % 100000}_$name"); put(MediaStore.MediaColumns.RELATIVE_PATH, "Download") }
        val u = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!
        InstrumentationRegistry.getInstrumentation().context.assets.open("any/$name").use { i -> ctx.contentResolver.openOutputStream(u)!!.use { i.copyTo(it) } }; return u
    }
    private fun local(name: String): Uri { val f = File(File(ctx.filesDir, "any_test").apply { mkdirs() }, name); if (!f.exists()) InstrumentationRegistry.getInstrumentation().context.assets.open("any/$name").use { i -> f.outputStream().use { i.copyTo(it) } }; return Uri.fromFile(f) }
    private fun log() = CrashLog.snapshot().lines().filter { it.contains("[import") }.takeLast(2).forEach { TestKit.log("       ${it.take(260)}") }
    private fun spread(b: Bitmap): Int { var lo = 255; var hi = 0; for (y in 0 until b.height step 5) for (x in 0 until b.width step 5) { val g = Color.green(b.getPixel(x, y)); lo = minOf(lo, g); hi = maxOf(hi, g) }; return hi - lo }
    private fun sheet(l: List<Pair<String, Bitmap>>, name: String) {
        val cols = 6; val s = Bitmap.createBitmap(cols * 210, ((l.size + cols - 1) / cols) * 134, Bitmap.Config.ARGB_8888); val c = Canvas(s); val p = Paint().apply { color = Color.WHITE; textSize = 13f }
        l.forEachIndexed { i, (n, b) -> val x = i % cols * 210f; val y = i / cols * 134f; c.drawBitmap(Bitmap.createScaledBitmap(b, 206, 116, true), x, y, null); c.drawText(n, x + 2, y + 129, p) }; TestKit.show(s, name)
    }

    private class V(val name: String, val w: Int, val h: Int, val ms: Int, val sound: Boolean, val same: Boolean = true)

    private fun videos(list: List<V>, pic: String) {
        val ref = (0 until 3).map { TestKit.frame(local("ref.mp4"), 500_000L + it * 500_000L, 320, 180) }; val got = ArrayList<Pair<String, Bitmap>>()
        for ((i, v) in list.withIndex()) try {
            val u = if (i % 2 == 0) shared(v.name) else local(v.name); val t0 = System.currentTimeMillis(); var last = 0
            val o = MediaImport.open(ctx, u, { false }) { last = it }; val s = (System.currentTimeMillis() - t0) / 1000f; val p = MediaProbe.probe(ctx, o)
            val w = p?.width ?: 0; val h = p?.height ?: 0; val k = w.toFloat() / v.w
            check(p != null && !p.isImage && kotlin.math.abs(h - v.h * k) < 3 && k >= 0.99f && kotlin.math.abs(p.durationMs - v.ms) < 180 && p.hasAudio == v.sound, "${v.name} (${u.scheme}): ${w}x$h ${p?.durationMs} ms ${p?.fps} fps sound ${p?.hasAudio} in $s s, $last%")
            val f = (0 until 3).map { TestKit.frame(o, (500_000L + it * 500_000L).coerceAtMost(v.ms * 1000L - 150_000L), 320, 180) }; got += v.name to f[1]
            if (v.same) { val d = f.indices.map { TestKit.diff(f[it], ref[it]) }; check(d.all { it < 14 }, "   the same picture at the same moment $d") } else check(spread(f[1]) > 120, "   a real picture (${spread(f[1])})")
            if (v.sound) { val a = com.cineforge.app.engine.AudioLab.decode(ctx, o.toString()); val m = a?.l?.maxOf { kotlin.math.abs(it) } ?: 0f; check(a != null && m > 0.05f && a.size in 85_000..102_000, "   its sound: ${a?.size}, loudest $m") }
            log()
        } catch (e: Throwable) { check(false, "${v.name}: $e"); log() }
        sheet(got, pic)
    }

    @Test fun a_videos1() { TestKit.log("== AVI, WMV, FLV, MPEG, TS, QuickTime, OGV, RM =="); videos(listOf(
        V("xvid.avi", 640, 360, 2040, true), V("mjpeg.avi", 640, 360, 2000, true), V("h264.avi", 640, 360, 2080, true), V("wmv2.wmv", 640, 360, 2040, true), V("wmv1.asf", 640, 360, 2000, false), V("old.flv", 640, 360, 2030, true),
        V("h264.flv", 640, 360, 2060, true), V("mpeg1.mpg", 352, 288, 2000, true, false), V("dvd.vob", 1024, 576, 2000, true, false), V("camera.mts", 1280, 720, 2000, true, false), V("quicktime.mov", 640, 360, 2000, false), V("photojpeg.mov", 640, 360, 2000, true),
        V("theora.ogv", 640, 360, 2000, true), V("real.rm", 352, 288, 2000, false, false)), "any_videos1"); done() }

    @Test fun b_videos2() { TestKit.log("== camera and studio kinds, odd sizes, GIF =="); videos(listOf(
        V("broadcast.mxf", 1280, 720, 2000, true, false), V("dnxhr.mov", 960, 540, 2000, true, false), V("cineform.mov", 960, 544, 2000, false, false), V("lossless.mkv", 640, 360, 2000, true), V("dts.mkv", 640, 360, 2000, true), V("pro422.mp4", 640, 360, 2000, true),
        V("turned.avi", 360, 640, 2000, false, false), V("dv.dv", 1024, 576, 1000, false, false), V("tiny.avi", 96, 64, 2000, false, false), V("moving.gif", 320, 180, 2000, false, false)), "any_videos2"); done() }

    @Test fun c_photos() {
        TestKit.log("== photos =="); val got = ArrayList<Pair<String, Bitmap>>()
        for ((i, n) in listOf("photo.tif", "deep.tiff", "photo.tga", "photo.jp2", "photo.exr", "photo.dpx", "photo.pcx", "photo.qoi", "photo.ppm", "photo.sgi", "photo.jls", "layers.psd", "camera.cr3").withIndex()) try {
            val u = if (i % 2 == 0) shared(n) else local(n); val o = MediaImport.open(ctx, u, { false }) {}; val p = MediaProbe.probe(ctx, o); val turned = n == "camera.cr3"
            check(p != null && p.isImage && p.width == (if (turned) 800 else 1200) && p.height == (if (turned) 1200 else 800), "$n (${u.scheme}): ${p?.width}x${p?.height}, named ${p?.name}")
            val b = android.graphics.BitmapFactory.decodeStream(ctx.contentResolver.openInputStream(o)); check(spread(b) > 120, "   a real picture"); got += n to b
        } catch (e: Throwable) { check(false, "$n: $e"); log() }
        sheet(got, "any_photos"); done()
    }

    @Test fun d_film() {
        TestKit.log("== a film of them =="); lateinit var vm: EditorViewModel; TestKit.main { vm = EditorViewModel(ctx.applicationContext as Application) }
        val l = listOf(shared("wmv2.wmv"), shared("photo.tif"), local("broken.avi"), shared("camera.mts"), local("cut.avi")); TestKit.main { vm.createProject(l, Project.ASPECT_16_9) }
        check(TestKit.waitFor(240) { vm.project?.clips?.size == 4 && vm.busy == null }, "four of the five are in the film, the broken one isn't: ${vm.project?.clips?.map { it.name + " " + it.width + "x" + it.height }}"); check(vm.message?.contains("broken") == true, "and it says so: ${vm.message}")
        var comp: androidx.media3.transformer.Composition? = null; TestKit.main { vm.testReleasePreview(); comp = vm.testComposition(360) }
        try { val f = TestKit.export(comp!!, "any_film", sec = 600, stuckSec = 240); sheet(listOf(1000L, 3000L, 6000L).map { "$it ms" to TestKit.frame(Uri.fromFile(f), it * 1000, 640, 360) }, "any_film"); check(spread(TestKit.frame(Uri.fromFile(f), 1_000_000, 320, 180)) > 120, "exported") } catch (e: Throwable) { check(false, "export: $e") }
        TestKit.main { vm.createPhotoProject(shared("layers.psd")) }; check(TestKit.waitFor(60) { vm.project?.isPhoto == true && vm.project?.clips?.firstOrNull()?.width == 1200 }, "a PSD in the photo editor: ${vm.project?.name}")
        done()
    }
}
