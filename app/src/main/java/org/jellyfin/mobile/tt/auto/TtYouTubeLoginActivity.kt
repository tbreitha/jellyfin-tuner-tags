package org.jellyfin.mobile.tt.auto

import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback

/**
 * Tuner-Tags: einmalige YouTube-/Google-Anmeldung am Handy. Die Cookies gelten app-weit, also auch für YouTube
 * auf dem Autodisplay. Danach erscheint m.youtube.com – mit Zurück schließen.
 */
class TtYouTubeLoginActivity : ComponentActivity() {
    private lateinit var web: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prime = intent.getBooleanExtra(EXTRA_PRIME, false)
        title = if (prime) "Prime Video-Anmeldung" else "YouTube-Anmeldung"
        web = WebView(this)
        TtYouTube.configure(web)
        web.webViewClient = WebViewClient()
        setContentView(web)
        if (prime && intent.getBooleanExtra(EXTRA_LOGOUT, false)) {
            TtYouTube.applyUserAgent(web, TtYouTube.PRIME_HOME)
            TtYouTube.removePrimeCookies { web.loadUrl(TtYouTube.PRIME_HOME) }
        } else if (prime) {
            // Prime Video: Desktop-Seite, Widevine freigeben – Abspielen lässt sich hier am Handy gleich testen
            TtYouTube.applyUserAgent(web, TtYouTube.PRIME_HOME)
            web.webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) = TtYouTube.grantProtectedMedia(request)
            }
            web.loadUrl(TtYouTube.PRIME_HOME)
        } else {
            web.loadUrl(if (intent.getBooleanExtra(EXTRA_LOGOUT, false)) TtYouTube.HOME else TtYouTube.LOGIN)
            if (intent.getBooleanExtra(EXTRA_LOGOUT, false)) {
                CookieManager.getInstance().removeAllCookies { web.loadUrl(TtYouTube.HOME) }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_LOGOUT = "logout"
        const val EXTRA_PRIME = "prime"
    }
}
