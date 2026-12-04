package com.supaspeed.pro.ui.downloads

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.supaspeed.pro.ui.components.VideoItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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

    val items: Flow<List<VideoItem>> = context.watchLaterDataStore.data.map { prefs ->
        (prefs[key] ?: emptySet()).mapNotNull { decode(it) }.sortedBy { it.title }
    }

    suspend fun add(video: VideoItem) {
        context.watchLaterDataStore.edit { prefs ->
            val current = (prefs[key] ?: emptySet()).toMutableSet()
            current.removeAll { decode(it)?.id == video.id }
            current.add(encode(video))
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
        val currentlySaved = items.first().any { it.id == video.id }
        if (currentlySaved) remove(video.id) else add(video)
        return !currentlySaved
    }

    suspend fun clear() {
        context.watchLaterDataStore.edit { it[key] = emptySet() }
    }

    private fun encode(v: VideoItem): String = listOf(
        v.id, v.title, v.channel, v.views, v.age, v.durationSec.toString(), v.thumbnailUrl, v.videoUrl, v.site,
    ).joinToString("\t") { URLEncoder.encode(it, "UTF-8") }

    private fun decode(raw: String): VideoItem? = runCatching {
        val parts = raw.split("\t").map { URLDecoder.decode(it, "UTF-8") }
        if (parts.size < 9) return@runCatching null
        VideoItem(
            id = parts[0], title = parts[1], channel = parts[2], views = parts[3], age = parts[4],
            durationSec = parts[5].toLong(), thumbnailUrl = parts[6], videoUrl = parts[7], site = parts[8],
        )
    }.getOrNull()
}
