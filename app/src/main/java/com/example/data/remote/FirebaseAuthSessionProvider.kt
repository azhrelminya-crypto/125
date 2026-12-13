package com.example.data.remote

import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthenticatedAuthSession
import com.google.firebase.auth.FirebaseAuth

internal interface AuthStateListenable {
    fun addAuthStateListener(listener: (String?) -> Unit): AutoCloseable
}

internal class FirebaseAuthStateListenable(
    private val auth: FirebaseAuth
) : AuthStateListenable {
    override fun addAuthStateListener(listener: (String?) -> Unit): AutoCloseable {
        val firebaseListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            listener(firebaseAuth.currentUser?.uid)
        }
        auth.addAuthStateListener(firebaseListener)
        return AutoCloseable {
            auth.removeAuthStateListener(firebaseListener)
        }
    }
}

internal class AuthSessionTracker(
    authStateListenable: AuthStateListenable? = null
) : AutoCloseable {
    constructor(firebaseAuth: FirebaseAuth) : this(FirebaseAuthStateListenable(firebaseAuth))

    private var currentUid: String? = null
    private var currentEpoch: Long = 0L
    private var nextEpoch: Long = 1L
    private var latestAllocatedEpoch: Long = 0L
    private var disposed: Boolean = false
    private val listenerRegistration: AutoCloseable?

    init {
        listenerRegistration = authStateListenable?.addAuthStateListener { observedUid ->
            onAuthStateChanged(observedUid)
        }
    }

    @Synchronized
    fun onNewSignIn(uid: String): Long {
        require(uid.isNotBlank()) { "AuthSessionTracker requires a non-blank uid." }
        val allocated = nextEpoch++
        currentUid = uid
        currentEpoch = allocated
        latestAllocatedEpoch = allocated
        return allocated
    }

    @Synchronized
    fun ensureActiveEpoch(uid: String): Long {
        require(uid.isNotBlank()) { "AuthSessionTracker requires a non-blank uid." }
        if (currentUid != uid || currentEpoch <= 0L) {
            val allocated = nextEpoch++
            currentUid = uid
            currentEpoch = allocated
            latestAllocatedEpoch = allocated
        }
        return currentEpoch
    }

    @Synchronized
    fun onSignedOut() {
        currentUid = null
        currentEpoch = 0L
        nextEpoch++
    }

    @Synchronized
    fun onSignedOutIfMatches(expectedUid: String, expectedEpoch: Long): Boolean {
        if (expectedEpoch <= 0L || currentUid != expectedUid || currentEpoch != expectedEpoch) {
            return false
        }
        onSignedOut()
        return true
    }

    @Synchronized
    fun onSignedOutIfNeeded() {
        if (currentUid != null || currentEpoch != 0L) {
            onSignedOut()
        }
    }

    @Synchronized
    fun onAuthStateChanged(observedUid: String?) {
        if (disposed) return
        if (observedUid.isNullOrBlank()) {
            onSignedOutIfNeeded()
        } else {
            ensureActiveEpoch(observedUid)
        }
    }

    @Synchronized
    fun isEpochActive(uid: String, epoch: Long): Boolean {
        return epoch > 0L && currentUid == uid && currentEpoch == epoch
    }

    @Synchronized
    fun hasSessionBeenReplacedSince(expectedEpoch: Long): Boolean {
        return latestAllocatedEpoch > expectedEpoch
    }

    @Synchronized
    fun currentUidOrNull(): String? = currentUid

    @Synchronized
    fun dispose() {
        if (disposed) return
        disposed = true
        listenerRegistration?.close()
    }

    override fun close() {
        dispose()
    }
}

class FirebaseAuthSessionProvider internal constructor(
    private val sessionReader: () -> Pair<String, String?>?,
    private val sessionTracker: AuthSessionTracker
) : AuthSessionProvider {
    internal constructor(
        auth: FirebaseAuth,
        sessionTracker: AuthSessionTracker
    ) : this(
        sessionReader = {
            auth.currentUser?.let { user -> user.uid to user.email }
        },
        sessionTracker = sessionTracker
    )

    override fun getCurrentSession(): AuthenticatedAuthSession? {
        val current = sessionReader() ?: run {
            sessionTracker.onSignedOutIfNeeded()
            return null
        }
        val uid = current.first
        if (uid.isBlank()) {
            sessionTracker.onSignedOutIfNeeded()
            return null
        }
        val epoch = sessionTracker.ensureActiveEpoch(uid)
        return AuthenticatedAuthSession(
            uid = uid,
            email = current.second,
            sessionEpoch = epoch
        )
    }
}
