package org.jellyfin.mobile.tt.auto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Tuner-Tags: kostenlose Rakuten-TV-Sender (Deutschland) als eingebaute TV-Liste (Adresse „rakuten:de“).
 *
 * Senderliste, Kategorien und Programm kommen von gizmo.rakuten.tv (Schnittstelle der Rakuten-Webseite, ohne
 * Anmeldung). Die Stream-Adresse holt die App erst beim Abspielen (POST avod/streamings) – sie gilt nur eine Weile.
 * In der Liste steht deshalb „rakuten:channel/<id>/<Tonsprache>“.
 */
object TtRakuten : TtFastSource {
    const val LIST_URL = "rakuten:de"
    const val LIST_NAME = "Rakuten TV"
    override val listUrl = LIST_URL
    override val listName = LIST_NAME

    private const val CHANNEL_PREFIX = "rakuten:channel/"
    private const val API = "https://gizmo.rakuten.tv/v3"
    private const val QUERY = "classification_id=307&device_identifier=web&locale=de&market_code=de"
    private const val PER_PAGE = 50
    private const val MAX_PAGES = 10
    private const val EPG_HOURS = 4L

    private val cache = TtFastCache()

    override fun isList(url: String): Boolean = url.equals(LIST_URL, ignoreCase = true)
    override fun isChannel(url: String): Boolean = url.startsWith(CHANNEL_PREFIX)

    override suspend fun cached(maxAgeMs: Long): TtM3uContent = cache.get(maxAgeMs) ?: load()

    override suspend fun load(): TtM3uContent = withContext(Dispatchers.IO) {
        // Kategorie je Sender (ein Sender kann in mehreren stehen: die erste zählt)
        val categories = runCatching { JSONObject(get("$API/live_channel_categories?$QUERY")).optJSONArray("data") }.getOrNull()
        val categoryOf = HashMap<String, String>()
        val categoryOrder = ArrayList<String>()
        if (categories != null) {
            for (i in 0 until categories.length()) {
                val c = categories.optJSONObject(i) ?: continue
                val name = c.optString("name").takeIf { it.isNotBlank() } ?: continue
                categoryOrder += name
                val ids = c.optJSONArray("live_channels") ?: continue
                for (j in 0 until ids.length()) categoryOf.putIfAbsent(ids.optString(j), name)
            }
        }
        val now = Instant.now().truncatedTo(ChronoUnit.HOURS)
        val epgQuery = "&epg_duration_minutes=${EPG_HOURS * 60}&epg_starts_at=${enc(stamp(now))}" +
            "&epg_ends_at=${enc(stamp(now.plus(EPG_HOURS + 1, ChronoUnit.HOURS)))}"
        val channels = ArrayList<TtM3uChannel>()
        val epg = HashMap<String, List<TtProgramme>>()
        var page = 1
        var pages = 1
        while (page <= pages && page <= MAX_PAGES) {
            val json = JSONObject(get("$API/live_channels?$QUERY&per_page=$PER_PAGE&page=$page$epgQuery"))
            pages = json.optJSONObject("meta")?.optJSONObject("pagination")?.optInt("total_pages", 1) ?: 1
            val data = json.optJSONArray("data") ?: break
            for (i in 0 until data.length()) {
                val c = data.optJSONObject(i) ?: continue
                val id = c.optString("id").takeIf { it.isNotBlank() } ?: continue
                val language = c.optJSONObject("labels")?.optJSONArray("languages")?.optJSONObject(0)?.optString("id")?.takeIf { it.isNotBlank() } ?: "MIS"
                val url = "$CHANNEL_PREFIX$id/$language"
                val images = c.optJSONObject("images")
                channels += TtM3uChannel(
                    name = c.optString("title").ifBlank { id },
                    url = url,
                    // weißes Logo auf durchsichtigem Grund (passt zur dunklen Liste)
                    logo = listOf("artwork_negative_webp", "artwork_negative", "artwork").firstNotNullOfOrNull { k ->
                        images?.optString(k)?.takeIf { it.startsWith("http") }
                    },
                    group = categoryOf[id] ?: c.optJSONObject("labels")?.optJSONArray("tags")?.optJSONObject(0)?.optString("name")?.takeIf { it.isNotBlank() },
                    number = c.optInt("channel_number", 0),
                    tvgId = id,
                    tvgName = c.optString("title"),
                )
                c.optJSONArray("live_programs")?.let { programmes(it) }?.takeIf { it.isNotEmpty() }?.let { epg[url] = it }
            }
            page++
        }
        if (channels.isEmpty()) error("Rakuten TV: keine Sender")
        // nach Kategorie (Reihenfolge wie bei Rakuten), darin nach Nummer
        val order = categoryOrder.withIndex().associate { it.value to it.index }
        val sorted = channels.sortedWith(compareBy({ order[it.group] ?: Int.MAX_VALUE }, { if (it.number > 0) it.number else Int.MAX_VALUE }))
        TtM3uContent(sorted, emptyList(), epg).let(cache::put)
    }

    private fun programmes(array: JSONArray): List<TtProgramme> = (0 until array.length()).mapNotNull { i ->
        val p = array.optJSONObject(i) ?: return@mapNotNull null
        val start = time(p.optString("starts_at")) ?: return@mapNotNull null
        val stop = time(p.optString("ends_at")) ?: return@mapNotNull null
        val title = p.optString("title").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        TtProgramme(start, stop, title, p.optString("subtitle").takeIf { it.isNotBlank() && it != "null" }, p.optString("description").takeIf { it.isNotBlank() && it != "null" })
    }.sortedBy { it.start }

    /** Stream-Adresse beim Anbieter abrufen (HLS ohne DRM). */
    override suspend fun streamUrl(channelUrl: String): String = withContext(Dispatchers.IO) {
        val (id, language) = channelUrl.removePrefix(CHANNEL_PREFIX).split('/', limit = 2).let { it[0] to (it.getOrNull(1) ?: "MIS") }
        val body = JSONObject()
            .put("audio_language", language)
            .put("audio_quality", "2.0")
            .put("classification_id", 307)
            .put("content_id", id)
            .put("content_type", "live_channels")
            .put("device_serial", "not implemented")
            .put("player", "web:HLS-NONE:NONE")
            .put("strict_video_quality", false)
            .put("subtitle_language", "MIS")
            .put("video_type", "stream")
        val address = "$API/avod/streamings?$QUERY&device_stream_audio_quality=2.0&device_stream_hdr_type=NONE" +
            "&device_stream_video_quality=FHD&disable_dash_legacy_packages=false"
        val json = JSONObject(post(address, body.toString()))
        json.optJSONObject("data")?.optJSONArray("stream_infos")?.optJSONObject(0)?.optString("url")?.takeIf { it.startsWith("http") }
            ?: error("Rakuten TV: kein Stream (${json.optJSONArray("errors")?.optJSONObject(0)?.optString("code")})")
    }

    private fun get(address: String): String = String(TtM3u.download(address), Charsets.UTF_8)

    private fun post(address: String, body: String): String {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("Accept", "application/json")
        try {
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: error("HTTP $code")
        } finally {
            connection.disconnect()
        }
    }

    private fun time(text: String): Long? = runCatching { java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()

    /** Zeit wie die Webseite sie schickt (mit Millisekunden, sonst lehnt die Schnittstelle ab). */
    private fun stamp(t: Instant) = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(java.time.ZoneOffset.UTC).format(t)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
