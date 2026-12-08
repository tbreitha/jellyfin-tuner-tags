package org.jellyfin.mobile.tt

import android.content.Context
import android.net.Uri
import org.jellyfin.mobile.BuildConfig
import org.jellyfin.mobile.tt.auto.TtLiveController
import org.jellyfin.mobile.tt.auto.TtLiveTv
import org.json.JSONArray
import org.json.JSONObject

/**
 * Tuner-Tags: Android-Auto-Einstellungen sichern und zurückholen (z. B. vor dem Neuinstallieren mit KingInstaller).
 * Enthält eigene M3U-Listen, Favoriten, zuletzt gesehene Sender, gewählte Senderliste, Qualität, Bildformat,
 * Fahrt-Sperre, Ton-Versatz und die Server-Adresse (nur als Hinweis – keine Anmeldedaten, kein YouTube-Login).
 */
object TtBackup {
    private const val FORMAT = "jellyfin-aa-settings"
    private const val AUTO_PREFS = "tt_auto"

    // nur geräte-/installationsbezogen, nicht mitnehmen
    private val SKIP = setOf("update_last_check", "update_skipped", "install_warned_version")
    private val APP_KEYS = setOf(TtLiveController.PREF_DRIVE_LOCK, TtLiveTv.PREF_AUDIO_OFFSET)

    fun fileName(): String = "jellyfin-aa-einstellungen-${java.time.LocalDate.now()}.json"

    fun export(context: Context, uri: Uri, server: String?): Int {
        val auto = dump(context.getSharedPreferences(AUTO_PREFS, Context.MODE_PRIVATE).all.filterKeys { it !in SKIP })
        val app = dump(appPrefs(context).all.filterKeys { it in APP_KEYS })
        val json = JSONObject()
            .put("format", FORMAT)
            .put("version", BuildConfig.VERSION_NAME)
            .put("created", java.time.OffsetDateTime.now().toString())
            .put("server", server ?: JSONObject.NULL)
            .put("auto", auto)
            .put("app", app)
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toString(2).toByteArray()) }
            ?: error("Datei lässt sich nicht schreiben")
        return auto.length() + app.length()
    }

    class Result(val count: Int, val server: String?, val m3uLists: Int)

    fun import(context: Context, uri: Uri): Result {
        val text = context.contentResolver.openInputStream(uri)?.use { String(it.readBytes(), Charsets.UTF_8) }
            ?: error("Datei lässt sich nicht lesen")
        val json = JSONObject(text)
        require(json.optString("format") == FORMAT) { "Keine Jellyfin-AA-Einstellungsdatei" }
        val auto = json.optJSONObject("auto") ?: JSONObject()
        val app = json.optJSONObject("app") ?: JSONObject()
        val autoEditor = context.getSharedPreferences(AUTO_PREFS, Context.MODE_PRIVATE).edit()
        var count = restore(auto, autoEditor) { it !in SKIP }
        autoEditor.apply()
        val appEditor = appPrefs(context).edit()
        count += restore(app, appEditor) { it in APP_KEYS }
        appEditor.apply()
        val m3u = runCatching { JSONArray(auto.getJSONObject("m3u_lists").getString("v")).length() }.getOrDefault(0)
        return Result(count, json.optString("server").takeIf { it.isNotBlank() && it != "null" }, m3u)
    }

    private fun appPrefs(context: Context) = context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)

    /** Werte mit Typ ablegen, damit sie beim Zurückholen wieder genauso gespeichert werden. */
    private fun dump(values: Map<String, *>): JSONObject {
        val out = JSONObject()
        for ((key, value) in values) {
            val entry = when (value) {
                is String -> JSONObject().put("t", "s").put("v", value)
                is Int -> JSONObject().put("t", "i").put("v", value)
                is Long -> JSONObject().put("t", "l").put("v", value)
                is Boolean -> JSONObject().put("t", "b").put("v", value)
                is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
                is Set<*> -> JSONObject().put("t", "ss").put("v", JSONArray(value.map { it.toString() }))
                else -> null
            } ?: continue
            out.put(key, entry)
        }
        return out
    }

    private fun restore(values: JSONObject, editor: android.content.SharedPreferences.Editor, allowed: (String) -> Boolean): Int {
        var count = 0
        for (key in values.keys()) {
            if (!allowed(key)) continue
            val e = values.optJSONObject(key) ?: continue
            when (e.optString("t")) {
                "s" -> editor.putString(key, e.getString("v"))
                "i" -> editor.putInt(key, e.getInt("v"))
                "l" -> editor.putLong(key, e.getLong("v"))
                "b" -> editor.putBoolean(key, e.getBoolean("v"))
                "f" -> editor.putFloat(key, e.getDouble("v").toFloat())
                "ss" -> editor.putStringSet(key, e.getJSONArray("v").let { a -> (0 until a.length()).map(a::getString).toSet() })
                else -> continue
            }
            count++
        }
        return count
    }
}
