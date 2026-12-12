package org.jellyfin.androidtv.tt

import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.R
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.zip.GZIPInputStream

/**
 * Tuner-Tags: kostenloses Senderangebot ohne Jellyfin-Server (Pluto TV, Samsung TV Plus, Rakuten TV) – Kategorien,
 * Sender mit Programm, Stream-Adresse erst beim Abspielen. Alle nutzen denselben Bildschirm (Kategorien links,
 * Sender rechts, Vollbild-Player).
 */
interface TtFastProvider {
	/** Name (Leiste, Meldungen). */
	val title: String

	/** Original-Logo (Vektor) und Hintergrundfarbe der kleinen Logo-Kachel; Breite/Höhe des Logos in dp. */
	val logo: Int
	val logoBackground: Color
	val logoWidth: Int get() = 29
	val logoHeight: Int get() = 22

	/** Logo für die Kachel in der oberen Leiste (gleich große Kacheln; breite Schriftzüge passen dort nicht). */
	val barLogo: Int get() = logo
	val barLogoWidth: Int get() = logoWidth
	val barLogoHeight: Int get() = logoHeight

	val userAgent: String get() = TtPluto.USER_AGENT

	/** Senderliste und Programm so oft neu laden. */
	val reloadMs: Long get() = 2 * 60 * 60_000L

	suspend fun load(): List<PlutoChannel>
	suspend fun streamUrl(channelId: String): String

	/** Nach einem Abspielfehler: Sitzung o. ä. verwerfen (nächster Versuch holt alles neu). */
	suspend fun invalidateSession() = Unit

	/** Art des Streams für den Player (null = am Inhalt erkennen lassen). Die festen Angebote liefern HLS. */
	fun mimeType(url: String): String? = androidx.media3.common.MimeTypes.APPLICATION_M3U8
}

/** Kleine Helfer für die Abrufe der Anbieter. */
internal object TtFastHttp {
	fun get(url: String, userAgent: String = TtPluto.USER_AGENT, max: Int = 16 * 1024 * 1024): ByteArray {
		var address = URL(url)
		repeat(5) {
			val conn = address.openConnection() as HttpURLConnection
			try {
				conn.connectTimeout = 15_000
				conn.readTimeout = 20_000
				conn.instanceFollowRedirects = false
				conn.setRequestProperty("User-Agent", userAgent)
				val code = conn.responseCode
				if (code in 300..399) {
					address = URL(address, conn.getHeaderField("Location") ?: error("HTTP $code ohne Ziel"))
					return@repeat
				}
				if (code !in 200..299) error("HTTP $code")
				return conn.inputStream.use { input ->
					val out = java.io.ByteArrayOutputStream()
					val buf = ByteArray(64 * 1024)
					while (out.size() < max) {
						val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n)
					}
					out.toByteArray()
				}
			} finally {
				conn.disconnect()
			}
		}
		error("Zu viele Weiterleitungen")
	}

	fun text(url: String, userAgent: String = TtPluto.USER_AGENT) = String(get(url, userAgent), Charsets.UTF_8)

	fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}

/**
 * Tuner-Tags: Samsung TV Plus (Deutschland) – Senderliste und Programm aus der öffentlich gepflegten Liste von i.mjh.nz,
 * Stream über die Weiterleitung jmp2.uk/stvp-<id> (erst beim Abspielen aufgelöst). Sender mit DRM bleiben draußen.
 * Portierung aus der Watchify-App für Android Auto.
 */
object TtSamsungTv : TtFastProvider {
	override val title = "Samsung TV Plus"
	override val logo = R.drawable.ic_tt_samsung_logo
	override val logoBackground = Color.White
	override val userAgent = "okhttp/4.12.0"

	private const val DATA_URL = "https://raw.githubusercontent.com/matthuisman/i.mjh.nz/master/SamsungTVPlus/.channels.json.gz"
	private const val STREAM_URL = "https://jmp2.uk/stvp-"
	private const val LAST_PROGRAMME_MS = 60 * 60_000L

	override suspend fun load(): List<PlutoChannel> = withContext(Dispatchers.IO) {
		val gz = TtFastHttp.get(DATA_URL)
		val json = GZIPInputStream(gz.inputStream()).bufferedReader(Charsets.UTF_8).use { it.readText() }
		val list = JSONObject(json).optJSONObject("regions")?.optJSONObject("de")?.optJSONObject("channels") ?: error("Samsung TV Plus: keine Sender")
		val channels = ArrayList<PlutoChannel>()
		for (id in list.keys()) {
			val c = list.optJSONObject(id) ?: continue
			if (c.optString("license_url").isNotBlank()) continue
			channels += PlutoChannel(
				id = id,
				name = c.optString("name").ifBlank { id },
				number = c.optInt("chno", 0),
				category = c.optString("group").ifBlank { "Sonstiges" },
				logo = c.optString("logo").takeIf { it.startsWith("http") },
				programmes = c.optJSONArray("programs")?.let(::programmes).orEmpty(),
			)
		}
		channels.sortedBy { if (it.number > 0) it.number else Int.MAX_VALUE }
	}

	/** Sendungen als [Start (Sekunden), Titel]; Ende = Beginn der nächsten. */
	private fun programmes(array: JSONArray): List<PlutoProgramme> {
		val starts = (0 until array.length()).mapNotNull { i ->
			val p = array.optJSONArray(i) ?: return@mapNotNull null
			val start = p.optLong(0, 0) * 1000
			val title = p.optString(1).takeIf { it.isNotBlank() } ?: return@mapNotNull null
			if (start <= 0) null else start to title
		}.sortedBy { it.first }
		return starts.mapIndexed { i, (start, title) ->
			PlutoProgramme(start, starts.getOrNull(i + 1)?.first ?: (start + LAST_PROGRAMME_MS), title, null, null)
		}
	}

	/** Weiterleitung auflösen; klappt das nicht, bekommt der Player die Weiterleitung selbst. */
	override suspend fun streamUrl(channelId: String): String = withContext(Dispatchers.IO) {
		val start = STREAM_URL + channelId
		runCatching {
			val conn = URL(start).openConnection() as HttpURLConnection
			try {
				conn.connectTimeout = 15_000
				conn.readTimeout = 15_000
				conn.instanceFollowRedirects = false
				conn.setRequestProperty("User-Agent", userAgent)
				if (conn.responseCode in 300..399) conn.getHeaderField("Location")?.let { URL(URL(start), it).toString() } else null
			} finally {
				conn.disconnect()
			}
		}.getOrNull() ?: start
	}
}

/**
 * Tuner-Tags: kostenlose Rakuten-TV-Sender (Deutschland) – Senderliste, Kategorien und Programm von gizmo.rakuten.tv,
 * Stream-Adresse (HLS ohne DRM) erst beim Abspielen (avod/streamings). Portierung aus der Watchify-App für Android Auto.
 */
object TtRakutenTv : TtFastProvider {
	override val title = "Rakuten TV"
	override val logo = R.drawable.ic_tt_rakuten_logo
	override val logoBackground = Color(0xFFBF0000)
	override val logoWidth = 52
	override val logoHeight = 12
	override val reloadMs = 60 * 60_000L

	private const val API = "https://gizmo.rakuten.tv/v3"
	private const val QUERY = "classification_id=307&device_identifier=web&locale=de&market_code=de"
	private const val PER_PAGE = 50
	private const val EPG_HOURS = 4L

	/** Sender-ID -> Tonsprache (für den Stream-Abruf). */
	private val languages = HashMap<String, String>()

	override suspend fun load(): List<PlutoChannel> = withContext(Dispatchers.IO) {
		val categoryOf = HashMap<String, String>()
		val order = ArrayList<String>()
		runCatching { JSONObject(TtFastHttp.text("$API/live_channel_categories?$QUERY")).optJSONArray("data") }.getOrNull()?.let { cats ->
			for (i in 0 until cats.length()) {
				val c = cats.optJSONObject(i) ?: continue
				val name = c.optString("name").takeIf { it.isNotBlank() } ?: continue
				order += name
				val ids = c.optJSONArray("live_channels") ?: continue
				for (j in 0 until ids.length()) categoryOf.putIfAbsent(ids.optString(j), name)
			}
		}
		val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
		val now = Instant.now().truncatedTo(ChronoUnit.HOURS)
		val epg = "&epg_duration_minutes=${EPG_HOURS * 60}&epg_starts_at=${TtFastHttp.enc(stamp.format(now))}" +
			"&epg_ends_at=${TtFastHttp.enc(stamp.format(now.plus(EPG_HOURS + 1, ChronoUnit.HOURS)))}"
		val channels = ArrayList<PlutoChannel>()
		var page = 1
		var pages = 1
		while (page <= pages && page <= 10) {
			val json = JSONObject(TtFastHttp.text("$API/live_channels?$QUERY&per_page=$PER_PAGE&page=$page$epg"))
			pages = json.optJSONObject("meta")?.optJSONObject("pagination")?.optInt("total_pages", 1) ?: 1
			val data = json.optJSONArray("data") ?: break
			for (i in 0 until data.length()) {
				val c = data.optJSONObject(i) ?: continue
				val id = c.optString("id").takeIf { it.isNotBlank() } ?: continue
				languages[id] = c.optJSONObject("labels")?.optJSONArray("languages")?.optJSONObject(0)?.optString("id")?.takeIf { it.isNotBlank() } ?: "MIS"
				val images = c.optJSONObject("images")
				channels += PlutoChannel(
					id = id,
					name = c.optString("title").ifBlank { id },
					number = c.optInt("channel_number", 0),
					category = categoryOf[id] ?: c.optJSONObject("labels")?.optJSONArray("tags")?.optJSONObject(0)?.optString("name")?.takeIf { it.isNotBlank() } ?: "Sonstiges",
					// weißes Logo auf durchsichtigem Grund (passt zur dunklen Liste)
					logo = listOf("artwork_negative_webp", "artwork_negative", "artwork").firstNotNullOfOrNull { k -> images?.optString(k)?.takeIf { it.startsWith("http") } },
					programmes = c.optJSONArray("live_programs")?.let(::programmes).orEmpty(),
				)
			}
			page++
		}
		if (channels.isEmpty()) error("Rakuten TV: keine Sender")
		val rank = order.withIndex().associate { it.value to it.index }
		channels.sortedWith(compareBy({ rank[it.category] ?: Int.MAX_VALUE }, { if (it.number > 0) it.number else Int.MAX_VALUE }))
	}

	private fun programmes(array: JSONArray): List<PlutoProgramme> = (0 until array.length()).mapNotNull { i ->
		val p = array.optJSONObject(i) ?: return@mapNotNull null
		val start = time(p.optString("starts_at")) ?: return@mapNotNull null
		val stop = time(p.optString("ends_at")) ?: return@mapNotNull null
		val title = p.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: return@mapNotNull null
		PlutoProgramme(start, stop, title, p.optString("subtitle").takeIf { it.isNotBlank() && it != "null" },
			p.optString("description").takeIf { it.isNotBlank() && it != "null" })
	}.sortedBy { it.start }

	private fun time(s: String): Long? = runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()

	override suspend fun streamUrl(channelId: String): String = withContext(Dispatchers.IO) {
		val body = JSONObject()
			.put("audio_language", languages[channelId] ?: "MIS").put("audio_quality", "2.0").put("classification_id", 307)
			.put("content_id", channelId).put("content_type", "live_channels").put("device_serial", "not implemented")
			.put("player", "web:HLS-NONE:NONE").put("strict_video_quality", false).put("subtitle_language", "MIS").put("video_type", "stream")
		val conn = URL("$API/avod/streamings?$QUERY&device_stream_audio_quality=2.0&device_stream_hdr_type=NONE&device_stream_video_quality=FHD&disable_dash_legacy_packages=false")
			.openConnection() as HttpURLConnection
		val text = try {
			conn.connectTimeout = 15_000
			conn.readTimeout = 15_000
			conn.requestMethod = "POST"
			conn.doOutput = true
			conn.setRequestProperty("Content-Type", "application/json")
			conn.setRequestProperty("Accept", "application/json")
			conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
			val code = conn.responseCode
			(if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
		} finally {
			conn.disconnect()
		}
		JSONObject(text).optJSONObject("data")?.optJSONArray("stream_infos")?.optJSONObject(0)?.optString("url")?.takeIf { it.startsWith("http") }
			?: error("Rakuten TV: kein Stream")
	}
}
