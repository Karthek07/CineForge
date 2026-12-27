package com.cineforge.app

import android.app.Application
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cineforge.app.engine.Backup
import com.cineforge.app.engine.Mask
import com.cineforge.app.engine.MaskType
import com.cineforge.app.model.AudioClip
import com.cineforge.app.model.Project
import com.cineforge.app.model.ProjectStore
import com.cineforge.app.model.VideoClip
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A backup restored after the project and all its files are gone from the phone. */
@RunWith(AndroidJUnit4::class)
class BackupTest {
    private val problems = ArrayList<String>()
    private fun check(ok: Boolean, what: String) { TestKit.log("${if (ok) "OK  " else "FAIL"} $what"); if (!ok) problems += what }

    /** A gallery video (content://), like the ones people edit. */
    private fun galleryVideo(): Uri {
        val r = TestKit.ctx.contentResolver
        val v = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Video.Media.DISPLAY_NAME, "backup_${System.currentTimeMillis()}.mp4")
            put(android.provider.MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        }
        val u = r.insert(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v)!!
        r.openOutputStream(u)!!.use { o -> r.openInputStream(TestKit.asset("take1.mp4"))!!.use { it.copyTo(o) } }
        return u
    }

    @Test
    fun backupSurvivesALostPhone() {
        TestKit.log("== Backup ==")
        val ctx = TestKit.ctx; val store = ProjectStore(ctx)
        val video = galleryVideo(); val bytes = ctx.contentResolver.openInputStream(video)!!.use { it.readBytes() }
        val mask = File(ctx.filesDir, "masks/bk_test.png").apply { parentFile!!.mkdirs(); writeText("mask-data") }
        val track = File(ctx.filesDir, "tracks/bk_test.bin").apply { parentFile!!.mkdirs(); writeText("track-data") }
        val music = File(ctx.filesDir, "sounds/bk test.wav").apply { parentFile!!.mkdirs(); writeText("music-data") }
        val clip = VideoClip(uri = video.toString(), sourceDurationMs = 4000L)
        val p = Project(name = "Holiday", clips = listOf(clip, clip.copy(id = "second")),
            audio = listOf(AudioClip(uri = "file://${music.path}", sourceDurationMs = 1000L, original = "$video|0|1000|4000")))
            .let { it.copy(grade = it.grade.copy(masks = listOf(Mask(type = MaskType.SUBJECT.id, raster = mask.path, track = "bk_test.bin")))) }
        store.save(p)
        val out = ByteArrayOutputStream()
        var top = 0f
        val w = Backup.write(ctx, listOf(p), true, out, { top = it }) { false }
        check(w.projects == 1 && w.missing == 0 && top > 0.99f, "backup written (${out.size() / 1024} kB, progress $top)")
        // Everything is lost.
        store.delete(p.id); mask.delete(); track.delete(); music.delete(); ctx.contentResolver.delete(video, null, null)
        val got = ArrayList<Project>()
        Backup.read(ctx, ByteArrayInputStream(out.toByteArray()), out.size().toLong(), {}, { false }) { q, _ -> got += q; store.save(q) }
        val q = got.single()
        fun read(u: String) = runCatching { ctx.contentResolver.openInputStream(Uri.parse(u))!!.use { it.readBytes() } }.getOrNull()
        check(q.name == "Holiday (restored)" && q.id != p.id && q.clips.size == 2, "project is back as a new project")
        check(read(q.clips[0].uri)?.contentEquals(bytes) == true && q.clips[0].uri == q.clips[1].uri, "the video is back, byte for byte, stored once")
        check(read(q.audio[0].uri)?.decodeToString() == "music-data", "the music is back")
        check(q.audio[0].original?.let { it.endsWith("|0|1000|4000") && read(it.substringBefore('|'))?.size == bytes.size } == true, "links to originals work")
        val m = q.grade.masks[0]
        check(File(m.raster!!).readText() == "mask-data" && File(ctx.filesDir, "tracks/${m.track}").readText() == "track-data", "masks and tracks are back")
        lateinit var vm: EditorViewModel
        TestKit.main { vm = EditorViewModel(ctx.applicationContext as Application); vm.openProject(q.id) }
        check(TestKit.waitFor(30) { vm.project?.id == q.id } && TestKit.waitFor(5) { vm.missingUris.isEmpty() }, "it opens with nothing missing")
        // A file that tries to write outside its folder, and one that isn't a backup, are refused.
        val evil = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z ->
            z.putNextEntry(ZipEntry("amarudu.json")); z.write("""{"format":1}""".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("files/../../../evil.txt")); z.write(1); z.closeEntry() } }
        check(runCatching { Backup.read(ctx, ByteArrayInputStream(evil.toByteArray()), 0, {}, { false }) { _, _ -> } }.isFailure && !File(ctx.filesDir, "evil.txt").exists(), "a tampered backup is refused")
        check(runCatching { Backup.read(ctx, ByteArrayInputStream("hello".toByteArray()), 0, {}, { false }) { _, _ -> } }.isFailure, "another file is refused")
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
