package com.example.data.repository

import com.example.data.local.AuthPreferences
import com.example.domain.model.AuthFailureReason
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.repository.AuthRemoteGateway
import com.example.domain.repository.AuthRepository
import com.example.domain.repository.UserRepository
import com.example.security.EmployeeIdAuthMapper
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AuthRepositoryImpl(
    private val remoteDataSource: AuthRemoteGateway,
    private val userRepository: UserRepository,
    private val authPreferences: AuthPreferences
) : AuthRepository {

    // Short-lived mutex protecting local Room/SharedPreferences mutations and sign-out ordering.
    // Never held across remote network operations.
    private val repoMutex = Mutex()
    private var signOutGeneration: Long = 0L

    override suspend fun login(
        employeeId: String,
        password: String,
        rememberEmployeeId: Boolean,
        keepSignedIn: Boolean
    ): AuthOutcome {
        val normalizedId = EmployeeIdAuthMapper.normalize(employeeId)
        val startSignOutGen = repoMutex.withLock { signOutGeneration }

        val outcome = remoteDataSource.signInAndVerify(normalizedId, password)
        if (outcome !is AuthOutcome.Success || !outcome.isServerVerifiedInSession) {
            return outcome
        }

        val proof = outcome.verificationState as? AuthVerificationState.ServerVerified
            ?: return AuthOutcome.Failure(
                reason = AuthFailureReason.UNKNOWN_ERROR,
                message = "تعذر التحقق من إثبات الجلسة السحابي."
            )

        return repoMutex.withLock {
            if (signOutGeneration != startSignOutGen) {
                return@withLock AuthOutcome.Failure(
                    reason = AuthFailureReason.UID_MISMATCH,
                    message = "تم تسجيل الخروج أثناء عملية تسجيل الدخول."
                )
            }

            val liveSession = remoteDataSource.getCurrentSession()
            if (liveSession == null ||
                liveSession.uid != proof.uid ||
                liveSession.email != proof.internalEmail ||
                liveSession.sessionEpoch != proof.sessionEpoch
            ) {
                return@withLock AuthOutcome.Failure(
                    reason = AuthFailureReason.UID_MISMATCH,
                    message = "تغيرت جلسة المصادقة أثناء إتمام تسجيل الدخول؛ يرجى المحاولة مجددًا."
                )
            }

            userRepository.saveVerifiedUser(
                ServerVerifiedUser.fromServerVerification(outcome.user, proof)
            )
            authPreferences.saveLoginPreferences(
                employeeId = normalizedId,
                rememberEmployeeId = rememberEmployeeId,
                keepSignedIn = keepSignedIn
            )
            outcome
        }
    }

    override suspend fun restorePersistentSession(): AuthOutcome? {
        val shouldClearSession = repoMutex.withLock {
            if (!authPreferences.isKeepSignedInEnabled()) {
                val session = remoteDataSource.getCurrentSession()
                if (session != null) {
                    remoteDataSource.safeSignOutIfMatches(
                        expectedUid = session.uid,
                        expectedEmail = session.email,
                        expectedSessionEpoch = session.sessionEpoch
                    )
                }
                true
            } else {
                false
            }
        }
        if (shouldClearSession) {
            return null
        }
        return verifyActiveSession()
    }

    override suspend fun verifyActiveSession(): AuthOutcome? {
        val (preSession, startSignOutGen) = repoMutex.withLock {
            remoteDataSource.getCurrentSession() to signOutGeneration
        }
        if (preSession == null) return null

        val preEmployeeId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(preSession.email)
        val outcome = remoteDataSource.verifyCurrentSession() ?: return null

        return repoMutex.withLock {
            val liveSession = remoteDataSource.getCurrentSession()
            val sessionStillMatchesPre = signOutGeneration == startSignOutGen &&
                liveSession != null &&
                liveSession.uid == preSession.uid &&
                liveSession.email == preSession.email &&
                liveSession.sessionEpoch == preSession.sessionEpoch

            when (outcome) {
                is AuthOutcome.Success -> {
                    val proof = outcome.verificationState as? AuthVerificationState.ServerVerified
                    if (!sessionStillMatchesPre ||
                        proof == null ||
                        !outcome.isServerVerifiedInSession ||
                        proof.uid != preSession.uid ||
                        proof.internalEmail != preSession.email ||
                        proof.sessionEpoch != preSession.sessionEpoch
                    ) {
                        return@withLock AuthOutcome.Failure(
                            reason = AuthFailureReason.UID_MISMATCH,
                            message = "تعارض هوية الجلسة أثناء إعادة التحقق السحابي؛ يرجى إعادة التحقق."
                        )
                    }
                    userRepository.saveVerifiedUser(
                        ServerVerifiedUser.fromServerVerification(outcome.user, proof)
                    )
                    outcome
                }

                is AuthOutcome.Failure -> {
                    when (outcome.reason) {
                        AuthFailureReason.NETWORK_UNAVAILABLE -> {
                            // Never grant OfflineCached using a stale preSession if the live session changed or ended.
                            if (!sessionStillMatchesPre) {
                                return@withLock AuthOutcome.Failure(
                                    reason = AuthFailureReason.UID_MISMATCH,
                                    message = "تغيرت جلسة المصادقة أثناء محاولة التحقق؛ تعذر الاعتماد على الجلسة المحلية."
                                )
                            }

                            val liveEmployeeId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(liveSession.email)
                            if (liveEmployeeId != null) {
                                val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(liveEmployeeId)
                                val cachedUser = userRepository.getUser(liveEmployeeId)
                                if (cachedUser != null &&
                                    cachedUser.uid == liveSession.uid &&
                                    cachedUser.employeeId == liveEmployeeId &&
                                    cachedUser.internalEmail == expectedEmail &&
                                    liveSession.email == expectedEmail &&
                                    cachedUser.isActive &&
                                    cachedUser.isApproved &&
                                    EmployeeIdAuthMapper.isValidAdministrationBinding(
                                        cachedUser.role,
                                        cachedUser.administrationId
                                    )
                                ) {
                                    return@withLock AuthOutcome.Success(
                                        user = cachedUser,
                                        verificationState = AuthVerificationState.OfflineCached
                                    )
                                }
                            }
                            outcome
                        }

                        AuthFailureReason.OPERATION_ABORTED,
                        AuthFailureReason.UNKNOWN_ERROR,
                        AuthFailureReason.INVALID_INPUT -> {
                            // Do NOT treat aborted/unknown transient operations as offline success or account rejection,
                            // and do NOT clear keepSignedIn.
                            if (!sessionStillMatchesPre && liveSession != null) {
                                AuthOutcome.Failure(
                                    reason = AuthFailureReason.UID_MISMATCH,
                                    message = "تغيرت جلسة المصادقة أثناء التحقق السحابي."
                                )
                            } else {
                                outcome
                            }
                        }

                        else -> {
                            // Explicit account, identity, or permission rejection:
                            // Only clear keepSignedIn / update local flags if this session still owns the outcome
                            // (never mutate preferences or flags of a newer session).
                            val stillOwned = signOutGeneration == startSignOutGen &&
                                remoteDataSource.isSessionOwnedOrEndedWithoutReplacement(
                                    expectedUid = preSession.uid,
                                    expectedSessionEpoch = preSession.sessionEpoch
                                )
                            if (!stillOwned) {
                                return@withLock AuthOutcome.Failure(
                                    reason = AuthFailureReason.UID_MISMATCH,
                                    message = "تغيرت جلسة المصادقة؛ تم تجاهل نتيجة التحقق القديمة."
                                )
                            }

                            authPreferences.clearKeepSignedIn()
                            if (preEmployeeId != null) {
                                when (outcome.reason) {
                                    AuthFailureReason.ACCOUNT_INACTIVE -> {
                                        userRepository.updateLocalVerificationFlags(
                                            employeeId = preEmployeeId,
                                            isActive = false
                                        )
                                    }
                                    AuthFailureReason.ACCOUNT_NOT_APPROVED -> {
                                        userRepository.updateLocalVerificationFlags(
                                            employeeId = preEmployeeId,
                                            isApproved = false
                                        )
                                    }
                                    else -> Unit
                                }
                            }
                            outcome
                        }
                    }
                }
            }
        }
    }

    override suspend fun signOut() {
        withContext(NonCancellable) {
            repoMutex.withLock {
                signOutGeneration++
                authPreferences.clearKeepSignedIn()
                remoteDataSource.safeSignOut()
            }
        }
    }

    override fun getRememberedEmployeeId(): String = authPreferences.getRememberedEmployeeId()
    override fun isRememberEmployeeIdEnabled(): Boolean = authPreferences.isRememberEmployeeIdEnabled()
    override fun isKeepSignedInEnabled(): Boolean = authPreferences.isKeepSignedInEnabled()
}
