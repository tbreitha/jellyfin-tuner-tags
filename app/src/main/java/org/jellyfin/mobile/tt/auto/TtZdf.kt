package org.jellyfin.mobile.tt.auto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.net.HttpURLConnection
import java.net.URL
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Tuner-Tags: Schnittstelle der ZDF Mediathek (api.zdf.de, GraphQL + PTMD) – wie die Webseite: den Web-Schlüssel
 * („videoToken“), den zdf.de in jede Seite einbettet und täglich wechselt, holt die App von einer kleinen zdf.de-Seite.
 * Inhalte ohne Anmeldung und ohne Kopierschutz.
 */
internal object TtZdfApi {
    private const val GRAPHQL = "https://api.zdf.de/graphql"
    private const val API = "https://api.zdf.de"
    private const val TOKEN_PAGE = "https://www.zdf.de/kontakt"
    private const val PLAYER_ID = "ngplayer_2_5"
    private val TOKEN = Regex("""videoToken\\?":\{\\?"apiToken\\?":\\?"([^"\\]+)""")

    @Volatile
    private var token: Pair<String, Long>? = null

    @Synchronized
    private fun token(refresh: Boolean = false): String {
        if (!refresh) token?.takeIf { System.currentTimeMillis() < it.second }?.let { return it.first }
        val html = String(TtM3u.download(TOKEN_PAGE, 4 * 1024 * 1024), Charsets.UTF_8)
        val t = TOKEN.find(html)?.groupValues?.get(1) ?: error("ZDF: kein Schlüssel")
        // wechselt etwa täglich – nach 6 Stunden neu holen
        return t.also { token = it to System.currentTimeMillis() + 6 * 3600_000L }
    }

    fun gql(query: String, variables: JSONObject): JSONObject {
        val body = JSONObject().put("query", query).put("variables", variables).toString()
        repeat(2) { attempt ->
            val c = URL(GRAPHQL).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Api-Auth", "Bearer ${token(refresh = attempt > 0)}")
            c.setRequestProperty("zdf-app-id", "ffw-mt-web-1")
            try {
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = c.responseCode
                if (code == 401 || code == 403) return@repeat
                if (code !in 200..299) error("ZDF: HTTP $code")
                val json = JSONObject(c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
                json.optJSONArray("errors")?.optJSONObject(0)?.optString("message")?.let { Timber.w("ZDF GraphQL: %s", it) }
                return json.optJSONObject("data") ?: JSONObject()
            } finally {
                c.disconnect()
            }
        }
        error("ZDF: Zugriff verweigert")
    }

    /** HLS-Adresse (Qualität „auto“, Hauptton) aus der PTMD-Vorlage eines Videos. */
    fun stream(ptmdTemplate: String): String {
        val path = ptmdTemplate.replace("{playerId}", PLAYER_ID)
        var json: JSONObject? = null
        for (attempt in 0..1) {
            val c = URL(API + path).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("Api-Auth", "Bearer ${token(refresh = attempt > 0)}")
            try {
                val code = c.responseCode
                if (code == 401 || code == 403) continue
                if (code !in 200..299) error("ZDF: HTTP $code")
                json = JSONObject(c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
                break
            } finally {
                c.disconnect()
            }
        }
        val ptmd = json ?: error("ZDF: Zugriff verweigert")
        val lists = ptmd.optJSONArray("priorityList") ?: JSONArray()
        var mp4: String? = null
        for (i in 0 until lists.length()) {
            val forms = lists.optJSONObject(i)?.optJSONArray("formitaeten") ?: continue
            for (j in 0 until forms.length()) {
                val f = forms.optJSONObject(j) ?: continue
                val qualities = f.optJSONArray("qualities") ?: continue
                val all = (0 until qualities.length()).mapNotNull { qualities.optJSONObject(it) }
                fun uri(q: JSONObject?): String? {
                    val tracks = q?.optJSONObject("audio")?.optJSONArray("tracks") ?: return null
                    val list = (0 until tracks.length()).mapNotNull { tracks.optJSONObject(it) }
                    return (list.firstOrNull { it.optString("class") == "main" } ?: list.firstOrNull())?.optString("uri")?.takeIf { it.startsWith("http") }
                }
                if (f.optString("mimeType").contains("mpegurl", ignoreCase = true)) {
                    uri(all.firstOrNull { it.optString("quality") == "auto" } ?: all.firstOrNull())?.let { return it }
                } else if (mp4 == null && f.optString("mimeType") == "video/mp4") {
                    mp4 = uri(all.firstOrNull { it.optString("quality") == "fhd" } ?: all.firstOrNull { it.optString("quality") == "hd" } ?: all.firstOrNull())
                }
            }
        }
        return mp4 ?: error("ZDF: kein Stream")
    }
}

/**
 * Tuner-Tags: ZDF-Livestreams als eingebaute TV-Liste (Adresse „zdf:de“): ZDF, ZDFneo, ZDFinfo, 3sat, phoenix, KiKA, arte.
 * Feste, öffentliche HLS-Adressen (CDN, ohne Kopierschutz); laufende/nächste Sendungen aus dem ZDF-Programm.
 */
object TtZdf : TtFastSource {
    const val LIST_URL = "zdf:de"
    const val LIST_NAME = "ZDF"
    override val listUrl = LIST_URL
    override val listName = LIST_NAME
    override val epgRefreshMs = 30 * 60_000L

    private const val CHANNEL_PREFIX = "zdf:channel/"

    /** Name, Kennung im ZDF-Programm, Stream. */
    private val CHANNELS = listOf(
        Triple("ZDF", "ZDF", "https://zdf-hls-15.akamaized.net/hls/live/2016498/de/high/master.m3u8"),
        Triple("ZDFneo", "ZDFneo", "https://zdf-hls-16.akamaized.net/hls/live/2016499/de/high/master.m3u8"),
        Triple("ZDFinfo", "ZDFinfo", "https://zdf-hls-17.akamaized.net/hls/live/2016500/de/high/master.m3u8"),
        Triple("3sat", "3sat", "https://zdf-hls-18.akamaized.net/hls/live/2016501/dach/high/master.m3u8"),
        Triple("phoenix", "PHOENIX", "https://zdf-hls-19.akamaized.net/hls/live/2016502/de/high/master.m3u8"),
        Triple("KiKA", "KI.KA", "https://kika-live.ard-mcdn.de/kika/live/hls/de/master.m3u8"),
        Triple("arte", "arte", "https://artelivezdf.akamaized.net/hls/live/2030993/artelive_de/index.m3u8"),
    )

    private val cache = TtFastCache()

    override fun isList(url: String): Boolean = url.equals(LIST_URL, ignoreCase = true)
    override fun isChannel(url: String): Boolean = url.startsWith(CHANNEL_PREFIX)

    override suspend fun load(): TtM3uContent = withContext(Dispatchers.IO) {
        val channels = CHANNELS.mapIndexed { i, (name, epgId, _) -> TtM3uChannel(name, CHANNEL_PREFIX + name, null, null, i + 1, epgId, name) }
        val epg = runCatching { epg(channels) }.onFailure { Timber.w(it, "ZDF Programm") }.getOrDefault(emptyMap())
        TtM3uContent(channels, emptyList(), epg).let(cache::put)
    }

    override suspend fun cached(maxAgeMs: Long): TtM3uContent = cache.get(maxAgeMs) ?: load()

    private fun epg(channels: List<TtM3uChannel>): Map<String, List<TtProgramme>> {
        val zone = ZoneId.of("Europe/Berlin")
        val now = OffsetDateTime.now(zone)
        val fmt = DateTimeFormatter.ISO_OFFSET_DATE_TIME
        val filter = JSONObject()
            .put("broadcasterIds", JSONArray(channels.map { it.tvgId }))
            .put("from", now.minusHours(1).withMinute(0).withSecond(0).withNano(0).format(fmt))
            .put("to", now.plusHours(4).format(fmt))
        val data = TtZdfApi.gql(
            "query E(\$f:EPGFilter!){ epg(filter:\$f){ broadcaster{ id now{ title airtimeBegin airtimeEnd } } broadcasts{ title airtimeBegin airtimeEnd } } }",
            JSONObject().put("f", filter),
        )
        val list = data.optJSONArray("epg") ?: return emptyMap()
        val result = HashMap<String, List<TtProgramme>>()
        for (i in 0 until list.length()) {
            val e = list.optJSONObject(i) ?: continue
            val id = e.optJSONObject("broadcaster")?.optString("id") ?: continue
            val channel = channels.firstOrNull { it.tvgId == id } ?: continue
            val items = ArrayList<TtProgramme>()
            e.optJSONObject("broadcaster")?.optJSONObject("now")?.let { prog(it) }?.let { items += it }
            e.optJSONArray("broadcasts")?.let { b -> (0 until b.length()).mapNotNull { b.optJSONObject(it)?.let(::prog) }.forEach { items += it } }
            if (items.isNotEmpty()) result[channel.url] = items.distinctBy { it.start }.sortedBy { it.start }
        }
        return result
    }

    private fun prog(o: JSONObject): TtProgramme? {
        val start = runCatching { OffsetDateTime.parse(o.optString("airtimeBegin")).toInstant().toEpochMilli() }.getOrNull() ?: return null
        val stop = runCatching { OffsetDateTime.parse(o.optString("airtimeEnd")).toInstant().toEpochMilli() }.getOrNull() ?: return null
        val title = o.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: return null
        return TtProgramme(start, stop, title, null, null)
    }

    override suspend fun streamUrl(channelUrl: String): String =
        CHANNELS.firstOrNull { it.first == channelUrl.removePrefix(CHANNEL_PREFIX) }?.third ?: error("ZDF: Sender unbekannt")
}

/**
 * Tuner-Tags: ZDF Mediathek – Startseite (Reihen), Kategorien (Film, Serie, Krimi, Doku …), Serien → Staffeln → Folgen,
 * Sendungen mit Abschnitten (z. B. heute journal), Filme. Abspielen über PTMD (HLS, ohne Kopierschutz).
 * Schlüssel: "" Start, „curated:<canonical>“, „cluster:<canonical>|<titel>“, „series:<canonical>“,
 * „season:<canonical>|<index>“, „sections:<canonical>“, „meta:<id>“.
 */
object TtZdfVod : TtVodSource {
    override val id = "zdf"
    override val name = "ZDF Mediathek"

    private const val START = "mt2025-startseite-100"
    private const val APP_ID = "zdf-web-8ef5208b"
    private const val MAX_PAGES = 6
    private const val SEARCH_RESULTS = 40

    private val templates = ConcurrentHashMap<UUID, String>()

    override fun owns(item: UUID) = templates.containsKey(item)

    override suspend fun stream(item: UUID): TtVodStream? = templates[item]?.let { t ->
        withContext(Dispatchers.IO) {
            val url = TtZdfApi.stream(t)
            TtVodStream(url, if (url.contains(".m3u8")) "application/x-mpegURL" else "video/mp4")
        }
    }

    private const val VIDEO = "... on Video{ canonical title editorialDate teaser{ description imageWithoutLogo{ layouts{ dim384X216 } } } " +
        "episodeInfo{ seasonNumber episodeNumber } currentMedia{ nodes{ ptmdTemplate ... on VodMedia{ duration } } } }"
    private const val ITEM = "__typename $VIDEO ... on ISmartCollection{ canonical title collectionType teaser{ imageWithoutLogo{ layouts{ dim384X216 } } } } " +
        "... on MovieSmartCollection{ video{ canonical title teaser{ description } currentMedia{ nodes{ ptmdTemplate ... on VodMedia{ duration } } } } } " +
        "... on MetaCollection{ id canonical title } ... on CuratedCollection{ canonical title }"

    /** Kategorie-Inhalte sind nur Sendungen/Filme (ISmartCollection) – ohne Video-/Sammlungs-Fragmente. */
    private const val META_ITEM = "__typename ... on ISmartCollection{ canonical title collectionType teaser{ imageWithoutLogo{ layouts{ dim384X216 } } } } " +
        "... on MovieSmartCollection{ video{ canonical title teaser{ description } currentMedia{ nodes{ ptmdTemplate ... on VodMedia{ duration } } } } }"

    override val searchable = true

    /** Suche der Mediathek: Sendungen, Serien, Filme, Videos. */
    override suspend fun search(query: String): List<TtEntry> = withContext(Dispatchers.IO) {
        val data = TtZdfApi.gql(
            "query S(\$q:String!){ searchDocuments(query:\$q, first:$SEARCH_RESULTS){ results{ item{ $ITEM } } } }",
            JSONObject().put("q", query),
        )
        val results = data.optJSONObject("searchDocuments")?.optJSONArray("results") ?: JSONArray()
        queue((0 until results.length()).mapNotNull { results.optJSONObject(it)?.optJSONObject("item")?.let(::entry) })
    }

    override suspend fun entries(key: String): List<TtEntry> = withContext(Dispatchers.IO) {
        val (kind, arg) = key.split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        when (kind) {
            "" -> curated(START, root = true)
            "curated" -> curated(arg, root = false)
            "cluster" -> arg.split('|', limit = 2).let { cluster(it[0], it.getOrElse(1) { "" }) }
            "series" -> seasons(arg)
            "season" -> arg.split('|', limit = 2).let { season(it[0], it.getOrElse(1) { "0" }.toIntOrNull() ?: 0) }
            "sections" -> sections(arg)
            "meta" -> meta(arg)
            else -> emptyList()
        }
    }

    private fun modules(canonical: String): List<JSONObject> {
        val data = TtZdfApi.gql(
            "query C(\$c:String!){ curatedCollectionByCanonical(canonical:\$c){ modules(first:50){ nodes{ __typename ... on StaticHorizontalCluster{ title items(first:26){ totalCount nodes{ $ITEM } } } } } } }",
            JSONObject().put("c", canonical),
        )
        val nodes = data.optJSONObject("curatedCollectionByCanonical")?.optJSONObject("modules")?.optJSONArray("nodes") ?: JSONArray()
        return (0 until nodes.length()).mapNotNull { nodes.optJSONObject(it) }.filter { it.optString("__typename") == "StaticHorizontalCluster" }
    }

    /** Sammlung (Startseite, Weihnachten, Nachrichten …): ihre Reihen als Ordner; die Livestream-Reihe bleibt draußen. */
    private fun curated(canonical: String, root: Boolean): List<TtEntry> {
        val rows = modules(canonical).filter { (it.optJSONObject("items")?.optJSONArray("nodes")?.length() ?: 0) > 0 }
            .filter { it.optString("title") !in setOf("Livestreams", "ZDF Channels") }
        if (rows.size == 1) return items(rows[0].optJSONObject("items")?.optJSONArray("nodes") ?: JSONArray())
        val list = rows.mapNotNull { m ->
            val title = m.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: return@mapNotNull null
            val count = m.optJSONObject("items")?.optInt("totalCount", 0) ?: 0
            TtEntry(title, if (count > 0) "$count Einträge" else null, open = TtNode.Vod(id, "cluster:$canonical|$title", title))
        }
        // Kategorien nach vorn (Film, Serie, Krimi …)
        return if (root) list.sortedBy { if (it.title == "Kategorien") 0 else 1 } else list
    }

    private fun cluster(canonical: String, title: String): List<TtEntry> {
        val m = modules(canonical).firstOrNull { it.optString("title") == title } ?: return emptyList()
        return items(m.optJSONObject("items")?.optJSONArray("nodes") ?: JSONArray())
    }

    private fun items(nodes: JSONArray): List<TtEntry> = queue((0 until nodes.length()).mapNotNull { nodes.optJSONObject(it)?.let(::entry) })

    private fun entry(o: JSONObject): TtEntry? {
        fun text(obj: JSONObject?, k: String) = obj?.optString(k)?.takeIf { it.isNotBlank() && it != "null" }
        val type = o.optString("__typename")
        val title = text(o, "title") ?: return null
        val image = o.optJSONObject("teaser")?.optJSONObject("imageWithoutLogo")?.optJSONObject("layouts")?.optString("dim384X216")?.takeIf { it.startsWith("http") }
        return when {
            type == "Video" -> video(o, title, image)
            type == "MovieSmartCollection" -> o.optJSONObject("video")?.let { video(it, title, image) }
            type == "MetaCollection" -> TtEntry(title, open = TtNode.Vod(id, "meta:${text(o, "id") ?: return null}", title))
            type == "CuratedCollection" -> TtEntry(title, open = TtNode.Vod(id, "curated:${text(o, "canonical") ?: return null}", title))
            type.endsWith("SmartCollection") -> {
                val canonical = text(o, "canonical") ?: return null
                val kind = if (o.optString("collectionType") == "DEFAULT_WITH_SECTIONS") "sections" else "series"
                TtEntry(title, "Sendung", imageId = image?.let { TtVod.uuid("zdf-img:$canonical") }, imageUrl = image, open = TtNode.Vod(id, "$kind:$canonical", title))
            }
            else -> null
        }
    }

    private fun video(v: JSONObject, title: String, image: String?): TtEntry? {
        val media = v.optJSONObject("currentMedia")?.optJSONArray("nodes")?.optJSONObject(0) ?: return null
        val template = media.optString("ptmdTemplate").takeIf { it.startsWith("/") } ?: return null
        val canonical = v.optString("canonical").ifBlank { template }
        val itemId = TtVod.uuid("zdf:$canonical")
        templates[itemId] = template
        val minutes = media.optInt("duration", 0).takeIf { it > 0 }?.let { (it + 30) / 60 }
        val ep = v.optJSONObject("episodeInfo")
        val epText = ep?.let { e ->
            val s = e.optInt("seasonNumber", 0)
            val n = e.optInt("episodeNumber", 0)
            if (n > 0) (if (s > 0) "Staffel $s • " else "") + "Folge $n" else null
        }
        val date = v.optString("editorialDate").take(10).split('-').let { if (it.size == 3 && it[0].length == 4) "${it[2]}.${it[1]}.${it[0]}" else null }
        val sub = listOfNotNull(epText, minutes?.let { "$it Min." }, date).joinToString(" · ").ifBlank { null }
        val desc = v.optJSONObject("teaser")?.optString("description")?.takeIf { it.isNotBlank() && it != "null" }
        return TtEntry(title, sub, imageId = itemId, imageUrl = image, play = TtVod.movie(itemId, title, null, minutes, desc))
    }

    /** Folgen einer Liste nacheinander spielen. */
    private fun queue(entries: List<TtEntry>): List<TtEntry> {
        val q = entries.mapNotNull { it.play }
        if (q.size < 2) return entries
        return entries.map { e -> if (e.play != null) TtEntry(e.title, e.subtitle, e.imageId, e.imageUrl, play = e.play, queue = q) else e }
    }

    private fun seasons(canonical: String): List<TtEntry> {
        val data = TtZdfApi.gql(
            "query S(\$c:String!){ smartCollectionByCanonical(canonical:\$c){ ... on ISeriesSmartCollection{ seasons(first:60){ nodes{ number title countEpisodes } } } } }",
            JSONObject().put("c", canonical),
        )
        val nodes = data.optJSONObject("smartCollectionByCanonical")?.optJSONObject("seasons")?.optJSONArray("nodes") ?: JSONArray()
        val list = (0 until nodes.length()).mapNotNull { i ->
            val s = nodes.optJSONObject(i) ?: return@mapNotNull null
            val title = s.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: "Staffel ${s.optInt("number")}"
            val count = s.optInt("countEpisodes", 0)
            TtEntry(title, if (count > 0) "$count Folgen" else null, open = TtNode.Vod(id, "season:$canonical|$i", title))
        }
        // nur eine Staffel: gleich die Folgen
        return if (list.size == 1) season(canonical, 0) else list
    }

    private fun season(canonical: String, index: Int): List<TtEntry> {
        val result = ArrayList<TtEntry>()
        var after: String? = null
        repeat(MAX_PAGES) {
            val data = TtZdfApi.gql(
                "query E(\$c:String!,\$i:Int!,\$a:Cursor){ smartCollectionByCanonical(canonical:\$c){ ... on ISeriesSmartCollection{ seasons(first:1, offset:\$i){ nodes{ " +
                    "episodes(first:48, after:\$a){ pageInfo{ hasNextPage endCursor } nodes{ __typename $VIDEO } } } } } } }",
                JSONObject().put("c", canonical).put("i", index).put("a", after ?: JSONObject.NULL),
            )
            val episodes = data.optJSONObject("smartCollectionByCanonical")?.optJSONObject("seasons")?.optJSONArray("nodes")?.optJSONObject(0)?.optJSONObject("episodes")
                ?: return queue(result)
            val nodes = episodes.optJSONArray("nodes") ?: JSONArray()
            for (i in 0 until nodes.length()) nodes.optJSONObject(i)?.let(::entry)?.let { result += it }
            val info = episodes.optJSONObject("pageInfo")
            if (info?.optBoolean("hasNextPage") != true) return queue(result)
            after = info.optString("endCursor").takeIf { it.isNotBlank() && it != "null" } ?: return queue(result)
        }
        return queue(result)
    }

    private fun sections(canonical: String): List<TtEntry> {
        val result = ArrayList<TtEntry>()
        var after: String? = null
        repeat(MAX_PAGES) {
            val data = TtZdfApi.gql(
                "query X(\$c:String!,\$a:Cursor){ smartCollectionByCanonical(canonical:\$c){ ... on DefaultWithSectionsSmartCollection{ sections(first:48, after:\$a){ pageInfo{ hasNextPage endCursor } nodes{ __typename $VIDEO } } } } }",
                JSONObject().put("c", canonical).put("a", after ?: JSONObject.NULL),
            )
            val sections = data.optJSONObject("smartCollectionByCanonical")?.optJSONObject("sections") ?: return queue(result)
            val nodes = sections.optJSONArray("nodes") ?: JSONArray()
            for (i in 0 until nodes.length()) nodes.optJSONObject(i)?.let(::entry)?.let { result += it }
            val info = sections.optJSONObject("pageInfo")
            if (info?.optBoolean("hasNextPage") != true) return queue(result)
            after = info.optString("endCursor").takeIf { it.isNotBlank() && it != "null" } ?: return queue(result)
        }
        return queue(result)
    }

    /** Kategorie (Film, Serie, Krimi …): Sendungen und Filme. */
    private fun meta(collectionId: String): List<TtEntry> {
        val result = ArrayList<TtEntry>()
        var after: String? = null
        repeat(MAX_PAGES) {
            val pagination = JSONObject().put("first", 48)
            after?.let { pagination.put("after", it) }
            val input = JSONObject().put("appId", APP_ID).put("pagination", pagination)
                .put("user", JSONObject().put("abGroup", "gruppe-a").put("userSegment", "segment_0"))
            val data = TtZdfApi.gql(
                "query M(\$id:String!,\$in:MetaCollectionContentInput!){ metaCollectionContent(collectionId:\$id, input:\$in){ pageInfo{ hasNextPage endCursor } smartCollections{ $META_ITEM } } }",
                JSONObject().put("id", collectionId).put("in", input),
            )
            val content = data.optJSONObject("metaCollectionContent") ?: return result
            val nodes = content.optJSONArray("smartCollections") ?: JSONArray()
            for (i in 0 until nodes.length()) nodes.optJSONObject(i)?.let(::entry)?.let { result += it }
            val info = content.optJSONObject("pageInfo")
            if (info?.optBoolean("hasNextPage") != true) return result
            after = info.optString("endCursor").takeIf { it.isNotBlank() && it != "null" } ?: return result
        }
        return result
    }
}
