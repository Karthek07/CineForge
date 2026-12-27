package com.cineforge.app.model

import android.content.Context
import android.graphics.Bitmap
import kotlinx.serialization.json.Json
import java.io.File

/** Saves every project as a JSON file in the app's private storage (survives the app being killed). */
class ProjectStore(context: Context) {
    private val dir = File(context.filesDir, "projects").apply { mkdirs() }
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun list(): List<Project> =
        dir.listFiles { f -> f.name.endsWith(".json") }
            ?.mapNotNull { f -> runCatching { json.decodeFromString(Project.serializer(), f.readText()) }.getOrNull() }
            ?.sortedByDescending { it.updatedAt }
            ?: emptyList()

    fun load(id: String): Project? =
        runCatching { json.decodeFromString(Project.serializer(), File(dir, "$id.json").readText()) }.getOrNull()

    @Synchronized
    fun save(project: Project) {
        val tmp = File(dir, "${project.id}.json.tmp")
        tmp.outputStream().use { o ->
            o.write(json.encodeToString(Project.serializer(), project).toByteArray())
            o.fd.sync()  // really on disk before it replaces the last good save
        }
        val target = File(dir, "${project.id}.json")
        if (!tmp.renameTo(target)) {
            target.writeText(tmp.readText())
            tmp.delete()
        }
    }

    fun delete(id: String) {
        File(dir, "$id.json").delete()
        thumbFile(id).delete()
    }

    fun thumbFile(id: String): File = File(dir, "$id.jpg")

    fun saveThumb(id: String, bitmap: Bitmap) {
        runCatching {
            thumbFile(id).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        }
    }
}
