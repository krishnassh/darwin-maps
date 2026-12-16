package com.darwinmaps.app

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal

/**
 * Passes the phone's position, or null if it isn't available.
 * Call only after location permission has been granted.
 */
@SuppressLint("MissingPermission")
fun currentLocation(context: Context, answer: (LatLon?) -> Unit) {
    val manager = context.getSystemService(LocationManager::class.java) ?: return answer(null)
    fun point(location: Location?) = location?.let { LatLon(it.latitude, it.longitude) }
    val providers = manager.getProviders(true)
    val last = providers.mapNotNull { manager.getLastKnownLocation(it) }.maxByOrNull { it.time }
    val provider = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
        .firstOrNull { it in providers }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || provider == null) {
        answer(point(last))
        return
    }
    try {
        manager.getCurrentLocation(provider, CancellationSignal(), context.mainExecutor) {
            answer(point(it ?: last))
        }
    } catch (e: SecurityException) {
        // The GPS provider needs precise location; the user may have granted only approximate.
        answer(point(last))
    }
}
