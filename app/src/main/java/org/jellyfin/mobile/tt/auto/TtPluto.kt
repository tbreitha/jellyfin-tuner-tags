package org.jellyfin.mobile.tt.auto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant
import java.util.UUID

/**
 * Tuner-Tags: Pluto TV als eingebaute TV-Liste (Adresse „pluto:de“).
 *
 * Die Senderliste samt Programm kommt von api.pluto.tv. Die Streams spielen nur mit einer Sitzung, wie sie auch der
 * Pluto-Webplayer holt (boot.pluto.tv, gilt einige Stunden) – sonst liefert Pluto nur eine Sperrtafel. Deshalb steht in
 * der Liste nur „pluto:channel/<id>“; die echte Stream-Adresse wird erst beim Abspielen mit frischer Sitzung gebaut.
 */
object TtPluto {
    const val LIST_URL = "pluto:de"
    const val LIST_NAME = "Pluto TV"
    private const val CHANNEL_PREFIX = "pluto:channel/"
    private const val EPG_HOURS = 3L

    /** Sitzung erst kurz vor Ablauf erneuern (Pluto nennt die Gültigkeit in refreshInSec). */
    private const val REFRESH_MARGIN_MS = 10 * 60_000L

    private val clientId = UUID.randomUUID().toString()
    private val mutex = Mutex()
    private var session: Session? = null

    private class Session(val stitcher: String, val params: String, val token: String, val validUntil: Long)

    fun isList(url: String): Boolean = url.startsWith("pluto:", ignoreCase = true) && !isChannel(url)
    fun isChannel(url: String): Boolean = url.startsWith(CHANNEL_PREFIX)

    private var cache: Pair<Long, TtM3uContent>? = null

    /** Senderliste aus dem Zwischenspeicher (für die Sprachsuche), höchstens [maxAgeMs] alt; sonst neu laden. */
    suspend fun cached(maxAgeMs: Long = 30 * 60_000L): TtM3uContent {
        cache?.takeIf { System.currentTimeMillis() - it.first < maxAgeMs }?.let { return it.second }
        return load()
    }

    /** Senderliste mit Programm der nächsten Stunden. */
    suspend fun load(): TtM3uContent = withContext(Dispatchers.IO) {
        val now = Instant.now()
        val api = "https://api.pluto.tv/v2/channels?start=${enc(now.toString())}&stop=${enc(now.plusSeconds(EPG_HOURS * 3600).toString())}"
        val array = JSONArray(String(TtM3u.download(api), Charsets.UTF_8))
        val channels = ArrayList<TtM3uChannel>()
        val epg = HashMap<String, List<TtProgramme>>()
        for (i in 0 until array.length()) {
            val c = array.optJSONObject(i) ?: continue
            val id = c.optString("_id").takeIf { it.isNotBlank() } ?: continue
            if (!c.optBoolean("isStitched", true)) continue
            val url = CHANNEL_PREFIX + id
            channels += TtM3uChannel(
                name = c.optString("name").ifBlank { id },
                url = url,
                logo = (c.optJSONObject("colorLogoPNG") ?: c.optJSONObject("logo"))?.optString("path")?.takeIf { it.isNotBlank() },
                group = c.optString("category").takeIf { it.isNotBlank() },
                number = c.optInt("number", 0),
                tvgId = id,
                tvgName = c.optString("name"),
            )
            c.optJSONArray("timelines")?.let { t -> programmes(t).takeIf { it.isNotEmpty() }?.let { epg[url] = it } }
        }
        TtM3uContent(channels.sortedBy { if (it.number > 0) it.number else Int.MAX_VALUE }, emptyList(), epg)
            .also { cache = System.currentTimeMillis() to it }
    }

    /** Stream-Adresse eines Pluto-Senders mit gültiger Sitzung. */
    suspend fun streamUrl(channelUrl: String): String = withContext(Dispatchers.IO) {
        val id = channelUrl.removePrefix(CHANNEL_PREFIX)
        val s = session()
        "${s.stitcher}/v2/stitch/hls/channel/$id/master.m3u8?${s.params}&jwt=${s.token}&masterJWTPassthrough=true"
    }

    private suspend fun session(): Session = mutex.withLock {
        session?.takeIf { System.currentTimeMillis() < it.validUntil }?.let { return it }
        val boot = "https://boot.pluto.tv/v4/start?appName=web&appVersion=9.0.0&deviceVersion=120&deviceModel=web" +
            "&deviceMake=firefox&deviceType=web&clientID=$clientId&clientModelNumber=1.0.0&serverSideAds=false"
        val json = JSONObject(String(TtM3u.download(boot), Charsets.UTF_8))
        val token = json.optString("sessionToken").takeIf { it.isNotBlank() } ?: error("Pluto TV: keine Sitzung")
        val stitcher = json.optJSONObject("servers")?.optString("stitcher")?.takeIf { it.isNotBlank() }
            ?: "https://cfd-v4-service-channel-stitcher-use1-1.prd.pluto.tv"
        val refreshMs = json.optLong("refreshInSec", 3600) * 1000
        Session(stitcher.trimEnd('/'), json.optString("stitcherParams"), token,
            System.currentTimeMillis() + (refreshMs - REFRESH_MARGIN_MS).coerceAtLeast(5 * 60_000L))
            .also { session = it }
    }

    private fun programmes(t: JSONArray): List<TtProgramme> = (0 until t.length()).mapNotNull { i ->
        val p = t.optJSONObject(i) ?: return@mapNotNull null
        val start = time(p.optString("start")) ?: return@mapNotNull null
        val stop = time(p.optString("stop")) ?: return@mapNotNull null
        val episode = p.optJSONObject("episode")
        val title = p.optString("title").ifBlank { episode?.optString("name").orEmpty() }
        val sub = episode?.optString("name")?.takeIf { it.isNotBlank() && it != title && !title.contains(it) }
        TtProgramme(start, stop, title, sub, episode?.optString("description")?.takeIf { it.isNotBlank() })
    }.sortedBy { it.start }

    private fun time(text: String): Long? = runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
