package org.jellyfin.androidtv.tt

import android.content.Context
import android.util.Log
import android.util.Xml
import androidx.compose.ui.graphics.Color
import androidx.media3.common.MimeTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.R
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream

/** Eigene M3U-Liste (Name + Adresse). */
data class TtM3uList(val name: String, val url: String)

/**
 * Tuner-Tags: reiner IPTV-Player – eigene M3U-Listen ohne Jellyfin-Server (wie „TV-Listen (M3U)“ in der
 * Android-Auto-App). Gruppen der Liste (group-title) erscheinen als Kategorien, das Programm kommt aus der
 * EPG-Adresse im Listenkopf (url-tvg / x-tvg-url). Gespielt wird direkt von der Adresse des Senders.
 */
object TtM3uTv : TtFastProvider {
	private const val LOG_TAG = "TtM3uTv"
	private const val PREFS = "tt_m3u"
	private const val KEY = "lists"
	private const val MAX_LIST_BYTES = 30 * 1024 * 1024
	private const val MAX_EPG_BYTES = 80 * 1024 * 1024
	private const val TIMEOUT_MS = 20_000
	private const val EPG_CACHE_MS = 6 * 60 * 60 * 1000L
	private const val PAST_MS = 2 * 60 * 60 * 1000L
	private const val FUTURE_MS = 24 * 60 * 60 * 1000L

	/** Kennung beim Abruf: viele IPTV-Anbieter lassen nur bekannte Player zu. */
	private const val VLC_AGENT = "VLC/3.0.21 LibVLC/3.0.21"

	override val title = "TV-Listen"
	override val logo = R.drawable.ic_tt_m3u_logo
	override val logoBackground = Color(0xFF0F766E)
	override val logoWidth get() = 24
	override val logoHeight get() = 22
	override val userAgent get() = VLC_AGENT

	private var appContext: Context? = null
	private val _lists = MutableStateFlow<List<TtM3uList>>(emptyList())

	/** Gespeicherte Listen (ändert sich beim Hinzufügen/Löschen – auch über die Eingabeseite am Handy). */
	val lists: StateFlow<List<TtM3uList>> get() = _lists

	/** Sender-ID -> Stream-Adresse der zuletzt geladenen Listen. */
	@Volatile
	private var urls: Map<String, String> = emptyMap()

	fun init(context: Context) {
		if (appContext != null) return
		appContext = context.applicationContext
		_lists.value = read(context.applicationContext)
	}

	fun add(context: Context, list: TtM3uList) {
		init(context)
		save(context, _lists.value + list)
	}

	fun remove(context: Context, index: Int) {
		init(context)
		save(context, _lists.value.filterIndexed { i, _ -> i != index })
	}

	private fun read(context: Context): List<TtM3uList> {
		val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
		return runCatching {
			val array = JSONArray(raw)
			(0 until array.length()).map { i -> array.getJSONObject(i).let { TtM3uList(it.getString("name"), it.getString("url")) } }
		}.getOrDefault(emptyList())
	}

	private fun save(context: Context, lists: List<TtM3uList>) {
		val array = JSONArray()
		lists.forEach { array.put(JSONObject().put("name", it.name).put("url", it.url)) }
		context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, array.toString()).apply()
		_lists.value = lists
	}

	// ---------- Laden ----------

	override suspend fun load(): List<PlutoChannel> = withContext(Dispatchers.IO) {
		val lists = _lists.value
		if (lists.isEmpty()) return@withContext emptyList()
		val result = ArrayList<PlutoChannel>()
		val ids = HashMap<String, String>()
		var failures = 0
		for (list in lists) {
			runCatching {
				val text = String(download(list.url, MAX_LIST_BYTES), Charsets.UTF_8)
				val channels = parse(text)
				val epg = loadEpg(epgUrls(text), channels)
				for (c in channels) {
					// mehrere Listen: Listenname vor der Gruppe, damit gleich benannte Gruppen getrennt bleiben
					val group = c.group ?: "Alle Sender"
					val category = if (lists.size > 1) "${list.name} · $group" else group
					val id = "m3u:" + sha1("${list.url}|${c.url}").take(16)
					if (id in ids) continue
					ids[id] = c.url
					result += PlutoChannel(id, c.name, c.number, category, c.logo, epg[c.url].orEmpty())
				}
			}.onFailure {
				failures++
				Log.w(LOG_TAG, "Liste ${list.name} nicht ladbar", it)
			}
		}
		// keine einzige Liste erreichbar -> Fehler (Bildschirm bietet „Erneut versuchen“)
		if (failures == lists.size) error("Keine Liste erreichbar")
		urls = ids
		result
	}

	override suspend fun streamUrl(channelId: String): String = urls[channelId] ?: error("Sender unbekannt")

	/** HLS am Namen erkennen; sonst (MPEG-TS u. a.) erkennt der Player die Art selbst. */
	override fun mimeType(url: String): String? {
		val path = url.substringBefore('?').lowercase()
		return when {
			path.endsWith(".m3u8") || path.contains("/hls") -> MimeTypes.APPLICATION_M3U8
			else -> null
		}
	}

	// ---------- M3U ----------

	private data class Entry(
		val name: String,
		val url: String,
		val logo: String?,
		val group: String?,
		val number: Int,
		val tvgId: String?,
		val tvgName: String?,
	)

	private val ATTRIBUTE = Regex("""([\w-]+)="([^"]*)"""")

	/** EPG-Adressen aus der Kopfzeile (#EXTM3U url-tvg="…" bzw. x-tvg-url="…", auch mehrere mit Komma). */
	private fun epgUrls(text: String): List<String> {
		val header = text.removePrefix("\uFEFF").lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return emptyList()
		if (!header.startsWith("#EXTM3U", ignoreCase = true)) return emptyList()
		return ATTRIBUTE.findAll(header)
			.filter { it.groupValues[1].lowercase() in setOf("url-tvg", "x-tvg-url", "tvg-url") }
			.flatMap { it.groupValues[2].split(',').asSequence() }
			.map { it.trim() }
			.filter { it.startsWith("http", ignoreCase = true) }
			.distinct()
			.toList()
	}

	private fun parse(text: String): List<Entry> {
		val result = ArrayList<Entry>()
		var name: String? = null
		var logo: String? = null
		var group: String? = null
		var tvgId: String? = null
		var tvgName: String? = null
		var number: Int? = null
		for (raw in text.removePrefix("\uFEFF").lineSequence()) {
			val line = raw.trim()
			when {
				line.startsWith("#EXTINF", ignoreCase = true) -> {
					val attributes = ATTRIBUTE.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
					// Name steht nach dem ersten Komma außerhalb der Anführungszeichen (darf selbst Kommas enthalten)
					val comma = firstCommaOutsideQuotes(line)
					name = (if (comma >= 0) line.substring(comma + 1).trim() else "").ifBlank { attributes["tvg-name"] }
					logo = attributes["tvg-logo"]?.ifBlank { null }
					group = attributes["group-title"]?.ifBlank { null }
					tvgId = attributes["tvg-id"]?.ifBlank { null }
					tvgName = attributes["tvg-name"]?.ifBlank { null }
					number = (attributes["tvg-chno"] ?: attributes["channel-number"])?.trim()?.toIntOrNull()
				}
				line.startsWith("#EXTGRP:", ignoreCase = true) -> group = line.substringAfter(':').trim().ifBlank { null }
				line.isEmpty() || line.startsWith("#") -> Unit
				else -> {
					result += Entry(
						name = name ?: line.substringAfterLast('/').substringBefore('?'),
						url = line,
						logo = logo,
						group = group,
						number = number ?: (result.size + 1),
						tvgId = tvgId,
						tvgName = tvgName,
					)
					name = null; logo = null; group = null; tvgId = null; tvgName = null; number = null
				}
			}
		}
		return result
	}

	private fun firstCommaOutsideQuotes(line: String): Int {
		var quoted = false
		line.forEachIndexed { i, c -> if (c == '"') quoted = !quoted else if (c == ',' && !quoted) return i }
		return -1
	}

	// ---------- EPG (XMLTV) ----------

	private val withOffset = DateTimeFormatter.ofPattern("yyyyMMddHHmmss Z")
	private val plain = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")

	/**
	 * Programm je Stream-Adresse. Die Datei (oft gepackt, > 10 MB) wird beim Lesen zerlegt; behalten werden nur die
	 * Sender der Liste und jetzt −2 h … +24 h. Ergebnis 6 h zwischengespeichert.
	 */
	private fun loadEpg(epgUrls: List<String>, channels: List<Entry>): Map<String, List<PlutoProgramme>> {
		if (epgUrls.isEmpty() || channels.isEmpty()) return emptyMap()
		val cache = appContext?.let { cacheFile(it, epgUrls, channels) }
		cache?.let { readCache(it) }?.let { return it }
		val now = System.currentTimeMillis()
		val byId = HashMap<String, MutableList<PlutoProgramme>>()
		val names = HashMap<String, String>()
		for (url in epgUrls) {
			runCatching { open(download(url, MAX_EPG_BYTES)).use { parseEpg(it, now, byId, names) } }
				.onFailure { Log.w(LOG_TAG, "EPG ${url.substringBefore('?')} nicht lesbar", it) }
		}
		// EPG-Sender je M3U-Sender: tvg-id, sonst gleicher Name
		val byName = names.entries.associate { (id, name) -> key(name) to id }
		val result = HashMap<String, List<PlutoProgramme>>()
		for (c in channels) {
			val id = c.tvgId?.takeIf { it in byId }
				?: c.tvgId?.let { byName[key(it)] }
				?: (c.tvgName ?: c.name).let { byName[key(it)] }
				?: continue
			byId[id]?.let { list -> result[c.url] = list.sortedBy { it.start } }
		}
		Log.i(LOG_TAG, "EPG: ${result.size} von ${channels.size} Sendern mit Programm")
		cache?.let { writeCache(it, result) }
		return result
	}

	private fun key(name: String) = name.lowercase().replace(Regex("""\(.*?\)|\bhd\b|[^a-z0-9]"""), "")

	private fun open(bytes: ByteArray): InputStream {
		val raw = ByteArrayInputStream(bytes)
		return if (bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) GZIPInputStream(raw, 64 * 1024) else raw
	}

	private fun time(text: String?): Long? {
		val t = text?.trim() ?: return null
		return runCatching { OffsetDateTime.parse(t, withOffset).toInstant().toEpochMilli() }.getOrNull()
			?: runCatching { LocalDateTime.parse(t.take(14), plain).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
	}

	private fun parseEpg(input: InputStream, now: Long, byId: MutableMap<String, MutableList<PlutoProgramme>>, names: MutableMap<String, String>) {
		val p = Xml.newPullParser()
		p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
		p.setInput(input, null)
		var channelId: String? = null
		var start = 0L
		var stop = 0L
		var title: String? = null
		var subTitle: String? = null
		var desc: String? = null
		var inProgramme = false
		var event = p.eventType
		while (event != XmlPullParser.END_DOCUMENT) {
			if (event == XmlPullParser.START_TAG) {
				when (p.name) {
					"channel" -> channelId = p.getAttributeValue(null, "id")
					"display-name" -> if (!inProgramme) {
						val id = channelId
						val name = p.nextText()
						if (id != null && id !in names) names[id] = name
					}
					"programme" -> {
						val s = time(p.getAttributeValue(null, "start"))
						val e = time(p.getAttributeValue(null, "stop"))
						channelId = p.getAttributeValue(null, "channel")
						inProgramme = s != null && e != null && e > now - PAST_MS && s < now + FUTURE_MS
						start = s ?: 0
						stop = e ?: 0
						title = null; subTitle = null; desc = null
					}
					"title" -> if (inProgramme && title == null) title = p.nextText().ttEpgText()
					"sub-title" -> if (inProgramme && subTitle == null) subTitle = p.nextText().ttEpgText()
					"desc" -> if (inProgramme && desc == null) desc = p.nextText().ttEpgText()
				}
			} else if (event == XmlPullParser.END_TAG && p.name == "programme") {
				val id = channelId
				val t = title
				if (inProgramme && id != null && !t.isNullOrBlank()) {
					byId.getOrPut(id) { ArrayList() } += PlutoProgramme(start, stop, t.trim(), subTitle?.trim()?.ifBlank { null }, desc?.trim()?.ifBlank { null })
				}
				inProgramme = false
			}
			event = p.next()
		}
	}

	private fun cacheFile(context: Context, urls: List<String>, channels: List<Entry>): File {
		val key = (urls + channels.map { "${it.url}|${it.tvgId}|${it.name}" }).joinToString("\n")
		return File(File(context.cacheDir, "tt-m3u-epg").apply { mkdirs() }, sha1(key) + ".json")
	}

	private fun readCache(file: File): Map<String, List<PlutoProgramme>>? = runCatching {
		if (!file.exists() || System.currentTimeMillis() - file.lastModified() > EPG_CACHE_MS) return null
		val root = JSONObject(file.readText())
		root.keys().asSequence().associateWith { url ->
			val array = root.getJSONArray(url)
			(0 until array.length()).map { i ->
				val o = array.getJSONObject(i)
				PlutoProgramme(o.getLong("s"), o.getLong("e"), o.getString("t"), o.optString("st").ifBlank { null }, o.optString("d").ifBlank { null })
			}
		}
	}.getOrNull()

	private fun writeCache(file: File, data: Map<String, List<PlutoProgramme>>) {
		runCatching {
			val root = JSONObject()
			data.forEach { (url, list) ->
				root.put(url, JSONArray().apply {
					list.forEach { p -> put(JSONObject().put("s", p.start).put("e", p.stop).put("t", p.title).put("st", p.subtitle ?: "").put("d", p.description ?: "")) }
				})
			}
			file.writeText(root.toString())
		}.onFailure { Log.w(LOG_TAG, "EPG-Zwischenspeicher", it) }
	}

	// ---------- Netz ----------

	/** Adresse abrufen (Weiterleitungen auch zwischen http und https), höchstens [max] Bytes. */
	private fun download(address: String, max: Int): ByteArray {
		var url = URL(address)
		repeat(5) {
			val connection = url.openConnection() as HttpURLConnection
			connection.connectTimeout = TIMEOUT_MS
			connection.readTimeout = TIMEOUT_MS
			connection.instanceFollowRedirects = false
			connection.setRequestProperty("User-Agent", VLC_AGENT)
			try {
				val code = connection.responseCode
				if (code in 300..399) {
					url = URL(url, connection.getHeaderField("Location") ?: error("Weiterleitung ohne Ziel"))
					return@repeat
				}
				if (code !in 200..299) error("HTTP $code")
				connection.inputStream.use { input ->
					val out = java.io.ByteArrayOutputStream()
					val buffer = ByteArray(64 * 1024)
					while (out.size() < max) {
						val n = input.read(buffer, 0, minOf(buffer.size, max - out.size()))
						if (n < 0) break
						out.write(buffer, 0, n)
					}
					return out.toByteArray()
				}
			} finally {
				connection.disconnect()
			}
		}
		error("Zu viele Weiterleitungen")
	}

	private fun sha1(text: String) = MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}

/**
 * EPG-Text bereinigen: manche XMLTV-Quellen (z. B. epgshare01) liefern Zeilenumbrüche als Text „\\n“ statt als echten
 * Umbruch – sonst stünde „\\n\\n“ mitten in der Beschreibung.
 */
internal fun String.ttEpgText(): String =
	replace("\\r\\n", "\n").replace("\\n", "\n").replace("\\t", " ").trim()
