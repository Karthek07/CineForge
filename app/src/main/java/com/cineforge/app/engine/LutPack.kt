package com.cineforge.app.engine

import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipFile

/** Reads LUT packs as they are sold and shared: a .zip with folders of .cube files (other files are skipped). */
object LutPack {
    class Found(val pack: String, val name: String, val lut: CubeLut)

    /** Folders that only say what kind of file is inside; the pack's name is the folder above. */
    private val plain = Regex("(?i)(for .*|\\.?(3d )?cubes?( files?| luts?)?|(3d )?luts?|files?|\\d+|__macosx)")
    private const val MAX_FILE = 24L shl 20

    /** "ON1_All_LUTs/ON1 Moody LUTs/For Other Programs/Cube Files/Moody1.cube" → "ON1 Moody". */
    fun packOf(path: String, zipName: String): String {
        val dirs = path.split('/', '\\').dropLast(1)
        val best = dirs.lastOrNull { it.isNotBlank() && !plain.matches(it.trim().replace('_', ' ')) } ?: zipName.substringBeforeLast('.')
        val s = best.replace('_', ' ').replace(Regex("\\s+"), " ").trim()
        return s.replace(Regex("(?i)\\s+(3d )?luts?( pack| collection)?$"), "").ifBlank { s }.ifBlank { "My LUTs" }
    }

    /** "Cinematic-10.cube" → "Cinematic 10", "BW1.cube" → "BW 1", "Green_Blues.cube" → "Green Blues". */
    fun nice(file: String): String {
        var s = file.substringAfterLast('/').substringAfterLast('\\')
        if (s.endsWith(".cube", true)) s = s.dropLast(5)
        s = s.replace('_', ' ').replace(Regex("(?<=\\w)-(?=\\w)"), " ").replace(Regex("\\s+"), " ").trim()
        return Regex("^([A-Za-z]{2,})(\\d+)$").matchEntire(s)?.let { "${it.groupValues[1]} ${it.groupValues[2]}" } ?: s.ifBlank { "LUT" }
    }

    /** 2 before 10. */
    val natural: Comparator<String> = Comparator { a, b ->
        val r = Regex("\\d+|\\D+"); val x = r.findAll(a.lowercase()).map { it.value }.toList(); val y = r.findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(x.size, y.size)) {
            val p = x[i].toLongOrNull(); val q = y[i].toLongOrNull()
            val c = if (p != null && q != null) p.compareTo(q) else x[i].compareTo(y[i])
            if (c != 0) return@Comparator c
        }
        x.size.compareTo(y.size)
    }

    /** Every .cube of [zip], one at a time to [each] (a pack can be large). Zips inside it are opened too. Returns how many couldn't be read. */
    fun read(zip: File, zipName: String, tmp: File, progress: (Int, Int) -> Unit, each: (Found) -> Unit, depth: Int = 0): Int {
        var bad = 0
        ZipFile(zip).use { z ->
            fun skip(n: String) = n.startsWith("__MACOSX") || n.substringAfterLast('/').startsWith("._")
            val all = z.entries().asSequence().filter { !it.isDirectory && !skip(it.name) }.toList()
            val cubes = all.filter { it.name.endsWith(".cube", true) }
            cubes.forEachIndexed { i, e ->
                progress(i + 1, cubes.size)
                runCatching {
                    require(e.size <= MAX_FILE) { "too large" }
                    each(Found(packOf(e.name, zipName), nice(e.name), z.getInputStream(e).use { CubeLut.parse(ByteArrayInputStream(it.readBytes())) }))
                }.onFailure { bad++ }
            }
            if (depth < 2) for (e in all.filter { it.name.endsWith(".zip", true) }) {
                val f = File(tmp, "inner$depth.zip")
                runCatching { z.getInputStream(e).use { i -> f.outputStream().use { i.copyTo(it) } }; bad += read(f, e.name.substringAfterLast('/'), tmp, progress, each, depth + 1) }.onFailure { bad++ }
                f.delete()
            }
        }
        return bad
    }
}
