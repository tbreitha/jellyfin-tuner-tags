package org.jellyfin.mobile.tt

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.mobile.BuildConfig
import org.json.JSONArray
import timber.log.Timber
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Tuner-Tags: Installationsweg prüfen und Updates für Jellyfin AA.
 *
 * Android Auto zeigt die Einträge „Live TV + Karte“ und „Live TV Vollbild“ per Kabel und mit beliebigen
 * Funkadaptern nur, wenn als Installationsquelle der Play Store eingetragen ist – das schafft ohne Root
 * KingInstaller (über Shizuku). Ein normal installiertes Update macht den Eintrag kaputt, deshalb übergibt die
 * Update-Funktion die neue APK direkt an KingInstaller.
 */
object TtInstall {
    const val GUIDE_URL = "https://github.com/tbreitha/jellyfin-tuner-tags/blob/android-aa/ANDROID-AUTO.md"
    private const val RELEASES_URL = "https://api.github.com/repos/tbreitha/jellyfin-tuner-tags/releases?per_page=40"
    private const val PLAY_STORE = "com.android.vending"
    private const val SHELL = "com.android.shell"
    private const val KING_INSTALLER = "com.example.kinginstaller"
    private const val APK_MIME = "application/vnd.android.package-archive"
    private const val PREFS = "tt_auto"
    private const val KEY_LAST_CHECK = "update_last_check"
    private const val KEY_SKIPPED = "update_skipped"
    private const val KEY_WARNED = "install_warned_version"

    /**
     * Ist KingInstaller auf diesem Gerät? Dann Hinweise und Updates über KingInstaller (für Android Auto nötig);
     * sonst (z. B. Tablet ohne Android Auto) keine Warnung und Updates mit dem normalen Installer von Android.
     */
    fun kingInstallerAvailable(context: Context): Boolean =
        runCatching { context.packageManager.getApplicationInfo(KING_INSTALLER, 0).enabled }.getOrDefault(false)
    private const val CHECK_EVERY_MS = 12 * 60 * 60 * 1000L
    private const val TIMEOUT_MS = 20_000
    private val AA_TAG = Regex("-aa\\.(\\d+)$")
    private val AA_VERSION = Regex("-aa\\.(\\d+)")

    enum class Source { KING_INSTALLER, NORMAL, ADB, UNKNOWN }

    /** Wie wurde die App installiert? (entscheidet, ob Android Auto sie bei jeder Verbindung zeigt) */
    fun source(context: Context): Source {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return Source.UNKNOWN
        val info = runCatching { context.packageManager.getInstallSourceInfo(context.packageName) }.getOrNull() ?: return Source.UNKNOWN
        return when {
            info.initiatingPackageName == SHELL -> Source.ADB
            info.installingPackageName == PLAY_STORE -> Source.KING_INSTALLER
            else -> Source.NORMAL
        }
    }

    /** Text für die Einstellungen. */
    fun sourceText(context: Context): String = if (!kingInstallerAvailable(context)) {
        "KingInstaller ist auf diesem Gerät nicht installiert – Updates werden normal installiert. Für Android Auto per Kabel " +
            "oder Funkadapter wird KingInstaller gebraucht (tippen für die Anleitung)."
    } else when (source(context)) {
        Source.KING_INSTALLER -> "✓ Richtig installiert (Play Store als Quelle eingetragen) – die App erscheint im Auto per Kabel, " +
            "mit jedem Funkadapter und mit AAWireless."
        Source.NORMAL, Source.ADB -> "⚠ Normal installiert – im Auto erscheint die App nur mit AAWireless im Entwicklermodus, " +
            "nicht per Kabel oder mit anderen Adaptern. Mit KingInstaller neu installieren – tippen für die Anleitung."
        Source.UNKNOWN -> "Installationsweg unbekannt. Tippen für die Anleitung (Installation mit KingInstaller)."
    }

    fun openGuide(context: Context) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GUIDE_URL))) }
    }

    /** Beim Start: einmal je Version warnen, wenn die App für Android Auto falsch installiert ist. */
    fun warnIfWrongSource(activity: Activity) {
        val src = source(activity)
        if (src != Source.NORMAL && src != Source.ADB) return
        // ohne KingInstaller (z. B. Tablet ohne Android Auto): keine Warnung
        if (!kingInstallerAvailable(activity)) return
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_WARNED, null) == BuildConfig.VERSION_NAME) return
        prefs.edit().putString(KEY_WARNED, BuildConfig.VERSION_NAME).apply()
        AlertDialog.Builder(activity)
            .setTitle("Android Auto: App falsch installiert")
            .setMessage(
                "Watchify wurde normal installiert. Im Auto erscheinen „Watchify“ und „Watchify Vollbild“ " +
                    "dann nur mit AAWireless im Entwicklermodus – nicht per Kabel und nicht mit anderen Adaptern.\n\n" +
                    "Abhilfe: Einstellungen sichern (Einstellungen → Android Auto → Einstellungen exportieren), App deinstallieren " +
                    "und mit KingInstaller über Shizuku-Next neu installieren.",
            )
            .setPositiveButton("Anleitung") { _, _ -> openGuide(activity) }
            .setNegativeButton("Später", null)
            .show()
    }

    // ---------- Updates ----------

    class Release(val tag: String, val rev: Int, val name: String, val notes: String, val apkUrl: String, val apkName: String, val shaUrl: String?)

    /** Nummer der installierten Version (2.7.1-aa.18 -> 18); null = eigener Testbau ohne Nummer. */
    fun installedRev(): Int? = AA_VERSION.find(BuildConfig.VERSION_NAME)?.groupValues?.get(1)?.toIntOrNull()

    /** Neueste veröffentlichte Version von GitHub (nur Jellyfin AA, Kennung -aa.<n>). */
    suspend fun latest(): Release? = withContext(Dispatchers.IO) {
        val array = JSONArray(String(get(RELEASES_URL), Charsets.UTF_8))
        (0 until array.length()).map { array.getJSONObject(it) }
            .filter { !it.optBoolean("draft") && !it.optBoolean("prerelease") }
            .mapNotNull { o ->
                val tag = o.getString("tag_name")
                val rev = AA_TAG.find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
                val assets = o.optJSONArray("assets") ?: return@mapNotNull null
                val list = (0 until assets.length()).map { assets.getJSONObject(it) }
                val apk = list.firstOrNull { a ->
                    val n = a.getString("name")
                    n.endsWith(".apk") && n.contains("aa", ignoreCase = true)
                } ?: return@mapNotNull null
                val apkName = apk.getString("name")
                val sha = list.firstOrNull { it.getString("name") == "$apkName.sha256" }?.getString("browser_download_url")
                Release(tag, rev, o.optString("name", tag), o.optString("body"), apk.getString("browser_download_url"), apkName, sha)
            }
            .maxByOrNull { it.rev }
    }

    /** Neuere Version vorhanden? null = nein (oder Testbau). */
    suspend fun newer(): Release? {
        val installed = installedRev() ?: return null
        return latest()?.takeIf { it.rev > installed }
    }

    /** Beim Start höchstens alle 12 h nachsehen und bei einer neuen (nicht übersprungenen) Version fragen. */
    suspend fun autoCheck(activity: Activity) {
        if (installedRev() == null) return
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST_CHECK, 0) < CHECK_EVERY_MS) return
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
        val release = runCatching { newer() }.onFailure { Timber.w(it, "Update-Prüfung") }.getOrNull() ?: return
        if (prefs.getInt(KEY_SKIPPED, 0) >= release.rev) return
        if (!activity.isFinishing) offer(activity, release, allowSkip = true)
    }

    /** Von Hand (Einstellungen): nachsehen und Ergebnis immer melden. */
    suspend fun manualCheck(activity: Activity) {
        if (installedRev() == null) {
            Toast.makeText(activity, "Testbau ohne Versionsnummer – keine Update-Prüfung.", Toast.LENGTH_LONG).show()
            return
        }
        val release = runCatching { newer() }.getOrElse {
            Toast.makeText(activity, "GitHub nicht erreichbar: ${it.message}", Toast.LENGTH_LONG).show()
            return
        }
        if (release == null) {
            Toast.makeText(activity, "Watchify ist aktuell (${BuildConfig.VERSION_NAME}).", Toast.LENGTH_LONG).show()
            return
        }
        offer(activity, release, allowSkip = false)
    }

    private fun offer(activity: Activity, release: Release, allowSkip: Boolean) {
        val notes = release.notes.replace(Regex("[*`#>]"), "").trim().take(1500)
        val king = kingInstallerAvailable(activity)
        AlertDialog.Builder(activity)
            .setTitle("Neue Version: ${release.name}")
            .setMessage(
                "Installiert: ${BuildConfig.VERSION_NAME}\n\n$notes\n\n" +
                    if (king) {
                        "Die APK wird heruntergeladen und an KingInstaller übergeben – nur so bleibt die App im Auto bei jeder " +
                            "Verbindung sichtbar. Shizuku-Next muss dafür laufen."
                    } else {
                        "Die APK wird heruntergeladen und mit dem normalen Installer von Android installiert."
                    },
            )
            .setPositiveButton(if (king) "Mit KingInstaller installieren" else "Installieren") { _, _ -> download(activity, release) }
            .apply { if (allowSkip) setNeutralButton("Diese Version überspringen") { _, _ -> skip(activity, release) } }
            .setNegativeButton("Später", null)
            .show()
    }

    private fun skip(context: Context, release: Release) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_SKIPPED, release.rev).apply()
    }

    private fun download(activity: Activity, release: Release) {
        val owner = activity as? androidx.lifecycle.LifecycleOwner ?: return
        val toast = Toast.makeText(activity, "Lade ${release.apkName} …", Toast.LENGTH_LONG)
        toast.show()
        owner.lifecycleScope.launch {
            val file = runCatching { fetchApk(activity, release) }.getOrElse {
                Timber.e(it, "Update laden")
                AlertDialog.Builder(activity).setTitle("Download fehlgeschlagen").setMessage(it.message ?: it.javaClass.simpleName)
                    .setPositiveButton(android.R.string.ok, null).show()
                return@launch
            }
            installWithKingInstaller(activity, file)
        }
    }

    private suspend fun fetchApk(context: Context, release: Release): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, release.apkName)
        val digest = MessageDigest.getInstance("SHA-256")
        open(release.apkUrl).use { input ->
            file.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    out.write(buffer, 0, n)
                }
            }
        }
        release.shaUrl?.let { url ->
            val expected = String(get(url), Charsets.UTF_8).trim().substringBefore(' ').lowercase()
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (expected.length == 64 && expected != actual) {
                file.delete()
                error("Prüfsumme stimmt nicht – Datei beschädigt.")
            }
        }
        file
    }

    /** APK an KingInstaller übergeben; fehlt KingInstaller, erklären statt normal zu installieren. */
    fun installWithKingInstaller(activity: Activity, file: File) {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.tt-files", file)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK_MIME).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // ohne KingInstaller: ganz normal mit dem Paketinstaller von Android installieren
        if (!kingInstallerAvailable(activity)) {
            try {
                activity.startActivity(Intent(intent).setPackage(systemInstaller(activity, intent)))
                return
            } catch (e: ActivityNotFoundException) {
                Timber.w(e, "Paketinstaller")
            }
        }
        val king = activity.packageManager.queryIntentActivities(intent, 0)
            .firstOrNull { it.activityInfo.packageName == KING_INSTALLER || it.activityInfo.packageName.contains("kinginstaller", ignoreCase = true) }
        if (king != null) {
            intent.setClassName(king.activityInfo.packageName, king.activityInfo.name)
            try {
                activity.startActivity(intent)
                return
            } catch (e: ActivityNotFoundException) {
                Timber.w(e, "KingInstaller")
            }
        }
        AlertDialog.Builder(activity)
            .setTitle("KingInstaller nicht gefunden")
            .setMessage(
                "Die neue Version ist geladen, aber KingInstaller ist nicht installiert. Ein normales Installieren würde die App " +
                    "im Auto wieder unsichtbar machen (außer mit AAWireless). Bitte KingInstaller und Shizuku-Next einrichten.",
            )
            .setPositiveButton("Anleitung") { _, _ -> openGuide(activity) }
            .setNeutralButton("Teilen …") { _, _ ->
                runCatching {
                    activity.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType(APK_MIME).putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                            "APK öffnen mit",
                        ),
                    )
                }
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    /** Paketinstaller von Android (nicht KingInstaller), der die APK öffnen kann; null = Auswahl dem System überlassen. */
    private fun systemInstaller(activity: Activity, intent: Intent): String? =
        activity.packageManager.queryIntentActivities(intent, 0)
            .map { it.activityInfo.packageName }
            .firstOrNull { !it.contains("kinginstaller", ignoreCase = true) && it.contains("packageinstaller") }

    private fun open(address: String): java.io.InputStream {
        var url = URL(address)
        repeat(6) {
            val c = url.openConnection() as HttpURLConnection
            c.connectTimeout = TIMEOUT_MS
            c.readTimeout = TIMEOUT_MS
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "Jellyfin-AA/${BuildConfig.VERSION_NAME}")
            c.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream, */*")
            val code = c.responseCode
            if (code in 300..399) {
                val location = c.getHeaderField("Location")
                c.disconnect()
                url = URL(url, location ?: error("Weiterleitung ohne Ziel"))
                return@repeat
            }
            if (code !in 200..299) {
                c.disconnect()
                error("HTTP $code")
            }
            return c.inputStream
        }
        error("Zu viele Weiterleitungen")
    }

    private fun get(address: String): ByteArray = open(address).use { it.readBytes() }
}
