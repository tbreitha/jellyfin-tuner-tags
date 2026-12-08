package org.jellyfin.androidtv.tt

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.ui.asTimerInfoDto
import org.jellyfin.androidtv.ui.livetv.TvManager
import org.jellyfin.androidtv.util.Utils
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.liveTvApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.koin.java.KoinJavaComponent
import java.util.UUID

/**
 * Aufnahmen aus dem EPG der Senderleiste über die Live-TV-DVR-API des Servers – dieselben Aufrufe wie der
 * Programmführer (LiveProgramDetailPopup): Standard-Timer der Sendung holen, daraus Timer bzw. Serien-Timer anlegen,
 * vorhandene Timer abbrechen.
 */
object TtDvr {
	private val api get() = KoinJavaComponent.get<ApiClient>(ApiClient::class.java)

	/** Darf der Benutzer Aufnahmen verwalten (Richtlinie "Live-TV-Verwaltung")? */
	fun canRecord(): Boolean = runCatching {
		Utils.canManageRecordings(KoinJavaComponent.get<UserRepository>(UserRepository::class.java).currentUser.value)
	}.getOrDefault(false)

	/** Sendung (oder mit series = true die ganze Serie) aufnehmen; liefert die aktualisierte Sendung. */
	suspend fun record(programId: UUID, series: Boolean): Result<BaseItemDto> = withContext(Dispatchers.IO) {
		runCatching {
			val timer by api.liveTvApi.getDefaultTimer(programId.toString())
			if (series) api.liveTvApi.createSeriesTimer(timer)
			else api.liveTvApi.createTimer(timer.asTimerInfoDto())
			TvManager.forceReload()
			api.liveTvApi.getProgram(programId.toString()).content
		}
	}

	/** Aufnahme (Timer) bzw. Serienaufnahme (Serien-Timer) abbrechen; liefert die aktualisierte Sendung. */
	suspend fun cancel(program: BaseItemDto, series: Boolean): Result<BaseItemDto> = withContext(Dispatchers.IO) {
		runCatching {
			if (series) api.liveTvApi.cancelSeriesTimer(requireNotNull(program.seriesTimerId))
			else api.liveTvApi.cancelTimer(requireNotNull(program.timerId))
			TvManager.forceReload()
			runCatching { api.liveTvApi.getProgram(program.id.toString()).content }
				.getOrElse { if (series) program.copy(seriesTimerId = null) else program.copy(timerId = null) }
		}
	}
}
