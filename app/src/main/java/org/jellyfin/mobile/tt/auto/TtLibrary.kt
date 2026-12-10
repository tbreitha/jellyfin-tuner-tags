package org.jellyfin.mobile.tt.auto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.imageApi
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.tvShowsApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.api.client.extensions.userViewsApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.ItemFilter
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.SortOrder
import java.util.UUID

/** Tuner-Tags: Stelle in der Mediathek (was eine Liste zeigt). */
sealed class TtNode(val title: String) {
    /** Startseite: Weiterschauen, Bibliotheken, Suche. */
    object Root : TtNode("Mediathek")
    class Library(val view: BaseItemDto) : TtNode(view.name.orEmpty())
    class Resume(val parentId: UUID?) : TtNode("Weiterschauen")
    class NextUp(val parentId: UUID?) : TtNode("Als Nächstes")
    class Latest(val parentId: UUID, val kind: BaseItemKind?, name: String) : TtNode(name)
    class Favorites(val parentId: UUID, val kinds: List<BaseItemKind>) : TtNode("Favoriten")
    class Letters(val parentId: UUID, val kind: BaseItemKind, name: String) : TtNode(name)
    class All(val parentId: UUID, val kind: BaseItemKind, name: String) : TtNode(name)
    class Letter(val parentId: UUID, val kind: BaseItemKind, val letter: Char) : TtNode(if (letter == '#') "0–9 …" else letter.toString())
    class Folder(val item: BaseItemDto) : TtNode(item.name.orEmpty())
    class Search(val query: String) : TtNode("„$query“")
    class ResumeChoice(val item: BaseItemDto, val queue: List<BaseItemDto>) : TtNode(item.name.orEmpty())

    /** Kostenloses Filmangebot ohne Jellyfin ([TtVod]): [source] = Angebot, [key] = Stelle darin ("" = Startseite). */
    class Vod(val source: String, val key: String, name: String) : TtNode(name)
}

/** Tuner-Tags: ein Eintrag in einer Mediathek-Liste. */
class TtEntry(
    val title: String,
    val subtitle: String? = null,
    val imageId: UUID? = null,
    val imageUrl: String? = null,
    /** Öffnet eine weitere Liste … */
    val open: TtNode? = null,
    /** … oder spielt [play] ab (mit Warteschlange und Startposition). */
    val play: BaseItemDto? = null,
    val queue: List<BaseItemDto> = emptyList(),
    val startTicks: Long? = null,
)

/**
 * Tuner-Tags: Mediathek für Android Auto – Filme, Serien, Musik, Playlists aus Jellyfin.
 * Liefert für jede Stelle ([TtNode]) die Einträge; beide Einstiege (Vollbild, geteilt) zeigen dieselben Listen.
 */
class TtLibrary(private val api: ApiClient, private val userId: UUID) {
    private val types = listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES, BaseItemKind.EPISODE, BaseItemKind.MUSIC_ALBUM,
        BaseItemKind.MUSIC_ARTIST, BaseItemKind.AUDIO, BaseItemKind.PLAYLIST, BaseItemKind.VIDEO, BaseItemKind.MUSIC_VIDEO)

    suspend fun entries(node: TtNode): List<TtEntry> = withContext(Dispatchers.IO) {
        when (node) {
            TtNode.Root -> root()
            // kostenlose Filmangebote lädt der Controller selbst (ohne Jellyfin)
            is TtNode.Vod -> emptyList()
            is TtNode.Library -> library(node.view)
            is TtNode.Resume -> items(
                api.itemsApi.getResumeItems(userId = userId, parentId = node.parentId, limit = 40,
                    imageTypeLimit = 1, enableImageTypes = listOf(ImageType.PRIMARY, ImageType.THUMB)).content.items,
            )
            is TtNode.NextUp -> items(
                api.tvShowsApi.getNextUp(userId = userId, parentId = node.parentId, limit = 40, imageTypeLimit = 1,
                    enableImageTypes = listOf(ImageType.PRIMARY)).content.items,
            )
            is TtNode.Latest -> items(
                api.userLibraryApi.getLatestMedia(userId = userId, parentId = node.parentId,
                    includeItemTypes = node.kind?.let { listOf(it) }, limit = 40, imageTypeLimit = 1,
                    // Folgen einzeln (sonst fasst der Server sie zur Serie zusammen); Musik als Alben
                    groupItems = node.kind != BaseItemKind.EPISODE,
                    enableImageTypes = listOf(ImageType.PRIMARY)).content,
            )
            is TtNode.Favorites -> items(
                api.itemsApi.getItems(userId = userId, parentId = node.parentId, includeItemTypes = node.kinds, recursive = true,
                    filters = listOf(ItemFilter.IS_FAVORITE), sortBy = listOf(ItemSortBy.SORT_NAME), imageTypeLimit = 1,
                    enableImageTypes = listOf(ImageType.PRIMARY), limit = 200).content.items,
            )
            is TtNode.Letters -> ("#" + ('A'..'Z').joinToString("")).map { c ->
                TtEntry(if (c == '#') "0–9 …" else c.toString(), open = TtNode.Letter(node.parentId, node.kind, c))
            }
            is TtNode.All -> items(
                api.itemsApi.getItems(userId = userId, parentId = node.parentId, includeItemTypes = listOf(node.kind), recursive = true,
                    sortBy = listOf(ItemSortBy.SORT_NAME), imageTypeLimit = 1, enableImageTypes = listOf(ImageType.PRIMARY),
                    limit = MAX_ALL).content.items,
            )
            is TtNode.Letter -> items(
                api.itemsApi.getItems(userId = userId, parentId = node.parentId, includeItemTypes = listOf(node.kind), recursive = true,
                    sortBy = listOf(ItemSortBy.SORT_NAME), imageTypeLimit = 1, enableImageTypes = listOf(ImageType.PRIMARY),
                    nameStartsWith = node.letter.takeIf { it != '#' }?.toString(),
                    nameLessThan = if (node.letter == '#') "A" else null, limit = 500).content.items,
            )
            is TtNode.Folder -> folder(node.item)
            is TtNode.Search -> items(
                api.itemsApi.getItems(userId = userId, searchTerm = node.query, includeItemTypes = types, recursive = true,
                    imageTypeLimit = 1, enableImageTypes = listOf(ImageType.PRIMARY), limit = 60).content.items,
            )
            is TtNode.ResumeChoice -> {
                val ticks = node.item.userData?.playbackPositionTicks ?: 0
                listOf(
                    TtEntry("Fortsetzen bei ${duration(ticks)}", node.item.name, play = node.item, queue = node.queue, startTicks = ticks),
                    TtEntry("Von vorn abspielen", node.item.name, play = node.item, queue = node.queue, startTicks = 0),
                )
            }
        }
    }

    private suspend fun root(): List<TtEntry> {
        val views = api.userViewsApi.getUserViews(userId = userId).content.items
            .filter { it.collectionType in SUPPORTED }
        return buildList {
            add(TtEntry("Weiterschauen", "Angefangene Filme und Folgen", open = TtNode.Resume(null)))
            if (views.any { it.collectionType == CollectionType.TVSHOWS }) add(TtEntry("Als Nächstes", "Nächste Folge deiner Serien", open = TtNode.NextUp(null)))
            for (v in views) {
                val kind = kindName(v.collectionType)?.takeIf { !it.equals(v.name, ignoreCase = true) }
                add(TtEntry(v.name.orEmpty(), kind, imageId = v.id, imageUrl = image(v), open = TtNode.Library(v)))
            }
        }
    }

    private suspend fun library(view: BaseItemDto): List<TtEntry> = when (view.collectionType) {
        CollectionType.MOVIES -> listOf(
            TtEntry("Weiterschauen", open = TtNode.Resume(view.id)),
            TtEntry("Neu hinzugefügt", open = TtNode.Latest(view.id, BaseItemKind.MOVIE, "Neue Filme")),
            TtEntry("Alle Filme", "alle in einer Liste zum Durchblättern", open = TtNode.All(view.id, BaseItemKind.MOVIE, "Alle Filme")),
            TtEntry("Filme nach Buchstaben", open = TtNode.Letters(view.id, BaseItemKind.MOVIE, "Filme A–Z")),
            TtEntry("Favoriten", open = TtNode.Favorites(view.id, listOf(BaseItemKind.MOVIE))),
        )
        CollectionType.TVSHOWS -> listOf(
            TtEntry("Als Nächstes", open = TtNode.NextUp(view.id)),
            TtEntry("Weiterschauen", open = TtNode.Resume(view.id)),
            TtEntry("Neue Folgen", open = TtNode.Latest(view.id, BaseItemKind.EPISODE, "Neue Folgen")),
            TtEntry("Alle Serien A–Z", open = TtNode.Letters(view.id, BaseItemKind.SERIES, "Serien A–Z")),
            TtEntry("Favoriten", open = TtNode.Favorites(view.id, listOf(BaseItemKind.SERIES))),
        )
        CollectionType.MUSIC -> {
            val shuffle = api.itemsApi.getItems(userId = userId, parentId = view.id, includeItemTypes = listOf(BaseItemKind.AUDIO),
                recursive = true, sortBy = listOf(ItemSortBy.RANDOM), limit = 100).content.items
            listOfNotNull(
                shuffle.firstOrNull()?.let { TtEntry("Zufallsmix", "${shuffle.size} zufällige Titel", play = it, queue = shuffle) },
                TtEntry("Neue Alben", open = TtNode.Latest(view.id, BaseItemKind.AUDIO, "Neue Alben")),
                TtEntry("Alben A–Z", open = TtNode.Letters(view.id, BaseItemKind.MUSIC_ALBUM, "Alben A–Z")),
                TtEntry("Interpreten A–Z", open = TtNode.Letters(view.id, BaseItemKind.MUSIC_ARTIST, "Interpreten A–Z")),
                TtEntry("Favoriten", open = TtNode.Favorites(view.id, listOf(BaseItemKind.MUSIC_ALBUM, BaseItemKind.AUDIO))),
            )
        }
        else -> folder(view)
    }

    private suspend fun folder(item: BaseItemDto): List<TtEntry> = when (item.type) {
        BaseItemKind.SERIES -> items(
            api.tvShowsApi.getSeasons(seriesId = item.id, userId = userId, imageTypeLimit = 1,
                enableImageTypes = listOf(ImageType.PRIMARY)).content.items,
        )
        BaseItemKind.SEASON -> items(
            api.tvShowsApi.getEpisodes(seriesId = item.seriesId ?: item.parentId ?: item.id, userId = userId, seasonId = item.id,
                imageTypeLimit = 1, enableImageTypes = listOf(ImageType.PRIMARY)).content.items,
        )
        BaseItemKind.MUSIC_ARTIST -> items(
            api.itemsApi.getItems(userId = userId, artistIds = listOf(item.id), includeItemTypes = listOf(BaseItemKind.MUSIC_ALBUM),
                recursive = true, sortBy = listOf(ItemSortBy.PRODUCTION_YEAR, ItemSortBy.SORT_NAME), sortOrder = listOf(SortOrder.DESCENDING),
                imageTypeLimit = 1, enableImageTypes = listOf(ImageType.PRIMARY)).content.items,
        )
        BaseItemKind.MUSIC_ALBUM -> {
            val tracks = api.itemsApi.getItems(userId = userId, parentId = item.id, includeItemTypes = listOf(BaseItemKind.AUDIO),
                recursive = true, sortBy = listOf(ItemSortBy.PARENT_INDEX_NUMBER, ItemSortBy.INDEX_NUMBER, ItemSortBy.SORT_NAME)).content.items
            val list = items(tracks)
            if (tracks.size > 1) {
                listOf(
                    TtEntry("Album abspielen", "${tracks.size} Titel", play = tracks.first(), queue = tracks),
                    TtEntry("Zufällig abspielen", play = tracks.random(), queue = tracks.shuffled()),
                ) + list
            } else list
        }
        else -> items(
            api.itemsApi.getItems(userId = userId, parentId = item.id, sortBy = listOf(ItemSortBy.IS_FOLDER, ItemSortBy.SORT_NAME),
                imageTypeLimit = 1, enableImageTypes = listOf(ImageType.PRIMARY), limit = 500).content.items,
        )
    }

    /** Elemente als Einträge: Ordner öffnen, Abspielbares spielen (Warteschlange = die ganze Liste ab hier). */
    private fun items(list: List<BaseItemDto>): List<TtEntry> {
        val playable = list.filter { isPlayable(it) }
        return list.map { item ->
            if (isPlayable(item)) {
                val queue = playable.dropWhile { it.id != item.id }
                val ticks = item.userData?.playbackPositionTicks ?: 0
                val resumable = isVideo(item) && ticks > MIN_RESUME_TICKS && item.userData?.played != true
                TtEntry(title(item), subtitle(item), item.id, image(item),
                    open = if (resumable) TtNode.ResumeChoice(item, queue) else null,
                    play = if (resumable) null else item, queue = queue)
            } else {
                TtEntry(title(item), subtitle(item), item.id, image(item), open = TtNode.Folder(item))
            }
        }
    }

    fun image(item: BaseItemDto, height: Int = IMAGE_HEIGHT): String? {
        item.imageTags?.get(ImageType.PRIMARY)?.let { tag ->
            return api.imageApi.getItemImageUrl(item.id, ImageType.PRIMARY, tag = tag, maxHeight = height)
        }
        val albumId = item.albumId
        val albumTag = item.albumPrimaryImageTag
        if (albumId != null && albumTag != null) return api.imageApi.getItemImageUrl(albumId, ImageType.PRIMARY, tag = albumTag, maxHeight = height)
        val seriesId = item.seriesId
        val seriesTag = item.seriesPrimaryImageTag
        if (seriesId != null && seriesTag != null) return api.imageApi.getItemImageUrl(seriesId, ImageType.PRIMARY, tag = seriesTag, maxHeight = height)
        return null
    }

    /** Sprachsuche: Filme, Serien und Folgen zum Suchbegriff. */
    suspend fun searchVideos(query: String): List<BaseItemDto> = withContext(Dispatchers.IO) {
        api.itemsApi.getItems(userId = userId, searchTerm = query, recursive = true, limit = 40,
            includeItemTypes = listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES, BaseItemKind.EPISODE),
            imageTypeLimit = 1, enableImageTypes = listOf(ImageType.PRIMARY)).content.items
    }

    /** Nächste ungesehene Folge einer Serie (sonst die erste Folge). */
    suspend fun nextEpisode(series: BaseItemDto): BaseItemDto? = withContext(Dispatchers.IO) {
        runCatching {
            api.tvShowsApi.getNextUp(userId = userId, seriesId = series.id, limit = 1).content.items.firstOrNull()
        }.getOrNull() ?: runCatching {
            api.tvShowsApi.getEpisodes(seriesId = series.id, userId = userId, limit = 1).content.items.firstOrNull()
        }.getOrNull()
    }

    /** Ganze Staffel als Warteschlange (Folge aus „Als Nächstes“/„Weiterschauen“ -> danach automatisch die nächste). */
    suspend fun seasonQueue(episode: BaseItemDto): List<BaseItemDto> = withContext(Dispatchers.IO) {
        val seriesId = episode.seriesId ?: return@withContext listOf(episode)
        runCatching {
            api.tvShowsApi.getEpisodes(seriesId = seriesId, userId = userId, startItemId = episode.id, limit = 30).content.items
        }.getOrNull()?.takeIf { it.firstOrNull()?.id == episode.id } ?: listOf(episode)
    }

    companion object {
        private const val IMAGE_HEIGHT = 240
        private const val MAX_ALL = 5000
        private const val MIN_RESUME_TICKS = 60L * 10_000_000 // ab 1 Minute fragen
        private val SUPPORTED = setOf(CollectionType.MOVIES, CollectionType.TVSHOWS, CollectionType.MUSIC, CollectionType.PLAYLISTS,
            CollectionType.HOMEVIDEOS, CollectionType.MUSICVIDEOS, CollectionType.BOXSETS, CollectionType.BOOKS, null)

        fun isPlayable(item: BaseItemDto) = item.isFolder != true && item.type in PLAYABLE
        private val PLAYABLE = setOf(BaseItemKind.MOVIE, BaseItemKind.EPISODE, BaseItemKind.AUDIO, BaseItemKind.AUDIO_BOOK,
            BaseItemKind.VIDEO, BaseItemKind.MUSIC_VIDEO, BaseItemKind.TRAILER)

        fun isAudio(item: BaseItemDto) = item.type == BaseItemKind.AUDIO || item.type == BaseItemKind.AUDIO_BOOK
        fun isVideo(item: BaseItemDto) = isPlayable(item) && !isAudio(item)

        fun title(item: BaseItemDto): String = when (item.type) {
            BaseItemKind.EPISODE -> listOfNotNull(episodeCode(item), item.name).joinToString("  ")
            BaseItemKind.AUDIO -> listOfNotNull(item.indexNumber?.let { "$it." }, item.name).joinToString(" ")
            else -> item.name.orEmpty()
        }

        private fun episodeCode(item: BaseItemDto): String? {
            val s = item.parentIndexNumber ?: return item.indexNumber?.let { "F$it" }
            val e = item.indexNumber ?: return null
            return "S${"%02d".format(s)}E${"%02d".format(e)}"
        }

        /** Unterzeile: Serie/Interpret, Jahr, Dauer bzw. Restzeit. */
        fun subtitle(item: BaseItemDto): String? {
            val parts = mutableListOf<String>()
            when (item.type) {
                BaseItemKind.EPISODE -> item.seriesName?.let(parts::add)
                BaseItemKind.AUDIO, BaseItemKind.MUSIC_ALBUM -> (item.albumArtist ?: item.artists?.firstOrNull())?.let(parts::add)
                BaseItemKind.SEASON -> item.childCount?.let { parts += "$it Folgen" }
                BaseItemKind.SERIES -> item.productionYear?.let { parts += it.toString() }
                else -> item.productionYear?.let { parts += it.toString() }
            }
            if (item.type == BaseItemKind.MUSIC_ALBUM) item.productionYear?.let { parts += it.toString() }
            val run = item.runTimeTicks
            val pos = item.userData?.playbackPositionTicks ?: 0
            if (run != null && isPlayable(item)) {
                parts += when {
                    isAudio(item) && item.type == BaseItemKind.AUDIO -> duration(run)
                    pos > 0 && item.userData?.played != true -> "noch ${minutes(run - pos)}"
                    else -> minutes(run)
                }
            }
            if (item.userData?.played == true && isVideo(item)) parts += "gesehen"
            return parts.joinToString(" · ").ifBlank { null }
        }

        private fun minutes(ticks: Long): String {
            val min = (ticks / 600_000_000).coerceAtLeast(1)
            return if (min < 60) "$min Min." else "${min / 60} Std. ${min % 60} Min."
        }

        /** 1:02:03 bzw. 4:05 */
        fun duration(ticks: Long): String = clock(ticks / 10_000)

        fun clock(ms: Long): String {
            val s = (ms / 1000).coerceAtLeast(0)
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }

        private fun kindName(type: CollectionType?) = when (type) {
            CollectionType.MOVIES -> "Filme"
            CollectionType.TVSHOWS -> "Serien"
            CollectionType.MUSIC -> "Musik"
            CollectionType.PLAYLISTS -> "Playlists"
            CollectionType.HOMEVIDEOS -> "Videos"
            CollectionType.MUSICVIDEOS -> "Musikvideos"
            CollectionType.BOXSETS -> "Sammlungen"
            CollectionType.BOOKS -> "Hörbücher"
            else -> null
        }
    }
}
