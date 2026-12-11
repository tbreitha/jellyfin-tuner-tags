package org.jellyfin.mobile.tt.auto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Tuner-Tags: abspielbarer Film eines kostenlosen Filmangebots (Adresse, Typ, ggf. Widevine-Lizenz). */
class TtVodStream(
    val url: String,
    val mimeType: String? = null,
    val widevineLicenseUrl: String? = null,
    /** Zusätzliche Kopfzeilen für die Lizenzanfrage (z. B. RTL+: x-dt-auth-token). */
    val licenseHeaders: Map<String, String> = emptyMap(),
)

/**
 * Tuner-Tags: kostenloses Filmangebot ohne Jellyfin-Server (Netzkino, JustWatch TV). Wird wie die Mediathek
 * gezeigt ([TtNode.Vod]); die Filme sind [BaseItemDto]s mit eigener Kennung, abgespielt über [stream].
 */
interface TtVodSource {
    /** Kennung in [TtNode.Vod.source]. */
    val id: String
    val name: String

    /** Einträge an Stelle [key] ("" = Startseite). */
    suspend fun entries(key: String): List<TtEntry>

    /** Stream eines Films dieses Angebots; null = gehört nicht dazu. */
    suspend fun stream(item: UUID): TtVodStream?

    fun owns(item: UUID): Boolean

    /** Hat eine eigene Suche ([search])? */
    val searchable: Boolean get() = false

    /** Suchergebnisse (Sendungen, Serien, Filme, Folgen) zu [query]. */
    suspend fun search(query: String): List<TtEntry> = emptyList()
}

object TtVod {
    val sources: List<TtVodSource> = listOf(TtNetzkino, TtJustWatch, TtRtlVod, TtArdVod, TtZdfVod, TtJoynVod)

    fun source(id: String): TtVodSource? = sources.firstOrNull { it.id == id }

    /** Schlüssel-Vorsatz für Suchergebnisse in [TtNode.Vod.key]. */
    const val SEARCH = "\u0000search:"

    /** Film aus einem der Angebote (nicht aus Jellyfin)? */
    fun owns(item: UUID): Boolean = sources.any { it.owns(item) }

    suspend fun stream(item: UUID): TtVodStream? = sources.firstOrNull { it.owns(item) }?.stream(item)

    internal fun movie(id: UUID, title: String, year: Int?, minutes: Int?, overview: String?) = BaseItemDto(
        id = id,
        type = BaseItemKind.MOVIE,
        name = title,
        productionYear = year,
        runTimeTicks = minutes?.takeIf { it > 0 }?.let { it * 60L * 10_000_000L },
        overview = overview,
    )

    internal fun subtitle(year: Int?, minutes: Int?, extra: String?): String? =
        listOfNotNull(year?.takeIf { it > 0 }?.toString(), minutes?.takeIf { it > 0 }?.let { "$it Min." }, extra?.takeIf { it.isNotBlank() })
            .joinToString(" · ").ifBlank { null }

    internal fun uuid(text: String): UUID = UUID.nameUUIDFromBytes(text.toByteArray())
}

/**
 * Tuner-Tags: Netzkino – kostenlose Filme (Kategorien wie auf netzkino.de), als MP4 ohne DRM.
 * Liste: api.netzkino.de (öffentliche Schnittstelle der Webseite); Film: pmd.netzkino-seite.netzkino.de/<Streaming>.mp4.
 */
object TtNetzkino : TtVodSource {
    override val id = "netzkino"
    override val name = "Netzkino"

    private const val API = "https://api.netzkino.de.simplecache.net/capi-2.0a"
    private const val STREAM = "https://pmd.netzkino-seite.netzkino.de/"

    private val streams = ConcurrentHashMap<UUID, String>()

    override fun owns(item: UUID) = streams.containsKey(item)

    override suspend fun stream(item: UUID): TtVodStream? = streams[item]?.let { TtVodStream(it, "video/mp4") }

    override suspend fun entries(key: String): List<TtEntry> = withContext(Dispatchers.IO) {
        if (key.isEmpty()) categories() else films(key)
    }

    private fun categories(): List<TtEntry> {
        val json = JSONObject(get("$API/index.json?d=www&l=de-DE"))
        val array = json.optJSONArray("categories") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val c = array.optJSONObject(i) ?: return@mapNotNull null
            val slug = c.optString("slug").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = c.optString("title").ifBlank { slug }
            val count = c.optInt("post_count", 0)
            if (count <= 0) return@mapNotNull null
            TtEntry(title, "$count Filme", open = TtNode.Vod(id, slug, title))
        }
    }

    private fun films(slug: String): List<TtEntry> {
        val json = JSONObject(get("$API/categories/${enc(slug)}.json?d=www&l=de-DE"))
        val posts = json.optJSONArray("posts") ?: return emptyList()
        return (0 until posts.length()).mapNotNull { i ->
            val p = posts.optJSONObject(i) ?: return@mapNotNull null
            val fields = p.optJSONObject("custom_fields") ?: return@mapNotNull null
            if (fields.optBoolean("drm", false)) return@mapNotNull null
            val countries = fields.optJSONArray("activeCountries")
            if (countries != null && countries.length() > 0 && (0 until countries.length()).none { countries.optString(it) == "DE" }) return@mapNotNull null
            val path = first(fields, "Streaming") ?: return@mapNotNull null
            val title = p.optString("title").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val itemId = TtVod.uuid("netzkino:${p.optString("slug").ifBlank { path }}")
            streams[itemId] = STREAM + path.split('/').joinToString("/") { enc(it).replace("+", "%20") } + ".mp4"
            val year = first(fields, "Jahr")?.toIntOrNull()
            val minutes = first(fields, "Duration")?.toIntOrNull()
            val fsk = first(fields, "FSK")?.let { "FSK $it" }
            TtEntry(
                title = title,
                subtitle = TtVod.subtitle(year, minutes, fsk),
                imageId = itemId,
                imageUrl = p.optString("thumbnail").takeIf { it.startsWith("http") } ?: first(fields, "Artikelbild"),
                play = TtVod.movie(itemId, title, year, minutes, p.optString("content").takeIf { it.isNotBlank() }),
            )
        }
    }

    /** Erster Wert eines Feldes (Netzkino liefert Felder als Liste mit einem Text). */
    private fun first(o: JSONObject, key: String): String? {
        val v = o.opt(key)
        val s = if (v is JSONArray) v.optString(0) else v?.toString()
        return s?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
    }

    private fun get(address: String) = String(TtM3u.download(address), Charsets.UTF_8)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}

/**
 * Tuner-Tags: JustWatch TV – kostenlose Filme (Paket „jwt“, mit Werbung auf der Webseite). Katalog und Wiedergabe über
 * die GraphQL-Schnittstelle der Webseite, ohne Anmeldung. Die Filme sind mit Widevine geschützt (Lizenz ohne Anmeldung);
 * FSK 16/18 gibt JustWatch ohne Anmeldung nicht frei – die bleiben draußen.
 */
object TtJustWatch : TtVodSource {
    override val id = "justwatch"
    override val name = "JustWatch TV"

    private const val API = "https://apis.justwatch.com/graphql"
    private const val IMAGES = "https://images.justwatch.com"
    private const val ALL = "*"
    private const val PAGE = 40
    private const val MAX_PAGES = 6
    private val AGES = listOf("0", "6", "12")

    private val offers = ConcurrentHashMap<UUID, String>()

    override fun owns(item: UUID) = offers.containsKey(item)

    override suspend fun entries(key: String): List<TtEntry> = withContext(Dispatchers.IO) {
        if (key.isEmpty()) genres() else films(key)
    }

    private fun genres(): List<TtEntry> {
        val data = query("{ genres { shortName translation(language: de) } }", JSONObject())
        val array = data.optJSONArray("genres") ?: JSONArray()
        val genres = (0 until array.length()).mapNotNull { i ->
            val g = array.optJSONObject(i) ?: return@mapNotNull null
            val code = g.optString("shortName").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = g.optString("translation").ifBlank { code }
            TtEntry(title, open = TtNode.Vod(id, code, title))
        }.sortedBy { it.title }
        return listOf(TtEntry("Beliebte Filme", "alle Genres", open = TtNode.Vod(id, ALL, "Beliebte Filme"))) + genres
    }

    private fun films(genre: String): List<TtEntry> {
        val result = ArrayList<TtEntry>()
        var after = ""
        repeat(MAX_PAGES) {
            val filter = JSONObject()
                .put("packages", JSONArray(listOf("jwt")))
                .put("monetizationTypes", JSONArray(listOf("FREE")))
                .put("objectTypes", JSONArray(listOf("MOVIE")))
                .put("ageCertifications", JSONArray(AGES))
            if (genre != ALL) filter.put("genres", JSONArray(listOf(genre)))
            val variables = JSONObject().put("country", "DE").put("language", "de").put("first", PAGE).put("after", after).put("filter", filter)
            val titles = query(TITLES, variables).optJSONObject("popularTitles") ?: return result
            val edges = titles.optJSONArray("edges") ?: return result
            for (i in 0 until edges.length()) {
                val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                entry(node)?.let { result += it }
            }
            val info = titles.optJSONObject("pageInfo")
            if (info?.optBoolean("hasNextPage") != true) return result
            after = info.optString("endCursor").takeIf { it.isNotBlank() } ?: return result
        }
        return result
    }

    private fun entry(node: JSONObject): TtEntry? {
        val content = node.optJSONObject("content") ?: return null
        val title = content.optString("title").takeIf { it.isNotBlank() } ?: return null
        val list = node.optJSONArray("offers") ?: return null
        val all = (0 until list.length()).mapNotNull { list.optJSONObject(it) }
        // HD bevorzugt
        val offer = (all.firstOrNull { it.optString("presentationType") == "HD" } ?: all.firstOrNull())?.optString("id")?.takeIf { it.isNotBlank() } ?: return null
        val itemId = TtVod.uuid("justwatch:${node.optString("id")}")
        offers[itemId] = offer
        val year = content.optInt("originalReleaseYear", 0).takeIf { it > 0 }
        val minutes = content.optInt("runtime", 0).takeIf { it > 0 }
        val fsk = content.optString("ageCertification").takeIf { it.isNotBlank() && it != "null" }?.let { "FSK $it" }
        val poster = content.optString("posterUrl").takeIf { it.startsWith("/") }
            ?.replace("{profile}", "s166")?.replace("{format}", "jpg")?.let { IMAGES + it }
        return TtEntry(
            title = title,
            subtitle = TtVod.subtitle(year, minutes, fsk),
            imageId = itemId,
            imageUrl = poster,
            play = TtVod.movie(itemId, title, year, minutes, content.optString("shortDescription").takeIf { it.isNotBlank() && it != "null" }),
        )
    }

    /** Wiedergabe-Infos frisch holen (Adresse und Lizenz gelten nur kurz). */
    override suspend fun stream(item: UUID): TtVodStream? {
        val offer = offers[item] ?: return null
        return withContext(Dispatchers.IO) {
            val input = JSONObject().put("offerId", offer).put("drmType", "WIDEVINE").put("deviceOs", "android").put("isManualStart", true)
            val info = query(PLAY, JSONObject().put("i", input)).optJSONObject("getPlayInformation") ?: error("JustWatch TV: keine Antwort")
            info.optString("errorCode").takeIf { it.isNotBlank() && it != "null" }?.let { error("JustWatch TV: $it") }
            val streams = info.optJSONArray("streams") ?: error("JustWatch TV: kein Stream")
            val stream = (0 until streams.length()).mapNotNull { streams.optJSONObject(it) }
                .firstOrNull { it.optString("manifestUrlSignedVariants").startsWith("http") } ?: error("JustWatch TV: kein Stream")
            val configs = stream.optJSONArray("drmConfigs")
            val license = configs?.let { c ->
                (0 until c.length()).mapNotNull { c.optJSONObject(it) }
                    .firstOrNull { it.optString("drmType").equals("WIDEVINE", ignoreCase = true) }?.optString("laURL")?.takeIf { it.startsWith("http") }
            }
            TtVodStream(stream.optString("manifestUrlSignedVariants"), "application/x-mpegURL", license)
        }
    }

    private fun query(query: String, variables: JSONObject): JSONObject {
        val body = JSONObject().put("query", query).put("variables", variables).toString()
        val connection = URL(API).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        try {
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) error("JustWatch TV: HTTP $code")
            val json = JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
            json.optJSONArray("errors")?.optJSONObject(0)?.optString("message")?.let { if (json.optJSONObject("data") == null) error("JustWatch TV: $it") }
            return json.optJSONObject("data") ?: JSONObject()
        } finally {
            connection.disconnect()
        }
    }

    private const val TITLES = "query L(\$country: Country!, \$language: Language!, \$first: Int!, \$after: String, \$filter: TitleFilter) {" +
        " popularTitles(country: \$country, first: \$first, after: \$after, filter: \$filter, sortBy: POPULAR) {" +
        " pageInfo { hasNextPage endCursor } edges { node { id objectType" +
        " content(country: \$country, language: \$language) { title originalReleaseYear runtime posterUrl shortDescription ageCertification }" +
        " offers(country: \$country, platform: WEB, filter: {packages: [\"jwt\"], monetizationTypes: [FREE]}) { id presentationType } } } } }"

    private const val PLAY = "mutation P(\$i: GetPlayInformationInput!) { getPlayInformation(input: \$i) { errorCode playbackId" +
        " streams { manifestUrlSignedVariants manifestUrlDash drmConfigs { drmType laURL } } } }"
}
