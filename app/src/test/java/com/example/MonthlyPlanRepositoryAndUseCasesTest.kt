package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.MonthlyPlanEntity
import com.example.data.local.PlanAssignmentEntity
import com.example.data.local.PlanHistoryEntity
import com.example.data.local.UserEntity
import com.example.data.remote.AuthBackendClient
import com.example.data.remote.AuthBackendUser
import com.example.data.remote.AuthStateListenable
import com.example.data.remote.MonthlyPlanRemoteDataSource
import com.example.data.remote.PlanAssignmentRemoteDataSource
import com.example.data.remote.PlanFirestoreGateway
import com.example.data.remote.PlanHistoryRemoteDataSource
import com.example.data.remote.PlanRemoteConflictException
import com.example.data.remote.PlanRemoteNetworkException
import com.example.data.remote.PlanRemotePermissionException
import com.example.data.remote.PlanRemoteValidationException
import com.example.data.remote.PlanTransactionScope
import com.example.data.remote.RawAdministrationReference
import com.example.data.remote.RawMonthlyPlanDocument
import com.example.data.remote.RawPlanAssignmentDocument
import com.example.data.remote.RawPlanHistoryDocument
import com.example.data.remote.RawSchoolReference
import com.example.data.remote.UserDirectoryNetworkException
import com.example.data.remote.UserDirectoryPermissionException
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.repository.MonthlyPlanRepositoryImpl
import com.example.data.repository.PlanAssignmentRepositoryImpl
import com.example.data.repository.PlanHistoryRepositoryImpl
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.di.AppContainer
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.PlanHistory
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.security.PlanValidationError
import com.example.security.RemoteUserSnapshotData
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MonthlyPlanRepositoryAndUseCasesTest {

    private class FakePlanFirestoreGateway : PlanFirestoreGateway {
        val users = mutableMapOf<String, RemoteUserSnapshotData>()
        val administrations = mutableMapOf<String, RawAdministrationReference>()
        val schools = mutableMapOf<String, RawSchoolReference>()
        val plans = linkedMapOf<String, RawMonthlyPlanDocument>()
        val assignments = linkedMapOf<String, RawPlanAssignmentDocument>()
        val histories = linkedMapOf<String, RawPlanHistoryDocument>()

        var callerProfileError: Throwable? = null
        var listPlansError: Throwable? = null
        var getPlanError: Throwable? = null
        var listAssignmentsError: Throwable? = null
        var listHistoryError: Throwable? = null
        var transactionError: Throwable? = null
        var listHistoryCalls = 0
        var runTransactionCalls = 0
        var serverClockMillis: Long = 1_785_000_000_000L

        override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData {
            callerProfileError?.let { throw it }
            return users[employeeId] ?: emptyRemoteUser()
        }

        override suspend fun getMonthlyPlanDocument(planId: String): RawMonthlyPlanDocument? {
            getPlanError?.let { throw it }
            return plans[planId]
        }

        override suspend fun listMonthlyPlanDocuments(
            administrationId: String?,
            supervisorId: String?
        ): List<RawMonthlyPlanDocument> {
            listPlansError?.let { throw it }
            return plans.values.filter { doc ->
                (administrationId == null || doc.administrationId == administrationId) &&
                    (supervisorId == null || doc.supervisorId == supervisorId)
            }
        }

        override suspend fun getPlanAssignmentDocument(assignmentId: String): RawPlanAssignmentDocument? {
            listAssignmentsError?.let { throw it }
            return assignments[assignmentId]
        }

        override suspend fun listPlanAssignmentDocuments(
            planId: String?,
            administrationId: String?,
            supervisorId: String?
        ): List<RawPlanAssignmentDocument> {
            listAssignmentsError?.let { throw it }
            return assignments.values.filter { doc ->
                (planId == null || doc.planId == planId) &&
                    (administrationId == null || doc.administrationId == administrationId) &&
                    (supervisorId == null || doc.supervisorId == supervisorId)
            }
        }

        override suspend fun listPlanHistoryDocuments(
            planId: String?,
            administrationId: String?
        ): List<RawPlanHistoryDocument> {
            listHistoryCalls++
            listHistoryError?.let { throw it }
            return histories.values.filter { doc ->
                (planId == null || doc.planId == planId) &&
                    (administrationId == null || doc.administrationId == administrationId)
            }
        }

        override suspend fun <T> runTransaction(block: (PlanTransactionScope) -> T): T {
            runTransactionCalls++
            transactionError?.let { throw it }

            val stagedPlans = LinkedHashMap(plans)
            val stagedAssignments = LinkedHashMap(assignments)
            val stagedHistories = LinkedHashMap(histories)

            val scope = object : PlanTransactionScope {
                override fun getMonthlyPlan(planId: String): RawMonthlyPlanDocument? = stagedPlans[planId]
                override fun getPlanAssignment(assignmentId: String): RawPlanAssignmentDocument? = stagedAssignments[assignmentId]
                override fun getPlanHistory(historyId: String): RawPlanHistoryDocument? = stagedHistories[historyId]

                override fun getAdministration(administrationId: String): RawAdministrationReference {
                    return administrations[administrationId] ?: RawAdministrationReference(false, null, null)
                }

                override fun getUser(employeeId: String): RemoteUserSnapshotData {
                    return users[employeeId] ?: emptyRemoteUser()
                }

                override fun getSchool(schoolId: String): RawSchoolReference {
                    return schools[schoolId] ?: RawSchoolReference(false, null, null, null)
                }

                override fun setMonthlyPlan(planId: String, data: Map<String, Any>) {
                    stagedPlans[planId] = RawMonthlyPlanDocument(
                        documentId = planId,
                        planId = data["planId"] as? String,
                        monthRaw = data["month"],
                        yearRaw = data["year"],
                        administrationId = data["administrationId"] as? String,
                        supervisorId = data["supervisorId"] as? String,
                        status = data["status"] as? String,
                        versionRaw = data["version"],
                        hasAdminNotesField = data.containsKey("adminNotes"),
                        adminNotesRaw = data["adminNotes"],
                        createdBy = data["createdBy"] as? String,
                        rawCreatedAt = resolveTimestamp(data["createdAt"]),
                        rawUpdatedAt = resolveTimestamp(data["updatedAt"])
                    )
                }

                override fun updateMonthlyPlan(planId: String, data: Map<String, Any>) {
                    val prev = stagedPlans[planId] ?: error("Missing plan $planId")
                    val deletesNotes = data["adminNotes"] == FieldValue.delete()
                    val hasNotes = if (deletesNotes) false else if (data.containsKey("adminNotes")) true else prev.hasAdminNotesField
                    val notesVal = if (deletesNotes) null else if (data.containsKey("adminNotes")) data["adminNotes"] else prev.adminNotesRaw
                    stagedPlans[planId] = prev.copy(
                        monthRaw = data["month"] ?: prev.monthRaw,
                        yearRaw = data["year"] ?: prev.yearRaw,
                        supervisorId = (data["supervisorId"] as? String) ?: prev.supervisorId,
                        status = (data["status"] as? String) ?: prev.status,
                        versionRaw = data["version"] ?: prev.versionRaw,
                        hasAdminNotesField = hasNotes,
                        adminNotesRaw = notesVal,
                        rawUpdatedAt = resolveTimestamp(data["updatedAt"])
                    )
                }

                override fun setPlanAssignment(assignmentId: String, data: Map<String, Any>) {
                    stagedAssignments[assignmentId] = RawPlanAssignmentDocument(
                        documentId = assignmentId,
                        assignmentId = data["assignmentId"] as? String,
                        planId = data["planId"] as? String,
                        administrationId = data["administrationId"] as? String,
                        supervisorId = data["supervisorId"] as? String,
                        schoolId = data["schoolId"] as? String,
                        targetDateRaw = data["targetDate"],
                        status = data["status"] as? String,
                        versionRaw = data["version"],
                        hasCompletedVisitIdField = data.containsKey("completedVisitId"),
                        completedVisitIdRaw = data["completedVisitId"],
                        rawUpdatedAt = resolveTimestamp(data["updatedAt"])
                    )
                }

                override fun updatePlanAssignment(assignmentId: String, data: Map<String, Any>) {
                    val prev = stagedAssignments[assignmentId] ?: error("Missing assignment $assignmentId")
                    stagedAssignments[assignmentId] = prev.copy(
                        schoolId = (data["schoolId"] as? String) ?: prev.schoolId,
                        supervisorId = (data["supervisorId"] as? String) ?: prev.supervisorId,
                        targetDateRaw = data["targetDate"] ?: prev.targetDateRaw,
                        status = (data["status"] as? String) ?: prev.status,
                        versionRaw = data["version"] ?: prev.versionRaw,
                        rawUpdatedAt = resolveTimestamp(data["updatedAt"])
                    )
                }

                override fun setPlanHistory(historyId: String, data: Map<String, Any>) {
                    stagedHistories[historyId] = RawPlanHistoryDocument(
                        documentId = historyId,
                        historyId = data["historyId"] as? String,
                        planId = data["planId"] as? String,
                        administrationId = data["administrationId"] as? String,
                        action = data["action"] as? String,
                        performedBy = data["performedBy"] as? String,
                        details = data["details"] as? String,
                        rawCreatedAt = resolveTimestamp(data["createdAt"])
                    )
                }

                private fun resolveTimestamp(raw: Any?): Any? {
                    return if (raw == FieldValue.serverTimestamp()) {
                        serverClockMillis += 1000L
                        Timestamp(Date(serverClockMillis))
                    } else {
                        raw
                    }
                }
            }

            val result = block(scope)
            plans.clear()
            plans.putAll(stagedPlans)
            assignments.clear()
            assignments.putAll(stagedAssignments)
            histories.clear()
            histories.putAll(stagedHistories)
            return result
        }

        private fun emptyRemoteUser(): RemoteUserSnapshotData = RemoteUserSnapshotData(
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

    private class FakeUserDirectoryRemoteSource(
        private val gateway: FakePlanFirestoreGateway
    ) : UserDirectoryRemoteSource {
        var fetchCallerError: Throwable? = null

        override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> {
            fetchCallerError?.let { return Result.failure(it) }
            return try {
                Result.success(gateway.getCallerProfileDocument(employeeId))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        override suspend fun fetchUsers(
            requesterRole: UserRole,
            requesterAdministrationId: String
        ): Result<List<User>> = Result.success(emptyList())
    }

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var gateway: FakePlanFirestoreGateway
    private lateinit var userRemote: FakeUserDirectoryRemoteSource
    private var sessionSnapshot: AuthSessionSnapshot =
        AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)

    private val authSessionProvider = object : AuthSessionProvider {
        override fun getCurrentSession(): AuthenticatedAuthSession? =
            (sessionSnapshot as? AuthSessionSnapshot.Authenticated)?.session

        override fun getSessionSnapshot(): AuthSessionSnapshot = sessionSnapshot
    }

    private lateinit var monthlyPlanRepository: MonthlyPlanRepositoryImpl
    private lateinit var planAssignmentRepository: PlanAssignmentRepositoryImpl
    private lateinit var planHistoryRepository: PlanHistoryRepositoryImpl
    private lateinit var supervisionRepository: SupervisionRepositoryImpl

    private val tsBase = Timestamp(Date(1_780_000_000_000L))

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

        gateway = FakePlanFirestoreGateway()
        userRemote = FakeUserDirectoryRemoteSource(gateway)

        val planRemote = MonthlyPlanRemoteDataSource(gateway, authSessionProvider)
        val assignmentRemote = PlanAssignmentRemoteDataSource(gateway, authSessionProvider)
        val historyRemote = PlanHistoryRemoteDataSource(gateway, authSessionProvider)

        monthlyPlanRepository = MonthlyPlanRepositoryImpl(
            monthlyPlanDao = db.monthlyPlanDao(),
            userDao = db.userDao(),
            authSessionProvider = authSessionProvider,
            monthlyPlanRemoteDataSource = planRemote,
            userRemoteDataSource = userRemote
        )
        planAssignmentRepository = PlanAssignmentRepositoryImpl(
            planAssignmentDao = db.planAssignmentDao(),
            userDao = db.userDao(),
            authSessionProvider = authSessionProvider,
            planAssignmentRemoteDataSource = assignmentRemote,
            userRemoteDataSource = userRemote
        )
        planHistoryRepository = PlanHistoryRepositoryImpl(
            planHistoryDao = db.planHistoryDao(),
            userDao = db.userDao(),
            authSessionProvider = authSessionProvider,
            planHistoryRemoteDataSource = historyRemote,
            userRemoteDataSource = userRemote
        )
        val userRepository = UserRepositoryImpl(db.userDao(), authSessionProvider, userRemote)
        supervisionRepository = SupervisionRepositoryImpl(db.supervisionDao(), userRepository, authSessionProvider)

        seedStaff("gen01", "uid_gen01", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
        seedStaff("mgreast", "uid_mgreast", "مدير شرق", UserRole.ADMINISTRATION_MANAGER, "admin_east")
        seedStaff("mgrwest", "uid_mgrwest", "مدير غرب", UserRole.ADMINISTRATION_MANAGER, "admin_west")
        seedStaff("supeast1", "uid_supeast1", "موجه شرق 1", UserRole.SUPERVISOR, "admin_east")
        seedStaff("supeast2", "uid_supeast2", "موجه شرق 2", UserRole.SUPERVISOR, "admin_east")
        seedStaff("supwest1", "uid_supwest1", "موجه غرب 1", UserRole.SUPERVISOR, "admin_west")

        gateway.administrations["admin_east"] = RawAdministrationReference(true, "admin_east", true)
        gateway.administrations["admin_west"] = RawAdministrationReference(true, "admin_west", true)
        gateway.schools["sch_east_1"] = RawSchoolReference(true, "sch_east_1", "admin_east", true)
        gateway.schools["sch_east_2"] = RawSchoolReference(true, "sch_east_2", "admin_east", true)
        gateway.schools["sch_west_1"] = RawSchoolReference(true, "sch_west_1", "admin_west", true)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun seedStaff(
        employeeId: String,
        uid: String,
        fullName: String,
        role: UserRole,
        administrationId: String,
        isActive: Boolean = true,
        isApproved: Boolean = true
    ) {
        val email = "emp.$employeeId@system.internal"
        gateway.users[employeeId] = RemoteUserSnapshotData(
            exists = true,
            uid = uid,
            employeeId = employeeId,
            fullName = fullName,
            roleRaw = role.name,
            administrationId = administrationId,
            specialization = null,
            phone = null,
            internalEmail = email,
            isActive = isActive,
            isApproved = isApproved,
            rawCreatedAt = tsBase
        )
        runBlocking {
            db.userDao().insertUser(
                UserEntity(
                    employeeId = employeeId,
                    uid = uid,
                    fullName = fullName,
                    role = role.name,
                    administrationId = administrationId,
                    specialization = null,
                    phone = null,
                    internalEmail = email,
                    isActive = isActive,
                    isApproved = isApproved,
                    createdAt = 1_780_000_000_000L
                )
            )
        }
    }

    private fun setAuthenticated(employeeId: String, uid: String, epoch: Long = 1L) {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession(
                uid = uid,
                email = "emp.$employeeId@system.internal",
                sessionEpoch = epoch
            )
        )
    }

    private fun putRemotePlan(
        planId: String,
        adminId: String,
        supervisorId: String,
        month: Int = 10,
        year: Int = 2026,
        status: String = MonthlyPlanStatus.APPROVED,
        version: Int = 1,
        createdBy: String = "gen01"
    ) {
        gateway.plans[planId] = RawMonthlyPlanDocument(
            documentId = planId,
            planId = planId,
            monthRaw = month,
            yearRaw = year,
            administrationId = adminId,
            supervisorId = supervisorId,
            status = status,
            versionRaw = version,
            hasAdminNotesField = false,
            adminNotesRaw = null,
            createdBy = createdBy,
            rawCreatedAt = tsBase,
            rawUpdatedAt = tsBase
        )
    }

    private fun putRemoteAssignment(
        assignmentId: String,
        planId: String,
        adminId: String,
        supervisorId: String,
        schoolId: String,
        targetDate: Long = 1_790_000_000_000L,
        status: String = PlanAssignmentStatus.UPCOMING,
        version: Int = 1,
        completedVisitId: String? = null
    ) {
        gateway.assignments[assignmentId] = RawPlanAssignmentDocument(
            documentId = assignmentId,
            assignmentId = assignmentId,
            planId = planId,
            administrationId = adminId,
            supervisorId = supervisorId,
            schoolId = schoolId,
            targetDateRaw = targetDate,
            status = status,
            versionRaw = version,
            hasCompletedVisitIdField = completedVisitId != null,
            completedVisitIdRaw = completedVisitId,
            rawUpdatedAt = tsBase
        )
    }

    private fun putRemoteHistory(
        historyId: String,
        planId: String,
        adminId: String,
        action: String = "PLAN_CREATED",
        performedBy: String = "gen01"
    ) {
        gateway.histories[historyId] = RawPlanHistoryDocument(
            documentId = historyId,
            historyId = historyId,
            planId = planId,
            administrationId = adminId,
            action = action,
            performedBy = performedBy,
            details = "تفاصيل $historyId",
            rawCreatedAt = tsBase
        )
    }

    private fun planEntity(
        planId: String,
        adminId: String,
        supervisorId: String,
        month: Int = 10,
        year: Int = 2026,
        status: String = MonthlyPlanStatus.APPROVED,
        version: Int = 1,
        createdBy: String? = "gen01",
        createdAt: Long? = 100L,
        updatedAt: Long? = 200L
    ) = MonthlyPlanEntity(
        planId = planId,
        month = month,
        year = year,
        administrationId = adminId,
        supervisorId = supervisorId,
        status = status,
        version = version,
        adminNotes = null,
        createdBy = createdBy,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    private fun assignmentEntity(
        assignmentId: String,
        planId: String,
        adminId: String?,
        supervisorId: String?,
        schoolId: String = "sch_east_1",
        targetDate: Long = 1_790_000_000_000L,
        status: String = PlanAssignmentStatus.UPCOMING,
        version: Int? = 1,
        completedVisitId: String? = null,
        updatedAt: Long? = 200L
    ) = PlanAssignmentEntity(
        assignmentId = assignmentId,
        planId = planId,
        administrationId = adminId,
        supervisorId = supervisorId,
        schoolId = schoolId,
        targetDate = targetDate,
        status = status,
        version = version,
        completedVisitId = completedVisitId,
        updatedAt = updatedAt
    )

    private fun historyEntity(
        historyId: String,
        planId: String,
        adminId: String,
        action: String = "PLAN_CREATED",
        performedBy: String = "gen01",
        createdAt: Long = 1_780_000_000_000L
    ) = PlanHistoryEntity(
        historyId = historyId,
        planId = planId,
        administrationId = adminId,
        action = action,
        performedBy = performedBy,
        details = "تفاصيل $historyId",
        createdAt = createdAt
    )

    @Test
    fun scenario1_reactiveRoomFlowsForPlansAssignmentsAndHistory_emitUpdatedData() = runBlocking {
        setAuthenticated("gen01", "uid_gen01")

        assertEquals(emptyList<MonthlyPlan>(), monthlyPlanRepository.observeMonthlyPlans().first())
        assertNull(monthlyPlanRepository.observeMonthlyPlanById("plan_e1").first())

        db.monthlyPlanDao().insertMonthlyPlan(planEntity("plan_e1", "admin_east", "supeast1"))
        db.planAssignmentDao().insertAssignment(assignmentEntity("asg_e1", "plan_e1", "admin_east", "supeast1"))
        db.planHistoryDao().insertPlanHistory(historyEntity("hist_e1", "plan_e1", "admin_east"))

        val plans = monthlyPlanRepository.observeMonthlyPlans().first()
        val detail = monthlyPlanRepository.observeMonthlyPlanById("plan_e1").first()
        val assignments = planAssignmentRepository.observeAssignments(planId = "plan_e1").first()
        val history = planHistoryRepository.observePlanHistory(planId = "plan_e1").first()

        assertEquals(listOf("plan_e1"), plans.map { it.planId })
        assertEquals("plan_e1", detail?.planId)
        assertEquals(listOf("asg_e1"), assignments.map { it.assignmentId })
        assertEquals(listOf("hist_e1"), history.map { it.historyId })
    }

    @Test
    fun scenario2_administrationManagerIsolation_readsRefreshesAndWritesScopedToOwnAdmin() = runBlocking {
        setAuthenticated("mgreast", "uid_mgreast")

        db.monthlyPlanDao().insertMonthlyPlans(
            listOf(
                planEntity("plan_e1", "admin_east", "supeast1"),
                planEntity("plan_w1", "admin_west", "supwest1")
            )
        )
        db.planAssignmentDao().insertAssignments(
            listOf(
                assignmentEntity("asg_e1", "plan_e1", "admin_east", "supeast1", "sch_east_1"),
                assignmentEntity("asg_w1", "plan_w1", "admin_west", "supwest1", "sch_west_1")
            )
        )
        db.planHistoryDao().insertPlanHistories(
            listOf(
                historyEntity("hist_e1", "plan_e1", "admin_east"),
                historyEntity("hist_w1", "plan_w1", "admin_west")
            )
        )
        putRemotePlan("plan_w1", "admin_west", "supwest1")

        // Reads stay isolated to admin_east
        assertEquals(listOf("plan_e1"), monthlyPlanRepository.observeMonthlyPlans().first().map { it.planId })
        assertEquals(emptyList<MonthlyPlan>(), monthlyPlanRepository.observeMonthlyPlans(administrationId = "admin_west").first())
        assertNull(monthlyPlanRepository.observeMonthlyPlanById("plan_w1").first())
        assertEquals(listOf("asg_e1"), planAssignmentRepository.observeAssignments().first().map { it.assignmentId })
        assertEquals(listOf("hist_e1"), planHistoryRepository.observePlanHistory().first().map { it.historyId })

        // Cross-admin refreshes and writes rejected
        assertTrue(monthlyPlanRepository.refreshMonthlyPlans(administrationId = "admin_west").exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(monthlyPlanRepository.fetchMonthlyPlanDetails("plan_w1").exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(planAssignmentRepository.refreshAssignments(administrationId = "admin_west").exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(planHistoryRepository.refreshPlanHistory(administrationId = "admin_west").exceptionOrNull() is PlanRemotePermissionException)

        val crossPlan = MonthlyPlan(
            planId = "plan_w_new",
            month = 11,
            year = 2026,
            administrationId = "admin_west",
            supervisorId = "supwest1",
            status = MonthlyPlanStatus.DRAFT,
            version = 1,
            adminNotes = null,
            createdBy = "mgreast",
            createdAt = 100L,
            updatedAt = 100L
        )
        assertTrue(monthlyPlanRepository.createMonthlyPlan(crossPlan).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(
            monthlyPlanRepository.changeMonthlyPlanStatus(
                planId = "plan_w1",
                expectedAdministrationId = "admin_west",
                targetStatus = MonthlyPlanStatus.IN_PROGRESS,
                expectedVersion = 1
            ).exceptionOrNull() is PlanRemotePermissionException
        )
        assertEquals(0, gateway.runTransactionCalls)
    }

    @Test
    fun scenario3_supervisorIsolation_blocksWritesAndPlanHistory() = runBlocking {
        setAuthenticated("supeast1", "uid_supeast1")

        db.monthlyPlanDao().insertMonthlyPlans(
            listOf(
                planEntity("plan_e1", "admin_east", "supeast1"),
                planEntity("plan_e2", "admin_east", "supeast2"),
                planEntity("plan_w1", "admin_west", "supwest1")
            )
        )
        db.planAssignmentDao().insertAssignments(
            listOf(
                assignmentEntity("asg_e1", "plan_e1", "admin_east", "supeast1"),
                assignmentEntity("asg_e2", "plan_e2", "admin_east", "supeast2"),
                assignmentEntity("asg_w1", "plan_w1", "admin_west", "supwest1")
            )
        )
        db.planHistoryDao().insertPlanHistories(
            listOf(historyEntity("hist_e1", "plan_e1", "admin_east"))
        )

        assertEquals(listOf("plan_e1"), monthlyPlanRepository.observeMonthlyPlans().first().map { it.planId })
        assertNull(monthlyPlanRepository.observeMonthlyPlanById("plan_e2").first())
        assertEquals(listOf("asg_e1"), planAssignmentRepository.observeAssignments().first().map { it.assignmentId })

        // Plan history ALWAYS blocked for supervisor
        assertEquals(emptyList<PlanHistory>(), planHistoryRepository.observePlanHistory().first())
        val historyRefresh = planHistoryRepository.refreshPlanHistory()
        assertTrue(historyRefresh.exceptionOrNull() is PlanRemotePermissionException)
        assertEquals(0, gateway.listHistoryCalls)

        // All writes blocked for supervisor
        val newPlan = MonthlyPlan("plan_s_new", 11, 2026, "admin_east", "supeast1", MonthlyPlanStatus.DRAFT, 1, null, "supeast1", 10L, 10L)
        val newAssignment = PlanAssignment("asg_s_new", "plan_e1", "admin_east", "supeast1", "sch_east_1", 100L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)

        assertTrue(monthlyPlanRepository.createMonthlyPlan(newPlan).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(monthlyPlanRepository.updateMonthlyPlan(newPlan, 1).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(monthlyPlanRepository.changeMonthlyPlanStatus("plan_e1", "admin_east", MonthlyPlanStatus.IN_PROGRESS, 1).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(planAssignmentRepository.createAssignment(newAssignment).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(planAssignmentRepository.updateAssignment(newAssignment, 1).exceptionOrNull() is PlanRemotePermissionException)
        assertEquals(0, gateway.runTransactionCalls)
    }

    @Test
    fun scenario4And5_networkOrServerFailure_preservesExistingLocalRoomRecords() = runBlocking {
        setAuthenticated("gen01", "uid_gen01")

        db.monthlyPlanDao().insertMonthlyPlan(planEntity("plan_cached", "admin_east", "supeast1"))
        db.planAssignmentDao().insertAssignment(assignmentEntity("asg_cached", "plan_cached", "admin_east", "supeast1"))
        db.planHistoryDao().insertPlanHistory(historyEntity("hist_cached", "plan_cached", "admin_east"))

        gateway.listPlansError = FirebaseNetworkException("offline")
        gateway.listAssignmentsError = FirebaseFirestoreException("unavailable", FirebaseFirestoreException.Code.UNAVAILABLE)
        gateway.listHistoryError = FirebaseFirestoreException("denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)

        val planRes = monthlyPlanRepository.refreshMonthlyPlans()
        val asgRes = planAssignmentRepository.refreshAssignments()
        val histRes = planHistoryRepository.refreshPlanHistory()

        assertTrue(planRes.exceptionOrNull() is PlanRemoteNetworkException)
        assertTrue(asgRes.exceptionOrNull() is PlanRemoteNetworkException)
        assertTrue(histRes.exceptionOrNull() is PlanRemotePermissionException)

        assertEquals(listOf("plan_cached"), db.monthlyPlanDao().getAllMonthlyPlans().first().map { it.planId })
        assertEquals(listOf("asg_cached"), db.planAssignmentDao().getAllAssignments().first().map { it.assignmentId })
        assertEquals(listOf("hist_cached"), db.planHistoryDao().getAllPlanHistory().first().map { it.historyId })

        // Network failure during caller profile check also preserves Room data
        gateway.listPlansError = null
        userRemote.fetchCallerError = UserDirectoryNetworkException("no network")
        assertTrue(monthlyPlanRepository.refreshMonthlyPlans().exceptionOrNull() is PlanRemoteNetworkException)
        assertEquals(listOf("plan_cached"), db.monthlyPlanDao().getAllMonthlyPlans().first().map { it.planId })
    }

    @Test
    fun scenario6_scopedRefresh_replacesOnlyRequestedScopeWithoutWipingOtherAdminOrSupervisor() = runBlocking {
        // Seed Room with admin_east (supeast1, supeast2) + admin_west (supwest1)
        db.monthlyPlanDao().insertMonthlyPlans(
            listOf(
                planEntity("plan_e1_keep", "admin_east", "supeast1", month = 9),
                planEntity("plan_e1_stale", "admin_east", "supeast1", month = 10),
                planEntity("plan_e2_other", "admin_east", "supeast2", month = 10),
                planEntity("plan_w1_other", "admin_west", "supwest1", month = 10)
            )
        )
        db.planAssignmentDao().insertAssignments(
            listOf(
                assignmentEntity("asg_e1_stale", "plan_e1_keep", "admin_east", "supeast1", "sch_east_1"),
                assignmentEntity("asg_e2_other_plan", "plan_e2_other", "admin_east", "supeast2", "sch_east_2"),
                assignmentEntity("asg_w1_other_admin", "plan_w1_other", "admin_west", "supwest1", "sch_west_1")
            )
        )
        db.planHistoryDao().insertPlanHistories(
            listOf(
                historyEntity("hist_e1_stale", "plan_e1_keep", "admin_east"),
                historyEntity("hist_e2_other_plan", "plan_e2_other", "admin_east"),
                historyEntity("hist_w1_other_admin", "plan_w1_other", "admin_west")
            )
        )

        // Server currently has only plan_e1_keep for supeast1 in admin_east
        putRemotePlan("plan_e1_keep", "admin_east", "supeast1", month = 9)
        putRemotePlan("plan_e2_other", "admin_east", "supeast2", month = 10)
        putRemotePlan("plan_w1_other", "admin_west", "supwest1", month = 10)
        putRemoteAssignment("asg_e1_fresh", "plan_e1_keep", "admin_east", "supeast1", "sch_east_1")
        putRemoteHistory("hist_e1_fresh", "plan_e1_keep", "admin_east")

        // Scoped refresh as ADMINISTRATION_MANAGER (admin_east) for supervisorId = supeast1
        setAuthenticated("mgreast", "uid_mgreast")
        assertTrue(monthlyPlanRepository.refreshMonthlyPlans(supervisorId = "supeast1").isSuccess)

        val remainingPlanIds = db.monthlyPlanDao().getAllMonthlyPlans().first().map { it.planId }.toSet()
        assertEquals(setOf("plan_e1_keep", "plan_e2_other", "plan_w1_other"), remainingPlanIds)

        // Fetch assignments for plan_e1_keep only -> replaces plan_e1_keep assignments in admin_east, preserves plan_e2_other and admin_west
        assertTrue(planAssignmentRepository.fetchAssignmentsForPlan("plan_e1_keep").isSuccess)
        val remainingAssignmentIds = db.planAssignmentDao().getAllAssignments().first().map { it.assignmentId }.toSet()
        assertEquals(setOf("asg_e1_fresh", "asg_e2_other_plan", "asg_w1_other_admin"), remainingAssignmentIds)

        // Refresh history for plan_e1_keep in admin_east -> preserves plan_e2_other and admin_west history
        assertTrue(planHistoryRepository.refreshPlanHistory(planId = "plan_e1_keep").isSuccess)
        val remainingHistoryIds = db.planHistoryDao().getAllPlanHistory().first().map { it.historyId }.toSet()
        assertEquals(setOf("hist_e1_fresh", "hist_e2_other_plan", "hist_w1_other_admin"), remainingHistoryIds)

        // Refresh admin_east whole administration as GENERAL_ADMIN -> leaves admin_west untouched
        setAuthenticated("gen01", "uid_gen01")
        gateway.plans.remove("plan_e2_other")
        assertTrue(monthlyPlanRepository.refreshMonthlyPlans(administrationId = "admin_east").isSuccess)
        val afterAdminRefresh = db.monthlyPlanDao().getAllMonthlyPlans().first().map { it.planId }.toSet()
        assertEquals(setOf("plan_e1_keep", "plan_w1_other"), afterAdminRefresh)
    }

    @Test
    fun scenario7_incompleteLegacyRecords_readableFromRoomButRejectedOnCloudWrite() = runBlocking {
        setAuthenticated("gen01", "uid_gen01")

        val legacyPlanEntity = planEntity(
            planId = "plan_legacy",
            adminId = "admin_east",
            supervisorId = "supeast1",
            createdBy = null,
            createdAt = null,
            updatedAt = null
        )
        val legacyAssignmentEntity = assignmentEntity(
            assignmentId = "asg_legacy",
            planId = "plan_legacy",
            adminId = null,
            supervisorId = null,
            version = null,
            updatedAt = null
        )
        db.monthlyPlanDao().insertMonthlyPlan(legacyPlanEntity)
        db.planAssignmentDao().insertAssignment(legacyAssignmentEntity)

        val observedPlans = monthlyPlanRepository.observeMonthlyPlans().first()
        assertEquals(1, observedPlans.size)
        val legacyPlan = observedPlans.first()
        assertFalse(legacyPlan.hasCompleteFirestoreFields)
        assertNull(legacyPlan.createdBy)

        val observedAssignments = planAssignmentRepository.observeAssignments().first()
        assertEquals(1, observedAssignments.size)
        val legacyAssignment = observedAssignments.first()
        assertFalse(legacyAssignment.hasCompleteFirestoreFields)

        val createPlanErr = monthlyPlanRepository.createMonthlyPlan(legacyPlan).exceptionOrNull() as? PlanRemoteValidationException
        assertNotNull(createPlanErr)
        assertTrue(PlanValidationError.INCOMPLETE_LEGACY_RECORD in createPlanErr!!.validationErrors)

        val updatePlanErr = monthlyPlanRepository.updateMonthlyPlan(legacyPlan, expectedVersion = 1).exceptionOrNull() as? PlanRemoteValidationException
        assertNotNull(updatePlanErr)
        assertTrue(PlanValidationError.INCOMPLETE_LEGACY_RECORD in updatePlanErr!!.validationErrors)

        val createAsgErr = planAssignmentRepository.createAssignment(legacyAssignment).exceptionOrNull() as? PlanRemoteValidationException
        assertNotNull(createAsgErr)
        assertTrue(PlanValidationError.INCOMPLETE_LEGACY_RECORD in createAsgErr!!.validationErrors)

        val updateAsgErr = planAssignmentRepository.updateAssignment(legacyAssignment, expectedVersion = 1).exceptionOrNull() as? PlanRemoteValidationException
        assertNotNull(updateAsgErr)
        assertTrue(PlanValidationError.INCOMPLETE_LEGACY_RECORD in updateAsgErr!!.validationErrors)

        assertEquals(0, gateway.runTransactionCalls)
    }

    @Test
    fun scenario8_roomUpdatedOnlyAfterCloudSuccess_andCompletedAssignmentCannotBeEdited() = runBlocking {
        setAuthenticated("mgreast", "uid_mgreast")

        val plan = MonthlyPlan(
            planId = "plan_create_1",
            month = 11,
            year = 2026,
            administrationId = "admin_east",
            supervisorId = "supeast1",
            status = MonthlyPlanStatus.DRAFT,
            version = 1,
            adminNotes = null,
            createdBy = "mgreast",
            createdAt = 1_780_000_000_000L,
            updatedAt = 1_780_000_000_000L
        )

        // Force failure on cloud transaction -> Room must remain empty
        gateway.transactionError = FirebaseFirestoreException("aborted", FirebaseFirestoreException.Code.ABORTED)
        val failedCreate = monthlyPlanRepository.createMonthlyPlan(plan)
        assertTrue(failedCreate.exceptionOrNull() is PlanRemoteConflictException)
        assertNull(db.monthlyPlanDao().getMonthlyPlanById("plan_create_1"))

        // Allow cloud transaction to succeed -> Room receives plan with version 1
        gateway.transactionError = null
        val created = monthlyPlanRepository.createMonthlyPlan(plan).getOrThrow()
        assertEquals(1, created.version)
        assertEquals(1, db.monthlyPlanDao().getMonthlyPlanById("plan_create_1")?.version)

        // Status change succeeds -> Room bumped to version 2
        val approved = monthlyPlanRepository.changeMonthlyPlanStatus(
            planId = "plan_create_1",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.APPROVED,
            expectedVersion = 1,
            adminNotes = "معتمدة"
        ).getOrThrow()
        assertEquals(MonthlyPlanStatus.APPROVED, approved.status)
        assertEquals(2, db.monthlyPlanDao().getMonthlyPlanById("plan_create_1")?.version)

        // Version conflict on update -> Room must stay at version 2
        val conflictUpdate = monthlyPlanRepository.updateMonthlyPlan(
            plan = approved.copy(adminNotes = "تعديل متضارب"),
            expectedVersion = 1
        )
        assertTrue(conflictUpdate.exceptionOrNull() is PlanRemoteConflictException)
        assertEquals(2, db.monthlyPlanDao().getMonthlyPlanById("plan_create_1")?.version)
        assertEquals("معتمدة", db.monthlyPlanDao().getMonthlyPlanById("plan_create_1")?.adminNotes)

        // Completed assignment is immutable
        val completedAsg = assignmentEntity(
            assignmentId = "asg_done",
            planId = "plan_create_1",
            adminId = "admin_east",
            supervisorId = "supeast1",
            status = PlanAssignmentStatus.COMPLETED,
            version = 2,
            completedVisitId = "visit_1"
        )
        db.planAssignmentDao().insertAssignment(completedAsg)
        putRemoteAssignment("asg_done", "plan_create_1", "admin_east", "supeast1", "sch_east_1", status = PlanAssignmentStatus.COMPLETED, version = 2, completedVisitId = "visit_1")

        val editCompletedAttempt = PlanAssignment(
            assignmentId = "asg_done",
            planId = "plan_create_1",
            administrationId = "admin_east",
            supervisorId = "supeast1",
            schoolId = "sch_east_2",
            targetDate = 1_795_000_000_000L,
            status = PlanAssignmentStatus.UPCOMING,
            version = 2,
            completedVisitId = null,
            updatedAt = 1_785_000_000_000L
        )
        val completedErr = planAssignmentRepository.updateAssignment(editCompletedAttempt, expectedVersion = 2)
            .exceptionOrNull() as? PlanRemoteValidationException
        assertNotNull(completedErr)
        assertTrue(PlanValidationError.COMPLETED_ASSIGNMENT_IMMUTABLE in completedErr!!.validationErrors)
        assertEquals(PlanAssignmentStatus.COMPLETED, db.planAssignmentDao().getAssignmentById("asg_done")?.status)
    }

    @Test
    fun scenario9_blockedOrUnauthenticatedSessions_areRejectedAcrossAllReposAndFlows() = runBlocking {
        db.monthlyPlanDao().insertMonthlyPlan(planEntity("plan_e1", "admin_east", "supeast1"))
        db.planAssignmentDao().insertAssignment(assignmentEntity("asg_e1", "plan_e1", "admin_east", "supeast1"))
        db.planHistoryDao().insertPlanHistory(historyEntity("hist_e1", "plan_e1", "admin_east"))

        for (reason in listOf(
            AuthSessionReadBlockReason.UNAUTHENTICATED,
            AuthSessionReadBlockReason.PENDING_VERIFICATION,
            AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS
        )) {
            sessionSnapshot = AuthSessionSnapshot.Blocked(reason)

            assertEquals(emptyList<MonthlyPlan>(), monthlyPlanRepository.observeMonthlyPlans().first())
            assertNull(monthlyPlanRepository.observeMonthlyPlanById("plan_e1").first())
            assertEquals(emptyList<PlanAssignment>(), planAssignmentRepository.observeAssignments().first())
            assertEquals(emptyList<PlanHistory>(), planHistoryRepository.observePlanHistory().first())

            assertTrue(monthlyPlanRepository.refreshMonthlyPlans().exceptionOrNull() is PlanRemotePermissionException)
            assertTrue(monthlyPlanRepository.fetchMonthlyPlanDetails("plan_e1").exceptionOrNull() is PlanRemotePermissionException)
            assertTrue(planAssignmentRepository.refreshAssignments().exceptionOrNull() is PlanRemotePermissionException)
            assertTrue(planAssignmentRepository.fetchAssignmentsForPlan("plan_e1").exceptionOrNull() is PlanRemotePermissionException)
            assertTrue(planHistoryRepository.refreshPlanHistory().exceptionOrNull() is PlanRemotePermissionException)
        }
    }

    @Test
    fun scenario10_preventsStaleLocalRoomRoleEscalationAndUpdatesDeactivatedCaller() = runBlocking {
        // Local Room caches emp01 as GENERAL_ADMIN, while Firestore Source.SERVER says SUPERVISOR in admin_east
        setAuthenticated("emp01", "uid_emp01")
        db.userDao().insertUser(
            UserEntity(
                employeeId = "emp01",
                uid = "uid_emp01",
                fullName = "مستخدم تغير دوره",
                role = UserRole.GENERAL_ADMIN.name,
                administrationId = "ALL",
                specialization = null,
                phone = null,
                internalEmail = "emp.emp01@system.internal",
                isActive = true,
                isApproved = true,
                createdAt = 100L
            )
        )
        gateway.users["emp01"] = RemoteUserSnapshotData(
            exists = true,
            uid = "uid_emp01",
            employeeId = "emp01",
            fullName = "مستخدم تغير دوره",
            roleRaw = UserRole.SUPERVISOR.name,
            administrationId = "admin_east",
            specialization = null,
            phone = null,
            internalEmail = "emp.emp01@system.internal",
            isActive = true,
            isApproved = true,
            rawCreatedAt = tsBase
        )

        // Seed Room with another supervisor's plan & west plan
        db.monthlyPlanDao().insertMonthlyPlans(
            listOf(
                planEntity("plan_e2", "admin_east", "supeast2"),
                planEntity("plan_w1", "admin_west", "supwest1")
            )
        )
        putRemotePlan("plan_emp01", "admin_east", "emp01")
        putRemotePlan("plan_e2", "admin_east", "supeast2")
        putRemotePlan("plan_w1", "admin_west", "supwest1")

        // Attempting history refresh fails immediately based on server role, and Room user is synced to SUPERVISOR
        val histAttempt = planHistoryRepository.refreshPlanHistory()
        assertTrue(histAttempt.exceptionOrNull() is PlanRemotePermissionException)
        assertEquals(UserRole.SUPERVISOR.name, db.userDao().getUser("emp01")?.role)

        // Refreshing monthly plans replaces only emp01's own scope and preserves plan_e2 and plan_w1!
        assertTrue(monthlyPlanRepository.refreshMonthlyPlans().isSuccess)
        val plansInRoom = db.monthlyPlanDao().getAllMonthlyPlans().first().map { it.planId }.toSet()
        assertEquals(setOf("plan_emp01", "plan_e2", "plan_w1"), plansInRoom)
        assertEquals(listOf("plan_emp01"), monthlyPlanRepository.observeMonthlyPlans().first().map { it.planId })

        // Deactivation on server flips Room flags to inactive and immediately blanks all reactive Flows
        gateway.users["emp01"] = gateway.users["emp01"]!!.copy(isActive = false)
        assertTrue(monthlyPlanRepository.refreshMonthlyPlans().exceptionOrNull() is PlanRemotePermissionException)
        assertFalse(db.userDao().getUser("emp01")!!.isActive)
        assertEquals(emptyList<MonthlyPlan>(), monthlyPlanRepository.observeMonthlyPlans().first())

        // Fails closed when userRemoteDataSource is null
        val noUserRemoteRepo = MonthlyPlanRepositoryImpl(
            monthlyPlanDao = db.monthlyPlanDao(),
            userDao = db.userDao(),
            authSessionProvider = authSessionProvider,
            monthlyPlanRemoteDataSource = MonthlyPlanRemoteDataSource(gateway, authSessionProvider),
            userRemoteDataSource = null
        )
        assertTrue(noUserRemoteRepo.refreshMonthlyPlans().exceptionOrNull() is PlanRemotePermissionException)
    }

    @Test
    fun scenario11_supervisionRepositoryCompatibility_andAppContainerUseCaseWiring() = runBlocking {
        setAuthenticated("gen01", "uid_gen01")

        var activeListener: ((String?) -> Unit)? = null
        val fakeListenable = object : AuthStateListenable {
            override fun addAuthStateListener(listener: (String?) -> Unit): AutoCloseable {
                activeListener = listener
                return AutoCloseable { activeListener = null }
            }
        }
        val fakeBackendClient = object : AuthBackendClient {
            override var currentUser: AuthBackendUser? =
                AuthBackendUser("uid_gen01", "emp.gen01@system.internal")

            override suspend fun signInWithEmailAndPassword(email: String, password: String): AuthBackendUser? =
                currentUser

            override fun signOut() {
                currentUser = null
                activeListener?.invoke(null)
            }
        }

        val container = AppContainer(
            context = context,
            customDatabase = db,
            customAuthStateListenable = fakeListenable,
            customAuthBackendClient = fakeBackendClient,
            customUserRemoteDataSource = userRemote,
            customMonthlyPlanRemoteDataSource = MonthlyPlanRemoteDataSource(gateway, authSessionProvider),
            customPlanAssignmentRemoteDataSource = PlanAssignmentRemoteDataSource(gateway, authSessionProvider),
            customPlanHistoryRemoteDataSource = PlanHistoryRemoteDataSource(gateway, authSessionProvider)
        )
        // Mark session tracker active for uid_gen01 inside AppContainer
        container.sessionTracker
        activeListener?.invoke("uid_gen01")

        try {
            // Verify singleton repository and usecase instances
            assertSame(container.monthlyPlanRepository, container.monthlyPlanRepository)
            assertSame(container.planAssignmentRepository, container.planAssignmentRepository)
            assertSame(container.planHistoryRepository, container.planHistoryRepository)

            val newPlan = MonthlyPlan(
                planId = "plan_uc_1",
                month = 12,
                year = 2026,
                administrationId = "admin_east",
                supervisorId = "supeast1",
                status = MonthlyPlanStatus.DRAFT,
                version = 1,
                adminNotes = "ملاحظة أولية",
                createdBy = "gen01",
                createdAt = 1_780_000_000_000L,
                updatedAt = 1_780_000_000_000L
            )
            assertTrue(container.createMonthlyPlanUseCase(newPlan).isSuccess)

            val updatedPlan = container.updateMonthlyPlanUseCase(
                plan = newPlan.copy(adminNotes = "ملاحظة محدثة"),
                expectedVersion = 1
            ).getOrThrow()
            assertEquals(2, updatedPlan.version)

            val approvedPlan = container.changeMonthlyPlanStatusUseCase(
                planId = "plan_uc_1",
                expectedAdministrationId = "admin_east",
                targetStatus = MonthlyPlanStatus.APPROVED,
                expectedVersion = 2
            ).getOrThrow()
            assertEquals(MonthlyPlanStatus.APPROVED, approvedPlan.status)
            assertEquals(3, approvedPlan.version)

            val newAsg = PlanAssignment(
                assignmentId = "asg_uc_1",
                planId = "plan_uc_1",
                administrationId = "admin_east",
                supervisorId = "supeast1",
                schoolId = "sch_east_1",
                targetDate = 1_792_000_000_000L,
                status = PlanAssignmentStatus.UPCOMING,
                version = 1,
                completedVisitId = null,
                updatedAt = 1_780_000_000_000L
            )
            assertTrue(container.createPlanAssignmentUseCase(newAsg).isSuccess)
            val updatedAsg = container.updatePlanAssignmentUseCase(
                assignment = newAsg.copy(schoolId = "sch_east_2"),
                expectedVersion = 1
            ).getOrThrow()
            assertEquals(2, updatedAsg.version)

            assertTrue(container.refreshPlanHistoryUseCase(planId = "plan_uc_1").isSuccess)
            assertEquals(5, container.observePlanHistoryUseCase(planId = "plan_uc_1").first().size)
            assertEquals(1, container.observeMonthlyPlansUseCase("admin_east").first().size)
            assertEquals("plan_uc_1", container.observeMonthlyPlanByIdUseCase("plan_uc_1").first()?.planId)
            assertEquals(1, container.observePlanAssignmentsUseCase(planId = "plan_uc_1").first().size)
            assertTrue(container.refreshMonthlyPlansUseCase().isSuccess)
            assertTrue(container.refreshPlanAssignmentsUseCase().isSuccess)
            assertEquals(1, container.fetchPlanAssignmentsForPlanUseCase("plan_uc_1").getOrThrow().size)
            assertEquals("plan_uc_1", container.fetchMonthlyPlanDetailsUseCase("plan_uc_1").getOrThrow()?.planId)

            // Existing SupervisionRepository.getMonthlyPlans remains intact and functional
            assertEquals(listOf("plan_uc_1"), supervisionRepository.getMonthlyPlans("admin_east").first().map { it.planId })
        } finally {
            container.dispose()
        }
    }
}
