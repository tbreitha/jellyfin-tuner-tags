package org.jellyfin.mobile.tt.auto

import android.os.Bundle
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.car.app.SurfaceContainer
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.authenticateUserByName
import org.jellyfin.sdk.api.client.extensions.userApi
import org.koin.android.ext.android.inject

/**
 * Nur Debug: zeigt die Android-Auto-Zeichenfläche (Vollbild-Einstieg) auf dem Handy, um sie ohne Auto zu testen.
 * Zugangsdaten aus files/tt-vorschau.txt (server=, user=, pw=), per "adb shell run-as" abgelegt.
 * Start: adb shell am start -n <paket>/org.jellyfin.mobile.tt.auto.TtAutoPreviewActivity [--es channel NAME]
 * Tasten: oben/unten = Kanal ±, i = Info, m = Mediathek, c = Senderliste, Esc/b = Liste zurück, j/k = blättern,
 * Leertaste = Pause, links/rechts = spulen bzw. Titel, v = zurück zu TV, y = YouTube, z = Bildformat, d = Fahrt,
 * s = freien Bereich simulieren, g = GPS-Fahrterkennung wie im geteilten Bildschirm, Antippen = wie im Auto.
 */
class TtAutoPreviewActivity : ComponentActivity() {
    private val api: ApiClient by inject()
    private lateinit var live: TtLiveController
    private var driving = false
    private var gps: TtGpsMotion? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        live = TtLiveController(this, "Vorschau")
        val renderer = live.renderer
        val view = SurfaceView(this)
        setContentView(view)
        // Tippen wie Android Auto weitergeben (nur Position beim Loslassen)
        view.setOnTouchListener { _, e ->
            if (e.action == android.view.MotionEvent.ACTION_UP) renderer.onClick(e.x, e.y)
            true
        }
        view.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                renderer.onSurfaceAvailable(SurfaceContainer(holder.surface, width, height, resources.displayMetrics.densityDpi))
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
        })
        renderer.setMessage("Verbinde …")
        lifecycleScope.launch { start() }
    }

    private suspend fun start() {
        val cfg = runCatching { java.io.File(filesDir, "tt-vorschau.txt").readLines() }.getOrDefault(emptyList())
            .filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
        val server = cfg["server"] ?: return live.renderer.setMessage("tt-vorschau.txt fehlt")
        runCatching {
            api.update(baseUrl = server)
            val auth = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                api.userApi.authenticateUserByName(cfg["user"].orEmpty(), cfg["pw"].orEmpty()).content
            }
            api.update(baseUrl = server, accessToken = auth.accessToken)
            live.startWithUser(auth.user!!.id)
            val want = intent.getStringExtra("channel")
            live.tv?.channels()?.firstOrNull { it.name == want }?.let(live::play)
        }.onFailure {
            android.util.Log.e("TtVorschau", "Fehler", it)
            live.renderer.setMessage("Fehler: $it")
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val r = live.renderer
        val b = live.browser
        when (keyCode) {
            KeyEvent.KEYCODE_M -> b.showLibrary()
            KeyEvent.KEYCODE_C -> b.showChannels()
            KeyEvent.KEYCODE_B, KeyEvent.KEYCODE_ESCAPE -> b.back()
            KeyEvent.KEYCODE_J -> r.onScroll(0f, 400f)
            KeyEvent.KEYCODE_K -> r.onScroll(0f, -400f)
            KeyEvent.KEYCODE_N -> b.page(1)
            KeyEvent.KEYCODE_P -> b.page(-1)
            KeyEvent.KEYCODE_SPACE -> live.togglePause()
            KeyEvent.KEYCODE_DPAD_LEFT -> if (live.mediaIsAudio) live.skipMedia(-1) else live.seek(-TtLiveController.BACK_MS)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (live.mediaIsAudio) live.skipMedia(1) else live.seek(TtLiveController.FORWARD_MS)
            KeyEvent.KEYCODE_DPAD_UP -> live.zap(1)
            KeyEvent.KEYCODE_DPAD_DOWN -> live.zap(-1)
            KeyEvent.KEYCODE_V -> live.backToTv()
            KeyEvent.KEYCODE_I -> live.toggleInfo()
            KeyEvent.KEYCODE_Y -> if (live.youtubeActive) live.closeYouTube() else live.openYouTube()
            KeyEvent.KEYCODE_T -> { val d = window.decorView; r.onClick(d.width / 2f, d.height / 3f) }
            KeyEvent.KEYCODE_Z -> live.cycleScale()
            KeyEvent.KEYCODE_D -> { driving = !driving; live.setMoving(driving) }
            KeyEvent.KEYCODE_S -> { val d = window.decorView; r.onStableAreaChanged(android.graphics.Rect(300, 0, d.width, d.height)) }
            KeyEvent.KEYCODE_G -> gps = gps ?: TtGpsMotion(this) { moving, message ->
                live.setMoving(moving, message)
                android.util.Log.i("TtVorschau", "GPS moving=$moving $message")
            }.also { it.start() }
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onDestroy() {
        gps?.stop()
        live.release()
        super.onDestroy()
    }
}
