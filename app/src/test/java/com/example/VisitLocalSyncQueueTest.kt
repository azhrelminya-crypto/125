package com.example

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.SyncQueueEntity
import com.example.data.local.SyncQueueEntityType
import com.example.data.local.SyncQueueOperationType
import com.example.data.local.SyncQueueStatus
import com.example.data.local.VisitEntity
import com.example.data.repository.PlanAssignmentRepositoryImpl
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitStatus
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.repository.SaveVisitFailureReason
import com.example.domain.repository.SaveVisitResult
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.GetVisitsUseCase
import com.example.domain.usecase.ObservePlanAssignmentsUseCase
import com.example.domain.usecase.RefreshPlanAssignmentsUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.SaveVisitUseCase
import com.example.presentation.supervisor.SupervisorVisitsViewModel
import com.example.security.VisitValidationError
import com.example.security.VisitValidator
import com.example.service.LocationErrorReason
import com.example.service.LocationResult
import com.example.service.LocationService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class VisitLocalSyncQueueTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var userRepo: UserRepositoryImpl
    private lateinit var supervisionRepo: SupervisionRepositoryImpl
    private var currentSession: AuthenticatedAuthSession? = null
    private val testDispatcher = StandardTestDispatcher()
    private val now = 1_780_000_000_000L

    private val supervisor = User(
        uid = "uid_sup_queue_001",
        employeeId = "supq001",
        fullName = "موجه اختبار المزامنة",
        role = UserRole.SUPERVISOR,
        administrationId = "admin_q",
        specialization = "رياضيات",
        phone = "01000000010",
        internalEmail = "emp.supq001@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now - 86_400_000L
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        userRepo = UserRepositoryImpl(db.userDao())
        supervisionRepo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = object : AuthSessionProvider {
                override fun getCurrentSession(): AuthenticatedAuthSession? = currentSession
            }
        )
        runBlocking {
            val proof = AuthVerificationState.ServerVerified(
                uid = supervisor.uid,
                employeeId = supervisor.employeeId,
                internalEmail = supervisor.internalEmail,
                sessionEpoch = 1L
            )
            userRepo.saveVerifiedUser(ServerVerifiedUser.fromServerVerification(supervisor, proof))
            currentSession = AuthenticatedAuthSession(
                uid = supervisor.uid,
                email = supervisor.internalEmail,
                sessionEpoch = 1L
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun makeVisit(
        visitId: String = VisitValidator.generateVisitId(),
        notes: String = "ملاحظات زيارة ميدانية",
        syncStatus: String = VisitSyncStatus.LOCAL_ONLY,
        createdAt: Long = now - 1000L
    ): Visit = Visit.createNew(
        visitId = visitId,
        uid = supervisor.uid,
        employeeId = supervisor.employeeId,
        supervisorName = supervisor.fullName,
        administrationId = supervisor.administrationId,
        schoolId = "school_q1",
        schoolName = "مدرسة النجاح",
        planId = "plan_q1",
        assignmentId = "asg_q1",
        visitDate = now - 2000L,
        latitude = 30.0444,
        longitude = 31.2357,
        gpsAccuracyMeters = 5.5f,
        googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.0444, 31.2357),
        notes = notes,
        isExempted = false,
        createdAt = createdAt,
        syncStatus = syncStatus
    )

    @Test
    fun generateVisitId_producesUniqueStrongIdsCompliantWithFirestoreRules() {
        val firestoreIdRegex = Regex("^[a-zA-Z0-9_-]{2,64}$")
        val generated = (1..1000).map { VisitValidator.generateVisitId() }

        assertEquals(1000, generated.toSet().size)
        generated.forEach { id ->
            assertTrue("ID '$id' must start with vst_", id.startsWith("vst_"))
            assertTrue("ID '$id' must match firestore.rules regex", firestoreIdRegex.matches(id))
            assertTrue("ID '$id' must pass VisitValidator.isValidVisitId", VisitValidator.isValidVisitId(id))
            assertTrue("ID length must be between 20 and 64", id.length in 20..64)
        }
    }

    @Test
    fun supervisorVisitsViewModel_keepsVisitIdStableAcrossValidationRetryAndGeneratesDistinctIdForNextVisit() = runTest {
        val fakeLocation = object : LocationService {
            var result: LocationResult = LocationResult.Error(LocationErrorReason.TIMEOUT, "timeout")
            override fun hasLocationPermission(): Boolean = true
            override suspend fun getCurrentLocation(): LocationResult = result
        }
        val stubPlanAssignmentRepo = object : com.example.domain.repository.PlanAssignmentRepository {
            override fun observeAssignments(planId: String?, administrationId: String?, supervisorId: String?) =
                kotlinx.coroutines.flow.flowOf(emptyList<com.example.domain.model.PlanAssignment>())
            override suspend fun refreshAssignments(planId: String?, administrationId: String?, supervisorId: String?) =
                Result.success(Unit)
            override suspend fun fetchAssignmentsForPlan(planId: String) =
                Result.success(emptyList<com.example.domain.model.PlanAssignment>())
            override suspend fun createAssignment(assignment: com.example.domain.model.PlanAssignment, details: String, historyId: String?) =
                Result.failure<com.example.domain.model.PlanAssignment>(UnsupportedOperationException())
            override suspend fun updateAssignment(assignment: com.example.domain.model.PlanAssignment, expectedVersion: Int, details: String, historyId: String?) =
                Result.failure<com.example.domain.model.PlanAssignment>(UnsupportedOperationException())
        }
        val vm = SupervisorVisitsViewModel(
            getSchoolsUseCase = GetSchoolsUseCase(supervisionRepo),
            refreshSchoolsUseCase = RefreshSchoolsUseCase(supervisionRepo),
            observePlanAssignmentsUseCase = ObservePlanAssignmentsUseCase(stubPlanAssignmentRepo),
            refreshPlanAssignmentsUseCase = RefreshPlanAssignmentsUseCase(stubPlanAssignmentRepo),
            getVisitsUseCase = GetVisitsUseCase(supervisionRepo),
            saveVisitUseCase = SaveVisitUseCase(supervisionRepo),
            locationService = fakeLocation,
            currentUser = supervisor
        )

        vm.openRecordVisitDialog(schoolId = "school_q1")
        val initialVisitId = vm.uiState.value.recordVisitId
        assertTrue(Regex("^[a-zA-Z0-9_-]{2,64}$").matches(initialVisitId))

        // First submit attempt fails validation (no GPS yet) - visitId must remain fixed
        vm.submitVisit()
        advanceUntilIdle()
        assertEquals(initialVisitId, vm.uiState.value.recordVisitId)

        // Open a second dialog session - must generate a new unique visitId
        vm.openRecordVisitDialog(schoolId = "school_q1")
        val secondVisitId = vm.uiState.value.recordVisitId
        assertNotEquals(initialVisitId, secondVisitId)
        assertTrue(Regex("^[a-zA-Z0-9_-]{2,64}$").matches(secondVisitId))
    }

    @Test
    fun saveVisit_atomicallyInsertsVisitAndSyncQueueEntryWithNonSyncedStatus() = runBlocking {
        val visit = makeVisit(syncStatus = VisitSyncStatus.LOCAL_ONLY)
        val result = supervisionRepo.saveVisit(visit)

        assertEquals(SaveVisitResult.Success, result)

        val storedVisit = supervisionRepo.getVisitById(visit.visitId)
        assertNotNull(storedVisit)
        assertEquals(VisitSyncStatus.LOCAL_ONLY, storedVisit!!.syncStatus)
        assertEquals(VisitStatus.SUBMITTED, storedVisit.status)

        val queueItems = db.supervisionDao().getSyncQueue()
        assertEquals(1, queueItems.size)
        val queue = queueItems.first()
        assertEquals("sync_visit_${visit.visitId}", queue.queueId)
        assertEquals(SyncQueueOperationType.CREATE_VISIT, queue.operationType)
        assertEquals(SyncQueueEntityType.VISIT, queue.entityType)
        assertEquals(visit.visitId, queue.entityId)
        assertEquals(SyncQueueStatus.PENDING, queue.status)
        assertEquals(0, queue.retryCount)
        assertNull(queue.lastError)
        assertNull(queue.lastAttemptAt)

        val payload = JSONObject(queue.payloadJson)
        assertEquals(visit.visitId, payload.getString("visitId"))
        assertEquals(visit.employeeId, payload.getString("employeeId"))
        assertEquals(visit.schoolId, payload.getString("schoolId"))
    }

    @Test
    fun saveVisit_rejectsClaimingSyncedStatusOnLocalSaveWithoutWritingToRoomOrQueue() = runBlocking {
        val spoofedSynced = makeVisit(syncStatus = VisitSyncStatus.SYNCED)
        val result = supervisionRepo.saveVisit(spoofedSynced)

        assertTrue(result is SaveVisitResult.Rejected)
        val rejected = result as SaveVisitResult.Rejected
        assertEquals(SaveVisitFailureReason.VALIDATION_FAILED, rejected.reason)
        assertTrue(rejected.validationErrors.contains(VisitValidationError.INVALID_STATUS))
        assertNull(supervisionRepo.getVisitById(spoofedSynced.visitId))
        assertTrue(db.supervisionDao().getSyncQueue().isEmpty())
    }

    @Test
    fun insertVisitWithSyncQueue_isAtomicTransaction_rollsBackBothTablesOnAnyFailure() = runBlocking {
        val dao = db.supervisionDao()
        val firstVisit = VisitEntity(
            visitId = "vst_atomic_001",
            uid = supervisor.uid,
            employeeId = supervisor.employeeId,
            supervisorName = supervisor.fullName,
            administrationId = supervisor.administrationId,
            schoolId = "school_q1",
            schoolName = "مدرسة النجاح",
            planId = "plan_q1",
            assignmentId = "asg_q1",
            visitDate = now - 2000L,
            latitude = 30.04,
            longitude = 31.23,
            gpsAccuracyMeters = 5f,
            googleMapsUrl = "https://maps.google.com/?q=30.04,31.23",
            notes = "أول زيارة",
            status = VisitStatus.SUBMITTED,
            isExempted = false,
            createdAt = now - 1000L,
            syncStatus = VisitSyncStatus.LOCAL_ONLY
        )
        val firstQueue = SyncQueueEntity(
            queueId = "sync_visit_vst_atomic_001",
            operationType = SyncQueueOperationType.CREATE_VISIT,
            entityType = SyncQueueEntityType.VISIT,
            entityId = "vst_atomic_001",
            payloadJson = """{"visitId":"vst_atomic_001"}""",
            status = SyncQueueStatus.PENDING,
            retryCount = 0,
            createdAt = now - 1000L
        )
        dao.insertVisitWithSyncQueue(firstVisit, firstQueue)

        // Case A: Visit insert passes (new visitId), but SyncQueue insert fails (duplicate queueId)
        // -> Room @Transaction MUST roll back the new VisitEntity so no visit exists without queue entry!
        val orphanCandidateVisit = firstVisit.copy(visitId = "vst_orphan_rollback_002", notes = "يجب التراجع عنها")
        val duplicateQueue = firstQueue.copy(entityId = "vst_orphan_rollback_002")
        val rolledBackOnQueueFailure = try {
            dao.insertVisitWithSyncQueue(orphanCandidateVisit, duplicateQueue)
            false
        } catch (_: SQLiteConstraintException) {
            true
        }
        assertTrue(rolledBackOnQueueFailure)
        assertNull("Orphan visit must NOT remain after queue failure rollback", dao.getVisitById("vst_orphan_rollback_002"))
        assertEquals(1, dao.getAllVisits().first().size)
        assertEquals(1, dao.getSyncQueue().size)

        // Case B: Visit insert fails (duplicate visitId) with a fresh queueId
        // -> No second SyncQueueEntity may be inserted!
        val duplicateVisit = firstVisit.copy(notes = "محاولة تكرار")
        val secondQueue = firstQueue.copy(queueId = "sync_visit_extra_should_not_exist")
        val rolledBackOnVisitFailure = try {
            dao.insertVisitWithSyncQueue(duplicateVisit, secondQueue)
            false
        } catch (_: SQLiteConstraintException) {
            true
        }
        assertTrue(rolledBackOnVisitFailure)
        assertEquals(1, dao.getSyncQueue().size)
        assertEquals("أول زيارة", dao.getVisitById("vst_atomic_001")!!.notes)
    }

    @Test
    fun duplicateVisitId_isRejectedByRepositoryWithoutAddingDuplicateSyncQueueItem() = runBlocking {
        val original = makeVisit(visitId = "vst_dup_check_001", notes = "النص الأصلي")
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(original))

        val duplicateResult = supervisionRepo.saveVisit(original)
        assertTrue(duplicateResult is SaveVisitResult.Rejected)
        assertEquals(SaveVisitFailureReason.DUPLICATE_VISIT_ID, (duplicateResult as SaveVisitResult.Rejected).reason)

        val tamperedResult = supervisionRepo.saveVisit(original.copy(notes = "نفس المعرف بنص مختلف"))
        assertTrue(tamperedResult is SaveVisitResult.Rejected)
        assertEquals(
            SaveVisitFailureReason.EXISTING_VISIT_IMMUTABLE_FIELD_CONFLICT,
            (tamperedResult as SaveVisitResult.Rejected).reason
        )

        assertEquals(1, supervisionRepo.getUnsyncedVisits().size)
        assertEquals(1, db.supervisionDao().getSyncQueue().size)
    }

    @Test
    fun getUnsyncedVisits_returnsAllNonSyncedStatusesAndExcludesSynced() = runBlocking {
        val vLocal = makeVisit(visitId = "vst_local", syncStatus = VisitSyncStatus.LOCAL_ONLY, createdAt = now - 5000L)
        val vPending = makeVisit(visitId = "vst_pending", syncStatus = VisitSyncStatus.PENDING, createdAt = now - 4000L)
        val vFailed = makeVisit(visitId = "vst_failed", syncStatus = VisitSyncStatus.FAILED, createdAt = now - 3000L)
        val vRetry = makeVisit(visitId = "vst_retry", syncStatus = VisitSyncStatus.RETRY_PENDING, createdAt = now - 2000L)
        val vWillBeSynced = makeVisit(visitId = "vst_synced", syncStatus = VisitSyncStatus.PENDING, createdAt = now - 1000L)

        listOf(vLocal, vPending, vFailed, vRetry, vWillBeSynced).forEach {
            assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(it))
        }
        assertTrue(supervisionRepo.updateVisitSyncStatus("vst_synced", VisitSyncStatus.SYNCED))

        val unsynced = supervisionRepo.getUnsyncedVisits()
        assertEquals(
            listOf("vst_local", "vst_pending", "vst_failed", "vst_retry"),
            unsynced.map { it.visitId }
        )
        assertFalse(unsynced.any { it.visitId == "vst_synced" })

        val observedUnsynced = supervisionRepo.observeUnsyncedVisits().first()
        assertEquals(4, observedUnsynced.size)
    }

    @Test
    fun updateVisitSyncStatus_changesOnlySyncStatusWithoutModifyingAnyOtherVisitField() = runBlocking {
        val original = makeVisit(
            visitId = "vst_status_only_001",
            notes = "ملاحظات ثابتة لا تتغير",
            syncStatus = VisitSyncStatus.LOCAL_ONLY,
            createdAt = now - 12345L
        )
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(original))

        assertTrue(supervisionRepo.updateVisitSyncStatus(original.visitId, VisitSyncStatus.PENDING))
        val pendingSnapshot = supervisionRepo.getVisitById(original.visitId)!!
        assertEquals(VisitSyncStatus.PENDING, pendingSnapshot.syncStatus)
        assertEquals(original.copy(syncStatus = VisitSyncStatus.PENDING), pendingSnapshot)

        assertTrue(supervisionRepo.updateVisitSyncStatus(original.visitId, VisitSyncStatus.SYNCED))
        val syncedSnapshot = supervisionRepo.getVisitById(original.visitId)!!
        assertEquals(VisitSyncStatus.SYNCED, syncedSnapshot.syncStatus)
        assertEquals(original.copy(syncStatus = VisitSyncStatus.SYNCED), syncedSnapshot)

        // Updating unknown visitId returns false safely
        assertFalse(supervisionRepo.updateVisitSyncStatus("vst_non_existent", VisitSyncStatus.PENDING))
    }

    @Test
    fun retryMetadata_updatesFailureAndRetryStateWithoutDeletingOrMutatingOriginalVisit() = runBlocking {
        val visit = makeVisit(
            visitId = "vst_retry_keep_original",
            notes = "تقرير ميداني أصلي",
            syncStatus = VisitSyncStatus.LOCAL_ONLY,
            createdAt = now - 5000L
        )
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(visit))

        // Simulate failed upload attempt
        val recordedFailure = supervisionRepo.recordVisitSyncAttemptFailure(
            visitId = visit.visitId,
            errorMessage = "لا يوجد اتصال Wi-Fi",
            attemptAtMillis = now - 100L
        )
        assertTrue(recordedFailure)

        val failedVisit = supervisionRepo.getVisitById(visit.visitId)!!
        assertEquals(VisitSyncStatus.FAILED, failedVisit.syncStatus)
        assertEquals(visit.copy(syncStatus = VisitSyncStatus.FAILED), failedVisit)

        val queueAfterFail = db.supervisionDao().getSyncQueueItemByEntity(SyncQueueEntityType.VISIT, visit.visitId)!!
        assertEquals(SyncQueueStatus.FAILED, queueAfterFail.status)
        assertEquals(1, queueAfterFail.retryCount)
        assertEquals("لا يوجد اتصال Wi-Fi", queueAfterFail.lastError)
        assertEquals(now - 100L, queueAfterFail.lastAttemptAt)

        // Reset for retry: original visit stays intact and retryCount is preserved
        assertTrue(supervisionRepo.resetVisitForRetry(visit.visitId))
        val retryVisit = supervisionRepo.getVisitById(visit.visitId)!!
        assertEquals(VisitSyncStatus.RETRY_PENDING, retryVisit.syncStatus)
        assertEquals(visit.copy(syncStatus = VisitSyncStatus.RETRY_PENDING), retryVisit)

        val queueAfterReset = db.supervisionDao().getSyncQueueItemByEntity(SyncQueueEntityType.VISIT, visit.visitId)!!
        assertEquals(SyncQueueStatus.PENDING, queueAfterReset.status)
        assertEquals(1, queueAfterReset.retryCount)
        assertTrue(supervisionRepo.getUnsyncedVisits().any { it.visitId == visit.visitId })
    }
}
