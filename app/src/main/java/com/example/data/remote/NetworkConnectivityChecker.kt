package com.example.data.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

fun interface NetworkConnectivityChecker {
    fun isNetworkAvailable(): Boolean

    companion object {
        val AlwaysAvailable: NetworkConnectivityChecker = NetworkConnectivityChecker { true }
    }
}

class AndroidNetworkConnectivityChecker(
    context: Context
) : NetworkConnectivityChecker {
    private val connectivityManager: ConnectivityManager? =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    override fun isNetworkAvailable(): Boolean {
        val cm = connectivityManager ?: return true
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}

internal fun Throwable.hasNetworkFailureInCauseChain(): Boolean {
    return generateSequence(this) { it.cause }.any { cause ->
        cause is FirebaseNetworkException ||
            cause is UnknownHostException ||
            cause is SocketTimeoutException ||
            cause is ConnectException ||
            (cause is FirebaseFirestoreException &&
                (cause.code == FirebaseFirestoreException.Code.UNAVAILABLE ||
                    cause.code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED)) ||
            cause is IOException
    }
}

internal suspend fun <T> retryOnceOnTransientUnavailable(
    delayMillis: Long = 450L,
    block: suspend () -> T
): T {
    return try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: FirebaseFirestoreException) {
        if (e.code == FirebaseFirestoreException.Code.UNAVAILABLE) {
            delay(delayMillis)
            block()
        } else {
            throw e
        }
    }
}
