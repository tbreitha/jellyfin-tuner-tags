package org.jellyfin.mobile.tt.auto

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Tuner-Tags: RTL+-Mediathek (Serien, Folgen, Filme) mit dem eigenen Abo – wie die Webseite aufgebaut:
 * Startseite und Rubriken (Menü der Webseite) → Reihen → Sendung → Blöcke (Staffeln, „Neue Folgen“ …) → Folgen.
 * Folgen/Filme spielen wie die RTL+-Sender (DASH + Widevine L3, bis 720p) über [TtRtl.stream].
 *
 * Schlüssel in [TtNode.Vod.key]: "" = Start, „page:<pfad>“ = Seite (z. B. page:program/7968),
 * „block:<pfad>|<blockId>“ = alle Einträge einer Reihe.
 */
object TtRtlVod : TtVodSource {
    override val id = "rtlplus"
    override val name = "RTL+ Mediathek"

    private const val MAX_BLOCK_PAGES = 3
    private const val MAX_ITEM_CALLS = 10
    private const val ITEMS_PER_CALL = 5

    /** Rubriken der Webseite (Stand Dezember 2026), falls das Menü nicht auswertbar ist. */
    private val FALLBACK = listOf(
        "Action" to "150", "Anime" to "165", "Komödie" to "24", "Romantik" to "104", "Reality" to "1", "Krimi & Thriller" to "144",
        "Familie" to "197", "News" to "224", "Dokus & Reportagen" to "221", "True Crime" to "33", "Sport" to "6",
    )

    /** Film/Folge -> clip_… */
    private val clips = ConcurrentHashMap<UUID, String>()

    override fun owns(item: UUID) = clips.containsKey(item)

    override val searchable = true

    /** Suche der Webseite (Reihe „Video & TV“; Podcasts und Hörbücher bleiben draußen). */
    override suspend fun search(query: String): List<TtEntry> {
        val blocks = TtRtl.layout("frontspace/search", query = query).optJSONArray("blocks") ?: return emptyList()
        val result = ArrayList<TtEntry>()
        val seen = HashSet<String>()
        for (i in 0 until blocks.length()) {
            val content = blocks.optJSONObject(i)?.optJSONObject("content") ?: continue
            val title = content.optJSONObject("title")?.optString("long").orEmpty()
            if (title.contains("Podcast", ignoreCase = true) || title.contains("Hörb", ignoreCase = true)) continue
            entries(content.optJSONArray("items") ?: continue).forEach { e -> if (seen.add(e.first)) result += e.second }
        }
        return result
    }

    override suspend fun stream(item: UUID): TtVodStream? = clips[item]?.let { TtRtl.stream("video", it) }

    override suspend fun entries(key: String): List<TtEntry> = when {
        key.isEmpty() -> root()
        key.startsWith("page:") -> page(key.removePrefix("page:"))
        key.startsWith("block:") -> key.removePrefix("block:").split('|', limit = 2).let { block(it[0], it.getOrElse(1) { "" }) }
        else -> emptyList()
    }

    /** Startseite + Rubriken aus dem Menü der Webseite (Action, Komödie, Krimi …, Sport). */
    private suspend fun root(): List<TtEntry> {
        val start = TtEntry("Startseite", "Neu, Top 10, Empfehlungen", open = TtNode.Vod(id, "page:alias/home", "Startseite"))
        val folders = LinkedHashMap<String, TtEntry>()
        val nav = runCatching { TtRtl.navigation() }.onFailure { timber.log.Timber.w(it, "RTL+ Menü") }.getOrNull()
        nav?.let { nav ->
            walk(nav) { o ->
                val label = o.optString("label").takeIf { it.isNotBlank() && it != "null" } ?: return@walk
                val vl = o.optJSONObject("target")?.optJSONObject("value_layout") ?: o.optJSONObject("action")?.optJSONObject("target")?.optJSONObject("value_layout") ?: return@walk
                if (vl.optString("type") != "folder") return@walk
                val path = "folder/${vl.optString("id")}"
                folders.putIfAbsent(path, TtEntry(label, open = TtNode.Vod(id, "page:$path", label)))
            }
        }
        if (folders.isEmpty()) {
            // Menü nicht auswertbar (z. B. anders aufgebaut mit Profil): bekannte Rubriken der Webseite
            timber.log.Timber.w("RTL+ Menü ohne Rubriken: %s", nav?.toString()?.take(800))
            FALLBACK.forEach { (title, folder) -> folders["folder/$folder"] = TtEntry(title, open = TtNode.Vod(id, "page:folder/$folder", title)) }
        }
        return listOf(start) + folders.values
    }

    /** Alle Objekte im Menü durchgehen. */
    private fun walk(o: Any?, visit: (JSONObject) -> Unit) {
        when (o) {
            is JSONObject -> {
                visit(o)
                o.keys().forEach { walk(o.opt(it), visit) }
            }
            is JSONArray -> for (i in 0 until o.length()) walk(o.opt(i), visit)
        }
    }

    /** Seite: Reihen mit Titel als Ordner, Einträge ohne Reihentitel (z. B. „Abspielen“ eines Films) direkt. */
    private suspend fun page(path: String): List<TtEntry> {
        val result = ArrayList<TtEntry>()
        val seen = HashSet<String>()
        var blockPage = 1
        repeat(MAX_BLOCK_PAGES) {
            val layout = TtRtl.layout(path, blockPage)
            // Titel der Seite (Film/Sendung) – für den Abspiel-Eintrag oben, der selbst keinen Titel hat
            val pageTitle = layout.optJSONObject("entity")?.optJSONObject("metadata")?.optString("title")?.takeIf { it.isNotBlank() && it != "null" }
            val blocks = layout.optJSONArray("blocks") ?: JSONArray()
            for (i in 0 until blocks.length()) {
                val b = blocks.optJSONObject(i) ?: continue
                val content = b.optJSONObject("content") ?: continue
                val items = content.optJSONArray("items") ?: continue
                if (items.length() == 0) continue
                val title = content.optJSONObject("title")?.optString("long")?.takeIf { it.isNotBlank() && it != "null" }
                val blockId = b.optString("id")
                val total = content.optJSONObject("pagination")?.optInt("totalItems", items.length()) ?: items.length()
                if (title != null && blockId.isNotBlank()) {
                    if (seen.add("block:$blockId")) {
                        result += TtEntry(title, if (total == 1) "1 Eintrag" else "$total Einträge", open = TtNode.Vod(id, "block:$path|$blockId", title))
                    }
                } else {
                    entries(items, pageTitle).forEach { e -> if (seen.add(e.first)) result += e.second }
                }
            }
            val next = layout.optJSONObject("pagination")?.optInt("nextPage", 0) ?: 0
            if (next <= blockPage) return result
            blockPage = next
        }
        return result
    }

    /** Alle Einträge einer Reihe (seitenweise nachgeladen). */
    private suspend fun block(path: String, blockId: String): List<TtEntry> {
        val result = ArrayList<TtEntry>()
        val seen = HashSet<String>()
        var page = 1
        repeat(MAX_ITEM_CALLS) {
            val json = TtRtl.block(path, blockId, page, ITEMS_PER_CALL)
            val content = json.optJSONObject("content") ?: return finish(result)
            entries(content.optJSONArray("items") ?: JSONArray()).forEach { e -> if (seen.add(e.first)) result += e.second }
            val next = content.optJSONObject("pagination")?.optInt("nextPage", 0) ?: 0
            if (next <= page) return finish(result)
            page = next
        }
        return finish(result)
    }

    /** Folgen einer Liste spielen nacheinander (Warteschlange = alle Folgen/Filme der Liste). */
    private fun finish(entries: List<TtEntry>): List<TtEntry> {
        val queue = entries.mapNotNull { it.play }
        if (queue.size < 2) return entries
        return entries.map { e -> if (e.play != null) TtEntry(e.title, e.subtitle, e.imageId, e.imageUrl, play = e.play, queue = queue) else e }
    }

    /** Einträge (Schlüssel zum Entdoppeln, Eintrag) aus den Elementen einer Reihe. */
    private fun entries(items: JSONArray, fallbackTitle: String? = null): List<Pair<String, TtEntry>> {
        val list = (0 until items.length()).mapNotNull { i -> items.optJSONObject(i)?.optJSONObject("itemContent")?.let { entry(it, fallbackTitle) } }
        return finish(list.map { it.second }).let { done -> list.mapIndexed { i, p -> p.first to done[i] } }
    }

    private fun entry(c: JSONObject, fallbackTitle: String? = null): Pair<String, TtEntry>? {
        val target = layoutTarget(c.optJSONObject("action")?.optJSONObject("target")) ?: return null
        val type = target.optString("type")
        val targetId = target.optString("id").takeIf { it.isNotBlank() } ?: return null
        val image = c.optJSONObject("image")?.optString("id")?.takeIf { it.isNotBlank() && it != "null" }?.let { TtRtl.imageUrl(it) }
        fun text(k: String) = c.optString(k).takeIf { it.isNotBlank() && it != "null" }
        return when (type) {
            "video" -> {
                // Folge: „Staffel 5 • Folge 78 • Truck Stop“ (highlight); Film: Titel
                val title = text("highlight")?.takeIf { it.contains("Folge") } ?: text("title") ?: text("extraTitle")
                    ?: fallbackTitle?.let { "▶ $it" } ?: return null
                val itemId = TtVod.uuid("rtlplus:$targetId")
                clips[itemId] = targetId
                val sub = listOfNotNull(text("title")?.takeIf { it != title }, text("extraTitle")?.takeIf { it != title }, text("extraDetails"), text("details")?.let { "noch $it" })
                    .joinToString(" · ").ifBlank { null }
                "video:$targetId" to TtEntry(title, sub, imageId = itemId, imageUrl = image,
                    play = TtVod.movie(itemId, title, null, null, text("description")))
            }
            "program", "folder", "alias" -> {
                val title = text("title") ?: text("extraTitle") ?: return null
                val path = "$type/$targetId"
                "page:$path" to TtEntry(title, text("extraDetails") ?: text("highlight"), imageId = TtVod.uuid("rtlplus-img:$path").takeIf { image != null },
                    imageUrl = image, open = TtNode.Vod(id, "page:$path", title))
            }
            else -> null
        }
    }

    /** Ziel „layout“ (ggf. hinter Sperren wie Einwilligung/Abo verpackt). */
    private fun layoutTarget(t: JSONObject?): JSONObject? {
        var target = t
        repeat(5) {
            target ?: return null
            when (target!!.optString("type")) {
                "layout" -> return target!!.optJSONObject("value_layout")
                "lock" -> target = target!!.optJSONObject("value_lock")?.optJSONObject("originalTarget")
                else -> return null
            }
        }
        return null
    }
}
