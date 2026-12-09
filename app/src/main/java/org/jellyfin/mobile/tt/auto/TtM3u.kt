package org.jellyfin.mobile.tt.auto

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** Tuner-Tags: eigene M3U-Liste (Name + Adresse), am Handy angelegt. */
data class TtM3uList(val name: String, val url: String)

/** Ein Sender aus einer M3U-Liste – wird direkt von [url] gespielt, ohne Jellyfin-Server. */
data class TtM3uChannel(
    val name: String,
    val url: String,
    val logo: String?,
    val group: String?,
    val number: Int,
    /** Kennung im EPG (tvg-id), Ersatz: tvg-name bzw. Name. */
    val tvgId: String? = null,
    val tvgName: String? = null,
) {
    private val id: UUID by lazy { UUID.nameUUIDFromBytes(url.toByteArray()) }

    /** Als Jellyfin-Element verpackt (mit laufender Sendung aus dem EPG), damit Ladeanzeige und Infoleiste dieselben bleiben. */
    fun asItem(now: TtProgramme? = null): BaseItemDto = BaseItemDto(
        id = id,
        type = BaseItemKind.TV_CHANNEL,
        name = name,
        channelNumber = number.toString(),
        currentProgram = now?.asItem(),
    )
}

/** Inhalt einer M3U-Liste: Sender und EPG-Adressen aus dem Kopf (url-tvg / x-tvg-url). */
data class TtM3uContent(
    val channels: List<TtM3uChannel>,
    val epgUrls: List<String>,
    /** Programm, das schon mit der Liste kommt (Pluto TV): Adresse des Senders -> Sendungen. */
    val epg: Map<String, List<TtProgramme>> = emptyMap(),
)

/**
 * Tuner-Tags: eigene M3U-Listen speichern, laden und zerlegen.
 * Die Listen liegen nur auf dem Handy; abgespielt wird direkt von den Sender-Adressen (unabhängig vom Jellyfin-Server).
 */
object TtM3u {
    private const val PREFS = "tt_auto"
    private const val KEY = "m3u_lists"
    private const val MAX_BYTES = 30 * 1024 * 1024
    private const val TIMEOUT_MS = 20_000

    /** Kennung beim Abruf: viele IPTV-Anbieter lassen nur bekannte Player zu. */
    const val USER_AGENT = "VLC/3.0.21 LibVLC/3.0.21"

    fun lists(context: Context): List<TtM3uList> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                TtM3uList(o.getString("name"), o.getString("url"))
            }
        }.getOrDefault(emptyList())
    }

    fun save(context: Context, lists: List<TtM3uList>) {
        val array = JSONArray()
        lists.forEach { array.put(JSONObject().put("name", it.name).put("url", it.url)) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, array.toString()).apply()
    }

    /** Liste aus dem Netz laden und zerlegen (#EXTINF mit tvg-logo, group-title, Name; darunter die Adresse). */
    suspend fun load(list: TtM3uList): TtM3uContent = withContext(Dispatchers.IO) {
        if (TtPluto.isList(list.url)) return@withContext TtPluto.load()
        val text = String(download(list.url), Charsets.UTF_8)
        TtM3uContent(parse(text), epgUrls(text))
    }

    /** EPG-Adressen aus der Kopfzeile (#EXTM3U url-tvg="…" bzw. x-tvg-url="…", auch mehrere mit Komma). */
    fun epgUrls(text: String): List<String> {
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

    /** Adresse abrufen (Weiterleitungen auch zwischen http und https), höchstens [max] Bytes. */
    fun download(address: String, max: Int = MAX_BYTES): ByteArray {
        var url = URL(address)
        // Weiterleitungen selbst verfolgen (auch zwischen http und https)
        repeat(5) {
            val connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", USER_AGENT)
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location") ?: error("Weiterleitung ohne Ziel")
                    url = URL(url, location)
                    return@repeat
                }
                if (code !in 200..299) error("HTTP $code")
                connection.inputStream.use { input -> return input.readNBytesCompat(max) }
            } finally {
                connection.disconnect()
            }
        }
        error("Zu viele Weiterleitungen")
    }

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (out.size() < max) {
            val n = read(buffer, 0, minOf(buffer.size, max - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private val ATTRIBUTE = Regex("""([\w-]+)="([^"]*)"""")

    fun parse(text: String): List<TtM3uChannel> {
        val result = ArrayList<TtM3uChannel>()
        var name: String? = null
        var logo: String? = null
        var group: String? = null
        var tvgId: String? = null
        var tvgName: String? = null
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
                }
                line.startsWith("#EXTGRP:", ignoreCase = true) -> group = line.substringAfter(':').trim().ifBlank { null }
                line.isEmpty() || line.startsWith("#") -> Unit
                else -> {
                    result += TtM3uChannel(
                        name = name ?: line.substringAfterLast('/').substringBefore('?'),
                        url = line,
                        logo = logo,
                        group = group,
                        number = result.size + 1,
                        tvgId = tvgId,
                        tvgName = tvgName,
                    )
                    name = null
                    logo = null
                    group = null
                    tvgId = null
                    tvgName = null
                }
            }
        }
        return result
    }

    private fun firstCommaOutsideQuotes(line: String): Int {
        var quoted = false
        line.forEachIndexed { i, c ->
            if (c == '"') quoted = !quoted else if (c == ',' && !quoted) return i
        }
        return -1
    }
}
