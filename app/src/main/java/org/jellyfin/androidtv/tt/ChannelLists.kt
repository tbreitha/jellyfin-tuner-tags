package org.jellyfin.androidtv.tt

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.HttpMethod
import org.jellyfin.sdk.api.client.extensions.liveTvApi
import org.jellyfin.sdk.model.api.BaseItemDto

/**
 * Senderlisten (Tuner-Tags) der Tuner-Tags-Server-Variante.
 *
 * Jeder Kanal erbt die Tags seines Tuners (z. B. "IPTV", "SAT"). Gewählt wird eine Liste pro Gerät,
 * leer = alle Sender. Der Server liefert die Tags über `LiveTv/ChannelTags` (nur Tuner-Tags, bereits
 * nach den für den Benutzer erlaubten Listen gefiltert).
 */
class ChannelLists(context: Context) {
	private val prefs = context.getSharedPreferences("tt_channel_lists", Context.MODE_PRIVATE)

	private val _selected = MutableStateFlow(prefs.getString(KEY_SELECTED, "") ?: "")

	/** Gewählte Liste ("" = alle Sender). */
	val selected: StateFlow<String> = _selected.asStateFlow()

	/** Wurde auf diesem Gerät schon einmal eine Liste gewählt (auch "alle")? */
	val hasChosen: Boolean get() = prefs.contains(KEY_SELECTED)

	/** Zuletzt aus der Kanalansicht abgespielter Sender (für den Fokus beim Zurückkommen). */
	var lastChannelId: String?
		get() = prefs.getString(KEY_LAST_CHANNEL, null)
		set(value) { prefs.edit().putString(KEY_LAST_CHANNEL, value).putLong(KEY_LAST_CHANNEL_AT, System.currentTimeMillis()).apply() }

	/** Zeitpunkt (ms), zu dem [lastChannelId] gesetzt wurde. */
	val lastChannelAt: Long get() = prefs.getLong(KEY_LAST_CHANNEL_AT, 0L)

	fun select(tag: String) {
		prefs.edit().putString(KEY_SELECTED, tag).apply()
		_selected.value = tag
	}

	/** Alle Listen, die der Benutzer sehen darf (sortiert). Fehler/alter Server -> leer. */
	suspend fun loadTags(api: ApiClient): List<String> = withContext(Dispatchers.IO) {
		runCatching {
			val raw = api.request(HttpMethod.GET, "/LiveTv/ChannelTags", emptyMap(), emptyMap(), null)
			if (raw.status !in 200..299) emptyList() else Json.decodeFromString<List<String>>(raw.body.decodeToString())
		}.getOrDefault(emptyList())
	}

	/** Kanäle auf die gewählte Liste beschränken (Kanäle müssen mit ItemFields.TAGS geladen sein). */
	fun filter(channels: Collection<BaseItemDto>, tag: String = selected.value): List<BaseItemDto> =
		if (tag.isBlank()) channels.toList()
		else channels.filter { channel -> channel.tags.orEmpty().any { it.equals(tag, ignoreCase = true) } }

	private var idCache: Triple<String, Long, Set<java.util.UUID>>? = null

	/** Kanal-IDs der Liste (5 Minuten zwischengespeichert), z. B. um Sendungen zu filtern. */
	suspend fun channelIds(api: ApiClient, tag: String = selected.value): Set<java.util.UUID> {
		idCache?.let { (t, time, ids) -> if (t == tag && System.currentTimeMillis() - time < 300_000) return ids }
		val ids = withContext(Dispatchers.IO) {
			api.liveTvApi.getLiveTvChannels(fields = setOf(org.jellyfin.sdk.model.api.ItemFields.TAGS), enableImages = false)
				.content.items.let { filter(it, tag) }.map { it.id }.toSet()
		}
		idCache = Triple(tag, System.currentTimeMillis(), ids)
		return ids
	}

	private companion object {
		const val KEY_SELECTED = "selected_tag"
		const val KEY_LAST_CHANNEL = "last_channel"
		const val KEY_LAST_CHANNEL_AT = "last_channel_at"
	}
}
