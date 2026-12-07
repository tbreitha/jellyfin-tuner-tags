package org.jellyfin.mobile.tt.auto

import android.content.pm.PackageManager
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
import org.jellyfin.mobile.R
import org.jellyfin.sdk.model.api.BaseItemDto
import timber.log.Timber

/**
 * Tuner-Tags: Hauptansicht in Android Auto (Vollbild, Navigations-App) – Live-TV-Bild im Vollbild, oben rechts
 * Senderliste, Kanal −/+ und letzter Sender, unten Pause, Mediathek, YouTube, Bildformat. Wischen hoch/runter
 * schaltet um. Mediathek (Filme, Serien, Musik) als Liste über dem Bild, Wiedergabe auf derselben Fläche.
 */
class TtLiveScreen(carContext: CarContext) : Screen(carContext), DefaultLifecycleObserver {
    private val live = TtLiveController(carContext, "Android Auto")
    private var hardware: CarHardwareManager? = null

    val tv: TtLiveTv? get() = live.tv
    val currentChannelId get() = live.currentChannelId
    val logos get() = live.logos

    fun safe(where: String, block: () -> Unit) = live.safe(where, block)
    fun play(channel: BaseItemDto) = live.play(channel)
    fun listChanged() = live.listChanged()
    fun setAudioOffset(ms: Int) = live.setAudioOffset(ms)
    fun replay() = live.replay()
    fun loadLogos(channels: List<BaseItemDto>, onLoaded: () -> Unit) = live.loadLogos(channels, onLoaded)
    val driveLock get() = live.driveLock
    fun toggleDriveLock() = live.toggleDriveLock()

    init {
        lifecycle.addObserver(this)
        live.onChanged = { invalidate() }
        live.onDriveLockChanged = { on -> if (on) watchSpeed() else stopSpeed() }
    }

    override fun onCreate(owner: LifecycleOwner) {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(live.renderer)
        if (live.driveLock) watchSpeed()
        live.start()
    }

    override fun onStart(owner: LifecycleOwner) = live.resume()

    override fun onDestroy(owner: LifecycleOwner) {
        stopSpeed()
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
        live.release()
    }

    // ---------- Fahrt erkennen: während der Fahrt nur Ton ----------

    private val speedListener = OnCarDataAvailableListener<Speed> { speed ->
        val value = speed.rawSpeedMetersPerSecond
        if (value.status != CarValue.STATUS_SUCCESS) return@OnCarDataAvailableListener
        live.setMoving((value.value ?: 0f) > MOVING_MS)
    }

    private fun stopSpeed() {
        runCatching { hardware?.carInfo?.removeSpeedListener(speedListener) }
        hardware = null
    }

    private fun watchSpeed() {
        if (hardware != null) return
        fun listen() {
            if (hardware != null) return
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
        if (live.youtubeActive) return youtubeTemplate()
        if (live.browser.isOpen) return browserTemplate()
        if (live.mediaActive) return mediaTemplate()
        val strip = ActionStrip.Builder()
            .addAction(action(R.drawable.ic_tt_list, "Sender") { screenManager.push(TtChannelListScreen(carContext, this)) })
            .addAction(action(R.drawable.ic_tt_down) { live.zap(-1) })
            .addAction(action(R.drawable.ic_tt_up) { live.zap(1) })
            .addAction(action(R.drawable.ic_tt_history) { live.previous() })
            .build()
        val builder = NavigationTemplate.Builder().setActionStrip(strip)
        if (carContext.carAppApiLevel >= 2) {
            // Infoleiste: Bild antippen
            builder.setMapActionStrip(
                ActionStrip.Builder()
                    .addAction(action(if (live.playing) R.drawable.ic_tt_pause else R.drawable.ic_tt_play) { live.togglePause() })
                    .addAction(action(R.drawable.ic_tt_library) { live.browser.showLibrary() })
                    .addAction(action(R.drawable.ic_tt_youtube) { live.openYouTube() })
                    .addAction(action(R.drawable.ic_tt_aspect) { live.cycleScale() })
                    .build(),
            )
        }
        return builder.build()
    }

    /** Film/Folge/Musik: oben Mediathek, zurück/vor, TV; unten Pause, Bildformat, YouTube. */
    private fun mediaTemplate(): Template {
        val audio = live.mediaIsAudio
        val strip = ActionStrip.Builder()
            .addAction(action(R.drawable.ic_tt_library, "Mediathek") { live.browser.showLibrary() })
            .addAction(action(if (audio) R.drawable.ic_tt_prev else R.drawable.ic_tt_rewind) {
                if (audio) live.skipMedia(-1) else live.seek(-TtLiveController.BACK_MS)
            })
            .addAction(action(if (audio) R.drawable.ic_tt_next else R.drawable.ic_tt_forward) {
                if (audio) live.skipMedia(1) else live.seek(TtLiveController.FORWARD_MS)
            })
            .addAction(action(R.drawable.ic_tt_tv, "TV") { live.backToTv() })
            .build()
        val builder = NavigationTemplate.Builder().setActionStrip(strip)
        if (carContext.carAppApiLevel >= 2) {
            builder.setMapActionStrip(
                ActionStrip.Builder()
                    .addAction(action(if (live.playing) R.drawable.ic_tt_pause else R.drawable.ic_tt_play) { live.togglePause() })
                    .addAction(action(R.drawable.ic_tt_aspect) { live.cycleScale() })
                    .addAction(action(R.drawable.ic_tt_youtube) { live.openYouTube() })
                    .build(),
            )
        }
        return builder.build()
    }

    /** Liste offen (Mediathek): oben Schließen, Zurück, Suche; unten Blättern. Antippen wählt, Wischen blättert. */
    private fun browserTemplate(): Template {
        val b = live.browser
        val strip = ActionStrip.Builder()
            .addAction(action(R.drawable.ic_tt_close, "Schließen") { b.close() })
            .addAction(action(R.drawable.ic_tt_back) { b.back() })
        if (b.inLibrary) {
            strip.addAction(action(R.drawable.ic_tt_search) { screenManager.push(TtLibrarySearchScreen(carContext) { q -> b.search(q) }) })
        }
        val builder = NavigationTemplate.Builder().setActionStrip(strip.build())
        if (carContext.carAppApiLevel >= 2) {
            builder.setMapActionStrip(
                ActionStrip.Builder()
                    .addAction(action(R.drawable.ic_tt_scroll_up) { b.page(-1) })
                    .addAction(action(R.drawable.ic_tt_scroll_down) { b.page(1) })
                    .addAction(Action.PAN)
                    .build(),
            )
            builder.setPanModeListener { }
        }
        return builder.build()
    }

    /** YouTube: oben TV, Suche, Blättern; unten Pause, Seite zurück, Verschieben (Wischen = Blättern). */
    private fun youtubeTemplate(): Template {
        val strip = ActionStrip.Builder()
            .addAction(action(R.drawable.ic_tt_tv, "TV") { live.closeYouTube() })
            .addAction(action(R.drawable.ic_tt_search) { screenManager.push(TtYouTubeSearchScreen(carContext) { q -> live.youtube.search(q) }) })
            .addAction(action(R.drawable.ic_tt_scroll_up) { live.youtube.scroll(-SCROLL_PX) })
            .addAction(action(R.drawable.ic_tt_scroll_down) { live.youtube.scroll(SCROLL_PX) })
            .build()
        val builder = NavigationTemplate.Builder().setActionStrip(strip)
        if (carContext.carAppApiLevel >= 2) {
            builder.setMapActionStrip(
                ActionStrip.Builder()
                    .addAction(action(R.drawable.ic_tt_pause) { live.togglePause() })
                    .addAction(action(R.drawable.ic_tt_back) { if (!live.youtube.back()) live.youtube.home() })
                    .addAction(Action.PAN)
                    .build(),
            )
            builder.setPanModeListener { }
        }
        return builder.build()
    }

    private companion object {
        const val SCROLL_PX = 500
        const val SPEED_PERMISSION = "com.google.android.gms.permission.CAR_SPEED"
        const val MOVING_MS = 2f // ab ~7 km/h gilt das Auto als fahrend
    }
}
