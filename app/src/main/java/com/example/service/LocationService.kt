package com.example.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

sealed interface LocationResult {
    data class Success(
        val latitude: Double,
        val longitude: Double,
        val accuracyMeters: Float
    ) : LocationResult

    data class Error(
        val reason: LocationErrorReason,
        val message: String
    ) : LocationResult
}

enum class LocationErrorReason {
    PERMISSION_DENIED,
    GPS_DISABLED,
    LOCATION_UNAVAILABLE,
    TIMEOUT
}

interface LocationService {
    fun hasLocationPermission(): Boolean
    suspend fun getCurrentLocation(): LocationResult
}

class DefaultLocationService(
    private val context: Context
) : LocationService {

    override fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    override suspend fun getCurrentLocation(): LocationResult {
        if (!hasLocationPermission()) {
            return LocationResult.Error(
                reason = LocationErrorReason.PERMISSION_DENIED,
                message = "صلاحية الموقع الجغرافي (GPS) غير ممنوحة. يرجى منح الإذن للمتابعة."
            )
        }

        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return LocationResult.Error(
                reason = LocationErrorReason.LOCATION_UNAVAILABLE,
                message = "خدمة تحديد الموقع غير متوفرة على هذا الجهاز."
            )

        val isGpsEnabled = try {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        } catch (_: Exception) {
            false
        }
        val isNetworkEnabled = try {
            locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        } catch (_: Exception) {
            false
        }

        if (!isGpsEnabled && !isNetworkEnabled) {
            return LocationResult.Error(
                reason = LocationErrorReason.GPS_DISABLED,
                message = "خدمة الموقع (GPS) معطلة. يرجى تفعيل الموقع من إعدادات الجهاز."
            )
        }

        // Check if there is an accurate and recent last known location (within 60 seconds)
        val bestLastKnown = getBestLastKnownLocation(locationManager)
        if (bestLastKnown != null && (System.currentTimeMillis() - bestLastKnown.time) < 60_000L) {
            val acc = if (bestLastKnown.hasAccuracy()) bestLastKnown.accuracy else 15f
            return LocationResult.Success(
                latitude = bestLastKnown.latitude,
                longitude = bestLastKnown.longitude,
                accuracyMeters = acc
            )
        }

        // Request a fresh single location fix with an 8-second timeout
        val freshLocation = withTimeoutOrNull(8000L) {
            requestFreshLocation(locationManager, isGpsEnabled, isNetworkEnabled)
        }

        if (freshLocation != null) {
            val acc = if (freshLocation.hasAccuracy()) freshLocation.accuracy else 10f
            return LocationResult.Success(
                latitude = freshLocation.latitude,
                longitude = freshLocation.longitude,
                accuracyMeters = acc
            )
        }

        // If fresh request timed out, fall back to best last known if available
        if (bestLastKnown != null) {
            val acc = if (bestLastKnown.hasAccuracy()) bestLastKnown.accuracy else 25f
            return LocationResult.Success(
                latitude = bestLastKnown.latitude,
                longitude = bestLastKnown.longitude,
                accuracyMeters = acc
            )
        }

        return LocationResult.Error(
            reason = LocationErrorReason.TIMEOUT,
            message = "تعذر تحديد الموقع الجغرافي في الوقت المحدد. يرجى التأكد من التواجد في مكان مفتوح والمحاولة مجددًا."
        )
    }

    private fun getBestLastKnownLocation(locationManager: LocationManager): Location? {
        val gpsLoc = try {
            locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
        } catch (_: SecurityException) {
            null
        }
        val netLoc = try {
            locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        } catch (_: SecurityException) {
            null
        }

        return when {
            gpsLoc != null && netLoc != null -> if (gpsLoc.time >= netLoc.time) gpsLoc else netLoc
            gpsLoc != null -> gpsLoc
            netLoc != null -> netLoc
            else -> null
        }
    }

    private suspend fun requestFreshLocation(
        locationManager: LocationManager,
        isGpsEnabled: Boolean,
        isNetworkEnabled: Boolean
    ): Location? = suspendCancellableCoroutine { continuation ->
        val provider = when {
            isGpsEnabled -> LocationManager.GPS_PROVIDER
            isNetworkEnabled -> LocationManager.NETWORK_PROVIDER
            else -> LocationManager.PASSIVE_PROVIDER
        }

        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                try {
                    locationManager.removeUpdates(this)
                } catch (_: Exception) {}
                if (continuation.isActive) {
                    continuation.resume(location)
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(p: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(p: String) {}
            override fun onProviderDisabled(p: String) {}
        }

        continuation.invokeOnCancellation {
            try {
                locationManager.removeUpdates(listener)
            } catch (_: Exception) {}
        }

        try {
            locationManager.requestLocationUpdates(
                provider,
                0L,
                0f,
                listener,
                Looper.getMainLooper()
            )
        } catch (e: Exception) {
            try {
                locationManager.removeUpdates(listener)
            } catch (_: Exception) {}
            if (continuation.isActive) {
                continuation.resume(null)
            }
        }
    }
}
