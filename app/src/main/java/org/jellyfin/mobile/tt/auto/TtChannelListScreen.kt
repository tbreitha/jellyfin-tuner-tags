package org.jellyfin.mobile.tt.auto

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.jellyfin.mobile.R
import org.jellyfin.sdk.model.api.BaseItemDto

/** Tuner-Tags: Senderliste in Android Auto (Logo, Nummer, Name, laufende Sendung), seitenweise. */
class TtChannelListScreen(
    carContext: CarContext,
    private val live: TtLiveScreen,
    /** Start in der Liste; null = beim laufenden Sender (ein Sender davor). */
    private val startOffset: Int? = null,
) : Screen(carContext), DefaultLifecycleObserver {
    private val first = startOffset == null
    private var offset = startOffset ?: 0

    private var channels: List<BaseItemDto>? = null

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        val tv = live.tv ?: return
        lifecycleScope.launch {
            val list = runCatching { tv.channels() }.getOrDefault(emptyList())
            if (startOffset == null) {
                // beim laufenden Sender anfangen (Android Auto kann Listen nicht an eine Stelle scrollen)
                val index = list.indexOfFirst { it.id == live.currentChannelId }
                offset = if (index > 0) index - 1 else 0
            }
            channels = list
            invalidate()
        }
    }

    private fun limit(): Int = runCatching {
        carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
    }.getOrDefault(DEFAULT_LIMIT).coerceAtLeast(2)

    @Suppress("DEPRECATION")
    override fun onGetTemplate(): Template {
        val tv = live.tv
        val listName = tv?.selectedList?.ifBlank { null } ?: "Alle Sender"
        val builder = ListTemplate.Builder()
            .setTitle(listName)
            .setHeaderAction(Action.BACK)
        if (first) {
            // Kopfzeile: höchstens 2 Knöpfe, davon nur 1 mit Text (Regel der Android-Auto-Bibliothek)
            builder.setActionStrip(
                ActionStrip.Builder()
                    .addAction(
                        Action.Builder().setTitle("Liste")
                            .setOnClickListener { live.safe("Liste") { screenManager.push(TtListPickerScreen(carContext, live)) } }.build(),
                    )
                    .addAction(
                        Action.Builder()
                            .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_tt_settings)).build())
                            .setOnClickListener { live.safe("Qualität") { screenManager.push(TtSettingsScreen(carContext, live)) } }.build(),
                    )
                    .build(),
            )
        }
        val all = channels ?: return builder.setLoading(true).build()

        val max = limit()
        val hasPrevious = offset > 0
        val room = max - (if (hasPrevious) 1 else 0)
        val hasMore = all.size - offset > room
        val page = all.drop(offset).take(if (hasMore) room - 1 else room)
        live.loadLogos(page) { invalidate() }

        val items = ItemList.Builder().setNoItemsMessage("Keine Sender in dieser Liste")
        if (hasPrevious) {
            val previousOffset = (offset - (max - 2).coerceAtLeast(1)).coerceAtLeast(0)
            items.addItem(
                Row.Builder()
                    .setTitle("Frühere Sender …")
                    .addText("ab ${TtLiveTv.label(all[previousOffset])}")
                    .setBrowsable(true)
                    .setOnClickListener { live.safe("Frühere Sender") { screenManager.push(TtChannelListScreen(carContext, live, previousOffset)) } }
                    .build(),
            )
        }
        val playing = live.currentChannelId
        for (c in page) {
            val row = Row.Builder()
                .setTitle(if (c.id == playing) "▶ ${TtLiveTv.label(c)}" else TtLiveTv.label(c))
                .setOnClickListener {
                    live.safe("Sender wählen") {
                        live.play(c)
                        screenManager.popToRoot()
                    }
                }
            TtLiveTv.nowText(c)?.let { now ->
                val rest = TtLiveTv.remainingMinutes(c)?.let { min -> if (min < 60) "noch $min Min." else "noch ${min / 60}:${"%02d".format(min % 60)} Std." }
                row.addText(if (rest != null) "$now · $rest" else now)
            }
            tv?.next?.get(c.id)?.let { n -> row.addText("Danach ${TtLiveTv.time(n.startDate)}  ${n.name.orEmpty()}") }
            live.logos[c.id]?.let { bmp -> row.setImage(CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build(), Row.IMAGE_TYPE_LARGE) }
            items.addItem(row.build())
        }
        if (hasMore) {
            val nextOffset = offset + page.size
            items.addItem(
                Row.Builder()
                    .setTitle("Weitere Sender …")
                    .addText("ab ${TtLiveTv.label(all[nextOffset])}")
                    .setBrowsable(true)
                    .setOnClickListener { live.safe("Weitere Sender") { screenManager.push(TtChannelListScreen(carContext, live, nextOffset)) } }
                    .build(),
            )
        }
        return builder.setSingleList(items.build()).build()
    }

    private companion object {
        const val DEFAULT_LIMIT = 6
    }
}

/** Tuner-Tags: Auswahl der Senderliste (Tuner-Tag) in Android Auto. */
class TtListPickerScreen(carContext: CarContext, private val live: TtLiveScreen) : Screen(carContext), DefaultLifecycleObserver {
    private var tags: List<String>? = null

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        val tv = live.tv ?: return
        lifecycleScope.launch {
            tags = tv.tags()
            invalidate()
        }
    }

    @Suppress("DEPRECATION")
    override fun onGetTemplate(): Template {
        val builder = ListTemplate.Builder().setTitle("Senderliste").setHeaderAction(Action.BACK)
        val all = tags ?: return builder.setLoading(true).build()
        val selected = live.tv?.selectedList.orEmpty()
        val items = ItemList.Builder()
        for (tag in listOf("") + all) {
            items.addItem(
                Row.Builder()
                    .setTitle(if (tag.isBlank()) "Alle Sender" else tag)
                    .apply { if (tag.equals(selected, ignoreCase = true)) addText("ausgewählt") }
                    .setOnClickListener {
                        live.safe("Liste wählen") {
                        live.tv?.selectedList = tag
                        live.listChanged()
                        screenManager.popToRoot()
                        }
                    }
                    .build(),
            )
        }
        return builder.setSingleList(items.build()).build()
    }
}

/** Tuner-Tags: Qualität (maximale Bitrate) für unterwegs. */
class TtQualityScreen(carContext: CarContext, private val live: TtLiveScreen) : Screen(carContext) {
    @Suppress("DEPRECATION")
    override fun onGetTemplate(): Template {
        val current = live.tv?.bitrate ?: TtLiveTv.DEFAULT_BITRATE
        val items = ItemList.Builder()
        for ((label, bitrate) in OPTIONS) {
            items.addItem(
                Row.Builder()
                    .setTitle(label)
                    .apply { if (bitrate == current) addText("ausgewählt") }
                    .setOnClickListener {
                        live.safe("Qualität wählen") {
                        live.tv?.bitrate = bitrate
                        live.replay()
                        screenManager.popToRoot()
                        }
                    }
                    .build(),
            )
        }
        return ListTemplate.Builder().setTitle("Qualität").setHeaderAction(Action.BACK).setSingleList(items.build()).build()
    }

    private companion object {
        val OPTIONS = listOf(
            "Original (bis 40 Mbit/s)" to 40_000_000,
            "8 Mbit/s" to 8_000_000,
            "4 Mbit/s" to 4_000_000,
            "2 Mbit/s – wenig Datenvolumen" to 2_000_000,
            "1 Mbit/s – schwacher Empfang" to 1_000_000,
        )
    }
}

/** Tuner-Tags: Einstellungen für Android Auto (Qualität, Ton-Versatz). */
class TtSettingsScreen(carContext: CarContext, private val live: TtLiveScreen) : Screen(carContext) {
    @Suppress("DEPRECATION")
    override fun onGetTemplate(): Template {
        val tv = live.tv
        val bitrate = tv?.bitrate ?: TtLiveTv.DEFAULT_BITRATE
        val offset = TtLiveTv.audioOffset(carContext)
        val items = ItemList.Builder()
            .addItem(
                Row.Builder().setTitle("Qualität").addText("${bitrate / 1_000_000} Mbit/s").setBrowsable(true)
                    .setOnClickListener { live.safe("Qualität") { screenManager.push(TtQualityScreen(carContext, live)) } }.build(),
            )
            .addItem(
                Row.Builder().setTitle("Ton-Versatz").addText(TtAudioOffsetScreen.label(offset)).setBrowsable(true)
                    .setOnClickListener { live.safe("Ton-Versatz") { screenManager.push(TtAudioOffsetScreen(carContext, live)) } }.build(),
            )
            .addItem(
                Row.Builder().setTitle("Fahrt-Sperre")
                    .addText(if (live.driveLock) "An – während der Fahrt nur Ton" else "Aus – Bild auch während der Fahrt (nur für Mitfahrer)")
                    .setToggle(
                        androidx.car.app.model.Toggle.Builder { _ ->
                            live.safe("Fahrt-Sperre") {
                                live.toggleDriveLock()
                                // ausgeschaltet: zurück zum Bild, dort steht der Hinweis zur Rechtslage
                                if (live.driveLock) invalidate() else screenManager.popToRoot()
                            }
                        }.setChecked(live.driveLock).build(),
                    ).build(),
            )
        return ListTemplate.Builder().setTitle("Einstellungen").setHeaderAction(Action.BACK).setSingleList(items.build()).build()
    }
}

/** Tuner-Tags: Ton-Versatz -2000..+2000 ms einstellen (0 = Mitte), wirkt sofort. */
class TtAudioOffsetScreen(carContext: CarContext, private val live: TtLiveScreen) : Screen(carContext) {
    private fun change(delta: Int?) {
        val value = if (delta == null) 0 else (TtLiveTv.audioOffset(carContext) + delta).coerceIn(-TtLiveTv.MAX_AUDIO_OFFSET, TtLiveTv.MAX_AUDIO_OFFSET)
        live.setAudioOffset(value)
        invalidate()
    }

    @Suppress("DEPRECATION")
    override fun onGetTemplate(): Template {
        val offset = TtLiveTv.audioOffset(carContext)
        val items = ItemList.Builder()
        for ((title, delta) in STEPS) {
            items.addItem(
                Row.Builder().setTitle(title)
                    .setOnClickListener { live.safe("Ton-Versatz") { change(delta) } }
                    .build(),
            )
        }
        return ListTemplate.Builder()
            .setTitle("Ton: ${label(offset)}")
            .setHeaderAction(Action.BACK)
            .setSingleList(items.build())
            .build()
    }

    companion object {
        private val STEPS = listOf(
            "Ton früher  −500 ms" to -500,
            "Ton früher  −100 ms" to -100,
            "Ton früher  −20 ms" to -20,
            "Ton später  +20 ms" to 20,
            "Ton später  +100 ms" to 100,
            "Ton später  +500 ms" to 500,
            "Zurücksetzen (0 ms)" to null,
        )

        fun label(ms: Int): String = when {
            ms == 0 -> "0 ms (Mitte)"
            ms < 0 -> "$ms ms (früher)"
            else -> "+$ms ms (später)"
        }
    }
}
