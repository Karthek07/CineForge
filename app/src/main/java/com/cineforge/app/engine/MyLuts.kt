package com.cineforge.app.engine

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cineforge.app.CrashLog
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * LUTs the owner adds on the phone (.cube files or whole .zip packs). They stay in the app's private storage and are
 * never part of the app or its source. The id is made from the colours, so the same LUT has the same id on every phone
 * and projects find it again. Files are named by id (filesDir/luts/<id>), which is also how backups carry them.
 */
object MyLuts {
    @Serializable
    data class Item(val id: String, val name: String, val pack: String)
    class Added(val count: Int, val packs: List<String>, val had: Int, val bad: Int, val last: Item?)

    private const val PREFIX = "my."
    private const val MAGIC = 0x414D4C31
    private lateinit var dir: File
    private val json = Json { ignoreUnknownKeys = true }

    /** What the Filters panel shows, in the order the packs were added. */
    var items by mutableStateOf<List<Item>>(emptyList())
        private set

    private val names = java.util.concurrent.ConcurrentHashMap<String, Item>()
    /** Ready LUTs; only the ones used lately stay in memory. */
    private val ready = object : LinkedHashMap<String, CubeLut>(32, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, CubeLut>) = size > 24 }

    fun init(ctx: Context) {
        dir = File(ctx.filesDir, "luts").apply { mkdirs() }
        synchronized(ready) { ready.clear() }; names.clear()
        items = runCatching { json.decodeFromString(ListSerializer(Item.serializer()), File(dir, "index.json").readText()) }.getOrDefault(emptyList()).filter { File(dir, it.id).isFile }
    }

    fun isMine(id: String) = id.startsWith(PREFIX)
    fun exists(id: String) = ::dir.isInitialized && File(dir, id).isFile

    private fun save(list: List<Item>) {
        val t = File(dir, "index.tmp"); t.writeText(json.encodeToString(ListSerializer(Item.serializer()), list)); t.renameTo(File(dir, "index.json"))
        items = list
    }

    /** Name and pack, also of a LUT that came with a restored project. */
    fun item(id: String): Item? = items.firstOrNull { it.id == id } ?: names[id] ?: runCatching {
        DataInputStream(File(dir, id).inputStream().buffered()).use { i -> require(i.readInt() == MAGIC); Item(id, i.readUTF(), i.readUTF()) }
    }.getOrNull()?.also { names[id] = it }

    fun cached(id: String): CubeLut? = synchronized(ready) { ready[id] }

    /** Reads the file; [keep] = it is being used for the picture (thumbnails aren't kept). */
    fun load(id: String, keep: Boolean): CubeLut? {
        cached(id)?.let { return it }
        if (!exists(id)) return null
        val l = runCatching {
            DataInputStream(File(dir, id).inputStream().buffered(1 shl 16)).use { i ->
                require(i.readInt() == MAGIC); i.readUTF(); i.readUTF()
                val n = i.readInt(); require(n in 2..65)
                val b = ByteArray(n * n * n * 6); i.readFully(b)
                val s = ByteBuffer.wrap(b).asShortBuffer()
                CubeLut(n, FloatArray(n * n * n * 3) { (s.get(it).toInt() and 0xFFFF) / 65535f })
            }
        }.onFailure { CrashLog.error("mylut", it) }.getOrNull() ?: return null
        if (keep) synchronized(ready) { ready[id] = l }
        return l
    }

    private fun store(f: LutPack.Found): Item {
        val n = f.lut.size
        val b = ByteBuffer.allocate(n * n * n * 6)
        for (v in f.lut.data) b.putShort((v.coerceIn(0f, 1f) * 65535f + 0.5f).toInt().toShort())
        val id = PREFIX + MessageDigest.getInstance("SHA-1").digest(b.array()).take(8).joinToString("") { "%02x".format(it) }
        val to = File(dir, id)
        if (!to.isFile) {
            val t = File(dir, "$id.tmp")
            DataOutputStream(t.outputStream().buffered(1 shl 16)).use { o -> o.writeInt(MAGIC); o.writeUTF(f.name); o.writeUTF(f.pack); o.writeInt(n); o.write(b.array()) }
            check(t.renameTo(to)) { "couldn't save" }
        }
        return Item(id, f.name, f.pack)
    }

    /** Adds .cube files and .zip packs. Slow: call it off the main thread. */
    fun add(ctx: Context, uris: List<Uri>, progress: (Int, Int) -> Unit): Added {
        val new = ArrayList<Item>(); var had = 0; var bad = 0; var last: Item? = null
        val list = LinkedHashSet(items)
        fun take(f: LutPack.Found) {
            val it = store(f); last = it
            if (it in list) had++ else { list += it; new += it }
        }
        val tmp = File(ctx.cacheDir, "lutpack").apply { deleteRecursively(); mkdirs() }
        try {
            uris.forEachIndexed { i, u ->
                runCatching {
                    val name = com.cineforge.app.model.MediaProbe.displayName(ctx, u)
                    val f = File(tmp, "in")
                    ctx.contentResolver.openInputStream(u)!!.use { s -> f.outputStream().use { s.copyTo(it) } }
                    val zip = f.inputStream().use { s -> s.read() == 'P'.code && s.read() == 'K'.code }
                    if (zip) bad += LutPack.read(f, name, tmp, progress, ::take)
                    else { progress(i + 1, uris.size); take(LutPack.Found("My LUTs", LutPack.nice(name), f.inputStream().use { CubeLut.parse(it) })) }
                }.onFailure { CrashLog.error("lut-import", it); bad++ }
            }
        } finally { tmp.deleteRecursively() }
        if (new.isNotEmpty()) {
            val order = list.map { it.pack }.distinct()
            save(order.flatMap { p -> list.filter { it.pack == p }.sortedWith { a, b -> LutPack.natural.compare(a.name, b.name) } })
        }
        return Added(new.size, new.map { it.pack }.distinct(), had, bad, last)
    }

    /** Takes a pack off the list. Files that a saved project or template still uses stay. */
    fun remove(ctx: Context, pack: String, inUse: String) {
        val gone = items.filter { it.pack == pack }; val left = items - gone.toSet()
        save(left)
        val texts = listOf(inUse) + File(ctx.filesDir, "projects").listFiles().orEmpty().filter { it.name.endsWith(".json") }.map { runCatching { it.readText() }.getOrDefault("") } +
            ctx.filesDir.walk().maxDepth(3).filter { it.name == "template.json" }.map { runCatching { it.readText() }.getOrDefault("") }
        for (g in gone) if (left.none { it.id == g.id } && texts.none { g.id in it }) File(dir, g.id).delete()
    }
}
