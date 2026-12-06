package org.jellyfin.mobile.tt.auto

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import timber.log.Timber

/**
 * Tuner-Tags: Fahrt über das GPS des Handys erkennen (für den geteilten Bildschirm – die alte
 * Projektions-Schnittstelle liefert die Geschwindigkeit des Autos nicht).
 * Ohne Standort-Freigabe gilt sicherheitshalber „fährt“ (nur Ton).
 */
class TtGpsMotion(private val context: Context, private val onMoving: (moving: Boolean, message: String) -> Unit) : LocationListener {
    private val manager = context.getSystemService(LocationManager::class.java)
    private var listening = false

    val permitted: Boolean
        get() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start() {
        if (!permitted || manager == null) {
            onMoving(true, NO_PERMISSION)
            return
        }
        runCatching {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, INTERVAL_MS, 0f, this, Looper.getMainLooper())
            listening = true
        }.onFailure {
            Timber.w(it, "GPS")
            onMoving(true, NO_PERMISSION)
        }
    }

    fun stop() {
        if (listening) runCatching { manager?.removeUpdates(this) }
        listening = false
    }

    // Ohne neue Position (Tunnel, Garage) bleibt der letzte Zustand
    override fun onLocationChanged(location: Location) {
        if (location.hasSpeed()) onMoving(location.speed > MOVING_MS, TtLiveController.DRIVING)
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    override fun onProviderEnabled(provider: String) = Unit

    override fun onProviderDisabled(provider: String) = onMoving(true, NO_GPS)

    private companion object {
        const val INTERVAL_MS = 1_000L
        const val MOVING_MS = 2f // ab ~7 km/h
        const val NO_PERMISSION = "Bild nur im Stand: bitte in Jellyfin AA auf dem Handy unter Einstellungen → Android Auto den Standort erlauben."
        const val NO_GPS = "Bild nur im Stand: bitte am Handy den Standort (GPS) einschalten."
    }
}
