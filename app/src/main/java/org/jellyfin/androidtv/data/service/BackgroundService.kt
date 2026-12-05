package org.jellyfin.androidtv.data.service

import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.auth.model.Server
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.preference.constant.BackdropBehavior
import org.jellyfin.androidtv.util.apiclient.getUrl
import org.jellyfin.androidtv.util.apiclient.itemBackdropImages
import org.jellyfin.androidtv.util.apiclient.parentBackdropImages
import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.imageApi
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.ItemSortBy
import kotlinx.coroutines.withContext
import timber.log.Timber
import org.jellyfin.sdk.model.api.BaseItemDto
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class BackgroundService(
	private val context: Context,
	private val jellyfin: Jellyfin,
	private val api: ApiClient,
	private val userPreferences: UserPreferences,
	private val imageLoader: ImageLoader,
) {
	companion object {
		val SLIDESHOW_DURATION = 30.seconds
		val TRANSITION_DURATION = 800.milliseconds

		// Tuner-Tags: wechselnde Film-/Serien-Hintergründe, wenn das markierte Element kein eigenes Bild hat
		val AMBIENT_SLIDE_DURATION = 20.seconds
		const val AMBIENT_COUNT = 6
		const val AMBIENT_WIDTH = 1280
		const val AMBIENT_REFRESH_MS = 30 * 60 * 1000L
	}

	private var ambientUrls = emptyList<String>()
	private var ambientLoadedAt = 0L
	private var ambientJob: Job? = null
	private var ambientActive = false

	// Async
	private val scope = MainScope()
	private var loadBackgroundsJob: Job? = null
	private var updateBackgroundTimerJob: Job? = null
	private var lastBackgroundTimerUpdate = 0L

	// Current background data
	private var _backgrounds = emptyList<ImageBitmap>()
	private var _currentIndex = 0
	private var _currentBackground = MutableStateFlow<ImageBitmap?>(null)
	private var _blurBackground = MutableStateFlow(false)
	private var _enabled = MutableStateFlow(true)
	val currentBackground get() = _currentBackground.asStateFlow()
	val blurBackground get() = _blurBackground.asStateFlow()
	val enabled get() = _enabled.asStateFlow()

	/**
	 * Use all available backdrops from [baseItem] as background.
	 */
	fun setBackground(baseItem: BaseItemDto?) {
		val backdropBehavior = userPreferences[UserPreferences.backdropBehavior]

		// Check if item is set and backgrounds are enabled
		if (baseItem == null || backdropBehavior == BackdropBehavior.DISABLED)
			return clearBackgrounds()

		// Enable blur for backdrops
		_blurBackground.value = backdropBehavior == BackdropBehavior.BACKDROP_WITH_BLUR

		// Get all backdrop urls
		val backdropUrls = (baseItem.itemBackdropImages + baseItem.parentBackdropImages)
			.map { it.getUrl(api) }
			.toSet()

		// Tuner-Tags: kein eigenes Bild (Bibliothek, Sender …) -> wechselnde Hintergründe aus der Bibliothek
		if (backdropUrls.isEmpty()) return setAmbient()

		loadBackgrounds(backdropUrls)
	}

	/**
	 * Tuner-Tags: zufällige Film- und Serien-Hintergründe als Diashow (wie in der Weboberfläche).
	 */
	fun setAmbient() {
		val backdropBehavior = userPreferences[UserPreferences.backdropBehavior]
		if (backdropBehavior == BackdropBehavior.DISABLED) return clearBackgrounds()
		_blurBackground.value = backdropBehavior == BackdropBehavior.BACKDROP_WITH_BLUR

		val fresh = System.currentTimeMillis() - ambientLoadedAt < AMBIENT_REFRESH_MS
		// läuft schon -> nichts neu laden (kein Flackern beim Wechsel zwischen Kacheln ohne Bild)
		if (ambientActive && fresh && (_backgrounds.isNotEmpty() || loadBackgroundsJob?.isActive == true)) {
			_enabled.value = true
			return
		}
		if (ambientJob?.isActive == true) return

		ambientJob = scope.launch {
			if (!fresh || ambientUrls.isEmpty()) {
				ambientUrls = try {
					withContext(Dispatchers.IO) {
						val response by api.itemsApi.getItems(
							includeItemTypes = listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES),
							recursive = true,
							sortBy = listOf(ItemSortBy.RANDOM),
							imageTypes = listOf(ImageType.BACKDROP),
							limit = AMBIENT_COUNT,
						)
						response.items.mapNotNull { item ->
							val tag = item.backdropImageTags?.firstOrNull() ?: return@mapNotNull null
							api.imageApi.getItemImageUrl(
								itemId = item.id,
								imageType = ImageType.BACKDROP,
								tag = tag,
								imageIndex = 0,
								maxWidth = AMBIENT_WIDTH,
								quality = 80,
							)
						}
					}
				} catch (err: Exception) {
					Timber.w(err, "Hintergründe konnten nicht geladen werden")
					emptyList()
				}
				ambientLoadedAt = System.currentTimeMillis()
			}
			if (ambientUrls.isEmpty()) clearBackgrounds() else loadBackgrounds(ambientUrls.toSet(), ambient = true)
		}
	}

	/**
	 * Use splashscreen from [server] as background.
	 */
	fun setBackground(server: Server) {
		// Check if item is set and backgrounds are enabled
		if (userPreferences[UserPreferences.backdropBehavior] == BackdropBehavior.DISABLED)
			return clearBackgrounds()

		// Check if splashscreen is enabled in (cached) branding options
		if (!server.splashscreenEnabled)
			return clearBackgrounds()

		// Disable blur on splashscreen
		_blurBackground.value = false

		// Manually grab the backdrop URL
		val api = jellyfin.createApi(baseUrl = server.address)
		val splashscreenUrl = api.imageApi.getSplashscreenUrl()

		loadBackgrounds(setOf(splashscreenUrl))
	}

	private fun loadBackgrounds(backdropUrls: Set<String>, ambient: Boolean = false) {
		if (!ambient) ambientJob?.cancel()
		ambientActive = ambient
		if (backdropUrls.isEmpty()) return clearBackgrounds()

		// Re-enable backgrounds if disabled
		_enabled.value = true

		// Cancel current loading job
		loadBackgroundsJob?.cancel()
		loadBackgroundsJob = scope.launch(Dispatchers.IO) {
			_backgrounds = backdropUrls.mapNotNull { url ->
				imageLoader.execute(
					request = ImageRequest.Builder(context).data(url).build()
				).image?.toBitmap()?.asImageBitmap()
			}

			// Go to first background
			_currentIndex = 0
			update()
		}
	}

	fun clearBackgrounds() {
		loadBackgroundsJob?.cancel()
		ambientJob?.cancel()
		ambientActive = false

		// Re-enable backgrounds if disabled
		_enabled.value = true

		if (_backgrounds.isEmpty()) return

		_backgrounds = emptyList()
		update()
	}

	/**
	 * Disable the showing of backgrounds until any function manipulating the backgrounds is called.
	 */
	fun disable() {
		ambientJob?.cancel()
		_enabled.value = false
	}

	internal fun update() {
		val now = Instant.now().toEpochMilli()
		if (lastBackgroundTimerUpdate > now - TRANSITION_DURATION.inWholeMilliseconds)
			return setTimer((lastBackgroundTimerUpdate - now).milliseconds + TRANSITION_DURATION, false)

		lastBackgroundTimerUpdate = now

		// Get next background to show
		if (_currentIndex >= _backgrounds.size) _currentIndex = 0

		// Set background
		_currentBackground.value = _backgrounds.getOrNull(_currentIndex)

		// Set timer for next background
		if (_backgrounds.size > 1) setTimer(if (ambientActive) AMBIENT_SLIDE_DURATION else SLIDESHOW_DURATION)
		else updateBackgroundTimerJob?.cancel()
	}

	private fun setTimer(updateDelay: Duration = SLIDESHOW_DURATION, increaseIndex: Boolean = true) {
		updateBackgroundTimerJob?.cancel()
		updateBackgroundTimerJob = scope.launch {
			delay(updateDelay)

			if (increaseIndex) _currentIndex++

			update()
		}
	}
}
