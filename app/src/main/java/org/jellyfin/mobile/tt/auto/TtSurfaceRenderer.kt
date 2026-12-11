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
    private var logoBitmap: android.graphics.Bitmap? = null
    private var listName: String = ""
    // Ladebild beim Umschalten (Logo + Name, bis das erste Bild da ist)
    private var loadingName: String? = null
    // YouTube statt Live-TV (null = Live-TV)
    private var youtube: TtYouTube? = null

    private val clockFormat = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
    private val clockTick = object : Runnable {
        override fun run() {
            views?.clock?.text = java.time.LocalTime.now().format(clockFormat)
            if (media != null) applyMediaProgress()
            if (infoVisible || media != null) handler.postDelayed(this, 1_000)
        }
    }

    /** Listen über dem Bild (Sender, Mediathek); wird bei jeder neuen Fläche eingehängt. */
    var browser: TtBrowser? = null

    // Mediathek: gerade gespieltes Element (null = Live-TV)
    private var media: BaseItemDto? = null
    private var mediaQueueText: String? = null

    /** Bildformat: 0 = einpassen, 1 = füllen (Zoom, schneidet Ränder ab), 2 = strecken. */
    var scaleMode = 0
        set(value) {
            field = value
            views?.aspect?.resizeMode = resizeMode(value)
        }

    /** Fläche bekannt/geändert (für die Fehlersuche: Größe von Fläche und freiem Bereich). */
    var onSurfaceInfo: (String) -> Unit = {}

    /** Tippen aufs Bild. */
    var onTap: () -> Unit = {}

    /** Wischen hoch (+1) / runter (-1). */
    var onSwipe: (Int) -> Unit = {}

    private val hideInfo = Runnable {
        // Musik: Infoleiste bleibt stehen (kein Bild, das sie verdecken würde)
        if (media?.let(TtLibrary::isAudio) == true) return@Runnable
        infoVisible = false
        if (media == null) handler.removeCallbacks(clockTick)
        views?.info?.visibility = View.GONE
    }

    // Fremder Player (VLC für M3U-Sender) zeichnet ins Bild: bekommt die Bildfläche statt ExoPlayer
    private var externalVideo: ((TextureView?) -> Unit)? = null

    /** VLC (o. ä.) übernimmt die Bildfläche ([target] bekommt sie, auch nach Neuaufbau) bzw. null = zurück an ExoPlayer. */
    fun setExternalVideo(target: ((TextureView?) -> Unit)?) {
        val v = views
        if (target != null) {
            v?.let { player.clearVideoTextureView(it.texture) }
            externalVideo = target
            target(v?.texture)
        } else {
            externalVideo?.invoke(null)
            externalVideo = null
            v?.let { player.setVideoTextureView(it.texture) }
        }
    }

    /** Seitenverhältnis des Bildes (Breite/Höhe) – für den fremden Player. */
    fun setVideoAspect(ratio: Float) {
        if (ratio > 0f) views?.aspect?.setAspectRatio(ratio)
    }

    private val videoListener = object : Player.Listener {
        override fun onRenderedFirstFrame() = hideLoading()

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
        surfaceWidth = surfaceContainer.width
        surfaceHeight = surfaceContainer.height
        bindViews(v)
        onSurfaceInfo("Fläche ${surfaceContainer.width}×${surfaceContainer.height} @ ${surfaceContainer.dpi} dpi")
    }

    /** Kurzbeschreibung für den Hinweis beim Umschalten des Bildformats. */
    fun sizeText(): String {
        val v = views
        val w = if (surfaceWidth > 0) surfaceWidth else v?.root?.width ?: 0
        val h = if (surfaceHeight > 0) surfaceHeight else v?.root?.height ?: 0
        val vs = player.videoSize
        return "Bild ${vs.width}×${vs.height} · Anzeige ${w}×${h}"
    }

    /** Hinweis für [ms] Millisekunden, danach wieder der vorige Hinweis. */
    fun flash(text: String, ms: Long = 3_000) {
        handler.removeCallbacks(endFlash)
        flashText = text
        applyState()
        handler.postDelayed(endFlash, ms)
    }

    private var flashText: String? = null
    private val endFlash = Runnable {
        flashText = null
        applyState()
    }

    /**
     * Ansicht direkt in eine Activity einhängen (geteilter Bildschirm, [TtProjectionActivity]) statt auf die
     * Zeichenfläche der Navigations-App. Rückgabe: Wurzel-View zum Einhängen.
     */
    fun attachView(context: Context): View {
        releaseDisplay()
        val v = buildViews(context)
        surfaceWidth = 0
        surfaceHeight = 0
        stableArea = null
        bindViews(v)
        v.root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (r - l != or_ - ol || b - t != ob - ot) onSurfaceInfo("freier Bereich (geteilt) ${r - l}×${b - t}")
        }
        return v.root
    }

    private fun bindViews(v: Views) {
        views = v
        applyArea()
        // schmale Fläche (geteilter Bildschirm): kompakte Infoleiste
        v.root.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ -> applyCompact(v, r - l) }
        val external = externalVideo
        if (external != null) external(v.texture) else player.setVideoTextureView(v.texture)
        player.addListener(videoListener)
        player.videoSize.let { videoListener.onVideoSizeChanged(it) }
        youtube?.attach(v.root.context, v.youtube)
        browser?.attach(v.root)
        applyArea()
        applyState()
    }

    /** YouTube anzeigen ([yt]) bzw. zurück zum Live-TV-Bild (null). */
    fun setYouTube(yt: TtYouTube?) {
        if (yt === youtube) return
        youtube?.detach()
        youtube = yt
        views?.let { v -> yt?.attach(v.root.context, v.youtube) }
        if (yt != null) {
            loadingName = null
            hideInfo.run()
        }
        applyState()
    }

    private fun applyCompact(v: Views, rootWidth: Int) {
        val compact = rootWidth in 1 until (COMPACT_DP * v.root.resources.displayMetrics.density).toInt()
        val sideVisibility = if (compact) View.GONE else View.VISIBLE
        if (v.side.visibility == sideVisibility) return
        v.root.post {
            v.side.visibility = sideVisibility
            v.divider.visibility = sideVisibility
            val d = v.root.resources.displayMetrics.density
            v.logo.layoutParams = (v.logo.layoutParams as LinearLayout.LayoutParams).apply {
                width = ((if (compact) 64 else 96) * d).toInt()
                height = ((if (compact) 40 else 58) * d).toInt()
            }
        }
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) = releaseDisplay()

    // Bereich, den Android Auto nicht mit eigenen Leisten überdeckt -> Infoleiste dort einpassen
    private var stableArea: Rect? = null
    private var surfaceWidth = 0
    private var surfaceHeight = 0

    override fun onStableAreaChanged(stableArea: Rect) {
        this.stableArea = Rect(stableArea)
        applyArea()
        onSurfaceInfo("freier Bereich $stableArea")
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        onSurfaceInfo("sichtbarer Bereich $visibleArea")
    }

    private fun applyArea() {
        val v = views ?: return
        val area = stableArea?.takeIf { !it.isEmpty && surfaceWidth > 0 } ?: Rect(0, 0, surfaceWidth, surfaceHeight)
        val margins = intArrayOf(area.left, area.top, (surfaceWidth - area.right).coerceAtLeast(0), (surfaceHeight - area.bottom).coerceAtLeast(0))
        // Bild und YouTube über die ganze Fläche: die Knopfleisten von Android Auto liegen darüber und
        // blenden sich nach kurzer Zeit aus (Tippen holt sie zurück) – nur die Infoleiste bleibt im freien Bereich
        val gap = (16 * v.root.resources.displayMetrics.density).toInt()
        (v.info.layoutParams as FrameLayout.LayoutParams).apply { setMargins(margins[0] + gap, 0, margins[2] + gap, margins[3] + gap) }
        v.info.requestLayout()
        (v.audio.layoutParams as FrameLayout.LayoutParams).apply { setMargins(margins[0], margins[1], margins[2], margins[3]) }
        v.audio.requestLayout()
        // Listen im freien Bereich (Knöpfe von Android Auto bleiben bedienbar)
        browser?.setMargins(margins[0], margins[1], margins[2], margins[3])
    }

    override fun onClick(x: Float, y: Float) {
        val b = browser
        if (b != null && b.isOpen) {
            b.tap(x, y)
            return
        }
        val yt = youtube
        if (yt != null) yt.tap(x, y) else onTap()
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        val b = browser
        if (b != null && b.isOpen) return b.scroll(distanceY.toInt())
        youtube?.scroll(distanceY.toInt())
    }

    override fun onFling(velocityX: Float, velocityY: Float) {
        if (browser?.isOpen == true) return
        if (abs(velocityY) > abs(velocityX) && abs(velocityY) > MIN_FLING) onSwipe(if (velocityY < 0) 1 else -1)
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        releaseDisplay()
    }

    private fun releaseDisplay() {
        youtube?.detach()
        externalVideo?.invoke(null)
        views?.let {
            player.clearVideoTextureView(it.texture)
            (it.root.parent as? ViewGroup)?.removeView(it.root)
        }
        player.removeListener(videoListener)
        presentation?.dismiss()
        presentation = null
        display?.release()
        display = null
        views = null
    }

    // ---------- Anzeige ----------

    /** Infoleiste für [channel] einblenden (6 s). */
    fun showInfo(channel: BaseItemDto, next: BaseItemDto?, logo: String?, list: String = listName) {
        info = channel to next
        listName = list
        infoVisible = true
        handler.removeCallbacks(clockTick)
        handler.post(clockTick)
        if (logo != logoUrl) {
            logoUrl = logo
            loadLogo()
        }
        handler.removeCallbacks(hideInfo)
        handler.postDelayed(hideInfo, INFO_MS)
        applyState()
    }

    /** Ladebild (großes Logo + Sendername) bis zum ersten Bild des neuen Senders. */
    fun showLoading(channel: BaseItemDto, logo: String?) {
        loadingName = TtLiveTv.label(channel)
        if (logo != logoUrl) {
            logoUrl = logo
            loadLogo()
        }
        applyState()
    }

    /** Mediathek-Element anzeigen (Titel, Fortschritt; Musik: großes Cover) bzw. zurück zu Live-TV (null). */
    fun setMedia(item: BaseItemDto?, imageUrl: String?, queueText: String? = null) {
        media = item
        mediaQueueText = queueText
        info = null
        if (item == null) {
            infoVisible = false
            handler.removeCallbacks(clockTick)
            applyState()
            return
        }
        if (imageUrl != logoUrl) {
            logoUrl = imageUrl
            loadLogo()
        }
        loadingName = if (TtLibrary.isAudio(item)) null else TtLibrary.title(item)
        showMediaInfo()
    }

    /** Infoleiste der Mediathek einblenden (Video: 6 s, Musik: bleibt). */
    fun showMediaInfo() {
        if (media == null) return
        infoVisible = true
        handler.removeCallbacks(clockTick)
        handler.post(clockTick)
        handler.removeCallbacks(hideInfo)
        handler.postDelayed(hideInfo, INFO_MS)
        applyState()
    }

    fun hideLoading() {
        if (loadingName == null) return
        loadingName = null
        applyState()
    }

    /** Höhe, die die Infoleiste unten belegt (0 = nicht sichtbar) – für Knöpfe darüber. */
    fun infoSpace(): Int {
        val v = views ?: return 0
        if (v.info.visibility != View.VISIBLE || v.info.height == 0) return 0
        return v.info.height + ((v.info.layoutParams as? FrameLayout.LayoutParams)?.bottomMargin ?: 0)
    }

    fun toggleInfo(channel: BaseItemDto?, next: BaseItemDto?, logo: String?, list: String = listName) {
        if (infoVisible) hideInfo.run() else if (channel != null) showInfo(channel, next, logo, list)
    }

    fun toggleMediaInfo() {
        if (infoVisible) hideInfo.run() else showMediaInfo()
    }

    private fun applyMediaProgress() {
        val v = views ?: return
        val item = media ?: return
        val duration = item.runTimeTicks?.let { it / 10_000 } ?: player.duration.takeIf { it > 0 } ?: 0
        val position = player.currentPosition.coerceAtLeast(0)
        v.bar.progress = if (duration > 0) (position * PROGRESS_MAX / duration).toInt().coerceIn(0, PROGRESS_MAX) else 0
        v.rest.text = if (duration > 0) "${TtLibrary.clock(position)} / ${TtLibrary.clock(duration)}" else TtLibrary.clock(position)
        v.audioBar.progress = v.bar.progress
        v.audioTime.text = v.rest.text
    }

    /** Steht gerade ein Hinweistext da? */
    fun hasMessage(): Boolean = message != null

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
        val musicOnly = media?.let(TtLibrary::isAudio) == true
        v.aspect.visibility = if (videoHidden || youtube != null || musicOnly) View.INVISIBLE else View.VISIBLE
        v.youtube.visibility = if (youtube != null) View.VISIBLE else View.GONE
        // während der Fahrt: YouTube abdecken (Ton läuft weiter)
        v.cover.visibility = if (videoHidden && youtube != null) View.VISIBLE else View.GONE
        val shown = flashText ?: message
        // Senderliste/Übersicht halbtransparent, solange ein Bild läuft und kein Hinweis darunter steht
        browser?.setSeeThrough(message.isNullOrBlank() && !videoHidden && youtube == null)
        v.message.text = shown
        v.message.visibility = if (shown.isNullOrBlank()) View.GONE else View.VISIBLE
        v.loading.visibility = if (loadingName != null) View.VISIBLE else View.GONE
        v.loadingName.text = loadingName
        v.loadingLogo.setImageBitmap(logoBitmap)
        v.loadingLogo.visibility = if (logoBitmap != null) View.VISIBLE else View.GONE
        v.logo.setImageBitmap(logoBitmap)
        v.list.text = listName.ifBlank { "Alle Sender" }
        v.clock.text = java.time.LocalTime.now().format(clockFormat)
        val item = media
        val audio = item != null && TtLibrary.isAudio(item)
        v.audio.visibility = if (audio && youtube == null) View.VISIBLE else View.GONE
        if (item != null) {
            if (logoBitmap != null) v.audioCover.setImageBitmap(logoBitmap) else v.audioCover.setImageResource(org.jellyfin.mobile.R.drawable.ic_tt_music)
            v.audioTitle.text = item.name
            v.audioSub.text = listOfNotNull(item.albumArtist ?: item.artists?.firstOrNull(), item.album).joinToString(" · ")
            v.audioQueue.text = mediaQueueText.orEmpty()
            v.audioQueue.visibility = if (mediaQueueText.isNullOrBlank()) View.GONE else View.VISIBLE
            // Musik: großes Cover in der Mitte statt Infoleiste
            v.info.visibility = if (infoVisible && youtube == null && !audio) View.VISIBLE else View.GONE
            v.list.text = if (audio) "Musik" else "Mediathek"
            v.name.text = SpannableStringBuilder().apply {
                append(TtLibrary.title(item), StyleSpan(Typeface.BOLD), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val sub = TtLibrary.subtitle(item.copy(userData = null))
            v.now.text = sub
            v.now.visibility = if (sub == null) View.GONE else View.VISIBLE
            v.barRow.visibility = View.VISIBLE
            v.next.text = mediaQueueText
            v.next.visibility = if (mediaQueueText.isNullOrBlank()) View.GONE else View.VISIBLE
            applyMediaProgress()
            return
        }
        val (c, n) = info ?: run { v.info.visibility = View.GONE; return }
        v.info.visibility = if (infoVisible && youtube == null) View.VISIBLE else View.GONE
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
        logoBitmap = null
        applyState()
        if (url == null) return
        logoJob = scope.launch {
            val image = SingletonImageLoader.get(carContext).execute(
                ImageRequest.Builder(carContext).data(url).allowHardware(false).build(),
            ).image ?: return@launch
            logoBitmap = image.toBitmap()
            applyState()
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
        val list: TextView,
        val clock: TextView,
        val side: LinearLayout,
        val divider: View,
        val youtube: FrameLayout,
        val cover: View,
        val loading: LinearLayout,
        val loadingLogo: ImageView,
        val loadingName: TextView,
        val audio: LinearLayout,
        val audioCover: ImageView,
        val audioTitle: TextView,
        val audioSub: TextView,
        val audioBar: ProgressBar,
        val audioTime: TextView,
        val audioQueue: TextView,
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
            resizeMode = resizeMode(scaleMode)
            addView(texture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        root.addView(aspect, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        val youtube = FrameLayout(context).apply { visibility = View.GONE }
        root.addView(youtube, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val cover = View(context).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE; isClickable = true }
        root.addView(cover, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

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
        val list = text(12f, Color.WHITE).apply {
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setColor(Color.argb(0x66, 0xF9, 0x73, 0x16)) }
        }
        val clock = text(26f, Color.WHITE).apply { setTypeface(typeface, Typeface.BOLD) }
        val side = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(clock, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        val divider = View(context).apply { setBackgroundColor(Color.argb(0x33, 0xFF, 0xFF, 0xFF)) }
        val info = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.argb(0xD9, 0x0B, 0x12, 0x20))
                setStroke(dp(1), Color.argb(0x33, 0xFF, 0xFF, 0xFF))
            }
            addView(logo, LinearLayout.LayoutParams(dp(96), dp(58)).apply { marginEnd = dp(14) })
            addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            // rechts wie am Fernseher: Trennstrich, gewählte Senderliste und Uhrzeit
            addView(divider, LinearLayout.LayoutParams(dp(1), dp(56)).apply { marginStart = dp(16); marginEnd = dp(14) })
            addView(side, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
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
        // Ladebild beim Umschalten: großes Logo und Name auf Schwarz (verdeckt das letzte Bild des alten Senders)
        val loadingLogo = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val loadingName = text(22f, Color.WHITE).apply { setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER }
        val loading = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            addView(loadingLogo, LinearLayout.LayoutParams(dp(200), dp(120)))
            addView(loadingName, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
            addView(ProgressBar(context).apply { indeterminateTintList = ColorStateList.valueOf(ACCENT) },
                LinearLayout.LayoutParams(dp(36), dp(36)).apply { topMargin = dp(16) })
            visibility = View.GONE
        }
        root.addView(loading, 3, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Musik: Cover, Titel, Interpret/Album, Fortschritt (mittig im freien Bereich, unter YouTube)
        val audioCover = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val audioTitle = text(24f, Color.WHITE).apply { setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER }
        val audioSub = text(17f, Color.rgb(0xD1, 0xD5, 0xDB)).apply { gravity = Gravity.CENTER }
        val audioBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = PROGRESS_MAX
            progressTintList = ColorStateList.valueOf(ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(Color.argb(0x55, 0xFF, 0xFF, 0xFF))
        }
        val audioTime = text(14f, Color.rgb(0xD1, 0xD5, 0xDB)).apply { gravity = Gravity.CENTER }
        val audioQueue = text(14f, Color.rgb(0x9C, 0xA3, 0xAF)).apply { gravity = Gravity.CENTER }
        val audio = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            setPadding(dp(24), dp(16), dp(24), dp(16))
            addView(audioCover, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(audioTitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
            addView(audioSub, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(audioBar, LinearLayout.LayoutParams(dp(320), dp(6)).apply { topMargin = dp(12) })
            addView(audioTime, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            addView(audioQueue, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            visibility = View.GONE
        }
        root.addView(audio, 1, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return Views(root, aspect, texture, info, logo, name, now, barRow, bar, rest, next, message, list, clock, side, divider, youtube, cover, loading,
            loadingLogo, loadingName, audio, audioCover, audioTitle, audioSub, audioBar, audioTime, audioQueue)
    }

    private fun resizeMode(mode: Int) = when (mode) {
        1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    }

    private companion object {
        const val INFO_MS = 6_000L
        const val PROGRESS_MAX = 1000
        const val MIN_FLING = 300f
        const val COMPACT_DP = 560
        val ACCENT = Color.rgb(0xF9, 0x73, 0x16)
    }
}
