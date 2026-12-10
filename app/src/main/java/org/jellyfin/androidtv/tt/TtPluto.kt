package org.jellyfin.androidtv.tt

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.R
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.util.UUID

/** Eine Sendung im Pluto-Programm (Zeiten in ms seit 1970). */
data class PlutoProgramme(
	val start: Long,
	val stop: Long,
	val title: String,
	val subtitle: String?,
	val description: String?,
)

/** Ein Pluto-Sender mit dem Programm der nächsten Stunden. */
data class PlutoChannel(
	val id: String,
	val name: String,
	val number: Int,
	val category: String,
	val logo: String?,
	val programmes: List<PlutoProgramme>,
) {
	/** Laufende und nächste Sendung zum Zeitpunkt [now]. */
	fun nowNext(now: Long = System.currentTimeMillis()): Pair<PlutoProgramme?, PlutoProgramme?> {
		val current = programmes.firstOrNull { now >= it.start && now < it.stop }
		val next = programmes.firstOrNull { it.start >= (current?.stop ?: now) }
		return current to next
	}
}

/**
 * Tuner-Tags: Pluto TV direkt von Pluto – ohne Jellyfin-Server (Portierung aus der Android-Auto-App).
 *
 * Senderliste samt Programm kommt von api.pluto.tv (deutsche Sender per IP-Standort). Die Streams spielen nur mit einer
 * Sitzung, wie sie auch der Pluto-Webplayer holt (boot.pluto.tv, gilt einige Stunden) – sonst liefert Pluto nur eine
 * Sperrtafel. Die echte Stream-Adresse wird deshalb erst beim Abspielen mit gültiger Sitzung gebaut.
 */
object TtPluto : TtFastProvider {
	override val title = "Pluto TV"
	override val logo = R.drawable.ic_tt_pluto_logo
	override val logoBackground = PlutoGelb
	override val userAgent = USER_AGENT
	override val reloadMs = RELOAD_MS

	/** Programm deckt so viele Stunden ab; nachgeladen wird alle [RELOAD_MS]. */
	private const val EPG_HOURS = 3L
	const val RELOAD_MS = 2 * 60 * 60_000L

	/** Sitzung erst kurz vor Ablauf erneuern (Pluto nennt die Gültigkeit in refreshInSec). */
	private const val REFRESH_MARGIN_MS = 10 * 60_000L

	const val USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64; rv:120.0) Gecko/20100101 Firefox/120.0"

	private val clientId = UUID.randomUUID().toString()
	private val mutex = Mutex()
	private var session: Session? = null

	private class Session(val stitcher: String, val params: String, val token: String, val validUntil: Long)

	/** Senderliste mit Programm der nächsten Stunden, sortiert nach Pluto-Nummer. */
	override suspend fun load(): List<PlutoChannel> = withContext(Dispatchers.IO) {
		val now = Instant.now()
		val api = "https://api.pluto.tv/v2/channels?start=${enc(now.toString())}&stop=${enc(now.plusSeconds(EPG_HOURS * 3600).toString())}"
		val array = JSONArray(download(api))
		val channels = ArrayList<PlutoChannel>()
		for (i in 0 until array.length()) {
			val c = array.optJSONObject(i) ?: continue
			val id = c.optString("_id").takeIf { it.isNotBlank() } ?: continue
			if (!c.optBoolean("isStitched", true)) continue
			channels += PlutoChannel(
				id = id,
				name = c.optString("name").ifBlank { id },
				number = c.optInt("number", 0),
				category = c.optString("category").ifBlank { "Sonstiges" },
				logo = (c.optJSONObject("colorLogoPNG") ?: c.optJSONObject("logo"))?.optString("path")?.takeIf { it.isNotBlank() },
				programmes = c.optJSONArray("timelines")?.let { programmes(it) }.orEmpty(),
			)
		}
		channels.sortedBy { if (it.number > 0) it.number else Int.MAX_VALUE }
	}

	/** Stream-Adresse eines Pluto-Senders mit gültiger Sitzung. */
	override suspend fun streamUrl(channelId: String): String = withContext(Dispatchers.IO) {
		val s = session()
		"${s.stitcher}/v2/stitch/hls/channel/$channelId/master.m3u8?${s.params}&jwt=${s.token}&masterJWTPassthrough=true"
	}

	/** Sitzung verwerfen (z. B. nach einem Abspielfehler) – die nächste Stream-Adresse holt eine neue. */
	override suspend fun invalidateSession() = mutex.withLock { session = null }

	private suspend fun session(): Session = mutex.withLock {
		session?.takeIf { System.currentTimeMillis() < it.validUntil }?.let { return it }
		val boot = "https://boot.pluto.tv/v4/start?appName=web&appVersion=9.0.0&deviceVersion=120&deviceModel=web" +
			"&deviceMake=firefox&deviceType=web&clientID=$clientId&clientModelNumber=1.0.0&serverSideAds=false"
		val json = JSONObject(download(boot))
		val token = json.optString("sessionToken").takeIf { it.isNotBlank() } ?: error("Pluto TV: keine Sitzung")
		val stitcher = json.optJSONObject("servers")?.optString("stitcher")?.takeIf { it.isNotBlank() }
			?: "https://cfd-v4-service-channel-stitcher-use1-1.prd.pluto.tv"
		val refreshMs = json.optLong("refreshInSec", 3600) * 1000
		Session(
			stitcher.trimEnd('/'), json.optString("stitcherParams"), token,
			System.currentTimeMillis() + (refreshMs - REFRESH_MARGIN_MS).coerceAtLeast(5 * 60_000L),
		).also { session = it }
	}

	private fun programmes(t: JSONArray): List<PlutoProgramme> = (0 until t.length()).mapNotNull { i ->
		val p = t.optJSONObject(i) ?: return@mapNotNull null
		val start = time(p.optString("start")) ?: return@mapNotNull null
		val stop = time(p.optString("stop")) ?: return@mapNotNull null
		val episode = p.optJSONObject("episode")
		val title = p.optString("title").ifBlank { episode?.optString("name").orEmpty() }
		val sub = episode?.optString("name")?.takeIf { it.isNotBlank() && it != title && !title.contains(it) }
		PlutoProgramme(start, stop, title, sub, episode?.optString("description")?.takeIf { it.isNotBlank() })
	}.sortedBy { it.start }

	private fun download(url: String): String {
		val conn = URL(url).openConnection() as HttpURLConnection
		try {
			conn.connectTimeout = 15_000
			conn.readTimeout = 20_000
			conn.setRequestProperty("User-Agent", USER_AGENT)
			conn.setRequestProperty("Accept", "application/json")
			if (conn.responseCode !in 200..299) error("Pluto TV: HTTP ${conn.responseCode}")
			return conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
		} finally {
			conn.disconnect()
		}
	}

	private fun time(text: String): Long? = runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()

	private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

	/** Kategoriesymbol per Stichwort (wie in der Android-Auto-App); sonst ein Fernseher. */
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

	fun categoryIcon(name: String): Int {
		val n = name.lowercase()
		return CATEGORY_ICONS.firstOrNull { (words, _) -> words.any { it in n } }?.second ?: R.drawable.ic_tt_cat_live_tv
	}
}
