package org.jellyfin.mobile.tt.auto

import android.app.Presentation
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jellyfin.sdk.model.api.BaseItemDto
import kotlin.math.abs

/**
 * Tuner-Tags: zeichnet das Live-TV-Bild auf die Zeichenfläche von Android Auto (Navigations-App-Fläche).
 * Über ein virtuelles Display mit einer Presentation werden normale Android-Views genutzt:
 * Video im richtigen Seitenverhältnis, Infoleiste wie beim Sat-Receiver und Hinweistexte.
 */
class TtSurfaceRenderer(
    private val carContext: Context,
    private val player: ExoPlayer,
) : SurfaceCallback {
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var views: Views? = null
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.Main)
    private var logoJob: Job? = null

    // Zustand, der auch ohne Fläche gemerkt wird (Fläche kann neu erzeugt werden)
    private var info: Pair<BaseItemDto, BaseItemDto?>? = null
    private var infoVisible = false
    private var message: String? = null
    private var videoHidden = false
    private var logoUrl: String? = null

    /** Tippen aufs Bild. */
    var onTap: () -> Unit = {}

    /** Wischen hoch (+1) / runter (-1). */
    var onSwipe: (Int) -> Unit = {}

    private val hideInfo = Runnable {
        infoVisible = false
        views?.info?.visibility = View.GONE
    }

    private val videoListener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                views?.aspect?.setAspectRatio(videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height)
            }
        }
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        val surface = surfaceContainer.surface ?: return
        releaseDisplay()
        val dm = carContext.getSystemService(DisplayManager::class.java)
        val vd = dm.createVirtualDisplay(
            "JellyfinTT",
            surfaceContainer.width,
            surfaceContainer.height,
            surfaceContainer.dpi,
            surface,
            0,
        )
        display = vd
        val p = Presentation(carContext, vd.display)
        val v = buildViews(p.context)
        p.setContentView(v.root)
        p.show()
        presentation = p
        views = v
        surfaceWidth = surfaceContainer.width
        surfaceHeight = surfaceContainer.height
        applyArea()
        player.setVideoTextureView(v.texture)
        player.addListener(videoListener)
        player.videoSize.let { videoListener.onVideoSizeChanged(it) }
        applyState()
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) = releaseDisplay()

    // Bereich, den Android Auto nicht mit eigenen Leisten überdeckt -> Bild und Infoleiste dort einpassen
    private var stableArea: Rect? = null
    private var surfaceWidth = 0
    private var surfaceHeight = 0

    override fun onStableAreaChanged(stableArea: Rect) {
        this.stableArea = Rect(stableArea)
        applyArea()
    }

    private fun applyArea() {
        val v = views ?: return
        val area = stableArea?.takeIf { !it.isEmpty && surfaceWidth > 0 } ?: Rect(0, 0, surfaceWidth, surfaceHeight)
        val margins = intArrayOf(area.left, area.top, (surfaceWidth - area.right).coerceAtLeast(0), (surfaceHeight - area.bottom).coerceAtLeast(0))
        (v.aspect.layoutParams as FrameLayout.LayoutParams).apply { setMargins(margins[0], margins[1], margins[2], margins[3]) }
        v.aspect.requestLayout()
        val gap = (16 * v.root.resources.displayMetrics.density).toInt()
        (v.info.layoutParams as FrameLayout.LayoutParams).apply { setMargins(margins[0] + gap, 0, margins[2] + gap, margins[3] + gap) }
        v.info.requestLayout()
    }

    override fun onClick(x: Float, y: Float) = onTap()

    override fun onFling(velocityX: Float, velocityY: Float) {
        if (abs(velocityY) > abs(velocityX) && abs(velocityY) > MIN_FLING) onSwipe(if (velocityY < 0) 1 else -1)
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        releaseDisplay()
    }

    private fun releaseDisplay() {
        views?.let { player.clearVideoTextureView(it.texture) }
        player.removeListener(videoListener)
        presentation?.dismiss()
        presentation = null
        display?.release()
        display = null
        views = null
    }

    // ---------- Anzeige ----------

    /** Infoleiste für [channel] einblenden (6 s). */
    fun showInfo(channel: BaseItemDto, next: BaseItemDto?, logo: String?) {
        info = channel to next
        infoVisible = true
        if (logo != logoUrl) {
            logoUrl = logo
            loadLogo()
        }
        handler.removeCallbacks(hideInfo)
        handler.postDelayed(hideInfo, INFO_MS)
        applyState()
    }

    fun toggleInfo(channel: BaseItemDto?, next: BaseItemDto?, logo: String?) {
        if (infoVisible) hideInfo.run() else if (channel != null) showInfo(channel, next, logo)
    }

    /** Hinweistext mittig (null = keiner). */
    fun setMessage(text: String?) {
        message = text
        applyState()
    }

    /** Während der Fahrt: Bild aus, Ton läuft weiter. */
    fun setVideoHidden(hidden: Boolean) {
        videoHidden = hidden
        applyState()
    }

    private fun applyState() {
        val v = views ?: return
        v.aspect.visibility = if (videoHidden) View.INVISIBLE else View.VISIBLE
        v.message.text = message
        v.message.visibility = if (message.isNullOrBlank()) View.GONE else View.VISIBLE
        val (c, n) = info ?: run { v.info.visibility = View.GONE; return }
        v.info.visibility = if (infoVisible) View.VISIBLE else View.GONE
        v.name.text = SpannableStringBuilder().apply {
            c.channelNumber?.let {
                append(it, ForegroundColorSpan(ACCENT), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                append("  ")
            }
            append(c.name.orEmpty(), StyleSpan(Typeface.BOLD), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val now = TtLiveTv.nowText(c)
        v.now.text = now
        v.now.visibility = if (now == null) View.GONE else View.VISIBLE
        v.barRow.visibility = if (now == null) View.GONE else View.VISIBLE
        v.bar.progress = (TtLiveTv.progress(c) * PROGRESS_MAX).toInt()
        v.rest.text = TtLiveTv.remainingMinutes(c)?.let { min ->
            if (min < 60) "noch $min Min." else "noch ${min / 60} Std. ${min % 60} Min."
        }.orEmpty()
        v.next.text = n?.let {
            SpannableStringBuilder().apply {
                append("Danach  ", ForegroundColorSpan(Color.rgb(0x9C, 0xA3, 0xAF)), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                append(TtLiveTv.time(it.startDate), ForegroundColorSpan(ACCENT), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                append("  ${it.name.orEmpty()}")
            }
        }
        v.next.visibility = if (n == null) View.GONE else View.VISIBLE
    }

    private fun loadLogo() {
        logoJob?.cancel()
        val url = logoUrl
        views?.logo?.setImageDrawable(null)
        if (url == null) return
        logoJob = scope.launch {
            val image = SingletonImageLoader.get(carContext).execute(
                ImageRequest.Builder(carContext).data(url).allowHardware(false).build(),
            ).image ?: return@launch
            views?.logo?.setImageBitmap(image.toBitmap())
        }
    }

    // ---------- Views ----------

    private class Views(
        val root: FrameLayout,
        val aspect: AspectRatioFrameLayout,
        val texture: TextureView,
        val info: LinearLayout,
        val logo: ImageView,
        val name: TextView,
        val now: TextView,
        val barRow: LinearLayout,
        val bar: ProgressBar,
        val rest: TextView,
        val next: TextView,
        val message: TextView,
    )

    private fun buildViews(context: Context): Views {
        fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()
        fun text(size: Float, color: Int) = TextView(context).apply {
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }

        val root = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
        val texture = TextureView(context)
        val aspect = AspectRatioFrameLayout(context).apply {
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            addView(texture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        root.addView(aspect, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))

        val logo = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val name = text(20f, Color.WHITE)
        val now = text(15f, Color.rgb(0xE5, 0xE7, 0xEB))
        val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = PROGRESS_MAX
            progressTintList = ColorStateList.valueOf(ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(Color.argb(0x55, 0xFF, 0xFF, 0xFF))
        }
        val rest = text(13f, Color.rgb(0xD1, 0xD5, 0xDB))
        val barRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(bar, LinearLayout.LayoutParams(0, dp(6), 1f))
            addView(rest, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10) })
        }
        val next = text(14f, Color.rgb(0xD1, 0xD5, 0xDB))
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(name)
            addView(now)
            addView(barRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(4) })
            addView(next)
        }
        val info = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.argb(0xD9, 0x0B, 0x12, 0x20))
                setStroke(dp(1), Color.argb(0x33, 0xFF, 0xFF, 0xFF))
            }
            addView(logo, LinearLayout.LayoutParams(dp(72), dp(44)).apply { marginEnd = dp(12) })
            addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            visibility = View.GONE
        }
        root.addView(
            info,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                setMargins(dp(16), 0, dp(16), dp(16))
            },
        )
        val message = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.argb(0xB3, 0, 0, 0))
            }
            visibility = View.GONE
        }
        root.addView(message, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        return Views(root, aspect, texture, info, logo, name, now, barRow, bar, rest, next, message)
    }

    private companion object {
        const val INFO_MS = 6_000L
        const val PROGRESS_MAX = 1000
        const val MIN_FLING = 300f
        val ACCENT = Color.rgb(0xF9, 0x73, 0x16)
    }
}
