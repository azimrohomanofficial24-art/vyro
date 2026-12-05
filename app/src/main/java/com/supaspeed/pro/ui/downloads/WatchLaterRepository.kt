package com.supaspeed.pro.ui.downloads

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.supaspeed.pro.ui.components.VideoItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder

private val Context.watchLaterDataStore: DataStore<Preferences> by preferencesDataStore(name = "supaspeed_watch_later")

/**
 * Watch Later list persisted in DataStore (no Room dependency — the list is
 * small, user-owned, and only stores metadata the user explicitly saved).
 * Each entry is a URL-encoded, tab-separated record; nothing is seeded.
 */
class WatchLaterRepository(private val context: Context) {

    private val key = stringSetPreferencesKey("watch_later_items")

    val items: Flow<List<VideoItem>> = context.watchLaterDataStore.data
        // A corrupt / unreadable DataStore file must not crash the list:
        // fall back to an empty set. Only IO failures are swallowed.
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { prefs ->
            (prefs[key] ?: emptySet()).mapNotNull { decode(it) }.sortedBy { it.title }
        }

    suspend fun add(video: VideoItem) {
        context.watchLaterDataStore.edit { prefs ->
            val current = (prefs[key] ?: emptySet()).toMutableSet()
            current.removeAll { decode(it)?.id == video.id }
            current.add(encode(video))
            enforceCap(current)
            prefs[key] = current
        }
    }

    suspend fun remove(videoId: String) {
        context.watchLaterDataStore.edit { prefs ->
            prefs[key] = (prefs[key] ?: emptySet()).filterNot { decode(it)?.id == videoId }.toSet()
        }
    }

    suspend fun isSaved(videoId: String): Boolean =
        items.first().any { it.id == videoId }

    /** Adds the video if absent, removes it if present. Returns true if the video is saved afterwards. */
    suspend fun toggle(video: VideoItem): Boolean {
        // Atomic: the read, the add/remove decision and the write all
        // happen inside one edit{} block, so two concurrent toggles
        // cannot both read "absent" and both add (or both remove).
        var saved = false
        context.watchLaterDataStore.edit { prefs ->
            val current = (prefs[key] ?: emptySet()).toMutableSet()
            saved = current.none { decode(it)?.id == video.id }
            current.removeAll { decode(it)?.id == video.id }
            if (saved) {
                current.add(encode(video))
                enforceCap(current)
            }
            prefs[key] = current
        }
        return saved
    }

    suspend fun clear() {
        context.watchLaterDataStore.edit { it[key] = emptySet() }
    }

    /**
     * Drops the oldest entries (by saved-at timestamp) until the set fits
     * [MAX_WATCH_LATER_ITEMS]. Entries are stored as an unordered set with
     * no insertion order of their own, so the timestamp carried in each
     * record (see [encode]) is what defines "oldest". Entries written
     * before the timestamp field existed have savedAt 0, so they count
     * as the oldest and are dropped first on overflow.
     */
    private fun enforceCap(items: MutableSet<String>) {
        if (items.size <= MAX_WATCH_LATER_ITEMS) return
        val overflow = items.size - MAX_WATCH_LATER_ITEMS
        items.sortedBy { savedAtOf(it) }.take(overflow).forEach { items.remove(it) }
    }

    /** Epoch millis the entry was saved, or 0 for pre-timestamp entries. */
    private fun savedAtOf(raw: String): Long = runCatching {
        val parts = raw.split("\t").map { URLDecoder.decode(it, "UTF-8") }
        if (parts.size > 9) parts[9].toLong() else 0L
    }.getOrDefault(0L)

    private fun encode(v: VideoItem): String = listOf(
        v.id, v.title, v.channel, v.views, v.age, v.durationSec.toString(), v.thumbnailUrl, v.videoUrl, v.site,
        // 10th field: saved-at epoch millis, used only by enforceCap to
        // drop the oldest entries. decode() ignores it (parts.size >= 9),
        // so records written before this field still decode fine.
        System.currentTimeMillis().toString(),
    ).joinToString("\t") { URLEncoder.encode(it, "UTF-8") }

    private fun decode(raw: String): VideoItem? = runCatching {
        val parts = raw.split("\t").map { URLDecoder.decode(it, "UTF-8") }
        if (parts.size < 9) return@runCatching null
        VideoItem(
            id = parts[0], title = parts[1], channel = parts[2], views = parts[3], age = parts[4],
            durationSec = parts[5].toLong(), thumbnailUrl = parts[6], videoUrl = parts[7], site = parts[8],
        )
    }.getOrNull()

    companion object {
        /** Maximum Watch Later entries; the oldest are dropped on overflow. */
        const val MAX_WATCH_LATER_ITEMS = 200
    }
}
