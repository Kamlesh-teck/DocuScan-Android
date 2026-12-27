package com.docuscan.pro

import android.content.Context
import org.json.JSONObject
import java.io.File

data class Doc(
    val id: String,
    val name: String,
    val date: Long,
    val fav: Boolean,
    val count: Int,
    val dir: File
)

// Each document is a folder: page_0.jpg, page_1.jpg ... and meta.json
class Library(ctx: Context) {
    private val root = File(ctx.filesDir, "library").apply { mkdirs() }

    fun list(): List<Doc> =
        (root.listFiles() ?: emptyArray())
            .mapNotNull { readDoc(it) }
            .sortedByDescending { it.date }

    private fun readDoc(dir: File): Doc? = try {
        val j = JSONObject(File(dir, "meta.json").readText())
        Doc(dir.name, j.getString("name"), j.getLong("date"), j.getBoolean("fav"), j.getInt("count"), dir)
    } catch (e: Exception) {
        null
    }

    fun pageFile(d: Doc, i: Int): File = File(d.dir, "page_$i.jpg")

    fun save(name: String, jpgs: List<ByteArray>): Doc {
        val now = System.currentTimeMillis()
        val dir = File(root, "$now-${(1000..9999).random()}").apply { mkdirs() }
        jpgs.forEachIndexed { i, b -> File(dir, "page_$i.jpg").writeBytes(b) }
        val d = Doc(dir.name, name, now, false, jpgs.size, dir)
        writeMeta(d)
        return d
    }

    fun writeMeta(d: Doc) {
        File(d.dir, "meta.json").writeText(
            JSONObject()
                .put("name", d.name)
                .put("date", d.date)
                .put("fav", d.fav)
                .put("count", d.count)
                .toString()
        )
    }

    fun delete(d: Doc) {
        d.dir.deleteRecursively()
    }
}
