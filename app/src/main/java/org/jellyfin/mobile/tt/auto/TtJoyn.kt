package org.jellyfin.mobile.tt.auto

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Tuner-Tags: Joyn mit dem eigenen Konto/Abo – wie die Webseite joyn.de:
 * - Anmeldung auf der Login-Seite von Joyn (7pass, Code + PKCE) im WebView am Handy; die App merkt sich nur die Tokens
 *   (eigene Einstellungsdatei, nicht in der Sicherung). Ohne Anmeldung: anonymer Zugang (frei verfügbare Inhalte).
 * - Katalog und Sender über die GraphQL-Schnittstelle der Webseite (öffentlicher Web-Schlüssel).
 * - Abspielen: Berechtigung (entitlement) → Playlist → DASH mit Widevine (L3, Lizenz-Adresse enthält das Token).
 *   Joyn gibt Software-Widevine bei Filmen/Folgen höchstens 576p, live bis 720p.
 */
internal object TtJoynApi {
    private const val AUTH = "https://auth.joyn.de"
    private const val GRAPHQL = "https://api.joyn.de/graphql?enable_user_location=true"
    private const val ENTITLEMENT = "https://entitlement.p7s1.io/api/user/entitlement-token"
    private const val PLAYLIST = "https://api.vod-prd.s.joyn.de/v1"
    private const val API_KEY = "4f0fd9f18abbe3cf0e87fdb556bc39c8"
    private const val CLIENT_VERSION = "5.1596.0"
    private const val WEB_CLIENT = "655e06a5-829b-40c7-8084-077b87d26f8c"
    const val REDIRECT_URI = "https://www.joyn.de/oauth"

    private const val PREFS = "tt_joyn"
    private const val KEY_DEVICE = "device_id"
    private const val KEY_ACCESS = "access_token"
    private const val KEY_REFRESH = "refresh_token"
    private const val KEY_USER = "user"

    private lateinit var prefs: android.content.SharedPreferences
    private val mutex = Mutex()
    private var anonymous: Pair<String, Long>? = null

    fun init(context: Context) {
        if (!::prefs.isInitialized) prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    val loggedIn: Boolean get() = ::prefs.isInitialized && prefs.getString(KEY_REFRESH, null) != null
    val user: String? get() = if (::prefs.isInitialized) prefs.getString(KEY_USER, null) else null

    private val deviceId: String
        get() = prefs.getString(KEY_DEVICE, null) ?: UUID.randomUUID().toString().also { prefs.edit().putString(KEY_DEVICE, it).apply() }

    private fun webHeaders(bearer: String? = null) = buildMap {
        put("Joyn-Platform", "web")
        put("Joyn-Client-Version", CLIENT_VERSION)
        put("Content-Type", "application/json")
        put("Origin", "https://www.joyn.de")
        bearer?.let { put("Authorization", "Bearer $it") }
    }

    // ---------- Anmeldung ----------

    class Pkce(val verifier: String, val state: String) {
        val challenge: String get() = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    }

    fun newPkce(): Pkce {
        val random = SecureRandom()
        fun token(n: Int) = ByteArray(n).also(random::nextBytes).let(::b64)
        return Pkce(token(48), token(16))
    }

    fun loginUrl(p: Pkce): String = "https://auth.7pass.de/authz-srv/authz?response_type=code&scope=${enc("openid email profile offline_access")}" +
        "&view_type=login&cd1=$deviceId&client_id=$WEB_CLIENT&prompt=consent&response_mode=query&redirect_uri=${enc(REDIRECT_URI)}" +
        "&state=${p.state}&code_challenge=${p.challenge}&code_challenge_method=S256"

    suspend fun finishLogin(code: String, p: Pkce): Boolean = withContext(Dispatchers.IO) {
        val body = JSONObject().put("code", code).put("client_id", WEB_CLIENT).put("redirect_uri", REDIRECT_URI)
            .put("tracking_id", deviceId).put("tracking_name", "web").put("code_verifier", p.verifier)
        val json = post("$AUTH/auth/7pass/token", body, webHeaders())
        val access = json.optString("access_token").takeIf { it.isNotBlank() } ?: return@withContext false.also { Timber.w("Joyn Anmeldung: kein Token") }
        val refresh = json.optString("refresh_token").takeIf { it.isNotBlank() } ?: return@withContext false
        mutex.withLock {
            prefs.edit().putString(KEY_ACCESS, access).putString(KEY_REFRESH, refresh).putString(KEY_USER, claim(access, "email")).apply()
        }
        Timber.i("Joyn angemeldet")
        TtJoyn.clearCache()
        true
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        prefs.getString(KEY_ACCESS, null)?.let { t -> runCatching { post("$AUTH/auth/logout", JSONObject(), webHeaders(t)) } }
        mutex.withLock { prefs.edit().remove(KEY_ACCESS).remove(KEY_REFRESH).remove(KEY_USER).apply() }
        TtJoyn.clearCache()
    }

    /** Gültiges Token: angemeldet (bei Bedarf erneuert), sonst anonym. */
    suspend fun token(): String = mutex.withLock {
        withContext(Dispatchers.IO) {
            val access = prefs.getString(KEY_ACCESS, null)
            val refresh = prefs.getString(KEY_REFRESH, null)
            if (access != null && refresh != null) {
                if (expiry(access) > System.currentTimeMillis() + 60_000) return@withContext access
                val body = JSONObject().put("client_id", deviceId).put("client_name", "web").put("grant_type", "Bearer").put("refresh_token", refresh)
                val result = runCatching { post("$AUTH/auth/refresh", body, webHeaders()) }
                val json = result.getOrNull()
                val newAccess = json?.optString("access_token")?.takeIf { it.isNotBlank() }
                if (newAccess != null) {
                    prefs.edit().putString(KEY_ACCESS, newAccess)
                        .putString(KEY_REFRESH, json.optString("refresh_token").takeIf { it.isNotBlank() } ?: refresh).apply()
                    Timber.i("Joyn Zugang: angemeldet")
                    return@withContext newAccess
                }
                val error = result.exceptionOrNull()
                if (error !is Rejected) throw error ?: IllegalStateException("Joyn: Anmeldung nicht erneuert")
                Timber.w("Joyn Anmeldung abgelaufen – anonym")
                prefs.edit().remove(KEY_ACCESS).remove(KEY_REFRESH).apply()
            }
            anonymous?.takeIf { System.currentTimeMillis() < it.second }?.let { return@withContext it.first }
            val body = JSONObject().put("client_id", deviceId).put("client_name", "web").put("anon_device_id", deviceId)
            val t = post("$AUTH/auth/anonymous", body, webHeaders()).optString("access_token").takeIf { it.isNotBlank() } ?: error("Joyn: kein Zugang")
            Timber.i("Joyn Zugang: anonym")
            t.also { anonymous = it to minOf(expiry(it), System.currentTimeMillis() + 12 * 3600_000L) - 60_000 }
        }
    }

    // ---------- Katalog ----------

    suspend fun gql(query: String, variables: JSONObject = JSONObject()): JSONObject {
        val bearer = token()
        return withContext(Dispatchers.IO) {
            val headers = webHeaders(bearer) + mapOf("x-api-key" to API_KEY, "Referer" to "https://www.joyn.de/")
            val json = post(GRAPHQL, JSONObject().put("query", query).put("variables", variables), headers)
            json.optJSONArray("errors")?.optJSONObject(0)?.optString("message")?.let { Timber.w("Joyn GraphQL: %s", it) }
            json.optJSONObject("data") ?: JSONObject()
        }
    }

    // ---------- Wiedergabe ----------

    /** Berechtigung + Playlist für einen Sender (LIVE) oder ein Video (VOD, a_…). */
    suspend fun stream(contentId: String, live: Boolean): TtVodStream {
        val bearer = token()
        return withContext(Dispatchers.IO) {
            val ent = runCatching {
                post(ENTITLEMENT, JSONObject().put("content_id", contentId).put("content_type", if (live) "LIVE" else "VOD"),
                    webHeaders(bearer) + mapOf("Joyn-Client-OS" to "UNKNOWN", "Joyn-B2B-Context" to "UNKNOWN"))
            }.getOrElse { e -> throw IllegalStateException(message(e.message), e) }
            val entitlement = ent.optString("entitlement_token").takeIf { it.isNotBlank() } ?: error(message(ent.toString()))
            val body = JSONObject().put("manufacturer", "unknown").put("model", "unknown").put("platform", "browser")
                .put("maxSecurityLevel", 1).put("protectionSystem", "widevine").put("streamingFormat", "dash")
            if (!live) body.put("enableDolbyAudio", false).put("enableMultiAudio", true).put("enableSubtitles", true).put("variantName", "default")
            val pl = post("$PLAYLIST/${if (live) "channel" else "asset"}/$contentId/playlist", body,
                mapOf("Authorization" to "Bearer $entitlement", "Content-Type" to "application/json", "Origin" to "https://www.joyn.de"))
            val manifest = pl.optString("manifestUrl").takeIf { it.startsWith("http") } ?: error("Joyn: keine Stream-Adresse")
            TtVodStream(manifest, "application/dash+xml", pl.optString("licenseUrl").takeIf { it.startsWith("http") })
        }
    }

    /** Fehler von Joyn verständlich machen. */
    private fun message(raw: String?): String {
        val t = raw.orEmpty()
        return when {
            "ENT_BUSINESS_MODEL_NOT_SUITABLE" in t -> "Nur mit Joyn PLUS+"
            "ENT_RVOD_Playback_Restricted" in t || "ENT_AuthenticationRequired" in t -> "Nur mit Joyn-Anmeldung – am Handy unter Einstellungen anmelden"
            "ENT_PINRequired" in t -> "Jugendschutz-PIN nötig – bitte in der Joyn-App ansehen"
            "ENT_WATCH_LIMIT" in t -> "Zu viele gleichzeitige Wiedergaben"
            "GEO" in t.uppercase() -> "Nur in Deutschland verfügbar"
            else -> "Joyn: nicht abspielbar"
        }
    }

    // ---------- HTTP ----------

    private class Rejected(message: String) : Exception(message)

    private fun post(address: String, body: JSONObject, headers: Map<String, String>): JSONObject {
        val c = URL(address).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 20_000
        c.requestMethod = "POST"
        c.doOutput = true
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        try {
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code in 400..499 && code != 409 && address.contains("/auth/refresh")) throw Rejected("Joyn: Anmeldung abgelehnt ($code)")
            if (code !in 200..299) error("HTTP $code ${text.take(300)}")
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            c.disconnect()
        }
    }

    private fun claims(jwt: String): JSONObject? = runCatching {
        JSONObject(String(Base64.decode(jwt.split('.')[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP), Charsets.UTF_8))
    }.getOrNull()

    private fun claim(jwt: String, key: String): String? = claims(jwt)?.optString(key)?.takeIf { it.isNotBlank() }

    private fun expiry(jwt: String): Long = (claims(jwt)?.optLong("exp", 0) ?: 0) * 1000

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}

/** Tuner-Tags: Joyn-Livesender als eingebaute TV-Liste (Adresse „joyn:de“), mit Programm; PLUS-Sender als eigene Gruppe. */
object TtJoyn : TtFastSource {
    const val LIST_URL = "joyn:de"
    const val LIST_NAME = "Joyn"
    override val listUrl = LIST_URL
    override val listName = LIST_NAME
    override val usesDrm = true
    override val epgRefreshMs = 30 * 60_000L

    private const val CHANNEL_PREFIX = "joyn:channel/"
    private val cache = TtFastCache()

    internal fun clearCache() = cache.clear()

    override fun isList(url: String): Boolean = url.equals(LIST_URL, ignoreCase = true)
    override fun isChannel(url: String): Boolean = url.startsWith(CHANNEL_PREFIX)

    override suspend fun cached(maxAgeMs: Long): TtM3uContent = cache.get(maxAgeMs) ?: load()

    override suspend fun load(): TtM3uContent {
        val now = System.currentTimeMillis() / 1000
        val data = TtJoynApi.gql(
            "query L(\$from:Timestamp,\$to:Timestamp){ liveStreams(first:100){ id title type markings logo{ url(profile:\"nextgen-web-artlogo-183x75\") } " +
                "epgEvents(from:\$from,to:\$to){ startDate endDate program{ ... on EpgEntry{ title } } } } }",
            JSONObject().put("from", now - 3600).put("to", now + 4 * 3600),
        )
        val list = data.optJSONArray("liveStreams") ?: error("Joyn: keine Sender")
        val channels = ArrayList<TtM3uChannel>()
        val epg = HashMap<String, List<TtProgramme>>()
        for (i in 0 until list.length()) {
            val s = list.optJSONObject(i) ?: continue
            if (s.optString("type").isNotBlank() && s.optString("type") != "LINEAR") continue
            val id = s.optString("id").takeIf { it.isNotBlank() } ?: continue
            val plus = s.optJSONArray("markings")?.let { m -> (0 until m.length()).any { m.optString(it) == "PLUS" } } == true
            val url = CHANNEL_PREFIX + id
            channels += TtM3uChannel(s.optString("title").ifBlank { id }, url, s.optJSONObject("logo")?.optString("url")?.takeIf { it.startsWith("http") },
                if (plus) "Joyn PLUS+" else "Sender", channels.size + 1, id, s.optString("title"))
            val events = s.optJSONArray("epgEvents") ?: JSONArray()
            (0 until events.length()).mapNotNull { j ->
                val e = events.optJSONObject(j) ?: return@mapNotNull null
                val title = e.optJSONObject("program")?.optString("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                TtProgramme(e.optLong("startDate") * 1000, e.optLong("endDate") * 1000, title, null, null)
            }.sortedBy { it.start }.takeIf { it.isNotEmpty() }?.let { epg[url] = it }
        }
        if (channels.isEmpty()) error("Joyn: keine Sender")
        return TtM3uContent(channels, emptyList(), epg).let(cache::put)
    }

    override suspend fun streamUrl(channelUrl: String): String = playStream(channelUrl).url

    override suspend fun playStream(channelUrl: String): TtVodStream = TtJoynApi.stream(channelUrl.removePrefix(CHANNEL_PREFIX), live = true)
}

/**
 * Tuner-Tags: Joyn-Mediathek – Startseite, Serien, Filme (Reihen der Webseite) → Serie → Staffeln → Folgen; Filme spielen direkt.
 * Schlüssel: "" Start, „page:<pfad>“, „lane:<blockId>|<titel>“, „series:<pfad>“, „season:<id>“.
 */
object TtJoynVod : TtVodSource {
    override val id = "joyn"
    override val name = "Joyn Mediathek"

    private const val IMG = "image(type: PRIMARY){ url(profile:\"nextgen-web-livestill-503x283\") }"
    private const val LANE_PAGE = 21
    private const val MAX_LANE_PAGES = 5

    /** Film/Folge -> Video-Kennung (a_…). */
    private val videos = ConcurrentHashMap<UUID, String>()

    override fun owns(item: UUID) = videos.containsKey(item)

    override suspend fun stream(item: UUID): TtVodStream? = videos[item]?.let { TtJoynApi.stream(it, live = false) }

    override val searchable = true

    /** Suche der Webseite: Serien und Filme. */
    override suspend fun search(query: String): List<TtEntry> {
        val data = TtJoynApi.gql(
            "query S(\$t:String!){ search(term:\$t){ results{ __typename ... on Series{ id title path $IMG } ... on Movie{ id title path $IMG video{ id duration } } } } }",
            JSONObject().put("t", query),
        )
        val results = data.optJSONObject("search")?.optJSONArray("results") ?: return emptyList()
        return (0 until results.length()).mapNotNull { results.optJSONObject(it)?.let(::entry) }
    }

    override suspend fun entries(key: String): List<TtEntry> {
        val (kind, arg) = key.split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        return when (kind) {
            "" -> listOf(
                TtEntry("Startseite", open = TtNode.Vod(id, "page:/", "Startseite")),
                TtEntry("Serien", open = TtNode.Vod(id, "page:/serien", "Serien")),
                TtEntry("Filme", open = TtNode.Vod(id, "page:/filme", "Filme")),
            )
            "page" -> page(arg)
            "lane" -> arg.split('|', limit = 2).let { lane(it[0]) }
            "series" -> seasons(arg)
            "season" -> season(arg)
            else -> emptyList()
        }
    }

    private suspend fun page(path: String): List<TtEntry> {
        val data = TtJoynApi.gql(
            "query P(\$p:String!){ page(path:\$p){ ... on LandingPage{ blocks(first:60, offset:0){ __typename id ... on StandardLane{ headline } ... on FeaturedLane{ headline } } } } }",
            JSONObject().put("p", path),
        )
        val blocks = data.optJSONObject("page")?.optJSONArray("blocks") ?: JSONArray()
        return (0 until blocks.length()).mapNotNull { blocks.optJSONObject(it) }
            .filter { it.optString("__typename") == "StandardLane" }
            .mapNotNull { b ->
                val title = b.optString("headline").takeIf { it.isNotBlank() && it != "null" } ?: return@mapNotNull null
                TtEntry(title, open = TtNode.Vod(id, "lane:${b.optString("id")}|$title", title))
            }
    }

    private suspend fun lane(blockId: String): List<TtEntry> {
        val result = ArrayList<TtEntry>()
        for (page in 0 until MAX_LANE_PAGES) {
            val data = TtJoynApi.gql(
                "query B(\$ids:[String]!,\$o:Int){ blocks(ids:\$ids){ ... on StandardLane{ assets(first:$LANE_PAGE, offset:\$o){ __typename " +
                    "... on Series{ id title path $IMG } ... on Movie{ id title path $IMG video{ id duration } } } } } }",
                JSONObject().put("ids", JSONArray(listOf(blockId))).put("o", page * LANE_PAGE),
            )
            val assets = data.optJSONArray("blocks")?.optJSONObject(0)?.optJSONArray("assets") ?: break
            for (i in 0 until assets.length()) assets.optJSONObject(i)?.let(::entry)?.let { result += it }
            if (assets.length() < LANE_PAGE) break
        }
        return result
    }

    private fun entry(a: JSONObject): TtEntry? {
        val title = a.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: return null
        val image = a.optJSONObject("image")?.optString("url")?.takeIf { it.startsWith("http") }
        return when (a.optString("__typename")) {
            "Series" -> {
                val path = a.optString("path").takeIf { it.startsWith("/") } ?: return null
                TtEntry(title, "Serie", imageId = image?.let { TtVod.uuid("joyn-img:$path") }, imageUrl = image, open = TtNode.Vod(id, "series:$path", title))
            }
            "Movie" -> video(a.optJSONObject("video"), title, image, "Film")
            else -> null
        }
    }

    private fun video(v: JSONObject?, title: String, image: String?, kind: String?): TtEntry? {
        val videoId = v?.optString("id")?.takeIf { it.isNotBlank() } ?: return null
        val itemId = TtVod.uuid("joyn:$videoId")
        videos[itemId] = videoId
        val minutes = v.optInt("duration", 0).takeIf { it > 0 }?.let { (it + 30) / 60 }
        val sub = listOfNotNull(kind, minutes?.let { "$it Min." }).joinToString(" · ").ifBlank { null }
        return TtEntry(title, sub, imageId = itemId, imageUrl = image, play = TtVod.movie(itemId, title, null, minutes, null))
    }

    private suspend fun seasons(path: String): List<TtEntry> {
        val data = TtJoynApi.gql(
            "query S(\$p:String!){ page(path:\$p){ ... on SeriesPage{ series{ seasons{ id number numberOfEpisodes } } } } }",
            JSONObject().put("p", path),
        )
        val seasons = data.optJSONObject("page")?.optJSONObject("series")?.optJSONArray("seasons") ?: return emptyList()
        val list = (0 until seasons.length()).mapNotNull { seasons.optJSONObject(it) }.map { s ->
            val count = s.optInt("numberOfEpisodes", 0)
            TtEntry("Staffel ${s.optInt("number")}", if (count > 0) "$count Folgen" else null, open = TtNode.Vod(id, "season:${s.optString("id")}", "Staffel ${s.optInt("number")}"))
        }
        return if (list.size == 1) season(seasons.optJSONObject(0)?.optString("id").orEmpty()) else list
    }

    private suspend fun season(seasonId: String): List<TtEntry> {
        val data = TtJoynApi.gql(
            "query E(\$id:ID!,\$f:Int,\$o:Int){ season(id:\$id){ number episodes(first:\$f, offset:\$o){ id title number licenseTypes $IMG video{ id duration } } } }",
            JSONObject().put("id", seasonId).put("f", 200).put("o", 0),
        )
        val season = data.optJSONObject("season") ?: return emptyList()
        val episodes = season.optJSONArray("episodes") ?: return emptyList()
        val list = (0 until episodes.length()).mapNotNull { episodes.optJSONObject(it) }.mapNotNull { e ->
            val plus = e.optJSONArray("licenseTypes")?.let { l -> (0 until l.length()).any { l.optString(it) == "SVOD" } } == true
            val title = "Folge ${e.optInt("number")} • ${e.optString("title")}"
            video(e.optJSONObject("video"), title, e.optJSONObject("image")?.optString("url"), if (plus) "PLUS+" else null)
        }
        val queue = list.mapNotNull { it.play }
        return if (queue.size < 2) list else list.map { TtEntry(it.title, it.subtitle, it.imageId, it.imageUrl, play = it.play, queue = queue) }
    }
}
