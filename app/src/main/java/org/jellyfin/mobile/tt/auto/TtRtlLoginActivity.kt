package org.jellyfin.mobile.tt.auto

import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Tuner-Tags: RTL+-Anmeldung am Handy. Zeigt RTLs eigene Login-Seite (auth.rtl.de); Benutzername und Passwort
 * gehen nur an RTL. Die App fängt nur die Rückleitung mit dem Code ab und tauscht ihn gegen ein Token (PKCE).
 * Mit [EXTRA_LOGOUT]: abmelden und schließen.
 */
class TtRtlLoginActivity : ComponentActivity() {
    private lateinit var web: WebView
    private val pkce = TtRtl.newPkce()
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TtRtl.init(this)
        title = "RTL+-Anmeldung"
        if (intent.getBooleanExtra(EXTRA_LOGOUT, false)) {
            lifecycleScope.launch {
                runCatching { TtRtl.logout() }.onFailure { Timber.w(it, "RTL+ abmelden") }
                Toast.makeText(this@TtRtlLoginActivity, "Bei RTL+ abgemeldet", Toast.LENGTH_SHORT).show()
                finish()
            }
            return
        }
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = intercept(request.url)

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (intercept(Uri.parse(url))) view.stopLoading()
            }
        }
        setContentView(web)
        web.loadUrl(TtRtl.loginUrl(pkce))
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })
    }

    /** Rückleitung zu plus.rtl.de mit Code abfangen (die Seite selbst wird nicht geladen). */
    private fun intercept(uri: Uri): Boolean {
        if (!uri.toString().startsWith(TtRtl.REDIRECT_URI)) return false
        if (done) return true
        val code = uri.getQueryParameter("code")
        if (code == null || uri.getQueryParameter("state") != pkce.state) {
            Toast.makeText(this, "RTL+-Anmeldung abgebrochen", Toast.LENGTH_LONG).show()
            finish()
            return true
        }
        done = true
        lifecycleScope.launch {
            val ok = runCatching { TtRtl.finishLogin(code, pkce) }.onFailure { Timber.w(it, "RTL+ Anmeldung") }.getOrDefault(false)
            Toast.makeText(
                this@TtRtlLoginActivity,
                if (ok) "Bei RTL+ angemeldet${TtRtl.user?.let { " ($it)" } ?: ""}" else "RTL+-Anmeldung fehlgeschlagen",
                Toast.LENGTH_LONG,
            ).show()
            finish()
        }
        return true
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_LOGOUT = "logout"
    }
}
