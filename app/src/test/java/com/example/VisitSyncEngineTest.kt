package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.SyncQueueEntity
import com.example.data.local.SyncQueueEntityType
import com.example.data.local.SyncQueueOperationType
import com.example.data.local.SyncQueueStatus
import com.example.data.local.VisitEntity
import com.example.data.remote.VisitPreconditionsResult
import com.example.data.remote.VisitRemoteDataSource
import com.example.data.repository.VisitSyncEngine
import com.example.data.repository.VisitSyncEngineResult
import com.example.data.sync.VisitSyncScheduler
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.SignOutResult
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.VisitStatus
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.AuthRemoteGateway
import com.example.domain.repository.AuthRepository
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.repository.UserRepository
import com.example.domain.usecase.SignOutUseCase
import com.example.security.CreateSupervisorRequest
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VisitSyncEngineTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private var currentSession: AuthenticatedAuthSession? = null

    private val testUid = "uid_sync_sup_001"
    private val testEmployeeId = "sync001"
    private val testEmail = com.example.security.EmployeeIdAuthMapper.deriveInternalEmail(testEmployeeId)
    private val testSessionEpoch = 100L
    private val originalCreatedAt = 1_780_000_000_000L

    private val testUser = User(
        uid = testUid,
        employeeId = testEmployeeId,
        fullName = "موجه اختبار محرك المزامنة",
        role = UserRole.SUPERVISOR,
        administrationId = "admin_sync_1",
        specialization = "إشراف تربوي",
        phone = "0500000000",
        internalEmail = testEmail,
        isActive = true,
        isApproved = true,
        createdAt = originalCreatedAt
    )

    private val sessionProvider = object : AuthSessionProvider {
        override fun getCurrentSession(): AuthenticatedAuthSession? = currentSession
    }

    private val fakeUserRepo = object : UserRepository {
        override suspend fun getUser(employeeId: String): User? = testUser
        override suspend fun saveVerifiedUser(verifiedUser: ServerVerifiedUser) {}
        override suspend fun updateLocalVerificationFlags(employeeId: String, isActive: Boolean?, isApproved: Boolean?) {}
        override fun getUsers(roleFilter: UserRole?, administrationFilter: String?): Flow<List<User>> = emptyFlow()
        override suspend fun refreshUsers(): Result<Unit> = Result.success(Unit)
        override suspend fun createSupervisor(request: CreateSupervisorRequest): Result<User> = Result.success(testUser)
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        currentSession = AuthenticatedAuthSession(
            uid = testUid,
            email = testEmail,
            sessionEpoch = testSessionEpoch
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun insertTestVisit(
        visitId: String = "vst_test_001",
        syncStatus: String = VisitSyncStatus.PENDING,
        createdAt: Long = originalCreatedAt
    ): VisitEntity {
        val entity = VisitEntity(
            visitId = visitId,
            uid = testUid,
            employeeId = testEmployeeId,
            supervisorName = testUser.fullName,
            administrationId = testUser.administrationId,
            schoolId = "sch_1",
            schoolName = "مدرسة التجربة الأولى",
            planId = "plan_1",
            assignmentId = "asg_1",
            visitDate = originalCreatedAt,
            latitude = 24.7136,
            longitude = 46.6753,
            gpsAccuracyMeters = 5.0f,
            googleMapsUrl = "https://maps.google.com/?q=24.7136,46.6753",
            notes = "ملاحظات زيارة ميدانية للتجربة",
            status = VisitStatus.SUBMITTED,
            isExempted = false,
            createdAt = createdAt,
            syncStatus = syncStatus
        )
        db.supervisionDao().insertVisit(entity)

        val queue = SyncQueueEntity(
            queueId = "sync_visit_$visitId",
            operationType = SyncQueueOperationType.CREATE_VISIT,
            entityType = SyncQueueEntityType.VISIT,
            entityId = visitId,
            payloadJson = "{}",
            status = SyncQueueStatus.PENDING,
            retryCount = 0,
            createdAt = createdAt
        )
        db.supervisionDao().insertSyncQueue(queue)
        return entity
    }

    private fun createFakeRemoteGateway(
        isSessionOwned: Boolean = true
    ): AuthRemoteGateway = object : AuthRemoteGateway {
        override suspend fun signInAndVerify(rawEmployeeId: String, password: String): AuthOutcome =
            throw UnsupportedOperationException()

        override suspend fun verifyCurrentSession(): AuthOutcome? {
            val session = currentSession ?: return null
            val proof = AuthVerificationState.ServerVerified(
                uid = session.uid,
                employeeId = testEmployeeId,
                internalEmail = testEmail,
                sessionEpoch = session.sessionEpoch
            )
            return AuthOutcome.Success(
                user = testUser,
                verificationState = proof
            )
        }

        override fun getCurrentSession(): AuthenticatedAuthSession? = currentSession
        override suspend fun reserveSignOut(): Long = 1L
        override suspend fun completeReservedSignOut(signOutOperationSeq: Long): SignOutResult = SignOutResult.Completed
        override suspend fun safeSignOut(): SignOutResult = SignOutResult.Completed
        override suspend fun safeSignOutIfMatches(expectedUid: String, expectedEmail: String?, expectedSessionEpoch: Long): Boolean = true
        override fun isSessionOwnedOrEndedWithoutReplacement(expectedUid: String, expectedSessionEpoch: Long): Boolean = isSessionOwned
    }

    private fun createFakeRemoteDataSource(
        onUpload: suspend (String, Map<String, Any>) -> Unit = { _, _ -> },
        reconcileResult: Boolean = false,
        trustedTime: Long = originalCreatedAt + 10_000L
    ): VisitRemoteDataSource {
        return object : VisitRemoteDataSource(
            firestore = com.google.firebase.firestore.FirebaseFirestore.getInstance(),
            tokenTimeProvider = { trustedTime }
        ) {
            override suspend fun fetchTrustedServerTimeMillis(): Long? = trustedTime
            override suspend fun fetchVisitPreconditionsFromServer(schoolId: String, planId: String, assignmentId: String): VisitPreconditionsResult {
                return VisitPreconditionsResult(
                    schoolExists = true,
                    schoolAdministrationId = testUser.administrationId,
                    schoolIsActive = true,
                    planExists = true,
                    planAdministrationId = testUser.administrationId,
                    planSupervisorId = testEmployeeId,
                    assignmentExists = true,
                    assignmentAdministrationId = testUser.administrationId,
                    assignmentSupervisorId = testEmployeeId,
                    assignmentPlanId = "plan_1",
                    assignmentSchoolId = "sch_1",
                    assignmentStatus = "DUE_TODAY"
                )
            }
            override suspend fun createVisitInTransaction(visitId: String, payload: Map<String, Any>) {
                onUpload(visitId, payload)
            }
            override suspend fun reconcileVisitFromServer(administrationId: String, employeeId: String, visitId: String): Boolean {
                return reconcileResult
            }
        }
    }

    @Test
    fun testSuccessfulVisitSyncMarksVisitSyncedAndRemovesQueue() = runTest {
        insertTestVisit("vst_001")
        var uploadedId: String? = null

        val fakeRemoteDataSource = createFakeRemoteDataSource(
            onUpload = { id, _ -> uploadedId = id }
        )
        val syncEngine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            visitRemoteDataSource = fakeRemoteDataSource,
            authRemoteGateway = createFakeRemoteGateway(),
            authSessionProvider = sessionProvider,
            userRepository = fakeUserRepo
        )

        val result = syncEngine.syncPendingVisits()
        assertTrue(result is VisitSyncEngineResult.Success)
        assertEquals(1, (result as VisitSyncEngineResult.Success).syncedCount)
        assertEquals("vst_001", uploadedId)

        val visitInDb = db.supervisionDao().getVisitById("vst_001")
        assertNotNull(visitInDb)
        assertEquals(VisitSyncStatus.SYNCED, visitInDb?.syncStatus)
        assertEquals(originalCreatedAt, visitInDb?.createdAt)

        val queueInDb = db.supervisionDao().getSyncQueueItemByEntity(SyncQueueEntityType.VISIT, "vst_001")
        assertNull(queueInDb)
    }

    @Test
    fun testReconciliationOnUploadFailureWhenDocumentAlreadyExistsOnServer() = runTest {
        insertTestVisit("vst_002")

        val fakeRemoteDataSource = createFakeRemoteDataSource(
            onUpload = { _, _ ->
                throw FirebaseFirestoreException("Document exists or permission denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
            },
            reconcileResult = true // Server has the matching document from this supervisor
        )

        val syncEngine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            visitRemoteDataSource = fakeRemoteDataSource,
            authRemoteGateway = createFakeRemoteGateway(),
            authSessionProvider = sessionProvider,
            userRepository = fakeUserRepo
        )

        val result = syncEngine.syncPendingVisits()
        assertTrue(result is VisitSyncEngineResult.Success)
        assertEquals(1, (result as VisitSyncEngineResult.Success).syncedCount)

        val visitInDb = db.supervisionDao().getVisitById("vst_002")
        assertEquals(VisitSyncStatus.SYNCED, visitInDb?.syncStatus)
        assertEquals(originalCreatedAt, visitInDb?.createdAt)

        val queueInDb = db.supervisionDao().getSyncQueueItemByEntity(SyncQueueEntityType.VISIT, "vst_002")
        assertNull(queueInDb)
    }

    @Test
    fun testPermissionDeniedWithoutReconciliationSetsRetryPendingAndRetainsVisit() = runTest {
        insertTestVisit("vst_003")

        val fakeRemoteDataSource = createFakeRemoteDataSource(
            onUpload = { _, _ ->
                throw FirebaseFirestoreException("Permission denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
            },
            reconcileResult = false
        )

        val syncEngine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            visitRemoteDataSource = fakeRemoteDataSource,
            authRemoteGateway = createFakeRemoteGateway(),
            authSessionProvider = sessionProvider,
            userRepository = fakeUserRepo
        )

        val result = syncEngine.syncPendingVisits()
        assertTrue(result is VisitSyncEngineResult.Success)
        assertEquals(0, (result as VisitSyncEngineResult.Success).syncedCount)

        val visitInDb = db.supervisionDao().getVisitById("vst_003")
        assertNotNull(visitInDb)
        assertEquals(VisitSyncStatus.RETRY_PENDING, visitInDb?.syncStatus)
        assertEquals(originalCreatedAt, visitInDb?.createdAt)

        val queueInDb = db.supervisionDao().getSyncQueueItemByEntity(SyncQueueEntityType.VISIT, "vst_003")
        assertNotNull(queueInDb)
        assertEquals(SyncQueueStatus.FAILED, queueInDb?.status)
    }

    @Test
    fun testClockSkewSetsRetryPendingWithoutDeletingVisitOrAlteringCreatedAt() = runTest {
        // Device createdAt is in the future relative to server trusted time
        val futureCreatedAt = System.currentTimeMillis() + 600_000L
        insertTestVisit("vst_004", createdAt = futureCreatedAt)

        val fakeRemoteDataSource = createFakeRemoteDataSource(
            trustedTime = System.currentTimeMillis() // Server time is behind phone time
        )

        val syncEngine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            visitRemoteDataSource = fakeRemoteDataSource,
            authRemoteGateway = createFakeRemoteGateway(),
            authSessionProvider = sessionProvider,
            userRepository = fakeUserRepo
        )

        val result = syncEngine.syncPendingVisits()
        assertTrue(result is VisitSyncEngineResult.Success)
        assertEquals(0, (result as VisitSyncEngineResult.Success).syncedCount)

        val visitInDb = db.supervisionDao().getVisitById("vst_004")
        assertNotNull(visitInDb)
        assertEquals(VisitSyncStatus.RETRY_PENDING, visitInDb?.syncStatus)
        assertEquals(futureCreatedAt, visitInDb?.createdAt)
    }

    @Test
    fun testSessionMismatchAbortsSyncWithoutStaleMutation() = runTest {
        insertTestVisit("vst_005")

        val syncEngine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            visitRemoteDataSource = createFakeRemoteDataSource(),
            authRemoteGateway = createFakeRemoteGateway(isSessionOwned = false), // Session no longer owned
            authSessionProvider = sessionProvider,
            userRepository = fakeUserRepo
        )

        val result = syncEngine.syncPendingVisits()
        assertTrue(result is VisitSyncEngineResult.Success)
        assertEquals(0, (result as VisitSyncEngineResult.Success).syncedCount)

        val visitInDb = db.supervisionDao().getVisitById("vst_005")
        assertEquals(VisitSyncStatus.PENDING, visitInDb?.syncStatus)
    }

    @Test
    fun testSignOutCancelsSyncScheduler() = runTest {
        var cancelSyncCalled = false
        val fakeScheduler = object : VisitSyncScheduler {
            override fun scheduleSync() {}
            override fun cancelSync() {
                cancelSyncCalled = true
            }
        }

        val fakeAuthRepo = object : AuthRepository {
            override suspend fun login(employeeId: String, password: String, rememberEmployeeId: Boolean, keepSignedIn: Boolean): AuthOutcome = throw UnsupportedOperationException()
            override suspend fun verifyActiveSession(): AuthOutcome? = null
            override suspend fun restorePersistentSession(): AuthOutcome? = null
            override suspend fun signOut(): SignOutResult = SignOutResult.Completed
            override fun getRememberedEmployeeId(): String = ""
            override fun isRememberEmployeeIdEnabled(): Boolean = false
            override fun isKeepSignedInEnabled(): Boolean = false
        }

        val signOutUseCase = SignOutUseCase(
            authRepository = fakeAuthRepo,
            onSignOutStarted = { fakeScheduler.cancelSync() }
        )

        val res = signOutUseCase()
        assertEquals(SignOutResult.Completed, res)
        assertTrue(cancelSyncCalled)
    }
}
