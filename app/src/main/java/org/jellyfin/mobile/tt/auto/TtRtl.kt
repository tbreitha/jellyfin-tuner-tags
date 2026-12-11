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
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/**
 * Tuner-Tags: RTL+ Live-TV als eingebaute TV-Liste (Adresse „rtlplus:de“) – mit dem eigenen RTL+-Abo.
 *
 * Gleicher Weg wie der Webplayer auf plus.rtl.de (Plattform „Bedrock“):
 * - Anmeldung: RTLs eigene Login-Seite (Keycloak, Code + PKCE) im WebView am Handy, die App merkt sich nur das
 *   Refresh-Token (eigene Einstellungsdatei, nicht in der Sicherung). Ohne Anmeldung: Gastzugang (nur Freies, z. B. ntv).
 * - Bedrock-Token mit fester Gerätekennung je Installation (zählt bei RTL+ als ein Gerät).
 * - Senderliste mit laufender Sendung aus dem Layout einer Live-Seite; Stream = DASH (CENC) mit Widevine über DRMtoday,
 *   Lizenz-Token (x-dt-auth-token) frisch vor jedem Start. Nur die „software“-Fassungen (bis 720p) – Full HD verlangt
 *   Widevine L1, dessen geschützte Bilder die Android-Auto-Fläche nicht zeigen kann.
 */
object TtRtl : TtFastSource {
    const val LIST_URL = "rtlplus:de"
    const val LIST_NAME = "RTL+"
    override val listUrl = LIST_URL
    override val listName = LIST_NAME
    override val usesDrm = true

    /** Programm (nur laufende Sendung) öfter auffrischen. */
    override val epgRefreshMs = 15 * 60_000L

    private const val CHANNEL_PREFIX = "rtlplus:channel/"
    private const val REALM = "https://auth.rtl.de/auth/realms/rtlplus/protocol/openid-connect"
    private const val CLIENT_ID = "bedrock-m6group_web"
    const val REDIRECT_URI = "https://plus.rtl.de/"

    // Gastzugang der Webseite (steht offen im Code von plus.rtl.de)
    private const val GUEST_ID = "anonymous-user"
    private const val GUEST_SECRET = "4bfeb73f-1c4a-4e9f-a7fa-96aa1ad3d94c"

    private const val FRONT_AUTH = "https://front-auth.rtlde.bedrock.tech/v2/rtlde/platforms/m6group_web/token"
    private const val LAYOUT = "https://layout.rtlde.bedrock.tech/front/v1/rtlde/m6group_web/main/token-web-31"
    private const val DRM = "https://drm.rtlde.bedrock.tech/v1/customers/rtlde/platforms/m6group_web/services"
    private const val LICENSE = "https://lic.drmtoday.com/license-proxy-widevine/cenc/?specConform=true"
    private const val IMAGE = "https://images-fio.rtlde.bedrock.tech/v2/images/%s/raw"

    /** Seite, deren Layout die Senderleiste enthält (ntv ist auch ohne Abo frei). */
    private const val CHANNEL_PAGE = "rtlde_ntv"

    private const val PREFS = "tt_rtl"
    private const val KEY_DEVICE = "device_id"
    private const val KEY_REFRESH = "refresh_token"
    private const val KEY_USER = "user"
    private const val KEY_PROFILE = "profile"
    private const val KEY_PROFILE_NAME = "profile_name"

    private lateinit var prefs: android.content.SharedPreferences
    private val mutex = Mutex()
    private val cache = TtFastCache()

    private var access: Pair<String, Long>? = null
    private var bedrock: Pair<String, Long>? = null

    /** Hinweis für die Oberfläche: Anmeldung abgelaufen (Gastzugang aktiv). */
    @Volatile
    var loginExpired = false
        private set

    fun init(context: Context) {
        if (!::prefs.isInitialized) prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    val loggedIn: Boolean get() = ::prefs.isInitialized && prefs.getString(KEY_REFRESH, null) != null

    /** Angemeldeter Name/E-Mail (für die Einstellungen). */
    val user: String? get() = if (::prefs.isInitialized) prefs.getString(KEY_USER, null) else null

    /** Feste Gerätekennung je Installation – RTL+ zählt jede Kennung als Gerät. */
    private val deviceId: String
        get() = prefs.getString(KEY_DEVICE, null) ?: UUID.randomUUID().toString().also { prefs.edit().putString(KEY_DEVICE, it).apply() }

    override fun isList(url: String): Boolean = url.equals(LIST_URL, ignoreCase = true)
    override fun isChannel(url: String): Boolean = url.startsWith(CHANNEL_PREFIX)

    override suspend fun cached(maxAgeMs: Long): TtM3uContent = cache.get(maxAgeMs) ?: load()

    // ---------- Anmeldung (PKCE) ----------

    class Pkce(val verifier: String, val state: String) {
        val challenge: String
            get() = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    }

    fun newPkce(): Pkce {
        val random = SecureRandom()
        fun token(n: Int) = ByteArray(n).also(random::nextBytes).let(::b64)
        return Pkce(token(48), token(16))
    }

    /** RTLs Login-Seite. */
    fun loginUrl(p: Pkce): String = "$REALM/auth?client_id=$CLIENT_ID&response_type=code&redirect_uri=${enc(REDIRECT_URI)}" +
        "&scope=${enc("openid email profile")}&code_challenge=${p.challenge}&code_challenge_method=S256&state=${p.state}"

    /** Code von der Login-Seite gegen Tokens tauschen; true = angemeldet. */
    suspend fun finishLogin(code: String, p: Pkce): Boolean = withContext(Dispatchers.IO) {
        val json = form(
            "$REALM/token",
            mapOf("client_id" to CLIENT_ID, "grant_type" to "authorization_code", "code" to code, "code_verifier" to p.verifier, "redirect_uri" to REDIRECT_URI),
        )
        val refresh = json.optString("refresh_token").takeIf { it.isNotBlank() } ?: return@withContext false.also { Timber.w("RTL+ Anmeldung: kein Token") }
        Timber.i("RTL+ angemeldet")
        mutex.withLock {
            prefs.edit().remove(KEY_PROFILE).remove(KEY_PROFILE_NAME).putString(KEY_REFRESH, refresh).putString(KEY_USER, claim(json.optString("id_token"), "email") ?: claim(json.optString("access_token"), "email")).apply()
            access = json.optString("access_token").takeIf { it.isNotBlank() }?.let { it to expiry(json) }
            bedrock = null
            loginExpired = false
        }
        cache.clear()
        true
    }

    /** Abmelden: Sitzung bei RTL beenden, Tokens löschen (Gerätekennung bleibt). */
    suspend fun logout() = withContext(Dispatchers.IO) {
        val refresh = prefs.getString(KEY_REFRESH, null)
        if (refresh != null) runCatching { form("$REALM/logout", mapOf("client_id" to CLIENT_ID, "refresh_token" to refresh)) }
        mutex.withLock {
            prefs.edit().remove(KEY_REFRESH).remove(KEY_USER).remove(KEY_PROFILE).remove(KEY_PROFILE_NAME).apply()
            access = null
            bedrock = null
        }
        cache.clear()
    }

    /** Zugangs-Token: angemeldet per Refresh-Token, sonst Gast. */
    private fun accessToken(): String {
        access?.takeIf { System.currentTimeMillis() < it.second }?.let { return it.first }
        val refresh = prefs.getString(KEY_REFRESH, null)
        if (refresh != null) {
            val result = runCatching { form("$REALM/token", mapOf("client_id" to CLIENT_ID, "grant_type" to "refresh_token", "refresh_token" to refresh)) }
            // Netzfehler: Anmeldung behalten (nicht still auf Gast wechseln)
            result.exceptionOrNull()?.let { if (it !is Rejected) throw it }
            val json = result.getOrNull()
            val token = json?.optString("access_token")?.takeIf { it.isNotBlank() }
            if (token != null) {
                json.optString("refresh_token").takeIf { it.isNotBlank() }?.let { prefs.edit().putString(KEY_REFRESH, it).apply() }
                loginExpired = false
                bedrock = null
                Timber.i("RTL+ Zugang: angemeldet")
                return token.also { access = it to expiry(json) }
            }
            // abgelaufen/abgemeldet: Gastzugang, Hinweis zum Neu-Anmelden
            Timber.w("RTL+ Anmeldung abgelaufen – Gastzugang")
            prefs.edit().remove(KEY_REFRESH).apply()
            loginExpired = true
        }
        val json = form("$REALM/token", mapOf("client_id" to GUEST_ID, "client_secret" to GUEST_SECRET, "grant_type" to "client_credentials"))
        val token = json.optString("access_token").takeIf { it.isNotBlank() } ?: error("RTL+: kein Zugang")
        bedrock = null
        Timber.i("RTL+ Zugang: Gast")
        return token.also { access = it to expiry(json) }
    }

    private suspend fun bedrockToken(): String = mutex.withLock {
        withContext(Dispatchers.IO) {
            val token = accessToken()
            bedrock?.takeIf { System.currentTimeMillis() < it.second }?.let { return@withContext it.first }
            val headers = mutableMapOf("Authorization" to "Bearer $token", "x-auth-device-id" to deviceId, "X-Customer-Name" to "rtlde")
            var jwt = JSONObject(get(FRONT_AUTH, headers)).optString("token").takeIf { it.isNotBlank() } ?: error("RTL+: kein Plattform-Token")
            // angemeldet: RTL+ will ein Profil (sonst kommt statt der Inhalte die Profilauswahl) – Token für das Profil holen
            if (prefs.getString(KEY_REFRESH, null) != null) {
                val profile = profileId
                if (profile != null) {
                    headers["X-Auth-profile-id"] = profile
                    jwt = JSONObject(get(FRONT_AUTH, headers)).optString("token").takeIf { it.isNotBlank() } ?: error("RTL+: kein Profil-Token")
                }
            }
            // gilt 12 h; nach 2 h neu holen (z. B. nach An-/Abmeldung)
            jwt.also { bedrock = it to System.currentTimeMillis() + 2 * 3600_000L }
        }
    }

    /** Profil für den Plattform-Token (gemerkt bis zur Abmeldung bzw. bis ein anderes gewählt wird). */
    private val profileId: String? get() = prefs.getString(KEY_PROFILE, null)

    /** Name des gewählten Profils (Einstellungen). */
    val profileName: String? get() = if (::prefs.isInitialized) prefs.getString(KEY_PROFILE_NAME, null) else null

    /**
     * Seite laden: [path] z. B. „live/rtlde_ntv“, „folder/150“, „program/7968“, „alias/home“. Kommt statt des Inhalts
     * die Profilauswahl (angemeldet, noch kein Profil), wird das erste Profil (Hauptprofil) genommen und neu geladen.
     */
    internal suspend fun layout(path: String, blockPage: Int = 1, retry: Boolean = true, query: String? = null): JSONObject {
        val jwt = bedrockToken()
        val search = query?.let { "&query=${enc(it)}" }.orEmpty()
        val json = withContext(Dispatchers.IO) {
            JSONObject(get("$LAYOUT/$path/layout?nbPages=2&blockPage=$blockPage$search", mapOf("Authorization" to "Bearer $jwt")))
        }
        if (retry && loggedIn) {
            profilesOf(json).firstOrNull()?.let { (name, uid) ->
                Timber.i("RTL+: Profilauswahl – nehme das erste Profil")
                setProfile(uid, name)
                return layout(path, blockPage, retry = false, query = query)
            }
        }
        return json
    }

    /** Weitere Einträge eines Blocks (Reihe/Staffel) ab Seite [page]. */
    internal suspend fun block(path: String, blockId: String, page: Int, pages: Int): JSONObject {
        val jwt = bedrockToken()
        return withContext(Dispatchers.IO) {
            JSONObject(get("$LAYOUT/$path/block/${enc(blockId)}?page=$page&nbPages=$pages", mapOf("Authorization" to "Bearer $jwt")))
        }
    }

    /** Hauptmenü der Webseite (Rubriken). */
    /** Hauptmenü der Webseite (Rubriken) – kommt als Liste von Gruppen. */
    internal suspend fun navigation(): Any {
        val jwt = bedrockToken()
        return withContext(Dispatchers.IO) {
            val text = get("$LAYOUT/navigation/desktop", mapOf("Authorization" to "Bearer $jwt")).trim()
            if (text.startsWith("[")) JSONArray(text) else JSONObject(text)
        }
    }

    internal fun imageUrl(id: String) = IMAGE.format(id)

    /** Profile aus einer Profilauswahl-Seite (Name, Kennung); leer = keine Profilauswahl. */
    private fun profilesOf(layout: JSONObject): List<Pair<String, String>> {
        val items = layout.optJSONArray("blocks")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val c = items.optJSONObject(i)?.optJSONObject("itemContent") ?: return@mapNotNull null
            val action = c.optJSONObject("action")?.toString() ?: return@mapNotNull null
            if (!action.contains("refreshAuth")) return@mapNotNull null
            val uid = PROFILE_UID.find(action)?.groupValues?.get(1) ?: return@mapNotNull null
            (c.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: "Profil ${i + 1}") to uid
        }
    }

    /** Profile des Kontos (Name, Kennung) – für die Auswahl am Handy. */
    suspend fun profiles(): List<Pair<String, String>> {
        if (!loggedIn) return emptyList()
        // Plattform-Token ohne Profil: RTL+ antwortet mit der Profilauswahl
        val jwt = mutex.withLock {
            withContext(Dispatchers.IO) {
                val token = accessToken()
                JSONObject(get(FRONT_AUTH, mapOf("Authorization" to "Bearer $token", "x-auth-device-id" to deviceId, "X-Customer-Name" to "rtlde")))
                    .optString("token").takeIf { it.isNotBlank() } ?: error("RTL+: kein Plattform-Token")
            }
        }
        val json = withContext(Dispatchers.IO) {
            JSONObject(get("$LAYOUT/live/$CHANNEL_PAGE/layout?nbPages=2&blockPage=1", mapOf("Authorization" to "Bearer $jwt")))
        }
        return profilesOf(json)
    }

    /** Profil wählen (gilt für Senderliste, Mediathek und Wiedergabe). */
    suspend fun setProfile(uid: String, name: String?) {
        mutex.withLock {
            prefs.edit().putString(KEY_PROFILE, uid).putString(KEY_PROFILE_NAME, name).apply()
            bedrock = null
        }
        cache.clear()
    }

    // ---------- Senderliste ----------

    override suspend fun load(): TtM3uContent {
        val layout = layout("live/$CHANNEL_PAGE")
        val blocks = layout.optJSONArray("blocks") ?: JSONArray()
        // Senderleiste: Block mit den meisten verschiedenen Sendern (Aufbau unterscheidet sich je nach Anmeldung/Abo)
        var items: JSONArray? = null
        var best = 1
        for (i in 0 until blocks.length()) {
            val list = blocks.optJSONObject(i)?.optJSONObject("content")?.optJSONArray("items") ?: continue
            val services = (0 until list.length()).mapNotNull { serviceOf(list.optJSONObject(it)?.optJSONObject("itemContent")) }.distinct().size
            if (services > best) {
                best = services
                items = list
            }
        }
        if (items == null) Timber.w("RTL+ Senderliste nicht gefunden: %s", describe(blocks))
        val channels = ArrayList<TtM3uChannel>()
        val epg = HashMap<String, List<TtProgramme>>()
        for (i in 0 until (items?.length() ?: 0)) {
            val c = items!!.optJSONObject(i)?.optJSONObject("itemContent") ?: continue
            val service = serviceOf(c) ?: continue
            val url = CHANNEL_PREFIX + service
            val name = c.optString("title").removeSuffix(" HD").ifBlank { service }
            channels += TtM3uChannel(
                name = name,
                url = url,
                logo = c.optJSONObject("image")?.optString("id")?.takeIf { it.isNotBlank() }?.let { IMAGE.format(it) },
                group = null,
                number = channels.size + 1,
                tvgId = service,
                tvgName = name,
            )
            programme(c)?.let { epg[url] = listOf(it) }
        }
        if (channels.isEmpty()) error("RTL+: keine Sender")
        return TtM3uContent(channels, emptyList(), epg).let(cache::put)
    }

    /** Sender-Kennung (z. B. rtlde_vox): Sendersymbol, sonst Ziel „live/…“, sonst erste Kennung „rtlde_…“ im Eintrag. */
    private fun serviceOf(c: JSONObject?): String? {
        c ?: return null
        val pictos = c.optJSONArray("pictos")
        if (pictos != null) {
            (0 until pictos.length()).mapNotNull { pictos.optJSONObject(it) }
                .firstOrNull { it.optString("type") == "service-icon" }?.optString("name")?.takeIf { it.isNotBlank() }?.let { return it }
        }
        val text = c.toString()
        LIVE_TARGET.find(text)?.let { return it.groupValues[1] }
        return SERVICE.find(text)?.groupValues?.get(1)
    }

    private val LIVE_TARGET = Regex(""""type"\s*:\s*"live"\s*,\s*"id"\s*:\s*"(rtlde_[a-z0-9_]+)"""")
    private val PROFILE_UID = Regex(""""profileUid"\s*:\s*"([0-9a-fA-F-]{8,})"""")
    private val SERVICE = Regex(""""(rtlde_[a-z0-9_]+)"""")

    /** Aufbau der Antwort fürs Protokoll (ohne Inhalte, die auf das Konto schließen lassen). */
    private fun describe(blocks: JSONArray): String = (0 until blocks.length()).joinToString(" | ") { i ->
        val b = blocks.optJSONObject(i)
        val list = b?.optJSONObject("content")?.optJSONArray("items")
        val first = list?.optJSONObject(0)?.optJSONObject("itemContent")
        "$i:${b?.optString("blockTemplateId")}:${list?.length() ?: 0}:${first?.optString("title")}:${first?.keys()?.asSequence()?.toList()}:${first?.toString()?.take(300)}"
    }

    /** Laufende Sendung aus „10:00“–„11:00“ (heute; über Mitternacht passend verschoben). */
    private fun programme(c: JSONObject): TtProgramme? {
        val title = c.optString("extraTitle").takeIf { it.isNotBlank() && it != "null" } ?: return null
        val bar = c.optJSONObject("progressBar") ?: return null
        val start = runCatching { LocalTime.parse(bar.optString("startTitle")) }.getOrNull() ?: return null
        val end = runCatching { LocalTime.parse(bar.optString("endTitle")) }.getOrNull() ?: return null
        val zone = ZoneId.systemDefault()
        val now = LocalDateTime.now(zone)
        var s = LocalDateTime.of(LocalDate.now(zone), start)
        if (s.isAfter(now.plusHours(1))) s = s.minusDays(1)
        var e = LocalDateTime.of(s.toLocalDate(), end)
        if (!e.isAfter(s)) e = e.plusDays(1)
        val desc = c.optString("description").takeIf { it.isNotBlank() && it != "null" }
        return TtProgramme(s.atZone(zone).toInstant().toEpochMilli(), e.atZone(zone).toInstant().toEpochMilli(), title,
            c.optString("extraDetails").takeIf { it.isNotBlank() && it != "null" }, desc)
    }

    // ---------- Wiedergabe ----------

    override suspend fun streamUrl(channelUrl: String): String = playStream(channelUrl).url

    override suspend fun playStream(channelUrl: String): TtVodStream = stream("live", channelUrl.removePrefix(CHANNEL_PREFIX))

    /** Stream eines Senders ([type] „live“) oder einer Folge/eines Films („video“, clip_…) samt Lizenz-Token. */
    internal suspend fun stream(type: String, id: String): TtVodStream {
        val live = type == "live"
        // Player-Eintrag mit Stream-Angaben (meist erster Block; je nach Konto auch weiter unten)
        val blocks = layout("$type/$id").optJSONArray("blocks") ?: JSONArray()
        val all = (0 until blocks.length()).asSequence()
            .mapNotNull { blocks.optJSONObject(it)?.optJSONObject("content")?.optJSONArray("items") }
            .flatMap { items -> (0 until items.length()).asSequence().mapNotNull { items.optJSONObject(it)?.optJSONObject("itemContent")?.optJSONObject("video") } }
            .mapNotNull { it.optJSONArray("assets") }
            .firstOrNull { it.length() > 0 }
            ?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
            .orEmpty()
        if (all.isEmpty()) Timber.w("RTL+ %s ohne Stream: %s", id, describe(blocks))
        // DASH mit Widevine, Software-Fassung; ohne eingefügte Werbung (yospace) bevorzugt
        val asset = all.filter { it.optString("format") == "dashcenc" && it.optJSONObject("drm")?.optString("type") == "software" }
            .sortedBy { if (it.optString("provider") == "yospace") 1 else 0 }
            .firstOrNull()
            ?: error(
                when {
                    !loggedIn -> "Nur mit RTL+-Abo – am Handy unter Einstellungen anmelden"
                    live -> "Sender nicht im RTL+-Abo"
                    else -> "Nicht im RTL+-Abo"
                },
            )
        val config = asset.optJSONObject("drm")?.optJSONObject("config") ?: error("RTL+: keine DRM-Angaben")
        val jwt = bedrockToken()
        val token = withContext(Dispatchers.IO) {
            val kind = if (config.optString("contentType") == "live" || (live && config.optString("contentType").isBlank())) "live" else "videos"
            val u = "$DRM/${config.optString("serviceCode")}/users/${config.optString("uid")}/$kind/${config.optString("contentId")}/upfront-token"
            JSONObject(get(u, mapOf("Authorization" to "Bearer $jwt"))).optString("token").takeIf { it.isNotBlank() } ?: error("RTL+: kein Lizenz-Token")
        }
        val url = asset.optString("path").ifBlank { asset.optString("reference") }.takeIf { it.startsWith("http") } ?: error("RTL+: keine Stream-Adresse")
        return TtVodStream(url, "application/dash+xml", LICENSE, mapOf("x-dt-auth-token" to token))
    }

    // ---------- HTTP ----------

    private fun get(address: String, headers: Map<String, String>): String {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
        connection.setRequestProperty("Accept", "application/json")
        try {
            val code = connection.responseCode
            if (code !in 200..299) error("RTL+: HTTP $code (${URL(address).host})")
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun form(address: String, fields: Map<String, String>): JSONObject {
        val body = fields.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        try {
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val text = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code == 400 || code == 401) throw Rejected("RTL+ Anmeldung abgelehnt (HTTP $code)")
            if (code !in 200..299) error("RTL+ Anmeldung: HTTP $code")
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }

    /** RTL lehnt Anmeldedaten/Token ab (abgelaufen, abgemeldet). */
    private class Rejected(message: String) : Exception(message)

    /** Ablauf aus expires_in (1 Minute Reserve). */
    private fun expiry(json: JSONObject) = System.currentTimeMillis() + (json.optLong("expires_in", 300) - 60).coerceAtLeast(30) * 1000

    /** Eintrag aus einem JWT lesen (ohne Prüfung – nur zur Anzeige). */
    private fun claim(jwt: String, key: String): String? = runCatching {
        val payload = jwt.split('.')[1]
        JSONObject(String(Base64.decode(payload, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP), Charsets.UTF_8)).optString(key).takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
