package com.shilapi.xcertplay.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.shilapi.xcertplay.transport.CarPlayLocationFix
import com.shilapi.xcertplay.vehicle.VehicleLocationSource
import com.shilapi.xcertplay.vehicle.VehicleLocationSample
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground Android location source for iAP2 LocationInformation.
 *
 * A fresh GPS fix is always preferred; fused or network location is used only while GPS is
 * stale, so a coarse fix never displaces satellite positioning. 参照实现 z10 只有
 * 7 个字段、GGA 质量与卫星数不随定位变化，读真实质量 / 卫星数 / 海拔的精确形态是死代码，已删除。
 */
class AndroidCarPlayLocationProvider(
    context: Context,
    private val preferredLocationAgeMillis: Long = DEFAULT_PREFERRED_LOCATION_AGE_MILLIS,
) : VehicleLocationSource {
    private val appContext = context.applicationContext
    private val locationManager = appContext.getSystemService(LocationManager::class.java)
    private val stateLock = Any()
    private val preferredProviders = buildList {
        add(LocationManager.GPS_PROVIDER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(LocationManager.FUSED_PROVIDER)
        }
        add(LocationManager.NETWORK_PROVIDER)
    }.filter { it in locationManager.allProviders }
    private val latestFixes = ConcurrentHashMap<String, Location>()
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val provider = location.provider ?: return
            if (provider in preferredProviders) {
                latestFixes[provider] = location
            }
        }

        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
        override fun onStatusChanged(provider: String, status: Int, extras: Bundle?) = Unit
    }

    private var started = false

    @SuppressLint("MissingPermission")
    override fun start(): Boolean = synchronized(stateLock) {
        if (started) {
            true
        } else {
            seedLastKnownLocations()
            var subscribedProviders = 0
            for (provider in preferredProviders) {
                try {
                    locationManager.requestLocationUpdates(
                        provider,
                        UPDATE_INTERVAL_MILLIS,
                        MIN_DISTANCE_METERS,
                        listener,
                        Looper.getMainLooper(),
                    )
                    subscribedProviders++
                } catch (error: Exception) {
                    Log.w(TAG, "Could not subscribe to Android location provider $provider", error)
                }
            }
            started = subscribedProviders > 0
            if (!started) {
                Log.w(TAG, "No Android location provider could be started")
            }
            started
        }
    }

    @SuppressLint("MissingPermission")
    private fun seedLastKnownLocations() {
        for (provider in preferredProviders) {
            val location = try {
                locationManager.getLastKnownLocation(provider)
            } catch (error: Exception) {
                Log.w(TAG, "Could not read last known location from $provider", error)
                null
            } ?: continue
            latestFixes[provider] = location
            Log.i(
                TAG,
                "Seeded $provider location ageMs=${(System.currentTimeMillis() - location.time).coerceAtLeast(0)}",
            )
        }
    }

    override fun stop() {
        val shouldUnregister = synchronized(stateLock) {
            val wasStarted = started
            started = false
            wasStarted
        }
        if (!shouldUnregister) return
        try {
            locationManager.removeUpdates(listener)
        } catch (_: Exception) {
            // Already unregistered.
        }
    }

    override fun location(): VehicleLocationSample? {
        val fix = latestFix() ?: return null
        return try {
            VehicleLocationSample(
                CarPlayLocationFix(
                    latitudeDegrees = fix.latitude,
                    longitudeDegrees = fix.longitude,
                    altitudeMeters = fix.altitude.takeIf { fix.hasAltitude() },
                    bearingDegrees = fix.bearing.takeIf { fix.hasBearing() }?.toDouble(),
                    speedMetersPerSecond = fix.speed.takeIf { fix.hasSpeed() }?.toDouble(),
                    accuracyMeters = fix.accuracy.takeIf { fix.hasAccuracy() }?.toDouble(),
                    timestampMillis = fix.time,
                ),
                elapsedRealtimeMillis = fix.elapsedRealtimeNanos / 1_000_000,
            )
        } catch (error: IllegalArgumentException) {
            Log.w(TAG, "Invalid Android location", error)
            null
        }
    }

    private fun latestFix(): Location? {
        val now = SystemClock.elapsedRealtime()
        val usable = preferredProviders.mapNotNull(latestFixes::get)
            .filter { now - it.elapsedRealtimeNanos / 1_000_000 in 0..preferredLocationAgeMillis }
        return usable.firstOrNull {
            it.provider == LocationManager.GPS_PROVIDER &&
                now - it.elapsedRealtimeNanos / 1_000_000 <= GPS_FRESH_MILLIS
        } ?: usable.maxByOrNull { it.elapsedRealtimeNanos }
    }

    companion object {
        private const val TAG = "CarPlayLocation"
        /** 参照实现 x8（字节码 769）：requestLocationUpdates 间隔 1000 ms；GNSS 芯片实际出数可能更慢。 */
        internal const val UPDATE_INTERVAL_MILLIS = 1000L
        private const val MIN_DISTANCE_METERS = 0f
        private const val DEFAULT_PREFERRED_LOCATION_AGE_MILLIS = 30_000L
        /** 参照实现 x8（字节码 292）：3000 ms 内的 GPS 定位优先于其它来源。 */
        internal const val GPS_FRESH_MILLIS = 3_000L
    }
}
