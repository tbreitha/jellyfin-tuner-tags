package org.jellyfin.mobile.tt.auto

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import timber.log.Timber

/**
 * Tuner-Tags: Fahrt über das GPS des Handys erkennen (nur bei eingeschalteter Fahrt-Sperre, für den geteilten Bildschirm – die alte
 * Projektions-Schnittstelle liefert die Geschwindigkeit des Autos nicht).
 * Ohne Standort-Freigabe gilt sicherheitshalber „fährt“ (nur Ton). Die Freigabe wird alle paar Sekunden
 * neu geprüft – wird sie am Handy erteilt, während die Ansicht läuft, kommt das Bild ohne Neustart zurück.
 */
class TtGpsMotion(private val context: Context, private val onMoving: (moving: Boolean, message: String) -> Unit) : LocationListener {
    private val manager = context.getSystemService(LocationManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var listening = false
    private var running = false

    val permitted: Boolean
        get() = granted(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    // Freigabe fehlt noch: regelmäßig nachsehen
    private val recheck = object : Runnable {
        override fun run() {
            if (!running || listening) return
            tryListen()
            if (!listening) handler.postDelayed(this, RECHECK_MS)
        }
    }

    fun start() {
        running = true
        if (listening) return
        tryListen()
        if (!listening) {
            handler.removeCallbacks(recheck)
            handler.postDelayed(recheck, RECHECK_MS)
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryListen() {
        if (manager == null) return onMoving(true, NO_PERMISSION)
        if (!permitted) {
            // nur „ungefährer Standort“ reicht nicht (keine Geschwindigkeit)
            return onMoving(true, if (granted(Manifest.permission.ACCESS_COARSE_LOCATION)) ONLY_COARSE else NO_PERMISSION)
        }
        runCatching {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, INTERVAL_MS, 0f, this, Looper.getMainLooper())
            listening = true
            Timber.i("GPS: Standort freigegeben, Fahrterkennung aktiv")
            // bis zur ersten Messung gilt „steht“ (wie im Vollbild-Einstieg)
            onMoving(!manager.isProviderEnabled(LocationManager.GPS_PROVIDER), NO_GPS)
        }.onFailure {
            Timber.w(it, "GPS")
            onMoving(true, NO_PERMISSION)
        }
    }

    fun stop() {
        running = false
        handler.removeCallbacks(recheck)
        if (listening) runCatching { manager?.removeUpdates(this) }
        listening = false
    }

    // Ohne neue Position (Tunnel, Garage) bleibt der letzte Zustand
    override fun onLocationChanged(location: Location) {
        if (location.hasSpeed()) onMoving(location.speed > MOVING_MS, TtLiveController.DRIVING)
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    override fun onProviderEnabled(provider: String) = onMoving(false, TtLiveController.DRIVING)

    override fun onProviderDisabled(provider: String) = onMoving(true, NO_GPS)

    private companion object {
        const val INTERVAL_MS = 1_000L
        const val MOVING_MS = 2f // ab ~7 km/h
        const val RECHECK_MS = 3_000L
        const val NO_PERMISSION = "Fahrt-Sperre an, aber kein Standort: am Handy Jellyfin AA → Einstellungen → Fahrt-Sperre aus- und wieder einschalten und Standort erlauben – oder die Sperre hier am Schloss ausschalten. Ton läuft weiter."
        const val ONLY_COARSE = "Bild nur mit genauem Standort: am Handy bei Jellyfin AA „Genauer Standort“ einschalten. Ton läuft weiter."
        const val NO_GPS = "Bild nur im Stand: bitte am Handy den Standort (GPS) einschalten."
    }
}
