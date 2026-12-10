package org.jellyfin.mobile.tt.auto

/**
 * Tuner-Tags: eingebaute TV-Liste eines kostenlosen Senderangebots (Pluto TV, Samsung TV Plus, Rakuten TV).
 *
 * Die Liste hat eine feste Adresse (z. B. „samsung:de“); ihre Sender stehen nur mit einer Kennung darin
 * („samsung:channel/<id>“) – die echte Stream-Adresse wird erst beim Abspielen geholt (Sitzung, Weiterleitung,
 * Abruf beim Anbieter). Senderliste und Programm der nächsten Stunden kommen zusammen.
 */
interface TtFastSource {
    val listUrl: String
    val listName: String

    fun isList(url: String): Boolean
    fun isChannel(url: String): Boolean

    /** Senderliste mit Programm (Programm hängt an der Sender-Adresse). */
    suspend fun load(): TtM3uContent

    /** Senderliste aus dem Zwischenspeicher (Sprachsuche), höchstens [maxAgeMs] alt; sonst neu laden. */
    suspend fun cached(maxAgeMs: Long = 30 * 60_000L): TtM3uContent

    /** Abspielbare Adresse eines Senders. */
    suspend fun streamUrl(channelUrl: String): String
}

/** Zwischenspeicher für [TtFastSource.cached]. */
internal class TtFastCache {
    private var cache: Pair<Long, TtM3uContent>? = null

    fun get(maxAgeMs: Long): TtM3uContent? = cache?.takeIf { System.currentTimeMillis() - it.first < maxAgeMs }?.second

    fun put(content: TtM3uContent): TtM3uContent = content.also { cache = System.currentTimeMillis() to it }
}

object TtFast {
    /** Alle eingebauten Listen in der Reihenfolge der Übersicht. */
    val sources: List<TtFastSource> = listOf(TtPluto, TtSamsung, TtRakuten)

    fun list(url: String): TtFastSource? = sources.firstOrNull { it.isList(url) }
    fun channel(url: String): TtFastSource? = sources.firstOrNull { it.isChannel(url) }
}
