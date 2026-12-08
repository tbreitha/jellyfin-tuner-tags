package org.jellyfin.androidtv

import android.app.Application
import android.content.Context
import org.jellyfin.androidtv.telemetry.TelemetryService

class JellyfinApplication : Application() {
	override fun attachBaseContext(base: Context?) {
		super.attachBaseContext(base)
		TelemetryService.init(this)
	}

	override fun onCreate() {
		super.onCreate()
		// Jellyfin TT: Erinnerungen an Sendungen (Zeitgeber, solange die App im Vordergrund ist)
		org.jellyfin.androidtv.tt.TtReminders.init(this)
	}
}
