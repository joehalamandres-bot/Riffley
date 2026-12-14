package com.riffley.app.data

import android.content.Context
import java.io.File

/** A saved song idea. Its audio and settings live under songs/[id]. */
data class Idea(val id: String, val name: String, val updatedMillis: Long)

/**
 * The list of ideas and which one is open. Every change to an idea is saved
 * as it happens (SongStore, HumStore); this only keeps names and order.
 * The idea made before ideas existed keeps the id "current".
 */
class IdeaStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("ideas", Context.MODE_PRIVATE)

    private fun ids(): List<String> =
        prefs.getString("ids", null)?.split(',')?.filter { it.isNotEmpty() } ?: listOf(FIRST_ID)

    private fun saveIds(ids: List<String>) = prefs.edit().putString("ids", ids.joinToString(",")).apply()

    fun list(): List<Idea> = ids().mapIndexed { i, id ->
        Idea(id, prefs.getString("name_$id", null) ?: defaultName(i), prefs.getLong("updated_$id", 0L))
    }.sortedByDescending { it.updatedMillis }

    fun currentId(): String = prefs.getString("current", null)?.takeIf { it in ids() } ?: ids().first()

    fun setCurrent(id: String) = prefs.edit().putString("current", id).apply()

    fun get(id: String): Idea? = list().firstOrNull { it.id == id }

    /** A new, empty idea named "Idea N". Not opened. */
    fun create(nowMillis: Long): Idea {
        val ids = ids()
        val id = "idea$nowMillis"
        val name = nextName(list().map { it.name })
        saveIds(ids + id)
        prefs.edit().putString("name_$id", name).putLong("updated_$id", nowMillis).apply()
        return Idea(id, name, nowMillis)
    }

    fun rename(id: String, name: String) {
        val clean = name.trim().take(MAX_NAME)
        if (clean.isNotEmpty()) prefs.edit().putString("name_$id", clean).apply()
    }

    /** Marks an idea as just changed, so the list shows it first. */
    fun touch(id: String, nowMillis: Long) = prefs.edit().putLong("updated_$id", nowMillis).apply()

    /** Deletes an idea's files and settings for good. */
    fun delete(id: String) {
        saveIds(ids() - id)
        prefs.edit().remove("name_$id").remove("updated_$id").apply()
        File(context.filesDir, "songs/$id").deleteRecursively()
        context.deleteSharedPreferences("song_$id")
        for (part in 0 until MAX_PARTS) context.deleteSharedPreferences(HumStore.prefsName(id, part))
    }

    companion object {
        const val FIRST_ID = "current"
        const val MAX_NAME = 40

        private fun defaultName(index: Int) = "Idea ${index + 1}"

        /** "Idea N" with N one more than the highest in use. */
        fun nextName(names: List<String>): String {
            val used = names.mapNotNull { Regex("^Idea (\\d+)$").find(it)?.groupValues?.get(1)?.toIntOrNull() }
            return "Idea ${(used.maxOrNull() ?: 0) + 1}"
        }
    }
}
