package org.jellyfin.mobile.tt.auto

import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.annotation.DrawableRes
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.Speed
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.launch
import org.jellyfin.mobile.R
import org.jellyfin.mobile.app.ApiClientController
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemDto
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import timber.log.Timber
import java.util.UUID

/**
 * Tuner-Tags: Hauptansicht in Android Auto – Live-TV-Bild im Vollbild, oben rechts Senderliste, Kanal −/+ und
 * letzter Sender, unten Pause und Info. Wischen hoch/runter schaltet um (sofern das Auto Gesten liefert).
 */
class TtLiveScreen(carContext: CarContext) : Screen(carContext), DefaultLifecycleObserver, KoinComponent {
    private val controller: ApiClientController by inject()
    private val api: ApiClient by inject()
    private val autoPlayer = TtAutoPlayer(carContext)
    private val renderer = TtSurfaceRenderer(carContext, autoPlayer.player)
    private var hardware: CarHardwareManager? = null
    private var moving = false

    /** Live-TV-Daten (null bis die Anmeldung geladen ist). */
    var tv: TtLiveTv? = null
        private set

    /** Gerade laufender Sender (für die Senderliste). */
    val currentChannelId: UUID? get() = autoPlayer.current?.id

    /** Senderlogos für die Listen (Bitmap je Sender). */
    val logos = HashMap<UUID, Bitmap>()

    /** Fehler beim Bedienen: melden und anzeigen statt Absturz. */
    private val errors = TtCrashReport.handler(api, "Android Auto") { e ->
        renderer.setMessage("Fehler: ${e.javaClass.simpleName}")
    }

    /** Knopfdruck abgesichert ausführen. */
    fun safe(where: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            renderer.setMessage("Fehler: ${e.javaClass.simpleName}")
            lifecycleScope.launch(errors) { TtCrashReport.report(api, where, e) }
        }
    }

    init {
        TtCrashReport.install(api)
        lifecycle.addObserver(this)
        renderer.onTap = { toggleInfo() }
        renderer.onSwipe = { zap(it) }
        autoPlayer.onError = { code ->
            renderer.hideLoading()
            renderer.setMessage("Sender kann gerade nicht abgespielt werden\n($code)")
        }
        // Lenkradtasten / Titel vor-zurück am Autoradio schalten Sender um
        autoPlayer.onSkip = { step -> zap(step) }
    }

    override fun onCreate(owner: LifecycleOwner) {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(renderer)
        renderer.setMessage("Verbinde mit Jellyfin …")
        watchSpeed()
        lifecycleScope.launch(errors) { connect() }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        runCatching { hardware?.carInfo?.removeSpeedListener(speedListener) }
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
        renderer.release()
        autoPlayer.release()
    }

    private suspend fun connect() {
        val user = runCatching { controller.loadSavedServerUser() }.getOrNull()?.user
        if (user?.accessToken == null) {
            renderer.setMessage("Bitte zuerst in der App „Jellyfin AA“ auf dem Handy anmelden.")
            return
        }
        val t = TtLiveTv(carContext, api, user.userId)
        tv = t
        autoPlayer.audioOffsetMs = t.audioOffsetMs
        val list = runCatching { t.channels() }.getOrElse {
            Timber.e(it, "Sender laden")
            renderer.setMessage("Keine Verbindung zum Jellyfin-Server")
            return
        }
        if (list.isEmpty()) {
            renderer.setMessage("Keine Sender in dieser Liste")
            return
        }
        play(t.channel(t.lastChannelId) ?: list.first())
        invalidate()
    }

    // ---------- Bedienung ----------

    fun play(channel: BaseItemDto) {
        val t = tv ?: return
        val current = autoPlayer.current
        if (current != null && current.id != channel.id) t.previousChannelId = current.id
        t.lastChannelId = channel.id
        renderer.setMessage(if (moving) DRIVING else null)
        renderer.showLoading(channel, t.logoUrl(channel))
        renderer.showInfo(channel, t.next[channel.id], t.logoUrl(channel), t.selectedList)
        lifecycleScope.launch(errors) {
            autoPlayer.play(channel, t.bitrate, TtLiveTv.nowText(channel)).onFailure {
                Timber.e(it, "Wiedergabe")
                renderer.hideLoading()
                renderer.setMessage("Sender kann nicht abgespielt werden")
            }
            invalidate()
        }
    }

    fun zap(step: Int) {
        val t = tv ?: return
        lifecycleScope.launch(errors) {
            runCatching { t.channels() } // Liste ggf. auffrischen (60 s Zwischenspeicher)
            t.neighbour(autoPlayer.current?.id, step)?.let(::play)
        }
    }

    private fun previous() {
        val t = tv ?: return
        t.channel(t.previousChannelId)?.let(::play)
    }

    /** Senderliste gewechselt: neu laden, laufender Sender bleibt. */
    fun listChanged() {
        val t = tv ?: return
        lifecycleScope.launch(errors) {
            val list = runCatching { t.channels(force = true) }.getOrDefault(emptyList())
            if (autoPlayer.current == null) list.firstOrNull()?.let(::play)
        }
    }

    /** Ton-Versatz ändern (wirkt sofort). */
    fun setAudioOffset(ms: Int) {
        val t = tv ?: return
        t.audioOffsetMs = ms
        autoPlayer.audioOffsetMs = t.audioOffsetMs
    }

    /** Qualität geändert: aktuellen Sender neu starten. */
    fun replay() {
        autoPlayer.current?.let(::play)
    }

    private fun togglePause() {
        val p = autoPlayer.player
        p.playWhenReady = !p.playWhenReady
        invalidate()
    }

    private fun toggleInfo() {
        val t = tv ?: return
        val c = autoPlayer.current?.let { t.channel(it.id) ?: it }
        renderer.toggleInfo(c, c?.let { t.next[it.id] }, c?.let { t.logoUrl(it) }, t.selectedList)
    }

    /** Logos der Sender laden (für die Liste), danach [onLoaded]. */
    fun loadLogos(channels: List<BaseItemDto>, onLoaded: () -> Unit) {
        val t = tv ?: return
        val missing = channels.filter { it.id !in logos }
        if (missing.isEmpty()) return
        lifecycleScope.launch(errors) {
            val loader = SingletonImageLoader.get(carContext)
            for (c in missing) {
                val url = t.logoUrl(c) ?: continue
                val image = runCatching {
                    loader.execute(ImageRequest.Builder(carContext).data(url).allowHardware(false).build()).image
                }.getOrNull() ?: continue
                logos[c.id] = image.toBitmap()
            }
            onLoaded()
        }
    }

    // ---------- Fahrt erkennen: während der Fahrt nur Ton ----------

    private val speedListener = OnCarDataAvailableListener<Speed> { speed ->
        val value = speed.rawSpeedMetersPerSecond
        if (value.status != CarValue.STATUS_SUCCESS) return@OnCarDataAvailableListener
        val nowMoving = (value.value ?: 0f) > MOVING_MS
        if (nowMoving != moving) {
            moving = nowMoving
            renderer.setVideoHidden(nowMoving)
            renderer.setMessage(if (nowMoving) DRIVING else null)
        }
    }

    private fun watchSpeed() {
        fun listen() {
            runCatching {
                val hw = carContext.getCarService(CarHardwareManager::class.java)
                hardware = hw
                hw.carInfo.addSpeedListener(ContextCompat.getMainExecutor(carContext), speedListener)
            }.onFailure { Timber.w(it, "Geschwindigkeit nicht verfügbar") }
        }
        if (carContext.checkSelfPermission(SPEED_PERMISSION) == PackageManager.PERMISSION_GRANTED) {
            listen()
        } else {
            runCatching {
                carContext.requestPermissions(listOf(SPEED_PERMISSION)) { granted, _ -> if (SPEED_PERMISSION in granted) listen() }
            }.onFailure { Timber.w(it, "Berechtigung Geschwindigkeit") }
        }
    }

    // ---------- Vorlage ----------

    private fun icon(@DrawableRes res: Int) = CarIcon.Builder(IconCompat.createWithResource(carContext, res)).build()

    private fun action(@DrawableRes res: Int, title: String? = null, onClick: () -> Unit): Action =
        Action.Builder().setIcon(icon(res)).apply { if (title != null) setTitle(title) }
            .setOnClickListener { safe(title ?: "Knopf") { onClick() } }.build()

    override fun onGetTemplate(): Template {
        val strip = ActionStrip.Builder()
            .addAction(action(R.drawable.ic_tt_list, "Sender") { screenManager.push(TtChannelListScreen(carContext, this)) })
            .addAction(action(R.drawable.ic_tt_down) { zap(-1) })
            .addAction(action(R.drawable.ic_tt_up) { zap(1) })
            .addAction(action(R.drawable.ic_tt_history) { previous() })
            .build()
        val builder = NavigationTemplate.Builder().setActionStrip(strip)
        if (carContext.carAppApiLevel >= 2) {
            val playing = autoPlayer.player.playWhenReady
            builder.setMapActionStrip(
                ActionStrip.Builder()
                    .addAction(action(if (playing) R.drawable.ic_tt_pause else R.drawable.ic_tt_play) { togglePause() })
                    .addAction(action(R.drawable.ic_tt_info) { toggleInfo() })
                    .build(),
            )
        }
        return builder.build()
    }

    private companion object {
        const val SPEED_PERMISSION = "com.google.android.gms.permission.CAR_SPEED"
        const val MOVING_MS = 2f // ab ~7 km/h gilt das Auto als fahrend
        const val DRIVING = "Während der Fahrt nur Ton – das Bild kommt im Stand zurück."
    }
}
