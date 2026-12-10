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
 * Tuner-Tags: Joyn-Anmeldung am Handy. Zeigt die Login-Seite von Joyn (auth.7pass.de / Joyn); Benutzername und Passwort
 * gehen nur an Joyn. Die App fängt nur die Rückleitung mit dem Code ab und tauscht ihn gegen ein Token (PKCE).
 * Mit [EXTRA_LOGOUT]: abmelden und schließen.
 */
class TtJoynLoginActivity : ComponentActivity() {
    private lateinit var web: WebView
    private val pkce = TtJoynApi.newPkce()
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TtJoynApi.init(this)
        title = "Joyn-Anmeldung"
        if (intent.getBooleanExtra(EXTRA_LOGOUT, false)) {
            lifecycleScope.launch {
                runCatching { TtJoynApi.logout() }.onFailure { Timber.w(it, "Joyn abmelden") }
                Toast.makeText(this@TtJoynLoginActivity, "Bei Joyn abgemeldet", Toast.LENGTH_SHORT).show()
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
        web.loadUrl(TtJoynApi.loginUrl(pkce))
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })
    }

    /** Rückleitung zu plus.rtl.de mit Code abfangen (die Seite selbst wird nicht geladen). */
    private fun intercept(uri: Uri): Boolean {
        if (!uri.toString().startsWith(TtJoynApi.REDIRECT_URI)) return false
        if (done) return true
        val code = uri.getQueryParameter("code")
        if (code == null || uri.getQueryParameter("state") != pkce.state) {
            Toast.makeText(this, "Joyn-Anmeldung abgebrochen", Toast.LENGTH_LONG).show()
            finish()
            return true
        }
        done = true
        lifecycleScope.launch {
            val ok = runCatching { TtJoynApi.finishLogin(code, pkce) }.onFailure { Timber.w(it, "Joyn Anmeldung") }.getOrDefault(false)
            Toast.makeText(
                this@TtJoynLoginActivity,
                if (ok) "Bei Joyn angemeldet${TtJoynApi.user?.let { " ($it)" } ?: ""}" else "Joyn-Anmeldung fehlgeschlagen",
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
