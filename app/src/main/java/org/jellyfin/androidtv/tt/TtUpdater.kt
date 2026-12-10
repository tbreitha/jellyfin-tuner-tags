package org.jellyfin.androidtv.tt

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jellyfin.androidtv.BuildConfig
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.util.MarkdownRenderer
import org.jellyfin.sdk.api.client.HttpClientOptions
import org.jellyfin.sdk.api.okhttp.OkHttpFactory
import org.koin.java.KoinJavaComponent
import timber.log.Timber
import java.io.File
import java.security.MessageDigest

/** Gefundene neuere App-Version (GitHub-Release mit passender APK). */
data class TtUpdate(
	val rev: Int,
	val version: String,
	val releaseName: String,
	val notes: String,
	val apkName: String,
	val apkUrl: String,
	val apkSize: Long,
	val sha256Url: String?,
)

/**
 * Update-Suche für Jellyfin TT über die öffentlichen GitHub-Releases von tbreitha/jellyfin-tuner-tags.
 *
 * Die TV-APK heißt `Watchify-ATV_<version>-tt.<n>.apk` (früher `jellyfin-tt-tv_<version>-tt.<n>.apk`) und liegt entweder in einem eigenen Release (Tag endet auf
 * `-tt.<n>`) oder zusammen mit dem Server in einem Tuner-Tags-Release. Maßgeblich ist <n> aus dem Namen der APK
 * (bzw. dem Tag); ist es größer als das der installierten Version, wird ein Dialog angeboten. Debug-Builds und
 * Versionen ohne `-tt.`-Endung suchen nicht.
 */
object TtUpdater {
	private const val RELEASES_URL = "https://api.github.com/repos/tbreitha/jellyfin-tuner-tags/releases?per_page=50"
	private const val PREFS = "tt_update"
	private const val KEY_LAST_CHECK = "last_check"
	private const val INTERVAL_MS = 12 * 60 * 60 * 1000L

	// seit tt.29 „Watchify-ATV_…apk“; der alte Name bleibt erkannt (Releases tragen für ältere Versionen beide)
	private val apkPattern = Regex("""^(?:Watchify-ATV_|jellyfin-tt-tv_)(.+-tt\.(\d+))\.apk$""")
	private val tagPattern = Regex("""-tt\.(\d+)$""")
	private val versionPattern = Regex("""-tt\.(\d+)$""")

	/** Heruntergeladene APK, die nach dem Erlauben von "Unbekannte Apps installieren" noch installiert werden soll. */
	private var pendingApk: File? = null
	private var startCheckDone = false

	/** <n> der installierten Version (null = Debug-Build oder keine TT-Version). */
	val installedRev: Int?
		get() = if (BuildConfig.DEBUG) null else installedRevOf(BuildConfig.VERSION_NAME)

	fun installedRevOf(versionName: String): Int? = versionPattern.find(versionName)?.groupValues?.get(1)?.toIntOrNull()

	private fun client(): OkHttpClient {
		val factory = KoinJavaComponent.get<OkHttpFactory>(OkHttpFactory::class.java)
		val options = KoinJavaComponent.get<HttpClientOptions>(HttpClientOptions::class.java)
		return factory.createClient(options)
	}

	/** Neuestes TT-Release aus der JSON-Antwort der GitHub-API (null = keins gefunden). */
	fun parseReleases(json: String): TtUpdate? {
		val releases = Json.parseToJsonElement(json) as? JsonArray ?: return null
		var best: TtUpdate? = null
		for (element in releases) {
			val r = element as? JsonObject ?: continue
			if (r["draft"]?.jsonPrimitive?.booleanOrNull == true) continue
			val tag = r["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
			val assets = r["assets"]?.jsonArray.orEmpty().mapNotNull { it as? JsonObject }
			val names = assets.associateBy { it["name"]?.jsonPrimitive?.contentOrNull.orEmpty() }
			for ((name, asset) in names) {
				val m = apkPattern.find(name) ?: continue
				val rev = m.groupValues[2].toIntOrNull() ?: tagPattern.find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: continue
				val url = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: continue
				if (best != null && best.rev >= rev) continue
				best = TtUpdate(
					rev = rev,
					version = m.groupValues[1],
					releaseName = r["name"]?.jsonPrimitive?.contentOrNull?.ifBlank { null } ?: tag,
					notes = r["body"]?.jsonPrimitive?.contentOrNull.orEmpty(),
					apkName = name,
					apkUrl = url,
					apkSize = asset["size"]?.jsonPrimitive?.longOrNull ?: -1L,
					sha256Url = names["$name.sha256"]?.get("browser_download_url")?.jsonPrimitive?.contentOrNull,
				)
			}
		}
		return best
	}

	/** Neuere Version auf GitHub (null = keine oder Fehler). */
	suspend fun findUpdate(): Result<TtUpdate?> = withContext(Dispatchers.IO) {
		runCatching {
			val current = installedRev ?: return@runCatching null
			val request = Request.Builder()
				.url(RELEASES_URL)
				.header("Accept", "application/vnd.github+json")
				.build()
			val body = client().newCall(request).execute().use { response ->
				if (!response.isSuccessful) error("HTTP ${response.code}")
				checkNotNull(response.body).string()
			}
			parseReleases(body)?.takeIf { it.rev > current }
		}
	}

	/** Beim App-Start: höchstens alle 12 h still suchen, nur bei einem Treffer erscheint der Dialog. */
	fun checkOnStart(activity: Activity, scope: CoroutineScope) {
		if (startCheckDone || installedRev == null) return
		startCheckDone = true
		val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
		val now = System.currentTimeMillis()
		if (now - prefs.getLong(KEY_LAST_CHECK, 0L) in 0 until INTERVAL_MS) return
		scope.launch {
			val result = findUpdate()
			if (result.isSuccess) prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
			else Timber.w(result.exceptionOrNull(), "TT update check failed")
			val update = result.getOrNull() ?: return@launch
			if (!activity.isFinishing && !activity.isDestroyed) showUpdateDialog(activity, update)
		}
	}

	/** Über die Einstellungen: sofort suchen und das Ergebnis immer melden. */
	fun checkNow(activity: Activity, scope: CoroutineScope = MainScope()) {
		val current = installedRev
		if (current == null) {
			Toast.makeText(activity, R.string.tt_update_not_tt, Toast.LENGTH_LONG).show()
			return
		}
		Toast.makeText(activity, R.string.tt_update_searching, Toast.LENGTH_SHORT).show()
		scope.launch {
			val result = findUpdate()
			if (activity.isFinishing || activity.isDestroyed) return@launch
			val update = result.getOrNull()
			when {
				result.isFailure -> Toast.makeText(
					activity,
					activity.getString(R.string.tt_update_error, result.exceptionOrNull()?.message.orEmpty()),
					Toast.LENGTH_LONG
				).show()

				update == null -> Toast.makeText(activity, activity.getString(R.string.tt_update_current, BuildConfig.VERSION_NAME), Toast.LENGTH_LONG).show()
				else -> {
					activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
					showUpdateDialog(activity, update)
				}
			}
		}
	}

	private fun dp(context: Context, value: Int) =
		TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()

	/** Dialog mit Release-Name und Änderungen (▲▼ blättert im Text), "Herunterladen und installieren" / "Später". */
	fun showUpdateDialog(activity: Activity, update: TtUpdate) {
		val markdown = runCatching { KoinJavaComponent.get<MarkdownRenderer>(MarkdownRenderer::class.java) }.getOrNull()
		val text = TextView(activity).apply {
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
			setText(markdown?.toMarkdownSpanned(update.notes) ?: update.notes)
		}
		val header = TextView(activity).apply {
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
			setText(activity.getString(R.string.tt_update_versions, BuildConfig.VERSION_NAME, update.version))
			setPadding(0, 0, 0, dp(activity, 10))
		}
		// fokussierbar, damit ▲▼ im Text blättert; am Ende wandert der Fokus zu den Knöpfen
		val scroll = ScrollView(activity).apply {
			isFocusable = true
			addView(text)
			layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (activity.resources.displayMetrics.heightPixels * 0.5).toInt())
		}
		val content = LinearLayout(activity).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(activity, 24), dp(activity, 12), dp(activity, 24), 0)
			addView(header)
			addView(scroll)
		}
		val dialog = AlertDialog.Builder(activity)
			.setTitle(activity.getString(R.string.tt_update_title, update.releaseName))
			.setView(content)
			.setPositiveButton(R.string.tt_update_install) { _, _ -> download(activity, update) }
			.setNegativeButton(R.string.tt_update_later, null)
			.create()
		dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus() }
		dialog.show()
	}

	private fun download(activity: Activity, update: TtUpdate) {
		val progressText = TextView(activity).apply {
			setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
			text = activity.getString(R.string.tt_update_downloading, 0)
		}
		val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
		val content = LinearLayout(activity).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(activity, 24), dp(activity, 16), dp(activity, 24), dp(activity, 8))
			addView(progressText)
			addView(bar)
		}
		var job: Job? = null
		val dialog = AlertDialog.Builder(activity)
			.setTitle(update.apkName)
			.setView(content)
			.setCancelable(false)
			.setNegativeButton(R.string.lbl_cancel) { _, _ -> job?.cancel() }
			.create()
		dialog.show()

		job = MainScope().launch {
			val result = withContext(Dispatchers.IO) {
				runCatching {
					val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
					dir.listFiles()?.forEach { it.delete() }
					val file = File(dir, update.apkName)
					val http = client()
					val digest = MessageDigest.getInstance("SHA-256")
					http.newCall(Request.Builder().url(update.apkUrl).build()).execute().use { response ->
						if (!response.isSuccessful) error("HTTP ${response.code}")
						val total = checkNotNull(response.body).contentLength().takeIf { it > 0 } ?: update.apkSize
						checkNotNull(response.body).byteStream().use { input ->
							file.outputStream().use { output ->
								val buffer = ByteArray(64 * 1024)
								var done = 0L
								var lastPercent = -1
								while (true) {
									ensureActive()
									val n = input.read(buffer)
									if (n < 0) break
									output.write(buffer, 0, n)
									digest.update(buffer, 0, n)
									done += n
									if (total > 0) {
										val percent = (done * 100 / total).toInt()
										if (percent != lastPercent) {
											lastPercent = percent
											withContext(Dispatchers.Main) {
												bar.progress = percent
												progressText.text = activity.getString(R.string.tt_update_downloading, percent)
											}
										}
									}
								}
							}
						}
					}
					val actual = digest.digest().joinToString("") { "%02x".format(it) }
					update.sha256Url?.let { url ->
						val expected = http.newCall(Request.Builder().url(url).build()).execute().use { response ->
							if (!response.isSuccessful) error("HTTP ${response.code} (sha256)")
							checkNotNull(response.body).string().trim().split(Regex("\\s+")).firstOrNull()?.lowercase()
						}
						if (expected != actual) {
							file.delete()
							error(activity.getString(R.string.tt_update_checksum))
						}
					}
					file
				}
			}
			dialog.dismiss()
			if (activity.isFinishing || activity.isDestroyed) return@launch
			result.onSuccess { install(activity, it) }
				.onFailure {
					if (it is kotlinx.coroutines.CancellationException) return@onFailure
					Timber.w(it, "TT update download failed")
					Toast.makeText(activity, activity.getString(R.string.tt_update_error, it.message.orEmpty()), Toast.LENGTH_LONG).show()
				}
		}
	}

	private fun canInstall(context: Context) =
		Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

	private fun install(activity: Activity, apk: File) {
		if (!canInstall(activity)) {
			// erst "Unbekannte Apps installieren" für diese App erlauben; nach der Rückkehr geht es weiter (onResume)
			pendingApk = apk
			Toast.makeText(activity, R.string.tt_update_allow_unknown, Toast.LENGTH_LONG).show()
			val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
			try {
				activity.startActivity(intent)
			} catch (_: ActivityNotFoundException) {
				runCatching { activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
			}
			return
		}
		pendingApk = null
		val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.tt.updates", apk)
		val intent = Intent(Intent.ACTION_VIEW)
			.setDataAndType(uri, "application/vnd.android.package-archive")
			.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
		try {
			activity.startActivity(intent)
		} catch (e: ActivityNotFoundException) {
			Toast.makeText(activity, activity.getString(R.string.tt_update_error, e.message.orEmpty()), Toast.LENGTH_LONG).show()
		}
	}

	/** Nach der Rückkehr aus den Einstellungen: liegt eine APK bereit und ist die Installation jetzt erlaubt, weitermachen. */
	fun resumePendingInstall(activity: Activity) {
		val apk = pendingApk ?: return
		if (!apk.exists()) { pendingApk = null; return }
		if (canInstall(activity)) install(activity, apk)
	}
}
