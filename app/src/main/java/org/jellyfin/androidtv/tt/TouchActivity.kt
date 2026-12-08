package org.jellyfin.androidtv.tt

import androidx.lifecycle.lifecycleScope
import android.annotation.SuppressLint
import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.jellyfin.androidtv.R

/**
 * Handy-/Tablet-Modus von „Jellyfin TT“: Auf Geräten ohne Fernseher-Oberfläche zeigt die App die Weboberfläche
 * des Tuner-Tags-Servers im Vollbild (Touch, Hoch-/Querformat, Video-Vollbild). Alle Tuner-Tags-Funktionen
 * (Senderlisten, Multiview, Infoleiste, Wischen zum Umschalten …) kommen dabei vom Server.
 */
class TouchActivity : ComponentActivity() {
	private lateinit var root: FrameLayout
	private var web: WebView? = null
	private var fullscreenView: View? = null
	private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
	// Video-Player der Weboberfläche (#/video) offen -> ohne System-Leisten
	private var playerPage = false

	private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		window.statusBarColor = Color.BLACK
		window.navigationBarColor = Color.BLACK
		root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
		setContentView(root)
		WindowCompat.setDecorFitsSystemWindows(window, false)
		// Inhalt nicht unter Status-/Navigationsleiste und Tastatur legen (außer im Vollbild)
		ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
			if (fullscreenView != null || playerPage) {
				v.setPadding(0, 0, 0, 0)
			} else {
				val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
				val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
				v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
			}
			insets
		}

		onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
			override fun handleOnBackPressed() {
				val w = web
				when {
					fullscreenView != null -> fullscreenCallback?.onCustomViewHidden()
					w == null -> finish()
					// Live TV im Player: erst Senderleiste, dann Player verlassen (regelt die Weboberfläche)
					playerPage -> w.evaluateJavascript(
						"(function(){try{return !!(window.ttAppBack&&window.ttAppBack());}catch(e){return false;}})()"
					) { handled -> if (handled != "true") w.evaluateJavascript("history.back()", null) }
					else -> normalBack(w)
				}
			}
		})

		val server = prefs.getString(KEY_SERVER, null)
		if (server.isNullOrBlank()) showServerInput(null) else showWeb(server, savedInstanceState)

		// höchstens alle 12 h nach einer neuen Version auf GitHub suchen
		TtUpdater.checkOnStart(this, lifecycleScope)
	}

	override fun onResume() {
		super.onResume()
		TtUpdater.resumePendingInstall(this)
	}

	// ---------- Serveradresse ----------

	private fun showServerInput(error: String?) {
		web?.destroy()
		web = null
		root.removeAllViews()
		val pad = (24 * resources.displayMetrics.density).toInt()
		val box = LinearLayout(this).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(pad, pad, pad, pad)
			gravity = Gravity.CENTER_VERTICAL
		}
		box.addView(TextView(this).apply {
			text = getString(R.string.tt_touch_title)
			textSize = 24f
			setTextColor(Color.WHITE)
		})
		box.addView(TextView(this).apply {
			text = getString(R.string.tt_touch_server_hint)
			textSize = 15f
			setTextColor(Color.LTGRAY)
			setPadding(0, pad / 3, 0, pad / 2)
		})
		val input = EditText(this).apply {
			setText(prefs.getString(KEY_SERVER, null) ?: "http://")
			setTextColor(Color.WHITE)
			setHintTextColor(Color.GRAY)
			hint = "http://192.168.1.10:8096"
			isSingleLine = true
			inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
			imeOptions = EditorInfo.IME_ACTION_GO
		}
		box.addView(input)
		if (error != null) box.addView(TextView(this).apply {
			text = error
			setTextColor(Color.rgb(0xF8, 0x71, 0x71))
			setPadding(0, pad / 3, 0, 0)
		})
		val save = Button(this).apply { text = getString(R.string.tt_touch_connect) }
		box.addView(save)
		fun go() {
			var url = input.text.toString().trim().trimEnd('/')
			if (!url.startsWith("http://") && !url.startsWith("https://")) url = "http://$url"
			if (url.length < 10) return
			prefs.edit().putString(KEY_SERVER, url).apply()
			showWeb(url, null)
		}
		save.setOnClickListener { go() }
		input.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_GO) { go(); true } else false }
		root.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
	}

	// ---------- Weboberfläche ----------

	@SuppressLint("SetJavaScriptEnabled")
	private fun showWeb(server: String, state: Bundle?) {
		root.removeAllViews()
		val w = WebView(this)
		web = w
		root.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
		CookieManager.getInstance().setAcceptCookie(true)
		CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
		w.setBackgroundColor(Color.BLACK)
		w.settings.apply {
			javaScriptEnabled = true
			domStorageEnabled = true
			@Suppress("DEPRECATION")
			databaseEnabled = true
			mediaPlaybackRequiresUserGesture = false
			mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
			loadWithOverviewMode = true
			useWideViewPort = true
			userAgentString = "$userAgentString JellyfinTT"
		}
		val host = Uri.parse(server).host
		w.webViewClient = object : WebViewClient() {
			override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
				val uri = request.url
				if (uri.host == host || uri.scheme == "blob" || uri.scheme == "data") return false
				// fremde Links (Trailer, IMDb …) im Browser öffnen
				runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
				return true
			}

			override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
				if (request.isForMainFrame) {
					showServerInput(getString(R.string.tt_touch_error, server, error.description))
				}
			}

			override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
				super.doUpdateVisitedHistory(view, url, isReload)
				val player = url?.contains("#/video") == true
				if (player != playerPage) {
					playerPage = player
					setVollbild(player || fullscreenView != null)
				}
			}
		}
		w.webChromeClient = object : WebChromeClient() {
			override fun onShowCustomView(view: View, callback: CustomViewCallback) {
				// Video-Vollbild der Weboberfläche
				fullscreenView?.let { onHideCustomView() }
				fullscreenView = view
				fullscreenCallback = callback
				root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
				setVollbild(true)
			}

			override fun onHideCustomView() {
				fullscreenView?.let { root.removeView(it) }
				fullscreenView = null
				fullscreenCallback = null
				setVollbild(playerPage)
			}
		}
		if (state != null) w.restoreState(state) else w.loadUrl("$server/web/index.html")
	}

	private fun normalBack(w: WebView) {
		if (w.canGoBack()) w.goBack() else finish()
	}

	private fun setVollbild(on: Boolean) {
		val controller = WindowInsetsControllerCompat(window, root)
		ViewCompat.requestApplyInsets(root)
		if (on) {
			controller.hide(WindowInsetsCompat.Type.systemBars())
			controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
			window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
		} else {
			controller.show(WindowInsetsCompat.Type.systemBars())
			window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
		}
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		web?.saveState(outState)
	}

	override fun onPause() {
		super.onPause()
		CookieManager.getInstance().flush()
	}

	override fun onDestroy() {
		web?.destroy()
		web = null
		super.onDestroy()
	}

	companion object {
		private const val PREFS = "tt_touch"
		private const val KEY_SERVER = "server_url"

		/** Fernseher (Leanback/TV-Modus) -> TV-Oberfläche; Handy/Tablet mit Touch -> Weboberfläche. */
		fun isTouchDevice(context: Context): Boolean {
			val ui = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
			if (ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return false
			val pm = context.packageManager
			if (pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return false
			return pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
		}

		/** Startet den Touch-Modus, wenn das Gerät kein Fernseher ist. true = gestartet. */
		fun startIfTouch(activity: Activity): Boolean {
			if (!isTouchDevice(activity)) return false
			activity.startActivity(Intent(activity, TouchActivity::class.java))
			activity.finish()
			return true
		}
	}
}
