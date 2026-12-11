package org.jellyfin.mobile.tt.auto

import android.content.Context

/**
 * Tuner-Tags: Reihenfolge und Sichtbarkeit der Kacheln in der Übersicht im Auto. Gespeichert in tt_auto;
 * im Auto per Halten + Ziehen (geteilter Bildschirm) und am Handy in den Einstellungen änderbar.
 * Kacheln, die nur manchmal da sind (Live TV/Mediathek ohne Server, Zuletzt gesehen, Favoriten), behalten ihren Platz.
 */
object TtTileOrder {
    class Tile(val key: String, val label: String)

    val DEFAULT = listOf(
        Tile(M3U, "TV-Listen (M3U)"),
        Tile(TV, "Live TV"),
        Tile(RECENT, "Zuletzt gesehen"),
        Tile(LIBRARY, "Mediathek (Jellyfin)"),
        Tile(PRIME, "Prime Video"),
        Tile(NETFLIX, "Netflix (Test)"),
        Tile(DISNEY, "Disney+ (Test)"),
        Tile(RTL, "RTL+"),
        Tile(JOYN, "Joyn"),
        Tile(ARD, "ARD Mediathek"),
        Tile(ZDF, "ZDF Mediathek"),
        Tile(PLUTO, "Pluto TV"),
        Tile(YOUTUBE, "YouTube"),
        Tile(SAMSUNG, "Samsung TV Plus"),
        Tile(RAKUTEN, "Rakuten TV"),
        Tile(NETZKINO, "Netzkino"),
        Tile(JUSTWATCH, "JustWatch TV"),
        Tile(FAVORITES, "Favoriten"),
    )

    private val defaultKeys = DEFAULT.map { it.key }

    fun label(key: String) = DEFAULT.firstOrNull { it.key == key }?.label ?: key

    private fun prefs(context: Context) = context.getSharedPreferences("tt_auto", Context.MODE_PRIVATE)

    /** Vollständige Reihenfolge aller Kacheln; neue (in späteren Versionen) an ihrem Standardplatz einsortiert. */
    fun order(context: Context): List<String> {
        val stored = prefs(context).getString(KEY_ORDER, null)?.split(",")?.filter { it in defaultKeys }?.distinct()
            ?: return defaultKeys
        val result = stored.toMutableList()
        defaultKeys.forEachIndexed { i, key ->
            if (key !in result) {
                val before = defaultKeys.take(i).lastOrNull { it in result }
                result.add(if (before == null) 0 else result.indexOf(before) + 1, key)
            }
        }
        return result
    }

    fun hidden(context: Context): Set<String> = prefs(context).getStringSet(KEY_HIDDEN, emptySet()).orEmpty()

    fun save(context: Context, order: List<String>, hidden: Set<String>) {
        prefs(context).edit().putString(KEY_ORDER, order.joinToString(",")).putStringSet(KEY_HIDDEN, hidden).apply()
    }

    fun reset(context: Context) {
        prefs(context).edit().remove(KEY_ORDER).remove(KEY_HIDDEN).apply()
    }

    /**
     * Im Auto neu angeordnet: [visible] sind die gerade gezeigten Kacheln in neuer Folge. Ausgeblendete oder gerade
     * fehlende Kacheln bleiben an ihrem Platz, nur die Plätze der sichtbaren werden neu belegt.
     */
    fun moveVisible(context: Context, visible: List<String>) {
        val full = order(context).toMutableList()
        val slots = full.indices.filter { full[it] in visible }
        if (slots.size != visible.size) return
        slots.forEachIndexed { j, index -> full[index] = visible[j] }
        save(context, full, hidden(context))
    }

    const val M3U = "m3u"
    const val TV = "tv"
    const val RECENT = "recent"
    const val LIBRARY = "library"
    const val PRIME = "prime"
    const val NETFLIX = "netflix"
    const val DISNEY = "disney"
    const val RTL = "rtl"
    const val JOYN = "joyn"
    const val ARD = "ard"
    const val ZDF = "zdf"
    const val PLUTO = "pluto"
    const val YOUTUBE = "youtube"
    const val SAMSUNG = "samsung"
    const val RAKUTEN = "rakuten"
    const val NETZKINO = "netzkino"
    const val JUSTWATCH = "justwatch"
    const val FAVORITES = "favorites"

    private const val KEY_ORDER = "tile_order"
    private const val KEY_HIDDEN = "tile_hidden"
}
