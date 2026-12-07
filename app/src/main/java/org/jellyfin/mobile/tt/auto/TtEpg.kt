package org.jellyfin.mobile.tt.auto

import android.content.Context
import android.util.Log
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.zip.GZIPInputStream

/** Eine Sendung aus dem EPG (Zeiten in ms seit 1970). */
data class TtProgramme(val start: Long, val stop: Long, val title: String, val subTitle: String?, val desc: String?) {
    private fun local(ms: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault())

    /** Als Jellyfin-Sendung verpackt – Infoleiste und Senderliste zeigen sie dann wie bei Jellyfin-Sendern. */
    fun asItem(): BaseItemDto = BaseItemDto(
        id = UUID.nameUUIDFromBytes("$start$title".toByteArray()),
        type = BaseItemKind.PROGRAM,
        name = title,
        episodeTitle = subTitle,
        overview = desc,
        startDate = local(start),
        endDate = local(stop),
    )
}

/**
 * Tuner-Tags: EPG (XMLTV) für eigene M3U-Listen – Adresse aus dem Listenkopf (url-tvg), Zuordnung über tvg-id
 * bzw. Sendernamen. Die Datei (oft gepackt, > 10 MB) wird beim Lesen zerlegt; behalten werden nur die Sender der
 * Liste und jetzt −2 h … +24 h. Ergebnis 6 h zwischengespeichert (Cache der App), damit nicht jeder Start neu lädt.
 */
object TtEpg {
    private const val LOG_TAG = "TtEpg"
    private const val MAX_EPG_BYTES = 80 * 1024 * 1024
    private const val CACHE_MS = 6 * 60 * 60 * 1000L
    private const val PAST_MS = 2 * 60 * 60 * 1000L
    private const val FUTURE_MS = 24 * 60 * 60 * 1000L
    private val withOffset = DateTimeFormatter.ofPattern("yyyyMMddHHmmss Z")
    private val plain = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")

    /** Sendungen je Sender-Adresse (sortiert); leer, wenn es keinen EPG gibt. */
    suspend fun load(context: Context, urls: List<String>, channels: List<TtM3uChannel>): Map<String, List<TtProgramme>> =
        withContext(Dispatchers.IO) {
            if (urls.isEmpty() || channels.isEmpty()) return@withContext emptyMap()
            val cache = cacheFile(context, urls, channels)
            readCache(cache)?.let { return@withContext it }
            val now = System.currentTimeMillis()
            val byId = HashMap<String, MutableList<TtProgramme>>()
            val names = HashMap<String, String>() // EPG-Sender-ID -> Name (für die Zuordnung ohne tvg-id)
            for (url in urls) {
                runCatching {
                    val bytes = TtM3u.download(url, MAX_EPG_BYTES)
                    open(bytes).use { parse(it, now, byId, names) }
                }.onFailure { Log.w(LOG_TAG, "EPG ${url.substringBefore('?')} nicht lesbar", it) }
            }
            // EPG-Sender je M3U-Sender: tvg-id, sonst gleicher Name
            val byName = names.entries.associate { (id, name) -> key(name) to id }
            val result = HashMap<String, List<TtProgramme>>()
            for (c in channels) {
                val id = c.tvgId?.takeIf { it in byId }
                    ?: c.tvgId?.let { byName[key(it)] }
                    ?: (c.tvgName ?: c.name).let { byName[key(it)] }
                    ?: continue
                byId[id]?.let { list -> result[c.url] = list.sortedBy { it.start } }
            }
            Log.i(LOG_TAG, "EPG: ${result.size} von ${channels.size} Sendern mit Programm (${byId.values.sumOf { it.size }} Sendungen)")
            writeCache(cache, result)
            result
        }

    /** Laufende und nächste Sendung. */
    fun nowAndNext(list: List<TtProgramme>?, now: Long = System.currentTimeMillis()): Pair<TtProgramme?, TtProgramme?> {
        if (list.isNullOrEmpty()) return null to null
        val i = list.indexOfFirst { it.start <= now && now < it.stop }
        if (i >= 0) return list[i] to list.getOrNull(i + 1)
        return null to list.firstOrNull { it.start > now }
    }

    private fun key(name: String) = name.lowercase().replace(Regex("""\(.*?\)|\bhd\b|[^a-z0-9]"""), "")

    private fun open(bytes: ByteArray): InputStream {
        val raw = ByteArrayInputStream(bytes)
        // gepackt (.gz) am Anfang erkennbar
        return if (bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) GZIPInputStream(raw, 64 * 1024) else raw
    }

    private fun time(text: String?): Long? {
        val t = text?.trim() ?: return null
        return runCatching { java.time.OffsetDateTime.parse(t, withOffset).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(t.take(14), plain).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
    }

    private fun parse(input: InputStream, now: Long, byId: MutableMap<String, MutableList<TtProgramme>>, names: MutableMap<String, String>) {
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
                        title = null
                        subTitle = null
                        desc = null
                    }
                    "title" -> if (inProgramme && title == null) title = p.nextText()
                    "sub-title" -> if (inProgramme && subTitle == null) subTitle = p.nextText()
                    "desc" -> if (inProgramme && desc == null) desc = p.nextText()
                }
            } else if (event == XmlPullParser.END_TAG && p.name == "programme") {
                val id = channelId
                val t = title
                if (inProgramme && id != null && !t.isNullOrBlank()) {
                    byId.getOrPut(id) { ArrayList() } += TtProgramme(start, stop, t.trim(), subTitle?.trim()?.ifBlank { null }, desc?.trim()?.ifBlank { null })
                }
                inProgramme = false
            }
            event = p.next()
        }
    }

    // ---------- Zwischenspeicher ----------

    private fun cacheFile(context: Context, urls: List<String>, channels: List<TtM3uChannel>): File {
        val key = (urls + channels.map { "${it.url}|${it.tvgId}|${it.name}" }).joinToString("\n")
        val hash = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(File(context.cacheDir, "tt-epg").apply { mkdirs() }, "$hash.json")
    }

    private fun readCache(file: File): Map<String, List<TtProgramme>>? = runCatching {
        if (!file.exists() || System.currentTimeMillis() - file.lastModified() > CACHE_MS) return null
        val root = JSONObject(file.readText())
        root.keys().asSequence().associateWith { url ->
            val array = root.getJSONArray(url)
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                TtProgramme(o.getLong("s"), o.getLong("e"), o.getString("t"), o.optString("st").ifBlank { null }, o.optString("d").ifBlank { null })
            }
        }
    }.getOrNull()

    private fun writeCache(file: File, data: Map<String, List<TtProgramme>>) {
        runCatching {
            val root = JSONObject()
            data.forEach { (url, list) ->
                root.put(
                    url,
                    JSONArray().apply {
                        list.forEach { p ->
                            put(JSONObject().put("s", p.start).put("e", p.stop).put("t", p.title).put("st", p.subTitle ?: "").put("d", p.desc ?: ""))
                        }
                    },
                )
            }
            file.writeText(root.toString())
        }.onFailure { Log.w(LOG_TAG, "EPG-Zwischenspeicher", it) }
    }
}
