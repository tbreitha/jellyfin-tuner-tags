package org.jellyfin.mobile.tt.auto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * Tuner-Tags: Samsung TV Plus (Deutschland) als eingebaute TV-Liste (Adresse „samsung:de“).
 *
 * Senderliste und Programm der nächsten Stunden kommen aus der öffentlich gepflegten Liste von i.mjh.nz
 * (Matt Huisman, wird laufend aus Samsungs Schnittstelle erneuert). Der Stream eines Senders liegt hinter einer
 * Weiterleitung (jmp2.uk/stvp-<id>), die erst beim Abspielen aufgelöst wird – die Ziele (meist Funke-Playout)
 * ändern sich. Sender mit DRM (license_url) bleiben draußen.
 */
object TtSamsung : TtFastSource {
    const val LIST_URL = "samsung:de"
    const val LIST_NAME = "Samsung TV Plus"
    override val listUrl = LIST_URL
    override val listName = LIST_NAME

    private const val CHANNEL_PREFIX = "samsung:channel/"
    private const val REGION = "de"
    private const val DATA_URL = "https://raw.githubusercontent.com/matthuisman/i.mjh.nz/master/SamsungTVPlus/.channels.json.gz"
    private const val STREAM_URL = "https://jmp2.uk/stvp-"
    private const val USER_AGENT = "okhttp/4.12.0"
    private const val MAX_BYTES = 8 * 1024 * 1024

    /** Letzte Sendung ohne Nachfolger: so lange annehmen. */
    private const val LAST_PROGRAMME_MS = 60 * 60_000L

    private val cache = TtFastCache()

    override fun isList(url: String): Boolean = url.equals(LIST_URL, ignoreCase = true)
    override fun isChannel(url: String): Boolean = url.startsWith(CHANNEL_PREFIX)

    override suspend fun cached(maxAgeMs: Long): TtM3uContent = cache.get(maxAgeMs) ?: load()

    override suspend fun load(): TtM3uContent = withContext(Dispatchers.IO) {
        val gz = TtM3u.download(DATA_URL, MAX_BYTES)
        val text = GZIPInputStream(gz.inputStream()).bufferedReader(Charsets.UTF_8).use { it.readText() }
        parse(text).let(cache::put)
    }

    /** Liste von i.mjh.nz zerlegen (Region Deutschland). */
    internal fun parse(json: String): TtM3uContent {
        val region = JSONObject(json).optJSONObject("regions")?.optJSONObject(REGION) ?: error("Samsung TV Plus: keine Sender für $REGION")
        val list = region.optJSONObject("channels") ?: error("Samsung TV Plus: keine Sender")
        val channels = ArrayList<TtM3uChannel>()
        val epg = HashMap<String, List<TtProgramme>>()
        for (id in list.keys()) {
            val c = list.optJSONObject(id) ?: continue
            if (c.optString("license_url").isNotBlank()) continue
            val url = CHANNEL_PREFIX + id
            channels += TtM3uChannel(
                name = c.optString("name").ifBlank { id },
                url = url,
                logo = c.optString("logo").takeIf { it.isNotBlank() },
                group = c.optString("group").takeIf { it.isNotBlank() },
                number = c.optInt("chno", 0),
                tvgId = id,
                tvgName = c.optString("name"),
            )
            c.optJSONArray("programs")?.let { programmes(it) }?.takeIf { it.isNotEmpty() }?.let { epg[url] = it }
        }
        return TtM3uContent(channels.sortedBy { if (it.number > 0) it.number else Int.MAX_VALUE }, emptyList(), epg)
    }

    /** Sendungen als [Start (Sekunden), Titel]; Ende = Beginn der nächsten. */
    private fun programmes(array: JSONArray): List<TtProgramme> {
        val starts = (0 until array.length()).mapNotNull { i ->
            val p = array.optJSONArray(i) ?: return@mapNotNull null
            val start = p.optLong(0, 0) * 1000
            val title = p.optString(1).takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (start <= 0) null else start to title
        }.sortedBy { it.first }
        return starts.mapIndexed { i, (start, title) ->
            val stop = starts.getOrNull(i + 1)?.first ?: (start + LAST_PROGRAMME_MS)
            TtProgramme(start, stop, title, null, null)
        }
    }

    /** Weiterleitung auflösen; klappt das nicht, bekommt der Player die Weiterleitung selbst. */
    override suspend fun streamUrl(channelUrl: String): String = withContext(Dispatchers.IO) {
        val start = STREAM_URL + channelUrl.removePrefix(CHANNEL_PREFIX)
        runCatching {
            val connection = URL(start).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", USER_AGENT)
            try {
                val code = connection.responseCode
                if (code in 300..399) connection.getHeaderField("Location")?.let { URL(URL(start), it).toString() } else null
            } finally {
                connection.disconnect()
            }
        }.onFailure { Timber.w(it, "Samsung TV Plus Weiterleitung") }.getOrNull() ?: start
    }
}
