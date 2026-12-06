package org.jellyfin.mobile.tt.auto

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.annotation.DrawableRes
import com.google.android.apps.auto.sdk.CarActivity
import com.google.android.apps.auto.sdk.CarActivityService
import org.jellyfin.mobile.R
import org.jellyfin.sdk.model.api.BaseItemDto

/**
 * Tuner-Tags: Einstieg „Jellyfin AA Live TV (geteilt)“ über die Projektions-Schnittstelle von Android Auto.
 * Läuft wie eine normale App und kann deshalb im geteilten Bildschirm neben Google Maps stehen
 * (die Vollbild-Variante [TtCarAppService] ist eine Navigations-App und belegt die ganze Fläche).
 */
class TtProjectionService : CarActivityService() {
    override fun getCarActivity(): Class<out CarActivity> = TtProjectionActivity::class.java
}

/** Live-TV-Bild mit eigener Bedienleiste und Senderliste (Bedienung per Touch im Auto). */
class TtProjectionActivity : CarActivity() {
    private lateinit var live: TtLiveController
    private lateinit var gps: TtGpsMotion
    private lateinit var root: FrameLayout
    private lateinit var controls: LinearLayout
    private lateinit var pauseButton: ImageButton
    private lateinit var panel: LinearLayout
    private lateinit var panelTitle: TextView
    private lateinit var panelButton: TextView
    private lateinit var listView: ListView
    private val handler = Handler(Looper.getMainLooper())
    private val hideControls = Runnable { controls.visibility = View.GONE }

    // Inhalt der Liste: Sender oder Senderlisten (Tuner-Tags)
    private var channels: List<BaseItemDto> = emptyList()
    private var tags: List<String>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Größe ändert sich im geteilten Bildschirm -> nicht neu erzeugen, Ansicht passt sich an
        setIgnoreConfigChanges(-1)
        runCatching {
            carUiController.statusBarController.hideAppHeader()
            carUiController.menuController.hideMenuButton()
        }
        live = TtLiveController(this, "Android Auto (geteilt)")
        live.onChanged = { updatePause() }
        live.renderer.onTap = { toggleControls() }
        setContentView(buildViews(this))
        gps = TtGpsMotion(this) { moving, message -> live.setMoving(moving, message) }
        gps.start()
        live.start()
    }

    override fun onStart() {
        super.onStart()
        if (::live.isInitialized) live.resume()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::gps.isInitialized) gps.stop()
        if (::live.isInitialized) live.release()
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (panel.visibility == View.VISIBLE) {
            if (tags != null) showChannels() else panel.visibility = View.GONE
        } else {
            super.onBackPressed()
        }
    }

    // ---------- Bedienleiste ----------

    private fun toggleControls() {
        if (controls.visibility == View.VISIBLE) {
            hideControls.run()
            live.renderer.toggleInfo(null, null, null)
        } else {
            showControls()
            live.toggleInfo()
        }
    }

    private fun showControls() {
        updatePause()
        controls.visibility = View.VISIBLE
        handler.removeCallbacks(hideControls)
        handler.postDelayed(hideControls, CONTROLS_MS)
    }

    private fun updatePause() {
        if (::pauseButton.isInitialized) pauseButton.setImageResource(if (live.playing) R.drawable.ic_tt_pause else R.drawable.ic_tt_play)
    }

    private fun button(@DrawableRes icon: Int, where: String, onClick: () -> Unit) = ImageButton(this).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(Color.WHITE)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(10), dp(10), dp(10), dp(10))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(0xCC, 0x0B, 0x12, 0x20))
            setStroke(dp(1), Color.argb(0x44, 0xFF, 0xFF, 0xFF))
        }
        contentDescription = where
        setOnClickListener {
            live.safe(where) {
                onClick()
                showControls()
            }
        }
    }

    // ---------- Senderliste ----------

    private fun showChannels() {
        tags = null
        panelButton.text = "Liste wechseln"
        panelTitle.text = live.tv?.selectedList?.ifBlank { null } ?: "Alle Sender"
        panel.visibility = View.VISIBLE
        hideControls.run()
        live.loadChannels { list ->
            channels = list
            adapter.notifyDataSetChanged()
            val index = list.indexOfFirst { it.id == live.currentChannelId }
            if (index >= 0) listView.setSelection((index - 1).coerceAtLeast(0))
            live.loadLogos(list) { adapter.notifyDataSetChanged() }
        }
    }

    private fun showTags() {
        panelTitle.text = "Senderliste wählen"
        panelButton.text = "Zurück"
        live.loadTags { list ->
            tags = listOf("") + list
            adapter.notifyDataSetChanged()
            listView.setSelection(0)
        }
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = tags?.size ?: channels.size
        override fun getItem(position: Int): Any = tags?.get(position) ?: channels[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = (convertView as? LinearLayout) ?: newRow()
            val logo = row.getChildAt(0) as ImageView
            val texts = row.getChildAt(1) as LinearLayout
            val title = texts.getChildAt(0) as TextView
            val sub = texts.getChildAt(1) as TextView
            val t = tags
            if (t != null) {
                val tag = t[position]
                logo.visibility = View.GONE
                title.text = tag.ifBlank { "Alle Sender" }
                val selected = tag.equals(live.tv?.selectedList.orEmpty(), ignoreCase = true)
                sub.text = if (selected) "ausgewählt" else ""
                sub.visibility = if (selected) View.VISIBLE else View.GONE
            } else {
                val c = channels[position]
                logo.visibility = View.VISIBLE
                logo.setImageBitmap(live.logos[c.id])
                title.text = if (c.id == live.currentChannelId) "▶ ${TtLiveTv.label(c)}" else TtLiveTv.label(c)
                val now = TtLiveTv.nowText(c)
                val rest = TtLiveTv.remainingMinutes(c)?.let { min -> if (min < 60) "noch $min Min." else "noch ${min / 60}:${"%02d".format(min % 60)} Std." }
                sub.text = listOfNotNull(now, rest).joinToString(" · ")
                sub.visibility = if (now == null) View.GONE else View.VISIBLE
            }
            return row
        }
    }

    private fun newRow() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        addView(ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }, LinearLayout.LayoutParams(dp(80), dp(48)).apply { marginEnd = dp(12) })
        addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(18f, Color.WHITE).apply { setTypeface(typeface, Typeface.BOLD) })
                addView(text(14f, Color.rgb(0xD1, 0xD5, 0xDB)))
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
    }

    private fun onRowClick(position: Int) {
        val t = tags
        if (t != null) {
            live.tv?.selectedList = t[position]
            live.listChanged { showChannels() }
        } else {
            live.play(channels[position])
            panel.visibility = View.GONE
        }
    }

    // ---------- Aufbau ----------

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(size: Float, color: Int) = TextView(this).apply {
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private fun buildViews(context: Context): View {
        root = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
        root.addView(live.renderer.attachView(context), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Tippen irgendwo ins Bild: Bedienleiste + Infoleiste
        root.getChildAt(0).setOnClickListener { live.renderer.onTap() }

        pauseButton = button(R.drawable.ic_tt_pause, "Pause") { live.togglePause() }
        controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            val size = dp(56)
            fun add(v: View) = addView(v, LinearLayout.LayoutParams(size, size).apply { setMargins(dp(6), 0, dp(6), 0) })
            add(button(R.drawable.ic_tt_list, "Senderliste") { showChannels() })
            add(button(R.drawable.ic_tt_down, "Kanal −") { live.zap(-1) })
            add(button(R.drawable.ic_tt_up, "Kanal +") { live.zap(1) })
            add(button(R.drawable.ic_tt_history, "Letzter Sender") { live.previous() })
            add(pauseButton)
            visibility = View.GONE
        }
        root.addView(controls, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(12) })

        panelTitle = text(20f, Color.WHITE).apply { setTypeface(typeface, Typeface.BOLD) }
        panelButton = text(16f, Color.WHITE).apply {
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.argb(0x99, 0xF9, 0x73, 0x16)) }
            setOnClickListener { live.safe("Liste wechseln") { if (tags == null) showTags() else showChannels() } }
        }
        val close = text(22f, Color.WHITE).apply {
            text = "✕"
            setPadding(dp(14), dp(4), dp(14), dp(4))
            setOnClickListener { panel.visibility = View.GONE }
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(12), dp(8))
            addView(close)
            addView(panelTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(panelButton)
        }
        listView = ListView(context).apply {
            adapter = this@TtProjectionActivity.adapter
            divider = GradientDrawable().apply { setColor(Color.argb(0x22, 0xFF, 0xFF, 0xFF)) }
            dividerHeight = dp(1)
            setOnItemClickListener { _, _, position, _ -> live.safe("Sender wählen") { onRowClick(position) } }
        }
        panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(0xF2, 0x0B, 0x12, 0x20))
            addView(header)
            addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            visibility = View.GONE
            isClickable = true
        }
        root.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return root
    }

    private companion object {
        const val CONTROLS_MS = 6_000L
    }
}
