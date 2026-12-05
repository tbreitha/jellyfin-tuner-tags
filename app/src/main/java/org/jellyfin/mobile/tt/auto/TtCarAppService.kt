package org.jellyfin.mobile.tt.auto

import android.content.Intent
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator

/**
 * Tuner-Tags: Android-Auto-Einstieg „Jellyfin TT Live TV“.
 *
 * Meldet sich als Navigations-App an, weil nur diese frei auf das Autodisplay zeichnen dürfen – darauf läuft das
 * Live-TV-Bild. Android Auto zeigt solche Apps ohne Play Store nur mit „Unbekannte Quellen“ in den
 * Android-Auto-Entwickleroptionen. Während der Fahrt wird nur der Ton wiedergegeben (sofern das Auto die
 * Geschwindigkeit meldet).
 */
class TtCarAppService : CarAppService() {
    // App wird nicht über den Play Store verteilt -> jede Android-Auto-Instanz zulassen
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR

    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = TtLiveScreen(carContext)
    }
}
