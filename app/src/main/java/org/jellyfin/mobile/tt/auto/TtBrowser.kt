package org.jellyfin.mobile.tt.auto

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import org.jellyfin.mobile.R

/**
 * Tuner-Tags: Listen-Ansicht über dem Bild (wie bei Fermata) – Senderliste, Senderlisten-Auswahl und Mediathek
 * (Filme, Serien, Musik). Wird in beiden Einstiegen genutzt: im geteilten Bildschirm per Touch, im Vollbild auf
 * der Zeichenfläche (Android Auto meldet dort Tipp-Positionen und Wischen, die hier weitergegeben werden).
 * Ohne Vorlagen gibt es keine Begrenzung der Tiefe (Serie → Staffel → Folge) oder der Länge der Listen.
 */
class TtBrowser(private val live: TtLiveController) {
    private companion object {
        private const val LONG_PRESS_MS = 400L
        private const val DRAG_SCALE = 1.12f
        const val FAV_ROW = "laufender Sender"
        const val M3U_TITLE = "TV-Listen (M3U)"
        const val MAX_TILE_DP = 190
        const val TILE_ICON_SCALE = 0.82f
        const val MANY_TILES = 8
        /** Übersicht immer in so vielen Reihen (auf jedem Autodisplay gleich, linksbündig). */
        const val GRID_ROWS = 3

        /** Stichworte im Kategorienamen -> Symbol (erste passende Zeile gewinnt). */
        private val CATEGORY_ICONS = listOf(
            listOf("weihnacht", "christmas", "xmas") to R.drawable.ic_tt_cat_park,
            listOf("sport", "fußball", "fussball", "darts", "poker") to R.drawable.ic_tt_cat_sports_soccer,
            listOf("crime", "krimi", "polizei") to R.drawable.ic_tt_cat_local_police,
            listOf("horror", "grusel", "mystery") to R.drawable.ic_tt_cat_skull,
            listOf("south park", "comedy", "sitcom", "lach") to R.drawable.ic_tt_cat_theater_comedy,
            listOf("sci-fi", "scifi", "science", "fantasy", "weltall") to R.drawable.ic_tt_cat_rocket_launch,
            listOf("kids", "kinder", "familie", "family") to R.drawable.ic_tt_cat_child_care,
            listOf("nachricht", "news") to R.drawable.ic_tt_cat_newspaper,
            listOf("doku", "wissen", "natur") to R.drawable.ic_tt_cat_public,
            listOf("western") to R.drawable.ic_tt_cat_landscape,
            listOf("action", "thriller") to R.drawable.ic_tt_cat_bolt,
            listOf("reality", "show") to R.drawable.ic_tt_cat_videocam,
            listOf("sinnlich", "romant", "liebe", "love") to R.drawable.ic_tt_cat_favorite,
            listOf("musik", "music") to R.drawable.ic_tt_cat_music_note,
            listOf("koch", "food", "essen", "küche") to R.drawable.ic_tt_cat_restaurant,
            listOf("tier", "animal", "pets") to R.drawable.ic_tt_cat_pets,
            listOf("quiz", "game", "spiel", "casino") to R.drawable.ic_tt_cat_casino,
            listOf("film", "movie", "kino") to R.drawable.ic_tt_cat_movie,
        )

        // Farbverläufe der TV-Listen (je Liste eine andere Farbe)
        val LIST_COLORS = listOf(
            Color.rgb(0x2D, 0xD4, 0xBF) to Color.rgb(0x04, 0x78, 0x57),
            Color.rgb(0xF9, 0x73, 0x16) to Color.rgb(0xC2, 0x41, 0x0C),
            Color.rgb(0xA8, 0x55, 0xF7) to Color.rgb(0x6D, 0x28, 0xD9),
            Color.rgb(0x38, 0xBD, 0xF8) to Color.rgb(0x1D, 0x4E, 0xD8),
            Color.rgb(0xF4, 0x3F, 0x5E) to Color.rgb(0xBE, 0x12, 0x3C),
            Color.rgb(0xFA, 0xCC, 0x15) to Color.rgb(0xCA, 0x8A, 0x04),
            Color.rgb(0x84, 0xCC, 0x16) to Color.rgb(0x3F, 0x62, 0x12),
            Color.rgb(0xEC, 0x48, 0x99) to Color.rgb(0x9D, 0x17, 0x4D),
        )
        const val ROW_DP = 84
        const val ROW_BIG_DP = 136
        const val TITLE_SP = 21f
        const val TITLE_BIG_SP = 30f
        const val SUB_SP = 16f
        const val SUB_BIG_SP = 19f
    }

    class Row(
        val title: String,
        val subtitle: String? = null,
        /** Untertitel beim Zeichnen berechnen (z. B. laufende Sendung aus nachgeladenem EPG). */
        val subtitleOf: (() -> String?)? = null,
        val image: () -> Bitmap? = { null },
        val browsable: Boolean = false,
        val hasImage: Boolean = true,
        /** Besonders große Zeile (Auswahl der Senderliste: wenige Einträge, gut zu treffen). */
        val big: Boolean = false,
        /** Doppelt so großes Bild (TV-Listen). */
        val bigImage: Boolean = false,
        /** Kennung der Kachel in der Übersicht (Reihenfolge, Ausblenden – [TtTileOrder]). */
        val key: String? = null,
        val onClick: () -> Unit,
    )

    private class Page(val title: String, val kind: Kind, val node: TtNode? = null) {
        var rows: List<Row>? = null
        var failed = false
        var selection = 0
    }

    private enum class Kind { HOME, CHANNELS, TAGS, LIBRARY, M3U, FAV }

    private val stack = ArrayList<Page>()

    /** Liste offen? */
    val isOpen: Boolean get() = stack.isNotEmpty()

    /** Zeigt gerade eine Mediathek mit Suche (Jellyfin, RTL+, Joyn, ARD, ZDF)? Netzkino/JustWatch TV nicht. */
    val inLibrary: Boolean get() = stack.lastOrNull()?.let { it.kind == Kind.LIBRARY && searchable(it.node) } == true

    /** Hinweis im Suchfeld: Jellyfin-Mediathek bzw. Name des Angebots. */
    val searchHint: String
        get() = (stack.lastOrNull()?.node as? TtNode.Vod)?.let { TtVod.source(it.source)?.name }?.let { "$it durchsuchen" }
            ?: "Filme, Serien, Musik suchen"

    private fun searchable(node: TtNode?): Boolean = node !is TtNode.Vod || TtVod.source(node.source)?.searchable == true

    /** Geöffnet/geschlossen/andere Seite (Knöpfe anpassen). */
    var onChanged: () -> Unit = {}

    /** Suche gewünscht (Tastatur des jeweiligen Einstiegs öffnen). */
    var onSearch: () -> Unit = {}

    // ---------- Inhalt ----------

    /** Übersicht nach dem Stoppen: Kacheln (Live TV, Mediathek, M3U, YouTube, Favoriten, zuletzt gesehen, kostenlose Angebote). */
    fun showHome() {
        stack.clear()
        push(Page("Übersicht", Kind.HOME))
        // Kacheln nach Kennung; Reihenfolge und Ausblenden legt der Nutzer fest (TtTileOrder), null = gerade nicht verfügbar
        // (ohne Jellyfin-Server kein Live TV und keine Mediathek, „Zuletzt gesehen“/Favoriten nur wenn vorhanden)
        val tiles: Map<String, Row?> = mapOf(
            TtTileOrder.M3U to Row(M3U_TITLE, image = { tileM3u() }, browsable = true, key = TtTileOrder.M3U) { showM3uLists() },
            TtTileOrder.TV to live.tv?.takeIf { live.serverOnline }?.let { Row("Live TV", image = { tileTv() }, browsable = true, key = TtTileOrder.TV) { showChannels() } },
            TtTileOrder.RECENT to live.recent().takeIf { it.isNotEmpty() }?.let { Row("Zuletzt gesehen", image = { tileRecent() }, browsable = true, key = TtTileOrder.RECENT) { showRecent() } },
            TtTileOrder.LIBRARY to live.tv?.takeIf { live.serverOnline }?.let { Row("Mediathek", image = { tileLibrary() }, browsable = true, key = TtTileOrder.LIBRARY) { showLibrary() } },
            // Prime Video: offizieller Web-Player von Amazon in der YouTube-Fläche (Anmeldung in den Einstellungen am Handy)
            TtTileOrder.PRIME to Row("Prime Video", image = { tilePrime() }, key = TtTileOrder.PRIME) {
                close()
                if (!live.youtube.prime) live.youtube.load(TtYouTube.PRIME_HOME)
                live.openYouTube()
            },
            // Disney+: offizieller Web-Player wie Prime Video (Anmeldung in den Einstellungen am Handy)
            TtTileOrder.DISNEY to webRow("Disney+", TtYouTube.WebSite.DISNEY, TtTileOrder.DISNEY) {
                live.logoTile(R.drawable.ic_tt_disney_logo, Color.rgb(0x11, 0x2D, 0x80))
            },
            TtTileOrder.RTL to Row(TtRtl.LIST_NAME, image = { tileRtl() }, browsable = true, key = TtTileOrder.RTL) { showProvider(TtRtl, TtRtlVod, "Sender des Abos mit laufender Sendung") },
            TtTileOrder.JOYN to Row(TtJoyn.LIST_NAME, image = { tileJoyn() }, browsable = true, key = TtTileOrder.JOYN) { showProvider(TtJoyn, TtJoynVod, "ProSieben, SAT.1, Kabel Eins, PLUS+-Sender und mehr") },
            TtTileOrder.ARD to Row("ARD Mediathek", image = { tileArd() }, browsable = true, key = TtTileOrder.ARD) { showProvider(TtArd, TtArdVod, "Das Erste, Dritte mit Regionalprogrammen, ONE, arte, 3sat …") },
            TtTileOrder.ZDF to Row("ZDF Mediathek", image = { tileZdf() }, browsable = true, key = TtTileOrder.ZDF) { showProvider(TtZdf, TtZdfVod, "ZDF, ZDFneo, ZDFinfo, 3sat, phoenix, KiKA, arte") },
            TtTileOrder.PLUTO to Row(TtPluto.LIST_NAME, image = { tilePluto() }, browsable = true, key = TtTileOrder.PLUTO) { showFast(TtPluto) },
            TtTileOrder.YOUTUBE to Row("YouTube", image = { tileYouTube() }, key = TtTileOrder.YOUTUBE) {
                close()
                if (live.youtube.site != null) live.youtube.load(TtYouTube.HOME)
                live.openYouTube()
            },
            TtTileOrder.SAMSUNG to Row(TtSamsung.LIST_NAME, image = { tileSamsung() }, browsable = true, key = TtTileOrder.SAMSUNG) { showFast(TtSamsung) },
            TtTileOrder.RAKUTEN to Row(TtRakuten.LIST_NAME, image = { tileRakuten() }, browsable = true, key = TtTileOrder.RAKUTEN) { showFast(TtRakuten) },
            TtTileOrder.NETZKINO to Row(TtNetzkino.name, image = { tileNetzkino() }, browsable = true, key = TtTileOrder.NETZKINO) { showLibrary(TtNode.Vod(TtNetzkino.id, "", TtNetzkino.name)) },
            TtTileOrder.JUSTWATCH to Row(TtJustWatch.name, image = { tileJustWatch() }, browsable = true, key = TtTileOrder.JUSTWATCH) { showLibrary(TtNode.Vod(TtJustWatch.id, "", TtJustWatch.name)) },
            TtTileOrder.FAVORITES to live.favorites().takeIf { it.isNotEmpty() }?.let { Row("Favoriten", image = { tileFav() }, browsable = true, key = TtTileOrder.FAVORITES) { showFavorites() } },
        )
        val hidden = TtTileOrder.hidden(live.appContext)
        stack.last().rows = TtTileOrder.order(live.appContext).filter { it !in hidden }.mapNotNull { tiles[it] }
        refresh(scroll = true)
    }

    fun showChannels() {
        // aus der Übersicht geöffnet: „zurück“ führt wieder dorthin
        if (stack.lastOrNull()?.kind != Kind.HOME) stack.clear()
        // läuft ein Sender aus einer TV-Liste (M3U, Pluto TV): dessen Liste zeigen, nicht die Jellyfin-Sender
        live.playingM3u?.let { (name, channels, current) ->
            showM3uChannels(name, channels)
            val page = stack.last()
            page.selection = channels.indexOfFirst { it.url == current.url }.coerceAtLeast(0) + ((page.rows?.size ?: 0) - channels.size).coerceAtLeast(0)
            refresh(scroll = true)
            return
        }
        push(Page(live.tv?.selectedList?.ifBlank { null } ?: "Alle Sender", Kind.CHANNELS))
        val page = stack.last()
        live.loadChannels { list ->
            page.rows = listOfNotNull(favoriteRow()) + list.map { c ->
                val now = TtLiveTv.nowText(c)
                val rest = TtLiveTv.remainingMinutes(c)?.let { min -> if (min < 60) "noch $min Min." else "noch ${min / 60}:${"%02d".format(min % 60)} Std." }
                Row(
                    title = if (c.id == live.currentChannelId && !live.mediaActive) "▶ ${TtLiveTv.label(c)}" else TtLiveTv.label(c),
                    subtitle = listOfNotNull(now, rest).joinToString(" · ").ifBlank { null },
                    image = { live.logos[c.id] },
                ) {
                    live.play(c)
                    close()
                }
            }
            page.selection = list.indexOfFirst { it.id == live.currentChannelId }.coerceAtLeast(0)
            live.loadLogos(list) { refresh() }
            refresh(scroll = true)
        }
    }

    private fun showTags() {
        push(Page("Senderliste wählen", Kind.TAGS))
        val page = stack.last()
        live.loadTags { list ->
            val selected = live.tv?.selectedList.orEmpty()
            page.rows = (listOf("") + list).map { tag ->
                Row(tag.ifBlank { "Alle Sender" }, if (tag.equals(selected, ignoreCase = true)) "ausgewählt" else null, hasImage = false, big = true) {
                    live.tv?.selectedList = tag
                    live.listChanged { showChannels() }
                }
            }
            refresh(scroll = true)
        }
    }

    /** Oberste Zeile der Senderlisten: laufenden Sender als Favorit merken bzw. entfernen. */
    private fun favoriteRow(): Row? {
        val fav = live.currentFav() ?: return null
        val isFav = live.isFavorite(fav)
        return Row(
            if (isFav) "★ ${fav.name} aus den Favoriten entfernen" else "☆ ${fav.name} als Favorit merken",
            FAV_ROW,
            image = { tileFav() },
        ) {
            live.toggleFavorite(fav)
            rebuildCurrent()
        }
    }

    /** Favoriten: Jellyfin- und M3U-Sender gemischt, in der gespeicherten Reihenfolge. */
    fun showFavorites() {
        if (stack.lastOrNull()?.kind != Kind.HOME) stack.clear()
        push(Page("Favoriten", Kind.FAV))
        fillFavs(stack.last(), live.favorites(), "Favoriten", withToggle = true)
    }

    private fun showRecent() {
        push(Page("Zuletzt gesehen", Kind.FAV))
        fillFavs(stack.last(), live.recent(), "Zuletzt gesehen", withToggle = false)
    }

    private fun fillFavs(page: Page, favs: List<TtFav>, groupName: String, withToggle: Boolean) {
        val m3u = favs.filter { it.isM3u }.map { it.asM3u() }
        live.loadM3uLogos(m3u) { refresh() }
        live.loadFavChannels(favs) { items ->
            val currentKey = live.currentFav()?.key
            page.rows = (if (withToggle) listOfNotNull(favoriteRow()) else emptyList()) + favs.map { f ->
                val item = f.channelId?.let { items[it] }
                Row(
                    title = if (f.key == currentKey) "▶ ${f.name}" else f.name,
                    subtitleOf = {
                        if (item != null) TtLiveTv.nowText(item) else if (f.isM3u) m3uSubtitle(f.asM3u()) ?: f.list else null
                    },
                    image = { if (f.isM3u) live.m3uLogos[f.url] else f.channelId?.let { live.logos[it] } },
                ) {
                    live.playFav(f, favs, groupName)
                    close()
                }
            }
            refresh(scroll = true)
        }
    }

    /** Aktuelle Seite neu aufbauen (nach Favoriten-Änderung). */
    private fun rebuildCurrent() {
        val page = stack.lastOrNull() ?: return
        when (page.kind) {
            Kind.CHANNELS -> { stack.removeAt(stack.size - 1); showChannels() }
            Kind.FAV -> { stack.removeAt(stack.size - 1); showFavorites() }
            Kind.M3U -> {
                page.rows = page.rows?.let { rows -> listOfNotNull(favoriteRow()) + rows.filter { it.subtitle != FAV_ROW } }
                refresh()
            }
            else -> refresh()
        }
    }

    // Kacheln der Übersicht (Farbverläufe passend zu den Diensten)
    private fun tileFav() = live.tile(R.drawable.ic_tt_star, Color.rgb(0xFA, 0xCC, 0x15), Color.rgb(0xCA, 0x8A, 0x04))
    private fun tileRecent() = live.tile(R.drawable.ic_tt_history, Color.rgb(0x60, 0xA5, 0xFA), Color.rgb(0x1D, 0x4E, 0xD8))
    private fun tileTv() = live.tile(R.drawable.ic_tt_tv, Color.rgb(0xFB, 0x92, 0x3C), Color.rgb(0xC2, 0x41, 0x0C))
    private fun tileLibrary() = live.tile(R.drawable.ic_tt_library, Color.rgb(0xAA, 0x5C, 0xC3), Color.rgb(0x00, 0xA4, 0xDC))
    /** Kachel für ein Streaming-Angebot im Web-Player (YouTube-Fläche). */
    private fun webRow(title: String, site: TtYouTube.WebSite, key: String, image: () -> Bitmap?) = Row(title, image = image, key = key) {
        close()
        if (live.youtube.site != site) live.youtube.load(site.home)
        live.openYouTube()
    }

    private fun tilePrime() = live.logoTile(R.drawable.ic_tt_prime_logo, Color.rgb(0x00, 0xA8, 0xE1))
    private fun tileYouTube() = live.tile(R.drawable.ic_tt_youtube, Color.rgb(0xFF, 0x33, 0x33), Color.rgb(0xB9, 0x1C, 0x1C))
    private fun tilePluto() = live.logoTile(R.drawable.ic_tt_pluto_logo, Color.rgb(0xFF, 0xF2, 0x00))
    // Original-Logos (Wikimedia Commons) auf Markenfarbe, wie Pluto TV
    private fun tileSamsung() = live.logoTile(R.drawable.ic_tt_samsung_logo, Color.WHITE)
    private fun tileRakuten() = live.logoTile(R.drawable.ic_tt_rakuten_logo, Color.rgb(0xBF, 0x00, 0x00))
    private fun tileArd() = live.logoTile(R.drawable.ic_tt_ard_logo, Color.rgb(0x00, 0x34, 0x80))
    private fun tileZdf() = live.logoTile(R.drawable.ic_tt_zdf_logo, Color.rgb(0xFA, 0x7D, 0x19))
    private fun tileJoyn() = live.logoTile(R.drawable.ic_tt_joyn_logo, Color.BLACK)
    private fun tileRtl() = live.logoTile(R.drawable.ic_tt_rtlplus_logo, Color.rgb(0x0A, 0x1F, 0x4D))
    private fun tileNetzkino() = live.logoTile(R.drawable.ic_tt_netzkino_logo, Color.rgb(0x69, 0xAB, 0xE7))
    private fun tileJustWatch() = live.logoTile(R.drawable.ic_tt_justwatch_logo, Color.rgb(0x0A, 0x1A, 0x2B))

    /** Eingebaute Liste (Pluto TV, Samsung TV Plus, Rakuten TV) direkt aus der Übersicht – gespeicherte Liste (Name wie am Handy) oder die eingebaute. */
    private fun showFast(source: TtFastSource) {
        showM3u(live.m3uLists().firstOrNull { source.isList(it.url) } ?: TtM3uList(source.listName, source.listUrl))
    }

    /** Sender mit Live-TV und Mediathek (RTL+, ARD, ZDF, Joyn): Auswahl Live-TV oder Mediathek. */
    private fun showProvider(fast: TtFastSource, vod: TtVodSource, liveText: String) {
        push(Page(fast.listName, Kind.M3U))
        stack.last().rows = listOf(
            Row("Live-TV", liveText, image = { live.tile(R.drawable.ic_tt_cat_live_tv, Color.rgb(0x03, 0x36, 0xEE), Color.rgb(0x02, 0x1F, 0x8A)) },
                browsable = true, big = true, bigImage = true) { showFast(fast) },
            Row("Mediathek", "Serien, Folgen, Filme und Dokus", image = { live.tile(R.drawable.ic_tt_library, Color.rgb(0x96, 0x24, 0xBB), Color.rgb(0x5B, 0x12, 0x73)) },
                browsable = true, big = true, bigImage = true) { showLibrary(TtNode.Vod(vod.id, "", vod.name)) },
        )
        refresh(scroll = true)
    }

    /** Symbol für eine Kategorie einer eingebauten Liste nach Stichworten im Namen (sonst Fernseher). */
    private fun categoryIcon(name: String): Int {
        val n = name.lowercase()
        return CATEGORY_ICONS.firstOrNull { (words, _) -> words.any { it in n } }?.second ?: R.drawable.ic_tt_cat_live_tv
    }

    private fun tileM3u() = live.tile(R.drawable.ic_tt_m3u, Color.rgb(0x2D, 0xD4, 0xBF), Color.rgb(0x04, 0x78, 0x57))

    /** „20:15–21:45  Titel · noch 37 Min.“ aus dem EPG (sobald geladen). */
    private fun m3uSubtitle(c: TtM3uChannel): String? {
        val (now, next) = live.m3uNowNext(c)
        val item = c.asItem(now)
        val rest = TtLiveTv.remainingMinutes(item)?.let { min -> if (min < 60) "noch $min Min." else "noch ${min / 60}:${"%02d".format(min % 60)} Std." }
        val current = TtLiveTv.nowText(item)?.let { if (rest != null) "$it · $rest" else it }
        return current ?: next?.let { "Ab ${TtLiveTv.time(it.asItem().startDate)}  ${it.title}" }
    }

    /** Aktuelle Seite neu zeichnen (z. B. EPG nachgeladen). */
    fun refreshCurrent() = refresh()

    /** Übersicht gerade offen: neu aufbauen (z. B. Server doch erreichbar -> Live TV und Mediathek dazu). */
    fun refreshHome() {
        if (stack.size == 1 && stack[0].kind == Kind.HOME) showHome()
    }

    /** Eigene M3U-Listen (am Handy unter Einstellungen → Android Auto angelegt). */
    private fun showM3uLists() {
        push(Page(M3U_TITLE, Kind.M3U))
        val lists = live.m3uLists()
        // jede Liste eigene Farbe, große Kachel – gut zu treffen
        stack.last().rows = lists.mapIndexed { i, l ->
            val (from, to) = LIST_COLORS[i % LIST_COLORS.size]
            Row(l.name, null, image = { live.tile(R.drawable.ic_tt_m3u, from, to) }, browsable = true, bigImage = true) { showM3u(l) }
        }
        if (lists.isEmpty()) stack.last().failed = false
        refresh(scroll = true)
    }

    /** Eine M3U-Liste laden; mit mehreren Gruppen (group-title) zuerst die Gruppen. */
    private fun showM3u(list: TtM3uList) {
        push(Page(list.name, Kind.M3U))
        val page = stack.last()
        live.loadM3u(list) { channels ->
            page.failed = channels == null
            val all = channels.orEmpty()
            val groups = all.mapNotNull { it.group }.distinct()
            // eingebaute Liste (Pluto TV, Samsung TV Plus, Rakuten TV)
            val pluto = TtFast.list(list.url) != null
            page.rows = if (groups.size > 1) {
                // eingebaute Liste: ganz oben alle Sender nach Nummer (Kanal +/− schaltet dann durch die ganze Liste)
                val allRow = if (pluto) {
                    listOf(Row("Alle Sender", "${all.size} Sender", image = { live.tile(R.drawable.ic_tt_cat_live_tv, Color.rgb(0x37, 0x41, 0x51), Color.rgb(0x11, 0x18, 0x27)) }, browsable = true) {
                        showM3uChannels("${list.name} · Alle Sender", all)
                    })
                } else {
                    emptyList()
                }
                allRow + groups.mapIndexed { i, g ->
                    val inGroup = all.filter { it.group == g }
                    // eingebaute Liste: jede Kategorie mit eigenem Symbol auf farbiger Kachel
                    val (from, to) = LIST_COLORS[i % LIST_COLORS.size]
                    val icon = categoryIcon(g)
                    Row(g, "${inGroup.size} Sender", image = { if (pluto) live.tile(icon, from, to) else null }, hasImage = pluto, browsable = true) { showM3uChannels("${list.name} · $g", inGroup) }
                } + all.filter { it.group == null }.let { rest ->
                    if (rest.isEmpty()) emptyList() else listOf(Row("Ohne Gruppe", "${rest.size} Sender", hasImage = false, browsable = true) { showM3uChannels(list.name, rest) })
                }
            } else {
                listOfNotNull(favoriteRow()) + m3uRows(list.name, all)
            }
            refresh(scroll = true)
        }
    }

    private fun showM3uChannels(title: String, channels: List<TtM3uChannel>) {
        push(Page(title, Kind.M3U))
        stack.last().rows = listOfNotNull(favoriteRow()) + m3uRows(title, channels)
        refresh(scroll = true)
    }

    private fun m3uRows(listName: String, channels: List<TtM3uChannel>): List<Row> {
        val withLogo = channels.any { it.logo != null }
        live.loadM3uLogos(channels) { refresh() }
        return channels.map { c ->
            val playing = live.playingM3u?.third?.url == c.url
            Row(if (playing) "▶ ${c.name}" else c.name, subtitleOf = { m3uSubtitle(c) }, image = { live.m3uLogos[c.url] }, hasImage = withLogo) {
                live.playDirect(c, channels, listName)
                close()
            }
        }
    }

    /** Mediathek an Stelle [node] öffnen (Startseite: neu beginnen). */
    fun showLibrary(node: TtNode = TtNode.Root) {
        val last = stack.lastOrNull()?.kind
        // aus der Übersicht bzw. der RTL+-Auswahl geöffnet: „zurück“ führt wieder dorthin
        val keep = last == Kind.HOME || (node is TtNode.Vod && last == Kind.M3U)
        if (!keep && (node === TtNode.Root || last != Kind.LIBRARY)) stack.clear()
        push(Page(node.title, Kind.LIBRARY, node))
        val page = stack.last()
        live.loadEntries(node) { entries ->
            page.failed = entries == null
            val list = entries.orEmpty()
            val playing = live.mediaItem?.id
            page.rows = list.map { e ->
                Row(
                    title = if (e.play != null && e.play.id == playing) "▶ ${e.title}" else e.title,
                    subtitle = e.subtitle,
                    image = { e.imageId?.let { id -> live.images[id] ?: null.also { live.requestImage(e) } } },
                    browsable = e.open != null,
                    hasImage = list.any { it.imageUrl != null },
                ) {
                    val open = e.open
                    if (open != null) showLibrary(open) else if (live.playEntry(e)) close()
                }
            }
            refresh(scroll = true)
        }
    }

    fun search(query: String) {
        if (query.isBlank()) return
        val q = query.trim()
        // in RTL+, Joyn, ARD, ZDF: deren eigene Suche; sonst die Jellyfin-Mediathek
        val vod = stack.lastOrNull()?.node as? TtNode.Vod
        if (vod != null) return showLibrary(TtNode.Vod(vod.source, TtVod.SEARCH + q, "„$q“"))
        showLibrary(TtNode.Search(q))
    }

    /** Eine Seite zurück; false = war schon die erste (dann geschlossen). */
    fun back(): Boolean {
        if (stack.size <= 1) {
            close()
            return false
        }
        saveSelection()
        stack.removeAt(stack.size - 1)
        render(scroll = true)
        onChanged()
        return true
    }

    fun close() {
        if (stack.isEmpty()) return
        stack.clear()
        render()
        onChanged()
    }

    private fun push(page: Page) {
        saveSelection()
        stack.add(page)
        render(scroll = true)
        onChanged()
    }

    private fun saveSelection() {
        val lv = listView ?: return
        stack.lastOrNull()?.selection = lv.firstVisiblePosition
    }

    private fun refresh(scroll: Boolean = false) = render(scroll)

    // ---------- Bedienung von außen (Vollbild: Android Auto meldet Tipp-Positionen und Wischen) ----------

    /** Antippen an Flächen-Koordinaten; true = Liste hat es angenommen. */
    fun tap(x: Float, y: Float): Boolean {
        val root = panel ?: return false
        if (!isOpen) return false
        val loc = IntArray(2)
        root.getLocationInWindow(loc)
        val lx = x - loc[0]
        val ly = y - loc[1]
        if (lx < 0 || ly < 0 || lx > root.width || ly > root.height) return false
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, lx, ly, 0)
        val up = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, lx, ly, 0)
        root.dispatchTouchEvent(down)
        root.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
        return true
    }

    /** Blättern um [dy] Pixel (+ = weiter nach unten). */
    fun scroll(dy: Int) {
        listView?.smoothScrollBy(dy, 150)
    }

    /** Eine Bildschirmseite blättern (+1 weiter, −1 zurück). */
    fun page(step: Int) {
        val lv = listView ?: return
        lv.smoothScrollBy(step * (lv.height * 4 / 5), 250)
    }

    // ---------- Ansicht ----------

    private var panel: LinearLayout? = null
    private var listView: ListView? = null
    private var titleView: TextView? = null
    private var backView: TextView? = null
    private var actionView: TextView? = null
    private var loadingView: View? = null
    private var emptyView: TextView? = null
    private var gridView: TileGrid? = null

    private val adapter = object : BaseAdapter() {
        private val rows: List<Row> get() = stack.lastOrNull()?.rows.orEmpty()
        override fun getCount() = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = (convertView as? LinearLayout) ?: newRow(parent.context)
            val r = rows[position]
            val image = row.getChildAt(0) as ImageView
            val texts = row.getChildAt(1) as LinearLayout
            val arrow = row.getChildAt(2) as TextView
            val bmp = r.image()
            image.setImageBitmap(bmp)
            image.visibility = if (r.hasImage) View.VISIBLE else View.GONE
            val c = parent.context
            (image.layoutParams as LinearLayout.LayoutParams).apply {
                val w = dp(c, if (r.bigImage) 144 else 104)
                val h = dp(c, if (r.bigImage) 144 else 72)
                if (width != w || height != h) {
                    width = w
                    height = h
                    image.layoutParams = this
                }
            }
            row.minimumHeight = dp(c, if (r.big) ROW_BIG_DP else ROW_DP)
            (texts.getChildAt(0) as TextView).apply {
                text = r.title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (r.big) TITLE_BIG_SP else TITLE_SP)
            }
            (texts.getChildAt(1) as TextView).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (r.big) SUB_BIG_SP else SUB_SP)
                val sub = r.subtitleOf?.invoke() ?: r.subtitle
                text = sub
                visibility = if (sub.isNullOrBlank()) View.GONE else View.VISIBLE
            }
            arrow.visibility = if (r.browsable) View.VISIBLE else View.GONE
            return row
        }
    }

    /** Ansicht in [parent] einhängen (bei neuer Zeichenfläche erneut aufrufen; Inhalt bleibt). */
    fun attach(parent: FrameLayout) {
        panel?.let { (it.parent as? ViewGroup)?.removeView(it) }
        val v = build(parent.context)
        parent.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        render(scroll = true)
    }

    // Läuft ein Bild, liegt die Liste halbtransparent darüber (etwa 50 % abgedunkelt, das Programm bleibt sichtbar).
    // Sonst deckend, damit Hinweise im Bild („Gestoppt …“, Fahrt, Fehler) nicht durchscheinen.
    private var seeThrough = false

    private fun background() = if (seeThrough) Color.argb(0x80, 0, 0, 0) else Color.rgb(0x0B, 0x12, 0x20)

    /** Vom Renderer: Bild sichtbar und kein Hinweis darüber? */
    fun setSeeThrough(on: Boolean) {
        if (on == seeThrough) return
        seeThrough = on
        panel?.setBackgroundColor(background())
    }

    /** Ränder (freier Bereich neben den Knöpfen von Android Auto). */
    fun setMargins(left: Int, top: Int, right: Int, bottom: Int) {
        val p = panel ?: return
        (p.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.setMargins(left, top, right, bottom)
            p.requestLayout()
        }
    }

    private fun render(scroll: Boolean = false) {
        val p = panel ?: return
        val page = stack.lastOrNull()
        p.visibility = if (page == null) View.GONE else View.VISIBLE
        if (page == null) return
        titleView?.text = page.title
        backView?.text = if (stack.size > 1) "‹" else "✕"
        actionView?.apply {
            when (page.kind) {
                Kind.CHANNELS -> { text = "Liste wechseln"; visibility = View.VISIBLE }
                Kind.LIBRARY -> visibility = if (!searchable(page.node)) View.GONE else { text = "Suchen"; View.VISIBLE }
                Kind.TAGS, Kind.HOME, Kind.M3U, Kind.FAV -> visibility = View.GONE
            }
        }
        val home = page.kind == Kind.HOME
        listView?.visibility = if (home) View.GONE else View.VISIBLE
        gridView?.let { g ->
            g.visibility = if (home) View.VISIBLE else View.GONE
            if (home) fillGrid(g, page.rows.orEmpty())
        }
        val loading = page.rows == null
        loadingView?.visibility = if (loading) View.VISIBLE else View.GONE
        val empty = !loading && !home && page.rows.isNullOrEmpty()
        emptyView?.apply {
            text = when {
                !page.failed -> "Hier ist nichts"
                page.kind == Kind.M3U -> "${page.title} gerade nicht erreichbar"
                page.node is TtNode.Vod -> "${TtVod.source((page.node as TtNode.Vod).source)?.name ?: "Angebot"} gerade nicht erreichbar"
                else -> "Keine Verbindung zum Jellyfin-Server"
            }
            visibility = if (empty) View.VISIBLE else View.GONE
        }
        adapter.notifyDataSetChanged()
        if (scroll) listView?.setSelection(page.selection)
    }

    /** Kacheln der Übersicht: großes Symbol, Text darunter – gut per Touch zu treffen. */
    private fun fillGrid(grid: TileGrid, rows: List<Row>) {
        val context = grid.context
        grid.removeAllViews()
        // viele Kacheln (kostenlose Angebote dazu): kleinere Schrift, damit alle auf eine Seite passen
        val many = rows.size > MANY_TILES
        grid.labelPx = dp(context, if (many) 44 else 56)
        for (r in rows) {
            val cell = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(context, 8), dp(context, 8), dp(context, 8), dp(context, 8))
                isClickable = true
                background = android.graphics.drawable.StateListDrawable().apply {
                    addState(
                        intArrayOf(android.R.attr.state_pressed),
                        GradientDrawable().apply { cornerRadius = dp(context, 20).toFloat(); setColor(Color.argb(0x40, 0xFF, 0xFF, 0xFF)) },
                    )
                }
                addView(
                    ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        // Bild einer Kachel defekt: Kachel ohne Bild zeigen, Übersicht nicht abbrechen
                        setImageBitmap(runCatching { r.image() }.getOrNull())
                        // Symbol etwas kleiner als die Zelle (Trefffläche bleibt die ganze Zelle)
                        scaleX = TILE_ICON_SCALE
                        scaleY = TILE_ICON_SCALE
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
                )
                addView(
                    text(context, if (many) 16f else 20f, Color.WHITE).apply {
                        text = r.title
                        gravity = Gravity.CENTER
                        // immer eine Zeile, zu lange Namen mit „…“ gekürzt – sonst schrumpft das Symbol und das Raster wirkt zerrupft
                        maxLines = 1
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                        setTypeface(typeface, Typeface.BOLD)
                        setPadding(0, dp(context, if (many) 3 else 6), 0, 0)
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )
                setOnClickListener { live.safe("Übersicht ${r.title}") { r.onClick() } }
                tag = r.key
            }
            grid.addView(cell)
        }
        // Halten + Ziehen ordnet die Kacheln neu (nur im Stand; im Vollbild meldet Android Auto nur Tipps, dort gibt es das nicht)
        grid.canReorder = { !live.moving && rows.all { it.key != null } }
        grid.onReordered = { keys ->
            TtTileOrder.moveVisible(live.appContext, keys)
            stack.lastOrNull()?.takeIf { it.kind == Kind.HOME }?.let { page ->
                page.rows = keys.mapNotNull { k -> page.rows?.firstOrNull { it.key == k } }
            }
        }
    }

    /**
     * Raster, das die Kacheln über die ganze Fläche verteilt: Spaltenzahl so gewählt, dass die Kacheln möglichst groß
     * werden (breiter Bildschirm 3 × 2, schmaler geteilter Bildschirm 2 × 3); unvollständige letzte Reihe linksbündig.
     */
    private class TileGrid(context: Context) : ViewGroup(context) {
        /** Umsortieren gerade erlaubt (im Stand, nur Übersicht)? */
        var canReorder: () -> Boolean = { false }

        /** Neue Reihenfolge (Kennungen der Kacheln) nach dem Loslassen. */
        var onReordered: (List<String>) -> Unit = {}

        private var downX = 0f
        private var downY = 0f
        private var dragged: View? = null
        private var pressed: View? = null
        private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        private val startDrag = Runnable {
            val v = pressed ?: return@Runnable
            if (!canReorder()) return@Runnable
            dragged = v
            parent?.requestDisallowInterceptTouchEvent(true)
            // Kacheln bekommen ein Abbrechen (kein Antippen nach dem Ziehen)
            val t = android.os.SystemClock.uptimeMillis()
            MotionEvent.obtain(t, t, MotionEvent.ACTION_CANCEL, downX, downY, 0).also { super.dispatchTouchEvent(it); it.recycle() }
            v.animate().scaleX(DRAG_SCALE).scaleY(DRAG_SCALE).alpha(0.85f).setDuration(120).start()
            v.translationZ = 24f
            v.background = GradientDrawable().apply {
                cornerRadius = 20f * resources.displayMetrics.density
                setColor(Color.argb(0x55, 0xF9, 0x73, 0x16))
                setStroke((2 * resources.displayMetrics.density).toInt(), Color.rgb(0xF9, 0x73, 0x16))
            }
        }

        private fun childAt(x: Float, y: Float, except: View? = null): View? =
            (0 until childCount).map(::getChildAt).firstOrNull { it !== except && x >= it.left && x < it.right && y >= it.top && y < it.bottom }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                    dragged = null
                    pressed = childAt(ev.x, ev.y)
                    removeCallbacks(startDrag)
                    if (pressed != null && canReorder()) postDelayed(startDrag, LONG_PRESS_MS)
                }
                MotionEvent.ACTION_MOVE -> {
                    val d = dragged
                    if (d == null) {
                        if (kotlin.math.hypot(ev.x - downX, ev.y - downY) > slop) removeCallbacks(startDrag)
                    } else {
                        moveDrag(d, ev.x, ev.y)
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(startDrag)
                    val d = dragged
                    if (d != null) {
                        drop(d)
                        return true
                    }
                }
            }
            return super.dispatchTouchEvent(ev)
        }

        private fun moveDrag(d: View, x: Float, y: Float) {
            // Kachel folgt dem Finger; über einer anderen Kachel nimmt sie deren Platz ein, die übrigen rücken nach
            val target = childAt(x, y, except = d)
            if (target != null) {
                val to = indexOfChild(target)
                // alte Plätze merken, damit die anderen Kacheln sichtbar nachrücken (statt zu springen)
                val before = (0 until childCount).map(::getChildAt).associateWith { it.left to it.top }
                removeViewInLayout(d)
                addViewInLayout(d, to, d.layoutParams ?: generateDefaultLayoutParams(), true)
                // Plätze sofort neu verteilen (layout() allein wird übersprungen, wenn sich die Größe nicht ändert)
                onLayout(true, left, top, right, bottom)
                for ((v, pos) in before) {
                    if (v === d) continue
                    val dx = (pos.first - v.left).toFloat()
                    val dy = (pos.second - v.top).toFloat()
                    if (dx != 0f || dy != 0f) {
                        v.translationX = dx
                        v.translationY = dy
                        v.animate().translationX(0f).translationY(0f).setDuration(150).start()
                    }
                }
            }
            d.translationX = x - (d.left + d.width / 2f)
            d.translationY = y - (d.top + d.height / 2f)
        }

        private fun drop(d: View) {
            dragged = null
            pressed = null
            d.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).alpha(1f).setDuration(150).start()
            d.translationZ = 0f
            d.background = android.graphics.drawable.StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_pressed),
                    GradientDrawable().apply { cornerRadius = 20f * resources.displayMetrics.density; setColor(Color.argb(0x40, 0xFF, 0xFF, 0xFF)) },
                )
            }
            val keys = (0 until childCount).mapNotNull { getChildAt(it).tag as? String }
            if (keys.size == childCount) onReordered(keys)
        }

        override fun generateDefaultLayoutParams(): LayoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

        var labelPx = 0
        /** Höchstgröße des Symbols – wenige Kacheln werden nicht riesig. */
        var maxImagePx = Int.MAX_VALUE
        private var cols = 1
        private var rows = 1
        private var cellH = 0

        /**
         * Immer [GRID_ROWS] Reihen (wie in der DHU), Spalten nach Anzahl der Kacheln.
         * Früher wurde die Aufteilung nach Fläche gewählt – auf breiten Autodisplays ergab das
         * zwei lange, gestauchte Reihen.
         */
        private fun choose() {
            val n = childCount.coerceAtLeast(1)
            rows = minOf(GRID_ROWS, n)
            cols = (n + rows - 1) / rows
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            setMeasuredDimension(w, h)
            val iw = w - paddingLeft - paddingRight
            val ih = h - paddingTop - paddingBottom
            choose()
            val cw = iw / cols
            cellH = minOf(ih / rows, maxImagePx + labelPx)
            for (i in 0 until childCount) {
                getChildAt(i).measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(cellH, MeasureSpec.EXACTLY))
            }
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val iw = width - paddingLeft - paddingRight
            val ih = height - paddingTop - paddingBottom
            val cw = iw / cols
            val ch = cellH
            // Raster senkrecht mittig, wenn die Kacheln kleiner als die Fläche sind
            val top = (ih - ch * rows) / 2
            for (i in 0 until childCount) {
                val row = i / cols
                val col = i % cols
                // auch eine unvollständige letzte Reihe beginnt links (wie die anderen Reihen)
                val x = paddingLeft + col * cw
                val y = paddingTop + top + row * ch
                getChildAt(i).layout(x, y, x + cw, y + ch)
            }
        }
    }

    private fun dp(context: Context, v: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    private fun text(context: Context, size: Float, color: Int) = TextView(context).apply {
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        // Schatten: Schrift bleibt auch über hellem Bild lesbar (Liste ist beim Abspielen halbtransparent)
        setShadowLayer(dp(context, 3).toFloat(), 0f, dp(context, 1).toFloat(), Color.argb(0xE6, 0, 0, 0))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun newRow(context: Context) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(context, ROW_DP)
        setPadding(dp(context, 14), dp(context, 8), dp(context, 14), dp(context, 8))
        addView(ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER },
            LinearLayout.LayoutParams(dp(context, 104), dp(context, 72)).apply { marginEnd = dp(context, 14) })
        addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(context, 18f, Color.WHITE).apply { setTypeface(typeface, Typeface.BOLD) })
                addView(text(context, 14f, Color.rgb(0xD1, 0xD5, 0xDB)))
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        addView(text(context, 32f, Color.rgb(0x9C, 0xA3, 0xAF)).apply { text = "›"; setPadding(dp(context, 8), 0, 0, 0) })
    }

    private fun build(context: Context): View {
        fun dp(v: Int) = dp(context, v)
        val title = text(context, 22f, Color.WHITE).apply { setTypeface(typeface, Typeface.BOLD) }
        val back = text(context, 32f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(2), dp(16), dp(2))
            setOnClickListener { live.safe("Liste zurück") { back() } }
        }
        val action = text(context, 19f, Color.WHITE).apply {
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.argb(0x99, 0xF9, 0x73, 0x16)) }
            setOnClickListener {
                live.safe("Liste Knopf") {
                    when (stack.lastOrNull()?.kind) {
                        Kind.CHANNELS -> showTags()
                        Kind.LIBRARY -> onSearch()
                        else -> Unit
                    }
                }
            }
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(12), dp(8))
            addView(back, LinearLayout.LayoutParams(dp(64), dp(56)))
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(action)
        }
        val list = ListView(context).apply {
            adapter = this@TtBrowser.adapter
            divider = GradientDrawable().apply { setColor(Color.argb(0x22, 0xFF, 0xFF, 0xFF)) }
            dividerHeight = dp(1)
            isVerticalScrollBarEnabled = true
            // lange Listen (alle Filme): Bildlaufleiste rechts zum Ziehen
            isFastScrollEnabled = true
            setOnItemClickListener { _, _, position, _ ->
                live.safe("Liste wählen") { stack.lastOrNull()?.rows?.getOrNull(position)?.onClick?.invoke() }
            }
        }
        val loading = ProgressBar(context).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.rgb(0xF9, 0x73, 0x16)) }
        val empty = text(context, 18f, Color.rgb(0xD1, 0xD5, 0xDB)).apply { gravity = Gravity.CENTER }
        val grid = TileGrid(context).apply {
            labelPx = dp(56)
            maxImagePx = dp(MAX_TILE_DP)
            setPadding(dp(12), dp(4), dp(12), dp(12))
            visibility = View.GONE
        }
        val body = FrameLayout(context).apply {
            addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(grid, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(loading, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
            addView(empty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        val p = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(background())
            addView(header)
            addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            isClickable = true
            visibility = View.GONE
        }
        panel = p
        listView = list
        titleView = title
        backView = back
        actionView = action
        loadingView = loading
        emptyView = empty
        gridView = grid
        return p
    }
}
