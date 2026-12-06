package org.jellyfin.mobile.tt.auto

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.operations.ClientLogApi
import timber.log.Timber
import java.time.LocalDateTime

/**
 * Tuner-Tags: Fehlerberichte des Android-Auto-Teils an den Jellyfin-Server schicken
 * (erscheinen im Dashboard unter Protokolle als „upload_Jellyfin for Android_…“).
 */
object TtCrashReport {
    @Volatile private var installed = false

    private fun text(where: String, e: Throwable) =
        "Jellyfin AA – Android Auto\nZeit: ${LocalDateTime.now()}\nOrt: $where\n\n${e.stackTraceToString()}"

    /** Fehler melden (ohne Absturz). */
    suspend fun report(api: ApiClient, where: String, e: Throwable) {
        Timber.e(e, where)
        runCatching { withContext(Dispatchers.IO) { ClientLogApi(api).logFile(text(where, e)) } }
    }

    /** Hinweis (kein Fehler) an den Server schicken. */
    suspend fun info(api: ApiClient, where: String, text: String) {
        runCatching {
            withContext(Dispatchers.IO) {
                ClientLogApi(api).logFile("Jellyfin AA – Android Auto (Info)\nZeit: ${LocalDateTime.now()}\nOrt: $where\n\n$text")
            }
        }
    }

    /** Handler für Coroutinen: Fehler melden statt Absturz. */
    fun handler(api: ApiClient, where: String, onError: (Throwable) -> Unit = {}) = CoroutineExceptionHandler { _, e ->
        onError(e)
        Thread { runBlocking { report(api, where, e) } }.start()
    }

    /** Unbehandelte Abstürze vor dem Beenden noch an den Server schicken (max. 4 s). */
    fun install(api: ApiClient) {
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val t = Thread { runBlocking { withTimeoutOrNull(4_000) { report(api, "Absturz ($thread)", e) } } }
                t.start()
                t.join(4_500)
            }
            previous?.uncaughtException(thread, e)
        }
    }
}
