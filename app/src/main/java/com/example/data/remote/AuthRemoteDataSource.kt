package com.example.data.remote

import com.example.domain.model.AuthFailureReason
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.repository.AuthRemoteGateway
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.security.EmployeeIdAuthMapper
import com.example.security.RemoteUserSnapshotData
import com.example.security.UserProfileValidationResult
import com.example.security.UserProfileValidator
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

internal data class AuthBackendUser(
    val uid: String,
    val email: String?
)

internal interface AuthBackendClient {
    val currentUser: AuthBackendUser?
    suspend fun signInWithEmailAndPassword(email: String, password: String): AuthBackendUser?
    fun signOut()
}

internal interface UserProfileServerSource {
    suspend fun fetchUserProfileFromServer(employeeId: String): RemoteUserSnapshotData
}

private class FirebaseAuthBackendClient(
    private val auth: FirebaseAuth
) : AuthBackendClient {
    override val currentUser: AuthBackendUser?
        get() = auth.currentUser?.let { user ->
            AuthBackendUser(uid = user.uid, email = user.email)
        }

    override suspend fun signInWithEmailAndPassword(email: String, password: String): AuthBackendUser? {
        val result = auth.signInWithEmailAndPassword(email, password).await()
        return result.user?.let { user ->
            AuthBackendUser(uid = user.uid, email = user.email)
        }
    }

    override fun signOut() {
        auth.signOut()
    }
}

private class FirestoreServerProfileSource(
    private val db: FirebaseFirestore
) : UserProfileServerSource {
    override suspend fun fetchUserProfileFromServer(employeeId: String): RemoteUserSnapshotData {
        val snapshot = db.collection("users")
            .document(employeeId)
            .get(Source.SERVER)
            .await()

        return RemoteUserSnapshotData(
            exists = snapshot.exists(),
            uid = snapshot.getString("uid"),
            employeeId = snapshot.getString("employeeId"),
            fullName = snapshot.get("fullName"),
            roleRaw = snapshot.getString("role"),
            administrationId = snapshot.getString("administrationId"),
            specialization = snapshot.get("specialization"),
            phone = snapshot.get("phone"),
            internalEmail = snapshot.getString("internalEmail"),
            isActive = snapshot.getBoolean("isActive"),
            isApproved = snapshot.getBoolean("isApproved"),
            rawCreatedAt = snapshot.get("createdAt"),
            rawUpdatedAt = snapshot.get("updatedAt")
        )
    }
}

class AuthRemoteDataSource internal constructor(
    private val authClient: AuthBackendClient,
    private val profileSource: UserProfileServerSource,
    private val sessionTracker: AuthSessionTracker
) : AuthRemoteGateway {

    internal constructor(
        auth: FirebaseAuth,
        db: FirebaseFirestore,
        sessionTracker: AuthSessionTracker
    ) : this(
        authClient = FirebaseAuthBackendClient(auth),
        profileSource = FirestoreServerProfileSource(db),
        sessionTracker = sessionTracker
    )

    // Short-lived mutex protecting local auth state / epoch transitions and conditional sign-out.
    // Never held across network awaits so signOut() and newer logins are never blocked.
    private val stateMutex = Mutex()
    private var latestLoginTicket: Long = 0L
    private var signOutCounter: Long = 0L

    override fun getCurrentSession(): AuthenticatedAuthSession? {
        val currentUser = authClient.currentUser ?: run {
            sessionTracker.onSignedOutIfNeeded()
            return null
        }
        if (currentUser.uid.isBlank()) {
            sessionTracker.onSignedOutIfNeeded()
            return null
        }
        val epoch = sessionTracker.ensureActiveEpoch(currentUser.uid)
        return AuthenticatedAuthSession(
            uid = currentUser.uid,
            email = currentUser.email,
            sessionEpoch = epoch
        )
    }

    override suspend fun signInAndVerify(rawEmployeeId: String, password: String): AuthOutcome {
        val normalizedId = EmployeeIdAuthMapper.normalize(rawEmployeeId)
        if (!EmployeeIdAuthMapper.isValidNormalizedId(normalizedId)) {
            return AuthOutcome.Failure(
                reason = AuthFailureReason.INVALID_INPUT,
                message = "صيغة رقم السجل الوظيفي غير صالحة. استخدم حروفًا إنجليزية وأرقامًا فقط (3 إلى 40 حرفًا)."
            )
        }
        if (password.isBlank()) {
            return AuthOutcome.Failure(
                reason = AuthFailureReason.INVALID_INPUT,
                message = "يرجى إدخال كلمة المرور."
            )
        }

        val derivedEmail = EmployeeIdAuthMapper.deriveInternalEmail(normalizedId)
        val (myLoginTicket, startSignOutCount) = stateMutex.withLock {
            val ticket = ++latestLoginTicket
            ticket to signOutCounter
        }

        val authUser = try {
            authClient.signInWithEmailAndPassword(derivedEmail, password)
        } catch (e: CancellationException) {
            throw e
        } catch (_: FirebaseAuthInvalidUserException) {
            return AuthOutcome.Failure(
                reason = AuthFailureReason.INVALID_CREDENTIALS,
                message = "رقم السجل الوظيفي غير مسجل أو تم تعطيله."
            )
        } catch (_: FirebaseAuthInvalidCredentialsException) {
            return AuthOutcome.Failure(
                reason = AuthFailureReason.INVALID_CREDENTIALS,
                message = "رقم السجل الوظيفي أو كلمة المرور غير صحيحة."
            )
        } catch (_: FirebaseNetworkException) {
            return AuthOutcome.Failure(
                reason = AuthFailureReason.NETWORK_UNAVAILABLE,
                message = "يتعذر تسجيل الدخول دون اتصال بالإنترنت. يرجى التحقق من الشبكة."
            )
        } catch (_: Exception) {
            return AuthOutcome.Failure(
                reason = AuthFailureReason.UNKNOWN_ERROR,
                message = "حدث خطأ غير متوقع أثناء إتمام المصادقة. يرجى المحاولة لاحقًا."
            )
        }

        var failureOutcome: AuthOutcome.Failure? = null
        var sessionEpoch = 0L

        stateMutex.withLock {
            if (authUser == null || authUser.uid.isBlank()) {
                failureOutcome = AuthOutcome.Failure(
                    reason = AuthFailureReason.UNKNOWN_ERROR,
                    message = "تعذر الحصول على بيانات الجلسة بعد المصادقة."
                )
                return@withLock
            }

            if (signOutCounter != startSignOutCount) {
                if (authClient.currentUser?.uid == authUser.uid) {
                    authClient.signOut()
                    sessionTracker.onSignedOutIfNeeded()
                }
                failureOutcome = AuthOutcome.Failure(
                    reason = AuthFailureReason.UID_MISMATCH,
                    message = "تم تسجيل الخروج أثناء إتمام المصادقة."
                )
                return@withLock
            }

            if (latestLoginTicket != myLoginTicket) {
                if (authClient.currentUser?.uid == authUser.uid &&
                    sessionTracker.currentUidOrNull() != authUser.uid
                ) {
                    authClient.signOut()
                    sessionTracker.onSignedOutIfNeeded()
                }
                failureOutcome = AuthOutcome.Failure(
                    reason = AuthFailureReason.UID_MISMATCH,
                    message = "بدأت عملية تسجيل دخول أحدث؛ تم إلغاء المحاولة السابقة."
                )
                return@withLock
            }

            val liveUser = authClient.currentUser
            if (liveUser == null || liveUser.uid != authUser.uid) {
                failureOutcome = AuthOutcome.Failure(
                    reason = AuthFailureReason.UID_MISMATCH,
                    message = "تغيرت جلسة المصادقة أثناء إتمام تسجيل الدخول."
                )
                return@withLock
            }

            if (liveUser.email != derivedEmail || authUser.email != derivedEmail) {
                authClient.signOut()
                sessionTracker.onSignedOutIfNeeded()
                failureOutcome = AuthOutcome.Failure(
                    reason = AuthFailureReason.EMAIL_MISMATCH,
                    message = "البريد المؤسسي المرتبط بالحساب غير مطابق للصيغة المعيارية."
                )
                return@withLock
            }

            sessionEpoch = sessionTracker.onNewSignIn(authUser.uid)
        }

        failureOutcome?.let { return it }

        return verifyUserProfileDocument(
            authUid = authUser!!.uid,
            normalizedEmployeeId = normalizedId,
            derivedEmail = derivedEmail,
            expectedSessionEpoch = sessionEpoch,
            signOutOnTransientError = true,
            expectedLoginTicket = myLoginTicket
        )
    }

    override suspend fun verifyCurrentSession(): AuthOutcome? {
        var authUid = ""
        var normalizedId = ""
        var derivedEmail = ""
        var expectedSessionEpoch = 0L
        var preFailure: AuthOutcome.Failure? = null
        var hasSession = true

        stateMutex.withLock {
            val currentUser = authClient.currentUser
            if (currentUser == null) {
                sessionTracker.onSignedOutIfNeeded()
                hasSession = false
                return@withLock
            }

            if (currentUser.uid.isBlank()) {
                authClient.signOut()
                sessionTracker.onSignedOutIfNeeded()
                preFailure = AuthOutcome.Failure(
                    reason = AuthFailureReason.UID_MISMATCH,
                    message = "جلسة غير صالحة: معرف المستخدم مفقود."
                )
                return@withLock
            }

            val epoch = sessionTracker.ensureActiveEpoch(currentUser.uid)
            val extractedId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(currentUser.email)
            if (extractedId == null) {
                signOutIfSessionMatchesLocked(currentUser.uid, currentUser.email, epoch)
                preFailure = AuthOutcome.Failure(
                    reason = AuthFailureReason.EMAIL_MISMATCH,
                    message = "جلسة غير صالحة: البريد المرتبط بالحساب لا يتبع النطاق المؤسسي."
                )
                return@withLock
            }

            val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(extractedId)
            if (currentUser.email != expectedEmail) {
                signOutIfSessionMatchesLocked(currentUser.uid, currentUser.email, epoch)
                preFailure = AuthOutcome.Failure(
                    reason = AuthFailureReason.EMAIL_MISMATCH,
                    message = "جلسة غير صالحة: البريد المؤسسي للحساب لا يطابق الصيغة المعيارية حرفيًا."
                )
                return@withLock
            }

            authUid = currentUser.uid
            normalizedId = extractedId
            derivedEmail = expectedEmail
            expectedSessionEpoch = epoch
        }

        if (!hasSession) return null
        preFailure?.let { return it }

        return verifyUserProfileDocument(
            authUid = authUid,
            normalizedEmployeeId = normalizedId,
            derivedEmail = derivedEmail,
            expectedSessionEpoch = expectedSessionEpoch,
            signOutOnTransientError = false,
            expectedLoginTicket = null
        )
    }

    private suspend fun verifyUserProfileDocument(
        authUid: String,
        normalizedEmployeeId: String,
        derivedEmail: String,
        expectedSessionEpoch: Long,
        signOutOnTransientError: Boolean,
        expectedLoginTicket: Long?
    ): AuthOutcome {
        val docPath = "users/$normalizedEmployeeId"
        return try {
            val data = profileSource.fetchUserProfileFromServer(normalizedEmployeeId)
            currentCoroutineContext().ensureActive()

            val validation = UserProfileValidator.validate(
                data = data,
                expectedAuthUid = authUid,
                expectedEmployeeId = normalizedEmployeeId,
                expectedInternalEmail = derivedEmail
            )

            withContext(NonCancellable) {
                stateMutex.withLock {
                    if (!isSessionStillOwnedLocked(authUid, derivedEmail, expectedSessionEpoch, expectedLoginTicket)) {
                        return@withLock AuthOutcome.Failure(
                            reason = AuthFailureReason.UID_MISMATCH,
                            message = "تغيرت جلسة المصادقة أثناء التحقق السحابي؛ يرجى إعادة التحقق."
                        )
                    }

                    when (validation) {
                        is UserProfileValidationResult.Invalid -> {
                            signOutIfSessionMatchesLocked(authUid, derivedEmail, expectedSessionEpoch)
                            AuthOutcome.Failure(
                                reason = validation.reason,
                                message = validation.message
                            )
                        }
                        is UserProfileValidationResult.Valid -> {
                            val verifiedUser = validation.user
                            val proof = AuthVerificationState.ServerVerified(
                                uid = verifiedUser.uid,
                                employeeId = verifiedUser.employeeId,
                                internalEmail = verifiedUser.internalEmail,
                                sessionEpoch = expectedSessionEpoch
                            )
                            AuthOutcome.Success(
                                user = verifiedUser,
                                verificationState = proof
                            )
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseFirestoreException) {
            currentCoroutineContext().ensureActive()
            handleFirestoreError(e, OperationType.GET, docPath)
            withContext(NonCancellable) {
                stateMutex.withLock {
                    if (!isSessionStillOwnedLocked(authUid, derivedEmail, expectedSessionEpoch, expectedLoginTicket)) {
                        return@withLock AuthOutcome.Failure(
                            reason = AuthFailureReason.UID_MISMATCH,
                            message = "تغيرت جلسة المصادقة أثناء التحقق السحابي؛ تم تجاهل النتيجة السابقة."
                        )
                    }

                    when (e.code) {
                        FirebaseFirestoreException.Code.UNAVAILABLE -> {
                            if (signOutOnTransientError) {
                                signOutIfSessionMatchesLocked(authUid, derivedEmail, expectedSessionEpoch)
                            }
                            AuthOutcome.Failure(
                                reason = AuthFailureReason.NETWORK_UNAVAILABLE,
                                message = "تعذر التحقق من الملف الوظيفي لعدم توفر الاتصال بالخادم."
                            )
                        }
                        FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> {
                            if (signOutOnTransientError) {
                                signOutIfSessionMatchesLocked(authUid, derivedEmail, expectedSessionEpoch)
                            }
                            AuthOutcome.Failure(
                                reason = AuthFailureReason.NETWORK_UNAVAILABLE,
                                message = "انتهت مهلة الاتصال بالخادم أثناء التحقق من الملف الوظيفي."
                            )
                        }
                        FirebaseFirestoreException.Code.PERMISSION_DENIED -> {
                            signOutIfSessionMatchesLocked(authUid, derivedEmail, expectedSessionEpoch)
                            AuthOutcome.Failure(
                                reason = AuthFailureReason.PERMISSION_DENIED,
                                message = "تم رفض الوصول: بيانات الحساب غير متطابقة أو غير مصرح لها."
                            )
                        }
                        FirebaseFirestoreException.Code.UNAUTHENTICATED -> {
                            signOutIfSessionMatchesLocked(authUid, derivedEmail, expectedSessionEpoch)
                            AuthOutcome.Failure(
                                reason = AuthFailureReason.UID_MISMATCH,
                                message = "انتهت صلاحية الجلسة على الخادم؛ يرجى إعادة تسجيل الدخول."
                            )
                        }
                        FirebaseFirestoreException.Code.ABORTED,
                        FirebaseFirestoreException.Code.CANCELLED -> {
                            if (signOutOnTransientError) {
                                signOutIfSessionMatchesLocked(authUid, derivedEmail, expectedSessionEpoch)
                            }
                            AuthOutcome.Failure(
                                reason = AuthFailureReason.OPERATION_ABORTED,
                                message = "تم إيقاف عملية التحقق مؤقتًا قبل اكتمالها؛ يرجى المحاولة مرة أخرى."
                            )
                        }
                        else -> {
                            if (signOutOnTransientError) {
                                signOutIfSessionMatchesLocked(authUid, derivedEmail, expectedSessionEpoch)
                            }
                            AuthOutcome.Failure(
                                reason = AuthFailureReason.UNKNOWN_ERROR,
                                message = "تعذر التحقق من الملف الوظيفي في الوقت الحالي. يرجى المحاولة لاحقًا."
                            )
                        }
                    }
                }
            }
        } catch (e: FirebaseNetworkException) {
            currentCoroutineContext().ensureActive()
            handleFirestoreError(e, OperationType.GET, docPath)
            withContext(NonCancellable) {
                stateMutex.withLock {
                    if (!isSessionStillOwnedLocked(authUid, derivedEmail, expectedSessionEpoch, expectedLoginTicket)) {
                        return@withLock AuthOutcome.Failure(
                            reason = AuthFailureReason.UID_MISMATCH,
                            message = "تغيرت جلسة المصادقة أثناء التحقق السحابي."
                        )
                    }
                    if (signOutOnTransientError) {
                        signOutIfSessionMatchesLocked(authUid, derivedEmail, expectedSessionEpoch)
                    }
                    AuthOutcome.Failure(
                        reason = AuthFailureReason.NETWORK_UNAVAILABLE,
                        message = "تعذر التحقق من الملف الوظيفي لعدم توفر الاتصال بالخادم."
                    )
                }
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            handleFirestoreError(e, OperationType.GET, docPath)
            withContext(NonCancellable) {
                stateMutex.withLock {
                    if (!isSessionStillOwnedLocked(authUid, derivedEmail, expectedSessionEpoch, expectedLoginTicket)) {
                        return@withLock AuthOutcome.Failure(
                            reason = AuthFailureReason.UID_MISMATCH,
                            message = "تغيرت جلسة المصادقة أثناء التحقق السحابي."
                        )
                    }
                    if (signOutOnTransientError) {
                        signOutIfSessionMatchesLocked(authUid, derivedEmail, expectedSessionEpoch)
                    }
                    AuthOutcome.Failure(
                        reason = AuthFailureReason.UNKNOWN_ERROR,
                        message = "حدث خطأ أثناء التحقق من الملف الوظيفي."
                    )
                }
            }
        }
    }

    override suspend fun safeSignOut() {
        withContext(NonCancellable) {
            stateMutex.withLock {
                signOutCounter++
                authClient.signOut()
                sessionTracker.onSignedOut()
            }
        }
    }

    override suspend fun safeSignOutIfMatches(
        expectedUid: String,
        expectedEmail: String?,
        expectedSessionEpoch: Long
    ): Boolean {
        return withContext(NonCancellable) {
            stateMutex.withLock {
                signOutIfSessionMatchesLocked(expectedUid, expectedEmail, expectedSessionEpoch)
            }
        }
    }

    override fun isSessionOwnedOrEndedWithoutReplacement(
        expectedUid: String,
        expectedSessionEpoch: Long
    ): Boolean {
        val liveUser = authClient.currentUser
        if (liveUser != null) {
            return liveUser.uid == expectedUid &&
                sessionTracker.isEpochActive(expectedUid, expectedSessionEpoch)
        }
        return !sessionTracker.hasSessionBeenReplacedSince(expectedSessionEpoch)
    }

    private fun isSessionStillOwnedLocked(
        expectedUid: String,
        expectedEmail: String,
        expectedSessionEpoch: Long,
        expectedLoginTicket: Long?
    ): Boolean {
        val liveUser = authClient.currentUser ?: return false
        if (liveUser.uid != expectedUid || liveUser.email != expectedEmail) {
            return false
        }
        if (!sessionTracker.isEpochActive(expectedUid, expectedSessionEpoch)) {
            return false
        }
        if (expectedLoginTicket != null && latestLoginTicket != expectedLoginTicket) {
            return false
        }
        return true
    }

    private fun signOutIfSessionMatchesLocked(
        expectedUid: String,
        expectedEmail: String?,
        expectedSessionEpoch: Long
    ): Boolean {
        val liveUser = authClient.currentUser ?: return false
        if (liveUser.uid != expectedUid ||
            liveUser.email != expectedEmail ||
            !sessionTracker.isEpochActive(expectedUid, expectedSessionEpoch)
        ) {
            return false
        }
        signOutCounter++
        authClient.signOut()
        sessionTracker.onSignedOutIfMatches(expectedUid, expectedSessionEpoch)
        return true
    }
}
