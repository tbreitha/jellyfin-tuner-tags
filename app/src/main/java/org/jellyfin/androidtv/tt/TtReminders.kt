package org.jellyfin.androidtv.tt

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.browsing.MainActivity
import org.jellyfin.androidtv.util.PlaybackHelper
import org.jellyfin.sdk.model.api.BaseItemDto
import org.koin.java.KoinJavaComponent
import timber.log.Timber
import java.lang.ref.WeakReference
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

/** Eine gemerkte Sendung. */
@Serializable
data class TtReminder(
	val programId: String,
	val channelId: String,
	val channelName: String,
	val name: String,
	/** Beginn in ms seit 1970. */
	val start: Long,
)

/**
 * Erinnerungen an kommende Sendungen ("Erinnern" in den Sendungsdetails).
 *
 * Gespeichert in SharedPreferences, vergangene werden verworfen. Geprüft wird mit einem Zeitgeber in der App,
 * solange sie im Vordergrund ist (kein AlarmManager): etwa 1 Minute vor Beginn erscheint ein Dialog
 * "<Sendung> beginnt gleich auf <Sender> – Umschalten?". Läuft die App zu diesem Zeitpunkt nicht im Vordergrund,
 * kommt die Erinnerung nach, sobald sie innerhalb von 5 Minuten nach Beginn wieder geöffnet wird.
 */
object TtReminders {
	private const val PREFS = "tt_reminders"
	private const val KEY = "list"
	private const val LEAD_MS = 60_000L
	private const val LATE_MS = 5 * 60_000L

	private lateinit var app: Application
	private val json = Json { ignoreUnknownKeys = true }
	private var resumed: WeakReference<Activity>? = null
	private var loop: Job? = null
	private var dialogShowing = false

	/** Alle Erinnerungen (Compose-beobachtbar, damit die Sendungsdetails den Knopf umschalten). */
	var all by mutableStateOf<List<TtReminder>>(emptyList())
		private set

	/**
	 * Umschalten im laufenden Live-TV-Player (setzt der Player, solange er offen ist; true = umgeschaltet);
	 * sonst wird der Sender neu gestartet.
	 */
	@JvmStatic
	var switchHandler: ((UUID) -> Boolean)? = null

	fun init(application: Application) {
		app = application
		all = load()
		application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
			override fun onActivityResumed(activity: Activity) {
				resumed = WeakReference(activity)
				check()
			}

			override fun onActivityPaused(activity: Activity) {
				if (resumed?.get() === activity) resumed = null
			}

			override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
			override fun onActivityStarted(activity: Activity) = Unit
			override fun onActivityStopped(activity: Activity) = Unit
			override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
			override fun onActivityDestroyed(activity: Activity) = Unit
		})
		ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
			override fun onStart(owner: LifecycleOwner) {
				loop?.cancel()
				loop = MainScope().launch {
					while (isActive) {
						check()
						delay(15_000)
					}
				}
			}

			override fun onStop(owner: LifecycleOwner) {
				loop?.cancel()
				loop = null
			}
		})
	}

	private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

	private fun load(): List<TtReminder> = runCatching {
		prefs().getString(KEY, null)?.let { json.decodeFromString<List<TtReminder>>(it) }
	}.getOrNull().orEmpty().filter { it.start + LATE_MS > System.currentTimeMillis() }

	private fun save(list: List<TtReminder>) {
		all = list
		prefs().edit().putString(KEY, json.encodeToString(list)).apply()
	}

	fun has(programId: UUID): Boolean = all.any { it.programId == programId.toString() }

	private fun LocalDateTime.millis() = atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

	/** Erinnerung für eine kommende Sendung an- bzw. abschalten; true = jetzt gesetzt. */
	fun toggle(program: BaseItemDto, channel: BaseItemDto): Boolean {
		val id = program.id.toString()
		if (all.any { it.programId == id }) {
			save(all.filter { it.programId != id })
			return false
		}
		val start = program.startDate?.millis() ?: return false
		if (start <= System.currentTimeMillis()) return false
		save(
			(all + TtReminder(
				programId = id,
				channelId = (program.channelId ?: channel.id).toString(),
				channelName = channel.name ?: program.channelName.orEmpty(),
				name = program.name.orEmpty(),
				start = start,
			)).sortedBy { it.start }
		)
		return true
	}

	/** Fällige Erinnerung anzeigen (eine nach der anderen), abgelaufene verwerfen. */
	private fun check() {
		if (!::app.isInitialized || dialogShowing) return
		val now = System.currentTimeMillis()
		val fresh = all.filter { it.start + LATE_MS > now }
		if (fresh.size != all.size) save(fresh)
		val due = fresh.firstOrNull { it.start - LEAD_MS <= now } ?: return
		// nur in der Fernseh-Oberfläche (dort kann umgeschaltet werden)
		val activity = resumed?.get() as? MainActivity ?: return
		if (activity.isFinishing || activity.isDestroyed) return
		save(all.filter { it.programId != due.programId })
		show(activity, due)
	}

	private fun show(activity: Activity, r: TtReminder) {
		dialogShowing = true
		val dialog = AlertDialog.Builder(activity)
			.setTitle(R.string.tt_reminder_title)
			.setMessage(activity.getString(R.string.tt_reminder_message, r.name, r.channelName))
			.setPositiveButton(R.string.tt_reminder_switch) { _, _ -> switchTo(activity, r) }
			.setNegativeButton(R.string.tt_reminder_dismiss, null)
			.create()
		dialog.setOnDismissListener {
			dialogShowing = false
			// weitere fällige Erinnerungen gleich danach
			MainScope().launch { delay(500); check() }
		}
		dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus() }
		dialog.show()
	}

	private fun switchTo(activity: Activity, r: TtReminder) {
		val id = runCatching { UUID.fromString(r.channelId) }.getOrNull() ?: return
		runCatching { KoinJavaComponent.get<ChannelLists>(ChannelLists::class.java).lastChannelId = id.toString() }
		if (switchHandler?.invoke(id) != true) {
			try {
				KoinJavaComponent.get<PlaybackHelper>(PlaybackHelper::class.java).retrieveAndPlay(id, false, activity)
			} catch (e: Exception) {
				Timber.w(e, "Reminder: unable to start channel")
			}
		}
	}
}
