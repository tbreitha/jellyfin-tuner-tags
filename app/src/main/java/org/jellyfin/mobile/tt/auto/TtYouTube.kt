package org.jellyfin.mobile.tt.auto

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout

/**
 * Tuner-Tags: YouTube im Auto – die normale mobile YouTube-Webseite (m.youtube.com) in einer WebView, angemeldet
 * mit dem Google-Konto aus der App (Anmeldung am Handy, Cookies gelten app-weit; mit Premium ohne Werbung).
 * Kein Herunterladen, kein Nachbau: es ist die offizielle Seite. Bild nur im Stand (Abdeckung macht der Renderer).
 */
class TtYouTube {
    private var webView: WebView? = null
    private var fullscreen: View? = null
    private var container: FrameLayout? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    /** Zuletzt geöffnete Seite (Fläche kann neu erzeugt werden). */
    var lastUrl: String = HOME
        private set

    /** WebView in [parent] erzeugen und die zuletzt offene Seite laden. */
    fun attach(context: Context, parent: FrameLayout) {
        detach()
        container = parent
        val wv = create(context)
        webView = wv
        parent.addView(wv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        applyUserAgent(wv, lastUrl)
        wv.loadUrl(lastUrl)
    }

    /** WebView freigeben (Seite wird gemerkt). */
    fun detach() {
        webView?.let { wv ->
            wv.url?.let { lastUrl = it }
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.destroy()
        }
        exitFullscreen()
        webView = null
        container = null
    }

    /** Gerade ein Streaming-Angebot (Prime Video, Netflix, Disney+) statt YouTube (gleiche Fläche)? */
    val site: WebSite? get() = siteOf(lastUrl)

    val prime: Boolean get() = site == WebSite.PRIME

    /** Hinweis im Suchfeld passend zur offenen Seite. */
    val searchHint: String get() = "${site?.title ?: "YouTube"} durchsuchen"

    fun search(query: String) {
        if (query.isBlank()) return
        val q = Uri.encode(query.trim())
        load(site?.let { it.search + q } ?: "https://m.youtube.com/results?search_query=$q")
    }

    /** Startseite der gerade offenen Seite (YouTube bzw. Streaming-Angebot). */
    fun home() = load(site?.home ?: HOME)

    fun load(url: String) {
        lastUrl = url
        webView?.let { applyUserAgent(it, url) }
        webView?.loadUrl(url)
    }

    /** Seite zurück; false = es gibt keine vorige Seite. */
    fun back(): Boolean {
        if (fullscreen != null) {
            exitFullscreen()
            return true
        }
        val wv = webView ?: return false
        if (!wv.canGoBack()) return false
        wv.goBack()
        return true
    }

    fun togglePlay() = js("var v=document.querySelector('video'); if(v){ if(v.paused) v.play(); else v.pause(); }")

    fun pause() = js("var v=document.querySelector('video'); if(v) v.pause();")

    /** Blättern (Pixel der Fläche, + = nach unten). */
    fun scroll(dy: Int) {
        val wv = webView ?: return
        wv.evaluateJavascript("window.scrollBy({top: ${(dy / wv.resources.displayMetrics.density).toInt()}, behavior: 'smooth'});", null)
    }

    /** Antippen an Flächen-Koordinaten (Vollbild-Variante: Android Auto meldet nur Tipp-Positionen). */
    fun tap(x: Float, y: Float) {
        val target = fullscreen ?: webView ?: return
        val loc = IntArray(2)
        target.getLocationInWindow(loc)
        val lx = x - loc[0]
        val ly = y - loc[1]
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, lx, ly, 0)
        val up = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, lx, ly, 0)
        target.dispatchTouchEvent(down)
        target.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    private fun js(code: String) {
        webView?.evaluateJavascript(code, null)
    }

    private fun exitFullscreen() {
        fullscreen?.let { (it.parent as? ViewGroup)?.removeView(it) }
        fullscreen = null
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
        webView?.visibility = View.VISIBLE
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun create(context: Context): WebView = WebView(context).apply {
        setBackgroundColor(Color.BLACK)
        configure(this)
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                // nur YouTube/Google im Fenster; Fremdlinks (z. B. Werbung, App-Store) nicht öffnen
                val host = request.url.host.orEmpty()
                if (siteOfHost(host) != null) return false
                return !(host.endsWith("youtube.com") || host.endsWith("google.com") || host.endsWith("youtu.be") ||
                    host.endsWith("gstatic.com") || host.endsWith("googleusercontent.com") || host.endsWith("google.de"))
            }

            override fun onPageFinished(view: WebView, url: String) {
                lastUrl = url
            }
        }
        webChromeClient = object : WebChromeClient() {
            // Vollbild-Knopf im Video: Video über die ganze Fläche
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                val parent = container ?: return callback.onCustomViewHidden()
                exitFullscreen()
                fullscreen = view
                fullscreenCallback = callback
                parent.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                this@apply.visibility = View.INVISIBLE
            }

            override fun onHideCustomView() = exitFullscreen()

            // Streaming-Angebote: Kopierschutz-Modul von Android (Widevine) nur für diese freigeben
            override fun onPermissionRequest(request: PermissionRequest) = grantProtectedMedia(request)
        }
    }

    enum class WebSite(
        val title: String,
        val home: String,
        val search: String,
        val hosts: List<String>,
        val cookieSites: List<String>,
        /** Betriebssystem in der Desktop-Kennung (Netflix lehnt den Android-Kopierschutz als „Windows“ ab). */
        val platform: String = WINDOWS,
    ) {
        PRIME(
            "Prime Video", "https://www.primevideo.com/", "https://www.primevideo.com/search?phrase=",
            listOf(
                "primevideo.com", "amazon.de", "amazon.com", "amazon.co.uk", "amazonvideo.com", "media-amazon.com",
                "ssl-images-amazon.com", "a2z.com", "aiv-cdn.net", "aiv-delivery.net", "amazon-adsystem.com",
            ),
            listOf("primevideo.com", "amazon.de", "amazon.com"),
        ),
        NETFLIX(
            "Netflix", "https://www.netflix.com/browse", "https://www.netflix.com/search?q=",
            listOf("netflix.com", "netflix.net", "nflxvideo.net", "nflximg.net", "nflxext.com", "nflxso.net"),
            listOf("netflix.com"),
            LINUX,
        ),
        DISNEY(
            "Disney+", "https://www.disneyplus.com/", "https://www.disneyplus.com/search?q=",
            listOf(
                "disneyplus.com", "disney-plus.net", "bamgrid.com", "dssott.com", "disneystreaming.com", "dssedge.com",
                "go.com", "disney.com", "disneynow.com",
            ),
            listOf("disneyplus.com", "disney.com", "go.com"),
        ),
    }

    companion object {
        const val HOME = "https://m.youtube.com"
        const val LOGIN = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fm.youtube.com%2F"

        /**
         * Streaming-Angebote über ihren offiziellen Web-Player, angemeldet mit dem eigenen Abo (Anmeldung am Handy).
         * Entschlüsselung macht Android selbst (Widevine) – nichts wird umgangen; Bild wie YouTube nur im Stand.
         * Netflix und Disney+ sind noch ein Versuch (ob deren Player in der WebView Bild liefert).
         */
        const val PRIME_HOME = "https://www.primevideo.com/"

        fun siteOfHost(host: String): WebSite? =
            WebSite.entries.firstOrNull { site -> site.hosts.any { host == it || host.endsWith(".$it") } }

        fun siteOf(url: String?): WebSite? = siteOfHost(url?.let { Uri.parse(it).host }.orEmpty())

        fun isPrime(url: String?): Boolean = siteOf(url) == WebSite.PRIME

        /** Anmeldung bei einem Angebot entfernen (nur dessen Cookies, YouTube und die anderen bleiben angemeldet). */
        fun removeCookies(site: WebSite, done: () -> Unit = {}) {
            val cm = CookieManager.getInstance()
            for (domain in site.cookieSites) {
                for (url in listOf("https://www.$domain", "https://$domain")) {
                    cm.getCookie(url)?.split(";")?.map { it.substringBefore("=").trim() }?.filter { it.isNotEmpty() }?.forEach { name ->
                        cm.setCookie(url, "$name=; Max-Age=0; Path=/")
                        cm.setCookie(url, "$name=; Max-Age=0; Path=/; Domain=.$domain")
                    }
                }
            }
            cm.flush()
            done()
        }

        /** Widevine-Freigabe nur für die Streaming-Angebote, alles andere ablehnen. */
        fun grantProtectedMedia(request: PermissionRequest) {
            val wanted = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
            if (wanted.isNotEmpty() && siteOfHost(request.origin.host.orEmpty()) != null) request.grant(wanted.toTypedArray())
            else request.deny()
        }

        /** Die Angebote leiten Handy-Browser auf ihre App um – dort als Desktop-Chrome melden. */
        fun applyUserAgent(wv: WebView, url: String) {
            val default = WebSettings.getDefaultUserAgent(wv.context)
            val site = siteOf(url)
            wv.settings.userAgentString = if (site != null) desktopUserAgent(default, site.platform) else chromeUserAgent(default)
        }

        const val WINDOWS = "Windows NT 10.0; Win64; x64"
        const val LINUX = "X11; Linux x86_64"

        fun desktopUserAgent(default: String, platform: String = WINDOWS): String {
            val chrome = Regex("Chrome/([\\d.]+)").find(default)?.groupValues?.get(1) ?: "131.0.0.0"
            return "Mozilla/5.0 ($platform) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chrome Safari/537.36"
        }

        /** Gemeinsame Einstellungen (auch für die Anmeldung am Handy). */
        @SuppressLint("SetJavaScriptEnabled")
        fun configure(wv: WebView) {
            wv.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
                loadWithOverviewMode = true
                useWideViewPort = true
                // wie Chrome melden: Google lässt die Anmeldung in eingebetteten Browsern („wv“) sonst nicht zu
                userAgentString = chromeUserAgent(WebSettings.getDefaultUserAgent(wv.context))
            }
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(wv, true)
            }
        }

        fun chromeUserAgent(default: String): String =
            default.replace("; wv)", ")").replace(Regex(" Version/\\d+(\\.\\d+)*"), "")
    }
}
