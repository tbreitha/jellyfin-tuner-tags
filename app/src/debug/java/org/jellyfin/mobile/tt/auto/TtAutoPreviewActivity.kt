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
import timber.log.Timber

/**
 * Nur Debug: zeigt die Android-Auto-Zeichenfläche (Video + Infoleiste) auf dem Handy, um sie ohne Auto zu testen.
 * Start: adb shell am start -n <paket>/org.jellyfin.mobile.tt.auto.TtAutoPreviewActivity
 *        --es server URL --es user NAME --es pw PASSWORT [--es channel NAME]
 * Tasten: oben/unten = Kanal +/-, i = Info.
 */
class TtAutoPreviewActivity : ComponentActivity() {
    private val api: ApiClient by inject()
    private lateinit var autoPlayer: TtAutoPlayer
    private lateinit var renderer: TtSurfaceRenderer
    private var tv: TtLiveTv? = null
    private var driving = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        autoPlayer = TtAutoPlayer(this)
        renderer = TtSurfaceRenderer(this, autoPlayer.player)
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
            override fun surfaceDestroyed(holder: SurfaceHolder) = renderer.release()
        })
        renderer.setMessage("Verbinde …")
        autoPlayer.onSkip = { step -> tv?.let { t -> t.neighbour(autoPlayer.current?.id, step)?.let(::play) } }
        lifecycleScope.launch { start() }
    }

    private suspend fun start() {
        // Zugangsdaten aus files/tt-vorschau.txt (server=, user=, pw=) – per "adb shell run-as" abgelegt, nicht in der Befehlszeile
        val cfg = runCatching { java.io.File(filesDir, "tt-vorschau.txt").readLines() }.getOrDefault(emptyList())
            .filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
        val server = cfg["server"] ?: return renderer.setMessage("tt-vorschau.txt fehlt")
        runCatching {
            api.update(baseUrl = server)
            val auth = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                api.userApi.authenticateUserByName(cfg["user"].orEmpty(), cfg["pw"].orEmpty()).content
            }
            api.update(baseUrl = server, accessToken = auth.accessToken)
            val t = TtLiveTv(this, api, auth.user!!.id)
            tv = t
            val list = t.channels()
            val want = intent.getStringExtra("channel")
            play(list.firstOrNull { it.name == want } ?: list.first())
        }.onFailure {
            android.util.Log.e("TtVorschau", "Fehler", it)
            renderer.setMessage("Fehler: $it")
        }
    }

    private fun play(c: org.jellyfin.sdk.model.api.BaseItemDto) {
        val t = tv ?: return
        renderer.setMessage(null)
        renderer.showLoading(c, t.logoUrl(c))
        renderer.showInfo(c, t.next[c.id], t.logoUrl(c), t.selectedList)
        lifecycleScope.launch { autoPlayer.play(c, t.bitrate).onFailure { android.util.Log.e("TtVorschau", "play", it); renderer.setMessage("Fehler: $it ${it.cause}") } }
    }

    private val youtube = TtYouTube()
    private var ytOn = false

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // YouTube wie im Auto: y = an/aus, t = Tipp in die Mitte, j/k = blättern, f = Suche "tagesschau", d = Fahrt-Abdeckung
        when (keyCode) {
            KeyEvent.KEYCODE_Y -> { ytOn = !ytOn; if (ytOn) { autoPlayer.stop(); renderer.setMessage(null) }; renderer.setYouTube(if (ytOn) youtube else null); return true }
            KeyEvent.KEYCODE_T -> { val d = window.decorView; renderer.onClick(d.width / 2f, d.height / 3f); return true }
            KeyEvent.KEYCODE_J -> { renderer.onScroll(0f, 600f); return true }
            KeyEvent.KEYCODE_K -> { renderer.onScroll(0f, -600f); return true }
            KeyEvent.KEYCODE_F -> { youtube.search("tagesschau"); return true }
            KeyEvent.KEYCODE_L -> { youtube.load(TtYouTube.LOGIN); return true }
            KeyEvent.KEYCODE_Z -> { renderer.scaleMode = (renderer.scaleMode + 1) % 3; renderer.flash("Modus ${renderer.scaleMode}\n${renderer.sizeText()}"); return true }
            KeyEvent.KEYCODE_D -> { driving = !driving; renderer.setVideoHidden(driving); renderer.setMessage(if (driving) "Fahrt" else null); return true }
        }
        val t = tv ?: return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> t.neighbour(autoPlayer.current?.id, 1)?.let(::play)
            KeyEvent.KEYCODE_DPAD_DOWN -> t.neighbour(autoPlayer.current?.id, -1)?.let(::play)
            KeyEvent.KEYCODE_MINUS -> { autoPlayer.audioOffsetMs = -1000; renderer.setMessage("Ton -1000 ms") }
            KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS -> { autoPlayer.audioOffsetMs = 1000; renderer.setMessage("Ton +1000 ms") }
            KeyEvent.KEYCODE_0 -> { autoPlayer.audioOffsetMs = 0; renderer.setMessage(null) }
            KeyEvent.KEYCODE_S -> { val d = window.decorView; renderer.onStableAreaChanged(android.graphics.Rect(300, 0, d.width, d.height)) }
            KeyEvent.KEYCODE_I -> autoPlayer.current?.let { renderer.toggleInfo(it, t.next[it.id], t.logoUrl(it)) }
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onDestroy() {
        renderer.release()
        autoPlayer.release()
        super.onDestroy()
    }
}
