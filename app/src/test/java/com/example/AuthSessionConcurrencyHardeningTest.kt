package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.AuthPreferences
import com.example.data.remote.AuthBackendClient
import com.example.data.remote.AuthBackendUser
import com.example.data.remote.AuthRemoteDataSource
import com.example.data.remote.AuthSessionTracker
import com.example.data.remote.AuthStateListenable
import com.example.data.remote.FirebaseAuthSessionProvider
import com.example.data.remote.UserProfileServerSource
import com.example.data.remote.VisitFirestoreMapper
import com.example.data.remote.VisitMappingResult
import com.example.data.remote.VisitWriteAuthorizationResult
import com.example.data.repository.AuthRepositoryImpl
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.AuthFailureReason
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.SaveVisitResult
import com.example.security.RemoteUserSnapshotData
import com.example.security.VisitValidationError
import com.example.security.VisitValidator
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuthSessionConcurrencyHardeningTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var authPrefs: AuthPreferences
    private lateinit var userRepo: UserRepositoryImpl
    private lateinit var fakeListenable: FakeAuthStateListenable
    private lateinit var sessionTracker: AuthSessionTracker
    private lateinit var authBackend: ControllableAuthBackendClient
    private lateinit var profileSource: ControllableProfileServerSource
    private lateinit var remoteDataSource: AuthRemoteDataSource
    private lateinit var sessionProvider: FirebaseAuthSessionProvider
    private lateinit var authRepo: AuthRepositoryImpl
    private lateinit var supervisionRepo: SupervisionRepositoryImpl

    private val now = 1_780_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("supervisor_auth_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        authPrefs = AuthPreferences(context)
        userRepo = UserRepositoryImpl(db.userDao())
        fakeListenable = FakeAuthStateListenable()
        sessionTracker = AuthSessionTracker(fakeListenable)
        authBackend = ControllableAuthBackendClient(fakeListenable)
        profileSource = ControllableProfileServerSource()
        remoteDataSource = AuthRemoteDataSource(
            authClient = authBackend,
            profileSource = profileSource,
            sessionTracker = sessionTracker
        )
        sessionProvider = FirebaseAuthSessionProvider(
            sessionReader = {
                authBackend.currentUser?.let { it.uid to it.email }
            },
            sessionTracker = sessionTracker
        )
        authRepo = AuthRepositoryImpl(
            remoteDataSource = remoteDataSource,
            userRepository = userRepo,
            authPreferences = authPrefs
        )
        supervisionRepo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = sessionProvider
        )
    }

    @After
    fun tearDown() {
        sessionTracker.dispose()
        db.close()
    }

    private fun userSnapshot(
        uid: String = "uid_sup_a",
        employeeId: String = "supa001",
        administrationId: String = "admin_a",
        role: String = "SUPERVISOR",
        isActive: Boolean = true,
        isApproved: Boolean = true,
        internalEmail: String = "emp.$employeeId@system.internal"
    ) = RemoteUserSnapshotData(
        exists = true,
        uid = uid,
        employeeId = employeeId,
        fullName = "موجه $employeeId",
        roleRaw = role,
        administrationId = administrationId,
        specialization = "رياضيات",
        phone = "01000000001",
        internalEmail = internalEmail,
        isActive = isActive,
        isApproved = isApproved,
        rawCreatedAt = Timestamp(Date(now - 86_400_000L)),
        rawUpdatedAt = null
    )

    private fun makeVisit(
        visitId: String = "visit_conc_001",
        uid: String = "uid_sup_a",
        employeeId: String = "supa001",
        administrationId: String = "admin_a",
        createdAt: Long = now - 5_000L
    ) = Visit.createNew(
        visitId = visitId,
        uid = uid,
        employeeId = employeeId,
        supervisorName = "موجه $employeeId",
        administrationId = administrationId,
        schoolId = "school_a1",
        schoolName = "مدرسة النيل الابتدائية",
        planId = "plan_a1",
        assignmentId = "assign_a1",
        visitDate = createdAt - 500L,
        latitude = 30.0444,
        longitude = 31.2357,
        gpsAccuracyMeters = 5.0f,
        googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.0444, 31.2357),
        notes = "ملاحظات التزامن",
        isExempted = false,
        createdAt = createdAt,
        syncStatus = VisitSyncStatus.PENDING
    )

    @Test
    fun `1 signOut while Source SERVER read is suspended completes immediately and blocks stale ServerVerified`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        val serverGate = profileSource.prepareFetchGate("supa001")

        coroutineScope {
            val loginDeferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            // Wait until Source.SERVER read is suspended
            profileSource.awaitFetchStarted("supa001")

            // Sign out MUST NOT block on the suspended Source.SERVER read
            withTimeout(1_000L) {
                authRepo.signOut()
            }
            assertNull(remoteDataSource.getCurrentSession())
            assertFalse(authRepo.isKeepSignedInEnabled())

            // Now let the stale Source.SERVER read return a valid profile for A
            serverGate.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001"))

            val loginOutcome = loginDeferred.await()
            assertTrue(loginOutcome is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (loginOutcome as AuthOutcome.Failure).reason)
            assertNull(remoteDataSource.getCurrentSession())
            assertNull(userRepo.getUser("supa001"))
            assertFalse(authRepo.isKeepSignedInEnabled())
        }
    }

    @Test
    fun `2 account switch while Source SERVER read is suspended rejects old verification without signing out new account`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        // Login A first
        val loginA = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true)
        assertTrue(loginA is AuthOutcome.Success)

        // Suspend A's verifyActiveSession on Source.SERVER
        val verifyAGate = profileSource.prepareFetchGate("supa001")

        coroutineScope {
            val verifyADeferred = async { authRepo.verifyActiveSession() }
            profileSource.awaitFetchStarted("supa001")

            // Switch to Account B while A's read is suspended
            authRepo.signOut()
            val loginB = authRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            assertTrue(loginB is AuthOutcome.Success)
            assertTrue((loginB as AuthOutcome.Success).isServerVerifiedInSession)

            // Resume A's read
            verifyAGate.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a"))
            val verifyAResult = verifyADeferred.await()

            assertTrue(verifyAResult is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (verifyAResult as AuthOutcome.Failure).reason)

            // B must remain signed in, keepSignedIn=true, and B's Room user intact
            val liveSession = sessionProvider.getCurrentSession()
            assertNotNull(liveSession)
            assertEquals("uid_sup_b", liveSession!!.uid)
            assertTrue(authRepo.isKeepSignedInEnabled())
            assertEquals("supb002", authRepo.getRememberedEmployeeId())
            assertNotNull(userRepo.getUser("supb002"))
        }
    }

    @Test
    fun `3 verification of account A completing after account B session started cannot emit ServerVerified or overwrite B`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        // Start login A and suspend its Source.SERVER read
        val serverAGate = profileSource.prepareFetchGate("supa001")

        coroutineScope {
            val loginADeferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            profileSource.awaitFetchStarted("supa001")

            // Start & complete login B (even while A is still pending!)
            val loginB = authRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            assertTrue(loginB is AuthOutcome.Success)
            val bEpoch = ((loginB as AuthOutcome.Success).verificationState as AuthVerificationState.ServerVerified).sessionEpoch

            // Complete A's Source.SERVER read now that B's session has started
            serverAGate.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a"))
            val loginAResult = loginADeferred.await()

            assertTrue(loginAResult is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (loginAResult as AuthOutcome.Failure).reason)

            // B remains the active session with the exact same epoch and preferences
            val currentSession = sessionProvider.getCurrentSession()!!
            assertEquals("uid_sup_b", currentSession.uid)
            assertEquals(bEpoch, currentSession.sessionEpoch)
            assertEquals("supb002", authRepo.getRememberedEmployeeId())
            assertTrue(authRepo.isKeepSignedInEnabled())
            assertNull(userRepo.getUser("supa001"))
            assertNotNull(userRepo.getUser("supb002"))
        }
    }

    @Test
    fun `4 verification failure of account A after account B started does not sign out B or clear B keepSignedIn`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        // Case A: Account A verifyActiveSession suspended, B signs in, A fails with ACCOUNT_INACTIVE
        assertTrue(authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) is AuthOutcome.Success)

        val inactiveGate = profileSource.prepareFetchGate("supa001")

        coroutineScope {
            val verifyA = async { authRepo.verifyActiveSession() }
            profileSource.awaitFetchStarted("supa001")

            val loginB = authRepo.login("supb002", "pass123", rememberEmployeeId = false, keepSignedIn = true)
            assertTrue(loginB is AuthOutcome.Success)
            val signOutCallsBeforeFailure = authBackend.signOutCount

            inactiveGate.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001", isActive = false))
            val resA = verifyA.await()

            assertTrue(resA is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (resA as AuthOutcome.Failure).reason)
            assertEquals(signOutCallsBeforeFailure, authBackend.signOutCount)
            assertEquals("uid_sup_b", sessionProvider.getCurrentSession()?.uid)
            assertTrue(authRepo.isKeepSignedInEnabled())
            assertTrue(userRepo.getUser("supa001")!!.isActive)
        }

        // Case B: A verifyActiveSession suspended, B signs in, A throws PERMISSION_DENIED
        assertTrue(authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) is AuthOutcome.Success)
        val permDeniedGate = profileSource.prepareFetchGate("supa001")

        coroutineScope {
            val verifyA2 = async { authRepo.verifyActiveSession() }
            profileSource.awaitFetchStarted("supa001")

            assertTrue(authRepo.login("supb002", "pass123", rememberEmployeeId = false, keepSignedIn = true) is AuthOutcome.Success)
            val signOutCallsBeforePermDenied = authBackend.signOutCount

            permDeniedGate.completeExceptionally(
                FirebaseFirestoreException("Denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
            )
            val resA2 = verifyA2.await()

            assertTrue(resA2 is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (resA2 as AuthOutcome.Failure).reason)
            assertEquals(signOutCallsBeforePermDenied, authBackend.signOutCount)
            assertEquals("uid_sup_b", sessionProvider.getCurrentSession()?.uid)
            assertTrue(authRepo.isKeepSignedInEnabled())
        }
    }

    @Test
    fun `5 concurrent verifyActiveSession calls handle success and revocation cleanly`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001")
        assertTrue(authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) is AuthOutcome.Success)

        // Subcase 1: Both concurrent verifyActiveSession calls succeed
        val gate1 = CompletableDeferred<RemoteUserSnapshotData>()
        val gate2 = CompletableDeferred<RemoteUserSnapshotData>()
        profileSource.queuedHooks["supa001"] = ArrayDeque(
            listOf(
                { gate1.await() },
                { gate2.await() }
            )
        )

        coroutineScope {
            val v1 = async { authRepo.verifyActiveSession() }
            val v2 = async { authRepo.verifyActiveSession() }
            yield()
            gate1.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001"))
            gate2.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001"))

            val r1 = v1.await()
            val r2 = v2.await()
            assertTrue(r1 is AuthOutcome.Success && r1.isServerVerifiedInSession)
            assertTrue(r2 is AuthOutcome.Success && r2.isServerVerifiedInSession)
            assertEquals("uid_sup_a", sessionProvider.getCurrentSession()?.uid)
        }

        // Subcase 2: Call 1 sees ACCOUNT_INACTIVE and signs out; Call 2 returns valid snapshot after revocation
        val revGate1 = CompletableDeferred<RemoteUserSnapshotData>()
        val revGate2 = CompletableDeferred<RemoteUserSnapshotData>()
        profileSource.queuedHooks["supa001"] = ArrayDeque(
            listOf(
                { revGate1.await() },
                { revGate2.await() }
            )
        )

        coroutineScope {
            val v1 = async { authRepo.verifyActiveSession() }
            val v2 = async { authRepo.verifyActiveSession() }
            yield()

            // Call 1 returns deactivated -> signs out session & sets Room isActive = false
            revGate1.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001", isActive = false))
            val r1 = v1.await()
            assertTrue(r1 is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.ACCOUNT_INACTIVE, (r1 as AuthOutcome.Failure).reason)

            // Now Call 2 returns stale valid snapshot -> MUST NOT resurrect Room user or return Success
            revGate2.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001", isActive = true))
            val r2 = v2.await()
            assertTrue(r2 is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (r2 as AuthOutcome.Failure).reason)
            assertNull(sessionProvider.getCurrentSession())
            assertFalse(userRepo.getUser("supa001")!!.isActive)
            assertFalse(authRepo.isKeepSignedInEnabled())
        }
    }

    @Test
    fun `6 overlapping login calls prevent stale signIn or Source SERVER from hijacking newer login`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        // Overlap at FirebaseAuth signInWithEmailAndPassword stage:
        val authGateA = authBackend.prepareSignInGate("emp.supa001@system.internal")

        coroutineScope {
            val loginADeferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            authBackend.awaitSignInStarted("emp.supa001@system.internal")

            // Newer login B starts and completes while login A is still suspended at signInWithEmailAndPassword
            val loginBResult = authRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = false)
            assertTrue(loginBResult is AuthOutcome.Success)
            assertEquals("supb002", authRepo.getRememberedEmployeeId())
            assertFalse(authRepo.isKeepSignedInEnabled())

            // Now login A's delayed signInWithEmailAndPassword finishes
            authGateA.complete(AuthBackendUser("uid_sup_a", "emp.supa001@system.internal"))
            val loginAResult = loginADeferred.await()

            assertTrue(loginAResult is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (loginAResult as AuthOutcome.Failure).reason)
            // Login A MUST NOT overwrite B's Room record or preferences
            assertNull(userRepo.getUser("supa001"))
            assertNotNull(userRepo.getUser("supb002"))
            assertEquals("supb002", authRepo.getRememberedEmployeeId())
            assertFalse(authRepo.isKeepSignedInEnabled())
        }
    }

    @Test
    fun `7 ServerVerified proof cannot be reused after logout or rapid same-UID relogin`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001")

        val login1 = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) as AuthOutcome.Success
        val proof1 = login1.verificationState as AuthVerificationState.ServerVerified
        val visitA = makeVisit(visitId = "visit_epoch_test", uid = "uid_sup_a", employeeId = "supa001")
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(visitA))

        // Prepare payload while epoch 1 is valid
        val prepared1 = VisitFirestoreMapper.toFirestorePayload(
            visit = visitA,
            authOutcome = login1,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(prepared1 is VisitMappingResult.Success)

        // Logout -> old proof and prepared payload MUST be rejected
        authRepo.signOut()
        val mapAfterLogout = VisitFirestoreMapper.toFirestorePayload(
            visit = visitA,
            authOutcome = login1,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(mapAfterLogout is VisitMappingResult.Rejected)
        assertTrue((mapAfterLogout as VisitMappingResult.Rejected).errors.contains(VisitValidationError.UNAUTHENTICATED))

        val gateAfterLogout = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = prepared1 as VisitMappingResult.Success,
            authOutcome = login1,
            authSessionProvider = sessionProvider
        )
        assertTrue(gateAfterLogout is VisitWriteAuthorizationResult.Rejected)
        assertTrue((gateAfterLogout as VisitWriteAuthorizationResult.Rejected).errors.contains(VisitValidationError.UNAUTHENTICATED))

        // Rapid re-login with the SAME UID -> new epoch allocated, old proof1 & prepared1 MUST remain invalid
        val login2 = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) as AuthOutcome.Success
        val proof2 = login2.verificationState as AuthVerificationState.ServerVerified
        assertTrue(proof2.sessionEpoch > proof1.sessionEpoch)

        val mapOldProofSameUid = VisitFirestoreMapper.toFirestorePayload(
            visit = visitA,
            authOutcome = login1,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(mapOldProofSameUid is VisitMappingResult.Rejected)
        assertTrue((mapOldProofSameUid as VisitMappingResult.Rejected).errors.contains(VisitValidationError.STALE_AUTH_VERIFICATION))

        val gateOldPreparedSameUid = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = prepared1,
            authOutcome = login2,
            authSessionProvider = sessionProvider
        )
        assertTrue(gateOldPreparedSameUid is VisitWriteAuthorizationResult.Rejected)
        assertTrue((gateOldPreparedSameUid as VisitWriteAuthorizationResult.Rejected).errors.contains(VisitValidationError.STALE_AUTH_VERIFICATION))
    }

    @Test
    fun `8 proof from account A cannot be reused with account B session`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        val loginA = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) as AuthOutcome.Success
        authRepo.signOut()
        authRepo.login("supb002", "pass123", rememberEmployeeId = false, keepSignedIn = true)

        val visitB = makeVisit(visitId = "visit_b_001", uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")
        val mapWithAProof = VisitFirestoreMapper.toFirestorePayload(
            visit = visitB,
            authOutcome = loginA,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(mapWithAProof is VisitMappingResult.Rejected)
        val errors = (mapWithAProof as VisitMappingResult.Rejected).errors
        assertTrue(errors.contains(VisitValidationError.UID_MISMATCH))
        assertTrue(errors.contains(VisitValidationError.STALE_AUTH_VERIFICATION))
    }

    @Test
    fun `9 error classification handles UNAVAILABLE DEADLINE_EXCEEDED PERMISSION_DENIED ABORTED and literal email match`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001")

        assertTrue(authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) is AuthOutcome.Success)
        val initialSignOutCount = authBackend.signOutCount

        // 1. UNAVAILABLE -> transient network error, no sign-out, preserves keepSignedIn, OfflineCached allowed
        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Unavailable", FirebaseFirestoreException.Code.UNAVAILABLE)
        }
        val unavailableDirect = remoteDataSource.verifyCurrentSession()
        assertEquals(AuthFailureReason.NETWORK_UNAVAILABLE, (unavailableDirect as AuthOutcome.Failure).reason)
        assertEquals(initialSignOutCount, authBackend.signOutCount)

        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Unavailable", FirebaseFirestoreException.Code.UNAVAILABLE)
        }
        val unavailableRepo = authRepo.verifyActiveSession()
        assertTrue(unavailableRepo is AuthOutcome.Success)
        assertEquals(AuthVerificationState.OfflineCached, (unavailableRepo as AuthOutcome.Success).verificationState)
        assertTrue(authRepo.isKeepSignedInEnabled())

        // 2. DEADLINE_EXCEEDED -> transient network error, no sign-out, preserves keepSignedIn, OfflineCached allowed
        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Deadline", FirebaseFirestoreException.Code.DEADLINE_EXCEEDED)
        }
        val deadlineDirect = remoteDataSource.verifyCurrentSession()
        assertEquals(AuthFailureReason.NETWORK_UNAVAILABLE, (deadlineDirect as AuthOutcome.Failure).reason)
        assertEquals(initialSignOutCount, authBackend.signOutCount)

        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Deadline", FirebaseFirestoreException.Code.DEADLINE_EXCEEDED)
        }
        val deadlineRepo = authRepo.verifyActiveSession()
        assertTrue(deadlineRepo is AuthOutcome.Success)
        assertEquals(AuthVerificationState.OfflineCached, (deadlineRepo as AuthOutcome.Success).verificationState)
        assertTrue(authRepo.isKeepSignedInEnabled())

        // 3. FirebaseNetworkException -> transient network error, no sign-out
        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseNetworkException("No network")
        }
        val fbNetRepo = authRepo.verifyActiveSession()
        assertEquals(AuthVerificationState.OfflineCached, (fbNetRepo as AuthOutcome.Success).verificationState)
        assertTrue(authRepo.isKeepSignedInEnabled())

        // 4. ABORTED while session intact -> OPERATION_ABORTED, NOT OfflineCached, NOT account rejection, no sign-out, keepSignedIn preserved
        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Aborted", FirebaseFirestoreException.Code.ABORTED)
        }
        val abortedRepo = authRepo.verifyActiveSession()
        assertTrue(abortedRepo is AuthOutcome.Failure)
        assertEquals(AuthFailureReason.OPERATION_ABORTED, (abortedRepo as AuthOutcome.Failure).reason)
        assertEquals(initialSignOutCount, authBackend.signOutCount)
        assertTrue(authRepo.isKeepSignedInEnabled())

        // 5. PERMISSION_DENIED -> NEVER converted to OfflineCached, conditionally signs out & clears keepSignedIn
        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Permission denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        }
        val permDeniedRepo = authRepo.verifyActiveSession()
        assertTrue(permDeniedRepo is AuthOutcome.Failure)
        assertEquals(AuthFailureReason.PERMISSION_DENIED, (permDeniedRepo as AuthOutcome.Failure).reason)
        assertEquals(initialSignOutCount + 1, authBackend.signOutCount)
        assertNull(sessionProvider.getCurrentSession())
        assertFalse(authRepo.isKeepSignedInEnabled())

        // 6. Non-canonical currentUser.email (uppercase / padded) fails literal check -> EMAIL_MISMATCH, NEVER OfflineCached
        authBackend.setCurrentUserDirect(AuthBackendUser("uid_sup_a", "EMP.supa001@system.internal"))
        val nonCanonicalEmailRes = authRepo.verifyActiveSession()
        assertTrue(nonCanonicalEmailRes is AuthOutcome.Failure)
        assertEquals(AuthFailureReason.EMAIL_MISMATCH, (nonCanonicalEmailRes as AuthOutcome.Failure).reason)
        assertNull(sessionProvider.getCurrentSession())
    }

    @Test
    fun `10 keepSignedIn false preserves active session on verifyActiveSession while restorePersistentSession signs out`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001")

        val login = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = false)
        assertTrue(login is AuthOutcome.Success)
        assertFalse(authRepo.isKeepSignedInEnabled())

        // Offline verifyActiveSession keeps session active (OfflineCached)
        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Unavailable", FirebaseFirestoreException.Code.UNAVAILABLE)
        }
        val offlineVerify = authRepo.verifyActiveSession()
        assertTrue(offlineVerify is AuthOutcome.Success)
        assertEquals(AuthVerificationState.OfflineCached, (offlineVerify as AuthOutcome.Success).verificationState)
        assertNotNull(sessionProvider.getCurrentSession())

        // Online verifyActiveSession restores ServerVerified
        val onlineVerify = authRepo.verifyActiveSession()
        assertTrue(onlineVerify is AuthOutcome.Success)
        assertTrue((onlineVerify as AuthOutcome.Success).isServerVerifiedInSession)

        // Cold-start restorePersistentSession sees keepSignedIn=false and signs out
        val restored = authRepo.restorePersistentSession()
        assertNull(restored)
        assertNull(sessionProvider.getCurrentSession())
    }

    @Test
    fun `11 prepared payload gate rejects after account switch epoch change or non-ServerVerified outcome`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        val loginA = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) as AuthOutcome.Success
        val visitA = makeVisit(visitId = "visit_payload_gate", uid = "uid_sup_a", employeeId = "supa001")

        val preparedA = VisitFirestoreMapper.toFirestorePayload(
            visit = visitA,
            authOutcome = loginA,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        ) as VisitMappingResult.Success

        // Valid while A is still active on same epoch
        val validWrite = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = preparedA,
            authOutcome = loginA,
            authSessionProvider = sessionProvider
        )
        assertTrue(validWrite is VisitWriteAuthorizationResult.Authorized)

        // OfflineCached proof MUST be rejected by gate even for same user
        val offlineOutcome = AuthOutcome.Success(user = loginA.user, verificationState = AuthVerificationState.OfflineCached)
        val offlineGate = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = preparedA,
            authOutcome = offlineOutcome,
            authSessionProvider = sessionProvider
        )
        assertTrue(offlineGate is VisitWriteAuthorizationResult.Rejected)
        assertTrue((offlineGate as VisitWriteAuthorizationResult.Rejected).errors.contains(VisitValidationError.SERVER_REVERIFICATION_REQUIRED))

        // Switch to account B -> gate MUST reject preparedA
        val loginB = authRepo.login("supb002", "pass123", rememberEmployeeId = false, keepSignedIn = true) as AuthOutcome.Success
        val switchedWithOldOutcome = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = preparedA,
            authOutcome = loginA,
            authSessionProvider = sessionProvider
        )
        assertTrue(switchedWithOldOutcome is VisitWriteAuthorizationResult.Rejected)
        assertTrue((switchedWithOldOutcome as VisitWriteAuthorizationResult.Rejected).errors.contains(VisitValidationError.UID_MISMATCH))

        val switchedWithNewOutcome = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = preparedA,
            authOutcome = loginB,
            authSessionProvider = sessionProvider
        )
        assertTrue(switchedWithNewOutcome is VisitWriteAuthorizationResult.Rejected)
        assertTrue((switchedWithNewOutcome as VisitWriteAuthorizationResult.Rejected).errors.contains(VisitValidationError.UID_MISMATCH))
    }

    @Test
    fun `12 deactivation and reactivation via real AuthRemoteDataSource preserves local visits createdAt and visit identity`() = runBlocking {
        val originalCreatedAt = now - 25_000L
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", isActive = true, isApproved = true)

        assertTrue(authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true) is AuthOutcome.Success)

        // Offline save
        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Offline", FirebaseFirestoreException.Code.UNAVAILABLE)
        }
        val offlineRes = authRepo.verifyActiveSession()
        assertEquals(AuthVerificationState.OfflineCached, (offlineRes as AuthOutcome.Success).verificationState)

        val visit = makeVisit(visitId = "visit_real_lifecycle", uid = "uid_sup_a", employeeId = "supa001", createdAt = originalCreatedAt)
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(visit))

        // Admin deactivates account -> cloud re-verification blocks sync, clears keepSignedIn, preserves local visit
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", isActive = false, isApproved = true)
        val deactivatedRes = authRepo.verifyActiveSession()
        assertTrue(deactivatedRes is AuthOutcome.Failure)
        assertEquals(AuthFailureReason.ACCOUNT_INACTIVE, (deactivatedRes as AuthOutcome.Failure).reason)
        assertFalse(authRepo.isKeepSignedInEnabled())
        assertFalse(userRepo.getUser("supa001")!!.isActive)

        val savedDuringDeactivation = supervisionRepo.getVisits().first().single()
        assertEquals("visit_real_lifecycle", savedDuringDeactivation.visitId)
        assertEquals("uid_sup_a", savedDuringDeactivation.uid)
        assertEquals(originalCreatedAt, savedDuringDeactivation.createdAt)

        val blockedMapping = VisitFirestoreMapper.toFirestorePayload(
            visit = savedDuringDeactivation,
            authOutcome = deactivatedRes,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(blockedMapping is VisitMappingResult.Rejected)
        assertTrue((blockedMapping as VisitMappingResult.Rejected).errors.contains(VisitValidationError.ACCOUNT_INACTIVE))

        // Admin reactivates account -> new login succeeds -> visit can now be prepared and authorized for write intact
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", isActive = true, isApproved = true)
        val reactivatedLogin = authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true) as AuthOutcome.Success
        assertTrue(reactivatedLogin.isServerVerifiedInSession)

        val restoredVisit = supervisionRepo.getVisits().first().single()
        val prepared = VisitFirestoreMapper.toFirestorePayload(
            visit = restoredVisit,
            authOutcome = reactivatedLogin,
            authSessionProvider = sessionProvider,
            assignmentStatus = "DUE_TODAY",
            trustedServerTimeMillis = now + 60_000L
        )
        assertTrue(prepared is VisitMappingResult.Success)
        val authorized = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = prepared as VisitMappingResult.Success,
            authOutcome = reactivatedLogin,
            authSessionProvider = sessionProvider
        )
        assertTrue(authorized is VisitWriteAuthorizationResult.Authorized)
        val payload = (authorized as VisitWriteAuthorizationResult.Authorized).payload
        assertEquals("visit_real_lifecycle", payload["visitId"])
        assertEquals("uid_sup_a", payload["uid"])
        assertEquals("supa001", payload["employeeId"])
        assertEquals(Timestamp(Date(originalCreatedAt)), payload["createdAt"])
    }

    @Test
    fun `13 AuthSessionTracker updates epoch via AuthStateListener on signOut same-UID relogin and removes listener on dispose`() {
        val listenable = FakeAuthStateListenable()
        val tracker = AuthSessionTracker(listenable)
        assertEquals(1, listenable.activeListenerCount())

        // Initial sign in as A
        listenable.emit("uid_a")
        val epoch1 = tracker.ensureActiveEpoch("uid_a")
        assertTrue(epoch1 > 0L)
        assertTrue(tracker.isEpochActive("uid_a", epoch1))

        // Sign out via AuthStateListener -> invalidates epoch1
        listenable.emit(null)
        assertFalse(tracker.isEpochActive("uid_a", epoch1))

        // Rapid re-login with the SAME UID A -> MUST allocate new epoch > epoch1
        listenable.emit("uid_a")
        val epoch2 = tracker.ensureActiveEpoch("uid_a")
        assertTrue(epoch2 > epoch1)
        assertFalse(tracker.isEpochActive("uid_a", epoch1))
        assertTrue(tracker.isEpochActive("uid_a", epoch2))

        // Account switch to B -> invalidates epoch2
        listenable.emit("uid_b")
        assertFalse(tracker.isEpochActive("uid_a", epoch2))
        val epochB = tracker.ensureActiveEpoch("uid_b")
        assertTrue(epochB > epoch2)
        assertTrue(tracker.isEpochActive("uid_b", epochB))

        // Dispose removes listener and ignores subsequent callbacks
        tracker.dispose()
        assertEquals(0, listenable.activeListenerCount())
        tracker.dispose() // idempotent
        listenable.emit(null)
        assertTrue(tracker.isEpochActive("uid_b", epochB))
    }

    private class FakeAuthStateListenable : AuthStateListenable {
        private val listeners = CopyOnWriteArrayList<(String?) -> Unit>()

        override fun addAuthStateListener(listener: (String?) -> Unit): AutoCloseable {
            listeners.add(listener)
            return AutoCloseable {
                listeners.remove(listener)
            }
        }

        fun emit(uid: String?) {
            listeners.forEach { it.invoke(uid) }
        }

        fun activeListenerCount(): Int = listeners.size
    }

    private class ControllableAuthBackendClient(
        private val listenable: FakeAuthStateListenable
    ) : AuthBackendClient {
        val accounts = ConcurrentHashMap<String, AuthBackendUser>()
        val nextSignInHook = ConcurrentHashMap<String, suspend () -> AuthBackendUser?>()
        private val signInStartedSignals = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

        @Volatile
        override var currentUser: AuthBackendUser? = null
            private set

        @Volatile
        var signOutCount: Int = 0
            private set

        fun setCurrentUserDirect(user: AuthBackendUser?) {
            currentUser = user
            listenable.emit(user?.uid)
        }

        fun prepareSignInGate(email: String): CompletableDeferred<AuthBackendUser?> {
            val gate = CompletableDeferred<AuthBackendUser?>()
            signInStartedSignals[email] = CompletableDeferred()
            nextSignInHook[email] = { gate.await() }
            return gate
        }

        suspend fun awaitSignInStarted(email: String) {
            val deferred = signInStartedSignals.computeIfAbsent(email) { CompletableDeferred() }
            deferred.await()
        }

        override suspend fun signInWithEmailAndPassword(email: String, password: String): AuthBackendUser? {
            signInStartedSignals.computeIfAbsent(email) { CompletableDeferred() }.complete(Unit)
            val hook = nextSignInHook.remove(email)
            val user = if (hook != null) hook.invoke() else accounts[email]
            if (user != null) {
                currentUser = user
                listenable.emit(user.uid)
            }
            return user
        }

        override fun signOut() {
            signOutCount++
            currentUser = null
            listenable.emit(null)
        }
    }

    private class ControllableProfileServerSource : UserProfileServerSource {
        val profiles = ConcurrentHashMap<String, RemoteUserSnapshotData>()
        val nextFetchHook = ConcurrentHashMap<String, suspend () -> RemoteUserSnapshotData>()
        val queuedHooks = ConcurrentHashMap<String, ArrayDeque<suspend () -> RemoteUserSnapshotData>>()
        private val fetchStartedSignals = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

        fun prepareFetchGate(employeeId: String): CompletableDeferred<RemoteUserSnapshotData> {
            val gate = CompletableDeferred<RemoteUserSnapshotData>()
            fetchStartedSignals[employeeId] = CompletableDeferred()
            nextFetchHook[employeeId] = { gate.await() }
            return gate
        }

        suspend fun awaitFetchStarted(employeeId: String) {
            val deferred = fetchStartedSignals.computeIfAbsent(employeeId) { CompletableDeferred() }
            deferred.await()
        }

        override suspend fun fetchUserProfileFromServer(employeeId: String): RemoteUserSnapshotData {
            fetchStartedSignals.computeIfAbsent(employeeId) { CompletableDeferred() }.complete(Unit)
            val queued = queuedHooks[employeeId]?.let { queue ->
                synchronized(queue) {
                    if (queue.isNotEmpty()) queue.removeFirst() else null
                }
            }
            val hook = queued ?: nextFetchHook.remove(employeeId)
            return if (hook != null) {
                hook.invoke()
            } else {
                profiles[employeeId] ?: RemoteUserSnapshotData(
                    exists = false,
                    uid = null,
                    employeeId = null,
                    fullName = null,
                    roleRaw = null,
                    administrationId = null,
                    specialization = null,
                    phone = null,
                    internalEmail = null,
                    isActive = null,
                    isApproved = null,
                    rawCreatedAt = null
                )
            }
        }
    }
}
