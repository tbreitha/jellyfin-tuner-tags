package org.jellyfin.mobile.tt.auto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Tuner-Tags: Favoriten und zuletzt gesehene Sender – gemeinsam für Jellyfin-Sender und Sender aus eigenen
 * M3U-Listen. Liegt auf dem Handy (tt_auto), wird mit den Einstellungen gesichert.
 */
data class TtFav(
    /** Jellyfin-Sender-ID (bei Jellyfin-Sendern). */
    val channelId: UUID? = null,
    /** Adresse des Streams (bei M3U-Sendern). */
    val url: String? = null,
    val name: String,
    val logo: String? = null,
    /** Name der M3U-Liste (Anzeige). */
    val list: String? = null,
    /** EPG-Kennung (tvg-id) und Nummer des M3U-Senders. */
    val tvgId: String? = null,
    val number: Int = 0,
) {
    val key: String get() = channelId?.toString() ?: url.orEmpty()
    val isM3u: Boolean get() = channelId == null

    fun asM3u(): TtM3uChannel = TtM3uChannel(name = name, url = url.orEmpty(), logo = logo, group = null, number = number, tvgId = tvgId)

    fun toJson(): JSONObject = JSONObject().put("name", name).apply {
        channelId?.let { put("id", it.toString()) }
        url?.let { put("url", it) }
        logo?.let { put("logo", it) }
        list?.let { put("list", it) }
        tvgId?.let { put("tvg", it) }
        if (number != 0) put("nr", number)
    }

    companion object {
        fun fromJson(o: JSONObject): TtFav? {
            val id = o.optString("id").takeIf { it.isNotBlank() }?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            val url = o.optString("url").takeIf { it.isNotBlank() }
            if (id == null && url == null) return null
            return TtFav(
                id, url, o.optString("name"),
                o.optString("logo").takeIf { it.isNotBlank() },
                o.optString("list").takeIf { it.isNotBlank() },
                o.optString("tvg").takeIf { it.isNotBlank() },
                o.optInt("nr", 0),
            )
        }
    }
}

/** Jellyfin-Sender als Favorit/Verlaufseintrag. */
fun org.jellyfin.sdk.model.api.BaseItemDto.asFav(logo: String?): TtFav =
    TtFav(channelId = id, name = TtLiveTv.label(this), logo = logo)

/** M3U-Sender als Favorit/Verlaufseintrag. */
fun TtM3uChannel.asFav(list: String): TtFav = TtFav(url = url, name = name, logo = logo, list = list, tvgId = tvgId, number = number)

object TtFavorites {
    private const val PREFS = "tt_auto"
    private const val KEY_FAVORITES = "favorites"
    private const val KEY_RECENT = "recent"
    const val MAX_RECENT = 12

    fun favorites(context: Context): List<TtFav> = read(context, KEY_FAVORITES)
    fun recent(context: Context): List<TtFav> = read(context, KEY_RECENT)

    fun isFavorite(context: Context, fav: TtFav): Boolean = favorites(context).any { it.key == fav.key }

    /** Favorit an/aus; true = jetzt Favorit. */
    fun toggle(context: Context, fav: TtFav): Boolean {
        val list = favorites(context)
        val now = list.none { it.key == fav.key }
        write(context, KEY_FAVORITES, if (now) list + fav else list.filter { it.key != fav.key })
        return now
    }

    fun remove(context: Context, keys: Set<String>) {
        write(context, KEY_FAVORITES, favorites(context).filter { it.key !in keys })
    }

    fun move(context: Context, from: Int, to: Int) {
        val list = favorites(context).toMutableList()
        if (from !in list.indices || to !in list.indices) return
        list.add(to, list.removeAt(from))
        write(context, KEY_FAVORITES, list)
    }

    /** Gesehenen Sender vorne in „Zuletzt gesehen“ eintragen. */
    fun played(context: Context, fav: TtFav) {
        val list = listOf(fav) + recent(context).filter { it.key != fav.key }
        write(context, KEY_RECENT, list.take(MAX_RECENT))
    }

    private fun read(context: Context, key: String): List<TtFav> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null) ?: return emptyList()
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { TtFav.fromJson(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    private fun write(context: Context, key: String, list: List<TtFav>) {
        val a = JSONArray()
        list.forEach { a.put(it.toJson()) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(key, a.toString()).apply()
    }
}
