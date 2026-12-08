package org.jellyfin.androidtv.tt

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.koin.java.KoinJavaComponent
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Schnelleres Umschalten: das vollständige Sender-Element (`/Items/{id}`, das [org.jellyfin.androidtv.ui.playback.playChannel]
 * vor dem Start braucht) wird für den nächsten und vorherigen Sender der Liste schon im Hintergrund geholt.
 *
 * Bewusst NICHT vorab: PlaybackInfo bzw. LiveStreams/Open – der Server öffnet dabei sofort einen Tuner, und die
 * Zahl der Tuner ist begrenzt. Es bleiben also keine zusätzlichen Tuner-Streams offen.
 */
object ChannelPrefetch {
	private const val MAX_AGE_MS = 5 * 60_000L

	private class Entry(val item: BaseItemDto, val at: Long)

	private val cache = ConcurrentHashMap<UUID, Entry>()
	private val api by lazy { KoinJavaComponent.get<ApiClient>(ApiClient::class.java) }

	/** Vorab geholtes Sender-Element (null = keins oder zu alt). */
	fun take(id: UUID): BaseItemDto? {
		val e = cache[id] ?: return null
		return if (System.currentTimeMillis() - e.at < MAX_AGE_MS) e.item else { cache.remove(id); null }
	}

	/** Diese Sender im Hintergrund holen (bereits frische werden übersprungen), alle anderen vergessen. */
	fun prefetch(scope: CoroutineScope, ids: Collection<UUID>) {
		cache.keys.retainAll(ids.toSet())
		for (id in ids.distinct()) {
			if (take(id) != null) continue
			scope.launch {
				val item = withContext(Dispatchers.IO) {
					runCatching { api.userLibraryApi.getItem(id).content }
						.onFailure { Timber.d(it, "Prefetch of channel %s failed", id) }
						.getOrNull()
				} ?: return@launch
				cache[id] = Entry(item, System.currentTimeMillis())
			}
		}
	}
}
