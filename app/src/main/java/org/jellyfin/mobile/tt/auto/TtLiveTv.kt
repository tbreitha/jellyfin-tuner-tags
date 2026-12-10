package org.jellyfin.mobile.tt.auto

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.HttpMethod
import org.jellyfin.sdk.api.client.extensions.imageApi
import org.jellyfin.sdk.api.client.extensions.liveTvApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.GetProgramsDto
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.ItemSortBy
import timber.log.Timber
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Tuner-Tags: Live-TV-Daten für Android Auto – Senderlisten (Tuner-Tags), Sender mit laufender und nächster Sendung,
 * gewählte Liste, letzter/vorheriger Sender und Qualität (pro Gerät gespeichert).
 */
class TtLiveTv(context: Context, private val api: ApiClient, private val userId: UUID) {
    private val prefs = context.getSharedPreferences("tt_auto", Context.MODE_PRIVATE)

    private var channels: List<BaseItemDto> = emptyList()
    private var channelsAt = 0L
    private var channelsList = ""

    /** Nächste Sendung je Sender. */
    var next: Map<UUID, BaseItemDto> = emptyMap()
        private set

    /** Gewählte Senderliste ("" = alle Sender). */
    var selectedList: String
        get() = prefs.getString(KEY_LIST, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_LIST, value).apply()
            channelsAt = 0
        }

    /** Maximale Bitrate (bit/s) für die Wiedergabe im Auto. */
    var bitrate: Int
        get() = prefs.getInt(KEY_BITRATE, DEFAULT_BITRATE)
        set(value) = prefs.edit().putInt(KEY_BITRATE, value).apply()

    // Ton-Versatz liegt in den App-Einstellungen (auch am Handy unter Einstellungen → Android Auto einstellbar)
    private val appPrefs = context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)

    /** Ton-Versatz in ms (-2000..+2000, + = Ton später), gilt für alle Sender. */
    var audioOffsetMs: Int
        get() = appPrefs.getInt(PREF_AUDIO_OFFSET, prefs.getInt(KEY_AUDIO_OFFSET, 0))
        set(value) = appPrefs.edit().putInt(PREF_AUDIO_OFFSET, value.coerceIn(-MAX_AUDIO_OFFSET, MAX_AUDIO_OFFSET)).apply()

    var lastChannelId: UUID?
        get() = prefs.getString(KEY_LAST, null)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        set(value) = prefs.edit().putString(KEY_LAST, value?.toString()).apply()

    /** Sender davor (für „letzter Sender“). */
    var previousChannelId: UUID? = null

    /** Alle Senderlisten, die der Benutzer sehen darf. Alter Server/Fehler -> leer. */
    suspend fun tags(): List<String> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = api.request(HttpMethod.GET, "/LiveTv/ChannelTags", emptyMap(), emptyMap(), null)
            if (raw.status !in 200..299) emptyList() else Json.decodeFromString<List<String>>(raw.body.decodeToString())
        }.onFailure { Timber.w(it, "ChannelTags") }.getOrDefault(emptyList())
    }

    /** Sender der gewählten Liste mit laufender Sendung (60 s zwischengespeichert). */
    suspend fun channels(force: Boolean = false): List<BaseItemDto> {
        val list = selectedList
        if (!force && channels.isNotEmpty() && list == channelsList && System.currentTimeMillis() - channelsAt < CACHE_MS) {
            return channels
        }
        if (force) allAt = 0
        val all = loadAll()
        val filtered = if (list.isBlank()) all else all.filter { c -> c.tags.orEmpty().any { it.equals(list, ignoreCase = true) } }
        channels = filtered
        channelsAt = System.currentTimeMillis()
        channelsList = list
        loadNext(filtered)
        return filtered
    }

    private var allChannels: List<BaseItemDto> = emptyList()
    private var allAt = 0L

    /** Alle Sender (unabhängig von der gewählten Liste), 60 s zwischengespeichert. */
    private suspend fun loadAll(): List<BaseItemDto> {
        if (allChannels.isNotEmpty() && System.currentTimeMillis() - allAt < CACHE_MS) return allChannels
        val all = withContext(Dispatchers.IO) {
            api.liveTvApi.getLiveTvChannels(
                userId = userId,
                addCurrentProgram = true,
                fields = listOf(ItemFields.TAGS),
                enableImages = true,
                imageTypeLimit = 1,
                enableImageTypes = listOf(ImageType.PRIMARY),
            ).content.items
        }
        allChannels = all
        allAt = System.currentTimeMillis()
        return all
    }

    /** Sender zu IDs (Favoriten, zuletzt gesehen) – auch aus anderen Senderlisten. */
    suspend fun channelsById(ids: Collection<UUID>): Map<UUID, BaseItemDto> {
        if (ids.isEmpty()) return emptyMap()
        return loadAll().filter { it.id in ids }.associateBy { it.id }
    }

    /** Alle Sender (für die Sprachsuche). */
    suspend fun allChannels(): List<BaseItemDto> = loadAll()

    private suspend fun loadNext(list: List<BaseItemDto>) {
        if (list.isEmpty()) return
        next = runCatching {
            withContext(Dispatchers.IO) {
                val now = LocalDateTime.now()
                api.liveTvApi.getPrograms(
                    GetProgramsDto(
                        channelIds = list.map { it.id },
                        userId = userId,
                        minStartDate = now,
                        maxStartDate = now.plusHours(3),
                        sortBy = listOf(ItemSortBy.START_DATE),
                        enableImages = false,
                        enableUserData = false,
                    ),
                ).content.items
                    .filter { it.channelId != null }
                    .groupBy { it.channelId!! }
                    .mapValues { (_, p) -> p.minByOrNull { it.startDate ?: LocalDateTime.MAX }!! }
            }
        }.onFailure { Timber.w(it, "Programs") }.getOrDefault(emptyMap())
    }

    fun channel(id: UUID?): BaseItemDto? = channels.firstOrNull { it.id == id } ?: allChannels.firstOrNull { it.id == id }

    /** Nachbarsender in der Liste (step +1 = nächster), am Ende wieder von vorn. */
    fun neighbour(current: UUID?, step: Int): BaseItemDto? {
        if (channels.isEmpty()) return null
        val index = channels.indexOfFirst { it.id == current }
        if (index < 0) return channels.first()
        return channels[(index + step + channels.size) % channels.size]
    }

    fun logoUrl(channel: BaseItemDto, height: Int = LOGO_HEIGHT): String? {
        val tag = channel.imageTags?.get(ImageType.PRIMARY) ?: return null
        return api.imageApi.getItemImageUrl(itemId = channel.id, imageType = ImageType.PRIMARY, tag = tag, maxHeight = height)
    }

    companion object {
        const val DEFAULT_BITRATE = 8_000_000
        private const val CACHE_MS = 60_000L
        private const val LOGO_HEIGHT = 120
        private const val KEY_LIST = "list"
        private const val KEY_BITRATE = "bitrate"
        private const val KEY_LAST = "last_channel"
        private const val KEY_AUDIO_OFFSET = "audio_offset_ms"
        const val MAX_AUDIO_OFFSET = 2000
        const val PREF_AUDIO_OFFSET = "pref_tt_audio_offset_ms"

        private fun appPrefs(context: Context) =
            context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)

        /** Ton-Versatz ohne angemeldeten Jellyfin-Benutzer (M3U, Pluto, Samsung …). */
        fun audioOffset(context: Context): Int = appPrefs(context).getInt(PREF_AUDIO_OFFSET, 0).coerceIn(-MAX_AUDIO_OFFSET, MAX_AUDIO_OFFSET)

        fun setAudioOffset(context: Context, ms: Int) =
            appPrefs(context).edit().putInt(PREF_AUDIO_OFFSET, ms.coerceIn(-MAX_AUDIO_OFFSET, MAX_AUDIO_OFFSET)).apply()

        private val uhr: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

        fun time(t: LocalDateTime?): String = t?.format(uhr).orEmpty()

        fun label(c: BaseItemDto): String = listOfNotNull(c.channelNumber, c.name).joinToString("  ")

        /** „07:25–08:45  Titel“ der laufenden Sendung. */
        fun nowText(c: BaseItemDto): String? {
            val p = c.currentProgram ?: return null
            return "${time(p.startDate)}–${time(p.endDate)}  ${p.name.orEmpty()}"
        }

        fun progress(c: BaseItemDto): Float {
            val p = c.currentProgram ?: return 0f
            val s = p.startDate ?: return 0f
            val e = p.endDate ?: return 0f
            val total = Duration.between(s, e).seconds.coerceAtLeast(1)
            return (Duration.between(s, LocalDateTime.now()).seconds.toFloat() / total).coerceIn(0f, 1f)
        }

        /** Restlaufzeit in Minuten (aufgerundet) oder null. */
        fun remainingMinutes(c: BaseItemDto): Long? {
            val e = c.currentProgram?.endDate ?: return null
            return ((Duration.between(LocalDateTime.now(), e).seconds + 59) / 60).coerceAtLeast(0)
        }
    }
}
