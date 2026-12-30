package com.cineforge.app.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.cineforge.app.model.Project
import com.cineforge.app.model.newId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Project backups: one .zip with every project's JSON, the files the app made for it (masks, tracks, titles,
 * clean backgrounds …) and, when asked, the original videos, photos and music, so it opens on another phone.
 * Paths inside the JSON are written as {files}/… and {media}/… and turned back into real ones on restore.
 * API keys and settings are never included.
 */
object Backup {
    class Cancelled : Exception("cancelled")
    class Result(val projects: Int, val missing: Int)

    private const val FILES = "{files}"
    private const val MEDIA = "{media}"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val content = Regex("content://[^|\"\\s]+")
    /** Sidecars stored in the project by bare file name. */
    private val byName = listOf("tracks", "stab", "luts")

    private fun map(e: JsonElement, f: (String) -> String): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.mapValues { map(it.value, f) })
        is JsonArray -> JsonArray(e.map { map(it, f) })
        is JsonPrimitive -> if (e.isString) JsonPrimitive(f(e.content)) else e
    }

    private fun copy(i: InputStream, o: OutputStream, cancelled: () -> Boolean, moved: (Long) -> Unit) {
        val buf = ByteArray(1 shl 18)
        while (true) {
            if (cancelled()) throw Cancelled()
            val n = i.read(buf); if (n < 0) return
            o.write(buf, 0, n); moved(n.toLong())
        }
    }

    private fun sizeOf(ctx: Context, u: String): Long = runCatching { ctx.contentResolver.openAssetFileDescriptor(Uri.parse(u), "r")?.use { it.length } }.getOrNull()?.coerceAtLeast(0L) ?: 0L

    private fun ext(ctx: Context, u: String): String {
        val name = runCatching { ctx.contentResolver.query(Uri.parse(u), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()
        val e = name?.substringAfterLast('.', "").orEmpty()
        if (e.length in 2..5 && e.all { it.isLetterOrDigit() }) return e.lowercase()
        return android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(ctx.contentResolver.getType(Uri.parse(u))) ?: "bin"
    }

    /** Writes [projects] to [out]. [progress] 0..1. Returns how many originals couldn't be read. */
    fun write(ctx: Context, projects: List<Project>, withMedia: Boolean, out: OutputStream, progress: (Float) -> Unit, cancelled: () -> Boolean): Result {
        val root = ctx.filesDir.absolutePath
        val files = LinkedHashSet<String>()          // relative to filesDir
        val media = LinkedHashMap<String, String>()  // content uri → name in the zip
        val texts = projects.map { p ->
            p.id to map(json.encodeToJsonElement(Project.serializer(), p)) { s ->
                var t = s
                byName.firstOrNull { s.isNotEmpty() && !s.contains('/') && File(ctx.filesDir, "$it/$s").isFile }?.let { files += "$it/$s" }
                if (t.contains(root)) {
                    Regex(Regex.escape(root) + "/([^|\"]+)").findAll(t).forEach { m -> if (File(root, m.groupValues[1]).isFile) files += m.groupValues[1] }
                    t = t.replace(root, FILES)
                }
                if (withMedia) t = content.replace(t) { m -> MEDIA + "/" + media.getOrPut(m.value) { "${media.size + 1}.${ext(ctx, m.value)}" } }
                t
            }.toString()
        }
        val total = (files.sumOf { File(root, it).length() } + media.keys.sumOf { sizeOf(ctx, it) }).coerceAtLeast(1L)
        var done = 0L
        val step = { n: Long -> done += n; progress((done.toFloat() / total).coerceIn(0f, 1f)) }
        // Originals that are gone from the phone: found first, so the JSON can keep their old address.
        val gone = media.keys.filter { u -> runCatching { ctx.contentResolver.openInputStream(Uri.parse(u))?.use { true } }.getOrNull() != true }
        ZipOutputStream(out.buffered(1 shl 18)).use { z ->
            z.setLevel(Deflater.BEST_SPEED)
            z.putNextEntry(ZipEntry("amarudu.json")); z.write("""{"format":1,"media":$withMedia}""".toByteArray()); z.closeEntry()
            for ((id, t0) in texts) {
                var t = t0
                for (u in gone) t = t.replace("$MEDIA/${media[u]}", u)
                z.putNextEntry(ZipEntry("projects/$id.json")); z.write(t.toByteArray()); z.closeEntry()
                File(ctx.filesDir, "projects/$id.jpg").takeIf { it.isFile }?.let { f ->
                    z.putNextEntry(ZipEntry("thumbs/$id.jpg")); f.inputStream().use { copy(it, z, cancelled) {} }; z.closeEntry()
                }
            }
            for (f in files) {
                z.putNextEntry(ZipEntry("files/$f")); File(root, f).inputStream().use { copy(it, z, cancelled, step) }; z.closeEntry()
            }
            z.setLevel(Deflater.NO_COMPRESSION)
            for ((u, name) in media) {
                if (u in gone) continue
                z.putNextEntry(ZipEntry("media/$name"))
                ctx.contentResolver.openInputStream(Uri.parse(u))!!.use { copy(it, z, cancelled, step) }
                z.closeEntry()
            }
        }
        return Result(projects.size, gone.size)
    }

    /** Restores every project of a backup as new projects (nothing on the phone is replaced). [save] stores one. */
    fun read(ctx: Context, input: InputStream, size: Long, progress: (Float) -> Unit, cancelled: () -> Boolean, save: (Project, ByteArray?) -> Unit): Result {
        val stamp = System.currentTimeMillis().toString(36)
        // Everything goes into its own folder, so a restored copy never shares files with a project on this phone.
        val home = File(ctx.filesDir, "restored/$stamp").apply { mkdirs() }
        val mediaDir = File(home, "media"); val fileDir = File(home, "files")
        val texts = LinkedHashMap<String, String>(); val thumbs = HashMap<String, ByteArray>()
        var known = false; var done = 0L
        fun inside(dir: File, rel: String): File {
            val f = File(dir, rel).canonicalFile
            require(f.path.startsWith(dir.canonicalPath + File.separator)) { "bad file name in the backup" }
            f.parentFile?.mkdirs()
            return f
        }
        val step = { n: Long -> done += n; if (size > 0) progress((done.toFloat() / size).coerceIn(0f, 1f)) }
        try {
            ZipInputStream(input.buffered(1 shl 18)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.isDirectory) continue
                    val n = e.name
                    when {
                        n == "amarudu.json" -> { known = json.parseToJsonElement(z.readBytes().decodeToString()).jsonObject.containsKey("format") }
                        !known -> error("this isn't an Amarudu backup")
                        n.startsWith("projects/") && n.endsWith(".json") -> texts[n.removePrefix("projects/").removeSuffix(".json")] = z.readBytes().decodeToString()
                        n.startsWith("thumbs/") -> thumbs[n.removePrefix("thumbs/").removeSuffix(".jpg")] = z.readBytes()
                        n.startsWith("files/") -> inside(fileDir, n.removePrefix("files/")).outputStream().use { copy(z, it, cancelled, step) }
                        n.startsWith("media/") -> inside(mediaDir, n.removePrefix("media/")).outputStream().use { copy(z, it, cancelled, step) }
                    }
                }
            }
            require(known && texts.isNotEmpty()) { "this isn't an Amarudu backup" }
            // Sidecars known by bare name (written once, unique names) go to their usual folders.
            for (d in byName) File(fileDir, d).listFiles()?.forEach { f ->
                val to = inside(File(ctx.filesDir, d).apply { mkdirs() }, f.name)
                if (!to.exists()) f.copyTo(to)
            }
            for ((id, t) in texts) {
                val e = map(json.parseToJsonElement(t)) { s ->
                    s.replace(FILES, fileDir.absolutePath).replace("$MEDIA/", "file://${mediaDir.absolutePath}/")
                }
                val p = json.decodeFromJsonElement(Project.serializer(), e)
                save(p.copy(id = newId(), name = p.name + " (restored)", updatedAt = System.currentTimeMillis()), thumbs[id])
            }
            return Result(texts.size, 0)
        } catch (e: Throwable) {
            home.deleteRecursively()
            throw e
        }
    }
}
