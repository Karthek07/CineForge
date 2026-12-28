package com.cineforge.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cineforge.app.engine.Pictures
import com.cineforge.app.model.Project
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

/** A photo whose file stops early still shows, as far as it goes. */
@RunWith(AndroidJUnit4::class)
class PictureTest {
    @Test
    fun cutShort() {
        val b = BitmapFactory.decodeFile(TestKit.asset("scene.png").path)
        val pics = listOf("jpg" to Bitmap.CompressFormat.JPEG, "png" to Bitmap.CompressFormat.PNG).map { (n, f) ->
            val o = ByteArrayOutputStream(); b.compress(f, 95, o); val all = o.toByteArray()
            File(TestKit.ctx.filesDir, "cut.$n").also { it.writeBytes(all.copyOf(all.size * 6 / 10)) }
        }
        for (f in pics) {
            val plain = runCatching { ImageDecoder.decodeBitmap(ImageDecoder.createSource(TestKit.ctx.contentResolver, Uri.fromFile(f))) }
            val r = Pictures.decode(TestKit.ctx, Uri.fromFile(f)) { d, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
            val top = r.getPixel(r.width / 2, 5); val want = b.getPixel(b.width / 2, 5)
            TestKit.log("PHOTO ${f.name}: Android alone ${plain.exceptionOrNull()?.message ?: "opens it"}; here ${r.width}x${r.height}, top ${Integer.toHexString(top)} wanted ${Integer.toHexString(want)}")
            assertTrue(f.name, plain.isFailure && r.width == b.width && kotlin.math.abs(Color.red(top) - Color.red(want)) < 12 && kotlin.math.abs(Color.blue(top) - Color.blue(want)) < 12)
        }
        val ins = InstrumentationRegistry.getInstrumentation()
        val act = ins.startActivitySync(Intent(TestKit.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        lateinit var vm: EditorViewModel
        TestKit.main { vm = ViewModelProvider(act)[EditorViewModel::class.java]; vm.createProject(listOf(TestKit.asset("person.mp4")), Project.ASPECT_16_9) }
        assertTrue(TestKit.waitFor(60) { vm.project?.clips?.size == 1 }); SystemClock.sleep(3000)
        for (f in pics) {
            TestKit.main { vm.message = null; vm.addOverlays(listOf(Uri.fromFile(f))) }; SystemClock.sleep(5000)
            ins.uiAutomation.takeScreenshot()?.let { TestKit.show(it, "photo_${f.extension}", 320) }
        }
        val log = CrashLog.diagnostics(TestKit.ctx)
        TestKit.log("PHOTO overlays ${vm.project?.overlays?.size}; error in the log: ${"ERROR [second-picture]" in log}")
        assertTrue(vm.project?.overlays?.size == 2 && "ERROR [second-picture]" !in log)
    }
}
