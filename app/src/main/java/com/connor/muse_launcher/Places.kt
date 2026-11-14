package com.connor.muse_launcher

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Muse Launcher's own named-places map: name -> Maps query. This is the
 * old Launcher backend's launcher-local places store (its JSON store's
 * "places" map) moved on-device, since there is no backend anymore.
 * Seeded with home/work/church; Muse edits it with the places_set and
 * places_delete commands.
 *
 * The caller may keep its own places store server-side
 * and the CALLER (Muse)
 * resolves against it first, sending the resolved address as the
 * destination; this map is the second resolver for bare names and the
 * only one that works offline. Resolution: case-insensitive exact match
 * on the name; everything else is not a place.
 */
class Places(private val file: File) {
    data class Place(val name: String, val query: String)

    /** The seed the old backend hardcoded as its fallback map. */
    companion object {
        const val FILE_NAME = "places.json"
        val SEED: List<Place> = listOf(
            Place("home", "1600 Amphitheatre Pkwy, Mountain View, CA 94043"),
            Place("work", "1 Infinite Loop, Cupertino, CA 95014"),
            Place("church", "350 5th Ave, New York, NY 10118"),
        )
        const val MAX_NAME_LEN = 64
        const val MAX_QUERY_LEN = 500
        fun key(name: String): String = name.trim().lowercase()
    }

    private val lock = Any()

    init {
        synchronized(lock) { load() }
    }

    /** All places, name-sorted case-insensitively (the old backend's
     *  list_places ordering). */
    fun list(): List<Place> = synchronized(lock) {
        load().sortedBy { key(it.name) }
    }

    /** Insert or overwrite (case-insensitive on the name; the first
     *  spelling seen is kept as the display name). Persists atomically. */
    fun set(name: String, query: String): Place = synchronized(lock) {
        val cleanName = validateName(name)
        val cleanQuery = validateQuery(query)
        val places = load().toMutableList()
        val existing = places.indexOfFirst { key(it.name) == key(cleanName) }
        val place = if (existing >= 0) Place(places[existing].name, cleanQuery) else Place(cleanName, cleanQuery)
        if (existing >= 0) places[existing] = place else places += place
        save(places)
        place
    }

    /** Remove a place (case-insensitive). True when it existed. */
    fun delete(name: String): Boolean = synchronized(lock) {
        val wanted = key(name)
        if (wanted.isBlank()) throw IllegalArgumentException("name is required")
        val places = load()
        val remaining = places.filterNot { key(it.name) == wanted }
        if (remaining.size == places.size) return false
        save(remaining)
        true
    }

    /** Case-insensitive exact match; null when the name is not a saved
     *  place (the caller then passes the text to Maps as-is). */
    fun resolve(destination: String): String? = synchronized(lock) {
        val wanted = key(destination)
        load().firstOrNull { key(it.name) == wanted }?.query
    }

    private fun validateName(name: String): String {
        val n = name.trim()
        if (n.isEmpty()) throw IllegalArgumentException("name is required")
        if (n.length > MAX_NAME_LEN) throw IllegalArgumentException("name must be at most $MAX_NAME_LEN characters")
        return n
    }

    private fun validateQuery(query: String): String {
        val q = query.trim()
        if (q.isEmpty()) throw IllegalArgumentException("query is required")
        if (q.length > MAX_QUERY_LEN) throw IllegalArgumentException("query must be at most $MAX_QUERY_LEN characters")
        return q
    }

    /** Raw stored form; a fresh store is seeded with home/work/church. */
    private fun load(): List<Place> {
        if (!file.exists()) {
            save(SEED)
            return SEED.toList()
        }
        return try {
            val o = JSONObject(file.readText())
            val arr = o.optJSONArray("places") ?: JSONArray()
            (0 until arr.length()).mapNotNull { i ->
                val p = arr.optJSONObject(i) ?: return@mapNotNull null
                val name = p.optString("name", "")
                val query = p.optString("query", "")
                if (name.isBlank() || query.isBlank()) null else Place(name, query)
            }
        } catch (e: Exception) {
            // An unreadable store must never wedge the launcher: fall back
            // to the seed and let the next set/delete rewrite the file.
            SEED.toList()
        }
    }

    private fun save(places: List<Place>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        val arr = JSONArray()
        for (p in places) arr.put(JSONObject().put("name", p.name).put("query", p.query))
        tmp.writeText(JSONObject().put("places", arr).toString())
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText())
            tmp.delete()
        }
    }
}

/** Process-wide handle to the store (one file per app install). */
object PlacesStore {
    @Volatile private var instance: Places? = null

    fun get(context: android.content.Context): Places =
        instance ?: Places(java.io.File(context.applicationContext.filesDir, Places.FILE_NAME))
            .also { instance = it }
}
