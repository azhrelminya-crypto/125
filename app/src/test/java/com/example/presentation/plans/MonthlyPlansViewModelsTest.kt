package com.example.presentation.plans

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AdministrationEntity
import com.example.data.local.AppDatabase
import com.example.data.local.MonthlyPlanEntity
import com.example.data.local.PlanAssignmentEntity
import com.example.data.local.PlanHistoryEntity
import com.example.data.local.SchoolEntity
import com.example.data.local.UserEntity
import com.example.data.remote.MonthlyPlanRemoteDataSource
import com.example.data.remote.PlanAssignmentRemoteDataSource
import com.example.data.remote.PlanFirestoreGateway
import com.example.data.remote.PlanHistoryRemoteDataSource
import com.example.data.remote.PlanTransactionScope
import com.example.data.remote.RawAdministrationReference
import com.example.data.remote.RawMonthlyPlanDocument
import com.example.data.remote.RawPlanAssignmentDocument
import com.example.data.remote.RawPlanHistoryDocument
import com.example.data.remote.RawSchoolReference
import com.example.data.remote.RemoteSchoolServerMetadata
import com.example.data.remote.SchoolFirestoreGateway
import com.example.data.remote.SchoolRemoteDataSource
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.repository.MonthlyPlanRepositoryImpl
import com.example.data.repository.PlanAssignmentRepositoryImpl
import com.example.data.repository.PlanHistoryRepositoryImpl
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.PlanHistory
import com.example.domain.model.School
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.usecase.ChangeMonthlyPlanStatusUseCase
import com.example.domain.usecase.CreateMonthlyPlanUseCase
import com.example.domain.usecase.CreatePlanAssignmentUseCase
import com.example.domain.usecase.FetchPlanAssignmentsForPlanUseCase
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.ObserveMonthlyPlanByIdUseCase
import com.example.domain.usecase.ObserveMonthlyPlansUseCase
import com.example.domain.usecase.ObservePlanAssignmentsUseCase
import com.example.domain.usecase.ObservePlanHistoryUseCase
import com.example.domain.usecase.RefreshMonthlyPlansUseCase
import com.example.domain.usecase.RefreshPlanHistoryUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.UpdateMonthlyPlanUseCase
import com.example.domain.usecase.UpdatePlanAssignmentUseCase
import com.example.security.RemoteUserSnapshotData
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MonthlyPlansViewModelsTest {

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var context: Context
    private lateinit var db: AppDatabase

    private val now = System.currentTimeMillis()
    private val nowTs = Timestamp(Date(now))

    private var sessionSnapshot: AuthSessionSnapshot =
        AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)

    private val testAuthSessionProvider = object : AuthSessionProvider {
        override fun getCurrentSession(): AuthenticatedAuthSession? {
            return (sessionSnapshot as? AuthSessionSnapshot.Authenticated)?.session
        }

        override fun getSessionSnapshot(): AuthSessionSnapshot = sessionSnapshot
    }

    private class FakePlanFirestoreGateway : PlanFirestoreGateway {
        val users = mutableMapOf<String, RemoteUserSnapshotData>()
        val administrations = mutableMapOf<String, RawAdministrationReference>()
        val schools = mutableMapOf<String, RawSchoolReference>()
        val plans = linkedMapOf<String, RawMonthlyPlanDocument>()
        val assignments = linkedMapOf<String, RawPlanAssignmentDocument>()
        val histories = linkedMapOf<String, RawPlanHistoryDocument>()

        var listPlansError: Throwable? = null
        var listAssignmentsError: Throwable? = null
        var listHistoryError: Throwable? = null
        var runTransactionError: Throwable? = null
        var callerProfileReads: Int = 0

        var delayMillis: Long = 0L

        override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData {
            callerProfileReads++
            return users[employeeId] ?: RemoteUserSnapshotData(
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

        override suspend fun getMonthlyPlanDocument(planId: String): RawMonthlyPlanDocument? {
            return plans[planId]
        }

        override suspend fun listMonthlyPlanDocuments(
            administrationId: String?,
            supervisorId: String?
        ): List<RawMonthlyPlanDocument> {
            if (delayMillis > 0) delay(delayMillis)
            listPlansError?.let { throw it }
            return plans.values.filter { doc ->
                (administrationId == null || doc.administrationId == administrationId) &&
                    (supervisorId == null || doc.supervisorId == supervisorId)
            }
        }

        override suspend fun getPlanAssignmentDocument(assignmentId: String): RawPlanAssignmentDocument? {
            return assignments[assignmentId]
        }

        override suspend fun listPlanAssignmentDocuments(
            planId: String?,
            administrationId: String?,
            supervisorId: String?
        ): List<RawPlanAssignmentDocument> {
            if (delayMillis > 0) delay(delayMillis)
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
            if (delayMillis > 0) delay(delayMillis)
            listHistoryError?.let { throw it }
            return histories.values.filter { doc ->
                (planId == null || doc.planId == planId) &&
                    (administrationId == null || doc.administrationId == administrationId)
            }
        }

        var serverClockMillis: Long = 1_785_000_000_000L

        private fun resolveTimestamp(raw: Any?): Any? {
            return if (raw == com.google.firebase.firestore.FieldValue.serverTimestamp()) {
                serverClockMillis += 1000L
                Timestamp(Date(serverClockMillis))
            } else {
                raw
            }
        }

        override suspend fun <T> runTransaction(block: (PlanTransactionScope) -> T): T {
            if (delayMillis > 0) delay(delayMillis)
            runTransactionError?.let { throw it }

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
                    return users[employeeId] ?: RemoteUserSnapshotData(
                        exists = false, uid = null, employeeId = null, fullName = null, roleRaw = null,
                        administrationId = null, specialization = null, phone = null, internalEmail = null,
                        isActive = null, isApproved = null, rawCreatedAt = null
                    )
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
                    stagedPlans[planId] = prev.copy(
                        monthRaw = data["month"] ?: prev.monthRaw,
                        yearRaw = data["year"] ?: prev.yearRaw,
                        supervisorId = (data["supervisorId"] as? String) ?: prev.supervisorId,
                        status = (data["status"] as? String) ?: prev.status,
                        versionRaw = data["version"] ?: prev.versionRaw,
                        hasAdminNotesField = if (data.containsKey("adminNotes")) true else prev.hasAdminNotesField,
                        adminNotesRaw = if (data.containsKey("adminNotes")) data["adminNotes"] else prev.adminNotesRaw,
                        rawUpdatedAt = resolveTimestamp(data["updatedAt"])
                    )
                }

                override fun setPlanAssignment(assignmentId: String, data: Map<String, Any>) {
                    stagedAssignments[assignmentId] = RawPlanAssignmentDocument(
                        documentId = assignmentId,
                        assignmentId = data["assignmentId"] as? String,
                        planId = data["planId"] as? String,
                        schoolId = data["schoolId"] as? String,
                        supervisorId = data["supervisorId"] as? String,
                        administrationId = data["administrationId"] as? String,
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
                        hasCompletedVisitIdField = if (data.containsKey("completedVisitId")) true else prev.hasCompletedVisitIdField,
                        completedVisitIdRaw = if (data.containsKey("completedVisitId")) data["completedVisitId"] else prev.completedVisitIdRaw,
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
            }

            val result = block(scope)
            plans.clear(); plans.putAll(stagedPlans)
            assignments.clear(); assignments.putAll(stagedAssignments)
            histories.clear(); histories.putAll(stagedHistories)
            return result
        }
    }

    private class FakeUserDirectoryRemoteSource(
        private val gateway: FakePlanFirestoreGateway
    ) : UserDirectoryRemoteSource {
        override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> {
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

    private lateinit var fakePlanGateway: FakePlanFirestoreGateway
    private lateinit var userRemote: FakeUserDirectoryRemoteSource
    private lateinit var planRemoteDataSource: MonthlyPlanRemoteDataSource
    private lateinit var assignmentRemoteDataSource: PlanAssignmentRemoteDataSource
    private lateinit var historyRemoteDataSource: PlanHistoryRemoteDataSource

    private lateinit var planRepo: MonthlyPlanRepositoryImpl
    private lateinit var assignmentRepo: PlanAssignmentRepositoryImpl
    private lateinit var historyRepo: PlanHistoryRepositoryImpl
    private lateinit var userRepo: UserRepositoryImpl
    private lateinit var supervisionRepo: SupervisionRepositoryImpl

    // UseCases
    private lateinit var observeMonthlyPlansUseCase: ObserveMonthlyPlansUseCase
    private lateinit var observeMonthlyPlanByIdUseCase: ObserveMonthlyPlanByIdUseCase
    private lateinit var refreshMonthlyPlansUseCase: RefreshMonthlyPlansUseCase
    private lateinit var createMonthlyPlanUseCase: CreateMonthlyPlanUseCase
    private lateinit var updateMonthlyPlanUseCase: UpdateMonthlyPlanUseCase
    private lateinit var changeMonthlyPlanStatusUseCase: ChangeMonthlyPlanStatusUseCase

    private lateinit var observePlanAssignmentsUseCase: ObservePlanAssignmentsUseCase
    private lateinit var fetchPlanAssignmentsForPlanUseCase: FetchPlanAssignmentsForPlanUseCase
    private lateinit var createPlanAssignmentUseCase: CreatePlanAssignmentUseCase
    private lateinit var updatePlanAssignmentUseCase: UpdatePlanAssignmentUseCase

    private lateinit var observePlanHistoryUseCase: ObservePlanHistoryUseCase
    private lateinit var refreshPlanHistoryUseCase: RefreshPlanHistoryUseCase

    private lateinit var getAdministrationsUseCase: GetAdministrationsUseCase
    private lateinit var getUsersUseCase: GetUsersUseCase
    private lateinit var getSchoolsUseCase: GetSchoolsUseCase

    // Test Users with valid internal emails conforming to emp.<id>@system.internal
    private val adminUser = User(
        uid = "uid_gen01",
        employeeId = "gen01",
        fullName = "المدير العام",
        role = UserRole.GENERAL_ADMIN,
        administrationId = "ALL",
        specialization = null,
        phone = "0100000001",
        internalEmail = "emp.gen01@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now
    )

    private val managerUser = User(
        uid = "uid_mgreast",
        employeeId = "mgreast",
        fullName = "مدير إدارة شرق",
        role = UserRole.ADMINISTRATION_MANAGER,
        administrationId = "admin_east",
        specialization = null,
        phone = "0100000002",
        internalEmail = "emp.mgreast@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now
    )

    private val supervisorUser = User(
        uid = "uid_supeast1",
        employeeId = "supeast1",
        fullName = "موجه شرق الأول",
        role = UserRole.SUPERVISOR,
        administrationId = "admin_east",
        specialization = "لغة عربية",
        phone = "0100000003",
        internalEmail = "emp.supeast1@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now
    )

    private val supervisorWestUser = User(
        uid = "uid_supwest1",
        employeeId = "supwest1",
        fullName = "موجه غرب الأول",
        role = UserRole.SUPERVISOR,
        administrationId = "admin_west",
        specialization = "رياضيات",
        phone = "0100000004",
        internalEmail = "emp.supwest1@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now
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

        fakePlanGateway = FakePlanFirestoreGateway()
        userRemote = FakeUserDirectoryRemoteSource(fakePlanGateway)

        planRemoteDataSource = MonthlyPlanRemoteDataSource(fakePlanGateway, testAuthSessionProvider)
        assignmentRemoteDataSource = PlanAssignmentRemoteDataSource(fakePlanGateway, testAuthSessionProvider)
        historyRemoteDataSource = PlanHistoryRemoteDataSource(fakePlanGateway, testAuthSessionProvider)

        userRepo = UserRepositoryImpl(
            userDao = db.userDao(),
            authSessionProvider = testAuthSessionProvider,
            userRemoteDataSource = userRemote
        )

        supervisionRepo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = testAuthSessionProvider
        )

        planRepo = MonthlyPlanRepositoryImpl(
            monthlyPlanDao = db.monthlyPlanDao(),
            userDao = db.userDao(),
            authSessionProvider = testAuthSessionProvider,
            monthlyPlanRemoteDataSource = planRemoteDataSource,
            userRemoteDataSource = userRemote
        )

        assignmentRepo = PlanAssignmentRepositoryImpl(
            planAssignmentDao = db.planAssignmentDao(),
            userDao = db.userDao(),
            authSessionProvider = testAuthSessionProvider,
            planAssignmentRemoteDataSource = assignmentRemoteDataSource,
            userRemoteDataSource = userRemote
        )

        historyRepo = PlanHistoryRepositoryImpl(
            planHistoryDao = db.planHistoryDao(),
            userDao = db.userDao(),
            authSessionProvider = testAuthSessionProvider,
            planHistoryRemoteDataSource = historyRemoteDataSource,
            userRemoteDataSource = userRemote
        )

        runBlocking {
            listOf(adminUser, managerUser, supervisorUser, supervisorWestUser).forEach { u ->
                db.userDao().insertUser(
                    UserEntity(
                        employeeId = u.employeeId,
                        uid = u.uid,
                        fullName = u.fullName,
                        role = u.role.name,
                        administrationId = u.administrationId,
                        specialization = u.specialization,
                        phone = u.phone,
                        internalEmail = u.internalEmail,
                        isActive = u.isActive,
                        isApproved = u.isApproved,
                        createdAt = u.createdAt
                    )
                )
                fakePlanGateway.users[u.employeeId] = RemoteUserSnapshotData(
                    exists = true,
                    uid = u.uid,
                    employeeId = u.employeeId,
                    fullName = u.fullName,
                    roleRaw = u.role.name,
                    administrationId = u.administrationId,
                    specialization = u.specialization,
                    phone = u.phone,
                    internalEmail = u.internalEmail,
                    isActive = u.isActive,
                    isApproved = u.isApproved,
                    rawCreatedAt = nowTs
                )
            }

            db.supervisionDao().insertAdministration(
                AdministrationEntity("admin_east", "إدارة شرق التعليمية", "مدير شرق", "info@east.gov.eg", true)
            )
            db.supervisionDao().insertAdministration(
                AdministrationEntity("admin_west", "إدارة غرب التعليمية", "مدير غرب", "info@west.gov.eg", true)
            )
            fakePlanGateway.administrations["admin_east"] = RawAdministrationReference(true, "admin_east", true)
            fakePlanGateway.administrations["admin_west"] = RawAdministrationReference(true, "admin_west", true)

            db.supervisionDao().insertSchool(
                SchoolEntity("sch_east_1", "مدرسة النور شرق", "ابتدائي", "admin_east", "شارع التحرير", 30.0, 31.0, true)
            )
            db.supervisionDao().insertSchool(
                SchoolEntity("sch_east_2", "مدرسة الفتح شرق", "إعدادي", "admin_east", "شارع الجمهورية", 30.1, 31.1, true)
            )
            fakePlanGateway.schools["sch_east_1"] = RawSchoolReference(true, "sch_east_1", "admin_east", true)
            fakePlanGateway.schools["sch_east_2"] = RawSchoolReference(true, "sch_east_2", "admin_east", true)
        }

        observeMonthlyPlansUseCase = ObserveMonthlyPlansUseCase(planRepo)
        observeMonthlyPlanByIdUseCase = ObserveMonthlyPlanByIdUseCase(planRepo)
        refreshMonthlyPlansUseCase = RefreshMonthlyPlansUseCase(planRepo)
        createMonthlyPlanUseCase = CreateMonthlyPlanUseCase(planRepo)
        updateMonthlyPlanUseCase = UpdateMonthlyPlanUseCase(planRepo)
        changeMonthlyPlanStatusUseCase = ChangeMonthlyPlanStatusUseCase(planRepo)

        observePlanAssignmentsUseCase = ObservePlanAssignmentsUseCase(assignmentRepo)
        fetchPlanAssignmentsForPlanUseCase = FetchPlanAssignmentsForPlanUseCase(assignmentRepo)
        createPlanAssignmentUseCase = CreatePlanAssignmentUseCase(assignmentRepo)
        updatePlanAssignmentUseCase = UpdatePlanAssignmentUseCase(assignmentRepo)

        observePlanHistoryUseCase = ObservePlanHistoryUseCase(historyRepo)
        refreshPlanHistoryUseCase = RefreshPlanHistoryUseCase(historyRepo)

        getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepo)
        getUsersUseCase = GetUsersUseCase(userRepo)
        getSchoolsUseCase = GetSchoolsUseCase(supervisionRepo)

        setSessionUser(adminUser)
    }

    private fun setSessionUser(user: User) {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession(
                uid = user.uid,
                email = user.internalEmail,
                sessionEpoch = 1L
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
        adminNotes: String? = null,
        createdBy: String = "gen01"
    ) {
        fakePlanGateway.plans[planId] = RawMonthlyPlanDocument(
            documentId = planId,
            planId = planId,
            monthRaw = month,
            yearRaw = year,
            administrationId = adminId,
            supervisorId = supervisorId,
            status = status,
            versionRaw = version,
            hasAdminNotesField = adminNotes != null,
            adminNotesRaw = adminNotes,
            createdBy = createdBy,
            rawCreatedAt = nowTs,
            rawUpdatedAt = nowTs
        )
    }

    private fun putRemoteAssignment(
        assignmentId: String,
        planId: String,
        adminId: String,
        supervisorId: String,
        schoolId: String,
        targetDate: Long,
        status: String = PlanAssignmentStatus.UPCOMING,
        version: Int = 1,
        completedVisitId: String? = null
    ) {
        fakePlanGateway.assignments[assignmentId] = RawPlanAssignmentDocument(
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
            rawUpdatedAt = nowTs
        )
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    // -------------------------------------------------------------------------
    // 1. GENERAL_ADMIN Tests
    // -------------------------------------------------------------------------
    @Test
    fun testGeneralAdminCanManageAllAdministrationsAndTransitions() = runTest {
        setSessionUser(adminUser)
        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser,
            initialAdministrationFilter = null
        )
        advanceUntilIdle()

        vm.setAdministrationFilter("admin_east")
        assertEquals("admin_east", vm.uiState.value.selectedAdministrationFilter)

        vm.setAdministrationFilter(null)
        assertNull(vm.uiState.value.selectedAdministrationFilter)

        vm.openCreateDialog()
        assertTrue(vm.uiState.value.isCreateDialogVisible)

        vm.onCreatePlanIdChange("plan_east_01")
        vm.onCreateMonthChange(10)
        vm.onCreateYearChange(2026)
        vm.onCreateAdministrationChange("admin_east")
        vm.onCreateSupervisorChange("supeast1")
        vm.onCreateStatusChange(MonthlyPlanStatus.DRAFT)
        vm.onCreateAdminNotesChange("خطة الفصل الدراسي الأول")

        vm.submitCreatePlan()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isCreateDialogVisible)
        assertNotNull(vm.uiState.value.successMessage)
        assertNull(vm.uiState.value.createFormError)

        val created = vm.uiState.value.plans.find { it.planId == "plan_east_01" }
        assertNotNull(created)
        assertEquals(MonthlyPlanStatus.DRAFT, created?.status)
        assertEquals("admin_east", created?.administrationId)

        vm.openChangeStatusDialog(created!!)
        assertTrue(vm.uiState.value.isChangeStatusDialogVisible)
        vm.onTargetStatusSelected(MonthlyPlanStatus.PENDING_APPROVAL)
        vm.onStatusAdminNotesChange("تم تقديم الخطة للاعتماد")
        vm.submitChangePlanStatus()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isChangeStatusDialogVisible)
        val updated = vm.uiState.value.plans.find { it.planId == "plan_east_01" }
        assertEquals(MonthlyPlanStatus.PENDING_APPROVAL, updated?.status)
    }

    // -------------------------------------------------------------------------
    // 2. ADMINISTRATION_MANAGER Tests
    // -------------------------------------------------------------------------
    @Test
    fun testAdministrationManagerLockedToTheirAdministration() = runTest {
        setSessionUser(managerUser)
        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = managerUser,
            initialAdministrationFilter = managerUser.administrationId
        )
        advanceUntilIdle()

        assertEquals("admin_east", vm.uiState.value.selectedAdministrationFilter)

        vm.setAdministrationFilter("admin_west")
        assertEquals("admin_east", vm.uiState.value.selectedAdministrationFilter)

        vm.openCreateDialog()
        assertEquals("admin_east", vm.uiState.value.createPlanAdministrationId)

        vm.onCreateAdministrationChange("admin_west")
        assertEquals("admin_east", vm.uiState.value.createPlanAdministrationId)

        vm.onCreatePlanIdChange("plan_mgr_east_01")
        vm.onCreateMonthChange(11)
        vm.onCreateYearChange(2026)
        vm.onCreateSupervisorChange("supeast1")
        vm.onCreateAdminNotesChange("ملاحظات مدير إدارة شرق")
        vm.submitCreatePlan()
        advanceUntilIdle()

        assertNotNull(vm.uiState.value.successMessage)
        val plan = vm.uiState.value.plans.find { it.planId == "plan_mgr_east_01" }
        assertNotNull(plan)
        assertEquals("admin_east", plan?.administrationId)
    }

    // -------------------------------------------------------------------------
    // 3. SUPERVISOR View-Only & Restrictions Tests
    // -------------------------------------------------------------------------
    @Test
    fun testSupervisorRestrictedToViewOnlyAndCannotPerformAdministrativeActions() = runTest {
        setSessionUser(supervisorUser)

        runBlocking {
            putRemotePlan("plan_sup_east", "admin_east", "supeast1")
            putRemotePlan("plan_sup_west", "admin_west", "supwest1")
            db.monthlyPlanDao().insertMonthlyPlans(listOf(
                MonthlyPlanEntity(
                    planId = "plan_sup_east",
                    month = 10,
                    year = 2026,
                    administrationId = "admin_east",
                    supervisorId = "supeast1",
                    status = MonthlyPlanStatus.APPROVED,
                    version = 1,
                    adminNotes = null,
                    createdBy = "gen01",
                    createdAt = now,
                    updatedAt = now
                ),
                MonthlyPlanEntity(
                    planId = "plan_sup_west",
                    month = 10,
                    year = 2026,
                    administrationId = "admin_west",
                    supervisorId = "supwest1",
                    status = MonthlyPlanStatus.APPROVED,
                    version = 1,
                    adminNotes = null,
                    createdBy = "gen01",
                    createdAt = now,
                    updatedAt = now
                )
            ))
        }

        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = supervisorUser,
            initialAdministrationFilter = supervisorUser.administrationId
        )
        advanceUntilIdle()

        assertEquals("admin_east", vm.uiState.value.selectedAdministrationFilter)
        assertEquals("supeast1", vm.uiState.value.selectedSupervisorFilter)

        val visiblePlans = vm.uiState.value.plans
        assertEquals(1, visiblePlans.size)
        assertEquals("plan_sup_east", visiblePlans.first().planId)

        vm.onCreatePlanIdChange("plan_hack_01")
        vm.submitCreatePlan()
        advanceUntilIdle()
        assertNull(db.monthlyPlanDao().getMonthlyPlanById("plan_hack_01"))

        vm.openChangeStatusDialog(visiblePlans.first())
        vm.onTargetStatusSelected(MonthlyPlanStatus.COMPLETED)
        vm.submitChangePlanStatus()
        advanceUntilIdle()
        assertEquals(MonthlyPlanStatus.APPROVED, db.monthlyPlanDao().getMonthlyPlanById("plan_sup_east")?.status)
    }

    // -------------------------------------------------------------------------
    // 4. Plan Assignments ViewModel Tests (Add, Edit, Validations, Supervisor Block)
    // -------------------------------------------------------------------------
    @Test
    fun testPlanAssignmentsManagementAndSupervisorBlocked() = runTest {
        setSessionUser(managerUser)
        putRemotePlan("plan_east_01", "admin_east", "supeast1", status = MonthlyPlanStatus.APPROVED)

        val asgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            currentUser = managerUser,
            planId = "plan_east_01",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 10,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED
        )
        advanceUntilIdle()

        asgVm.openCreateDialog()
        assertTrue(asgVm.uiState.value.isCreateDialogVisible)

        asgVm.onCreateAssignmentIdChange("asg_001")
        asgVm.onCreateSchoolIdChange("sch_east_1")
        val targetDate = Date(126, 9, 15).time
        asgVm.onCreateTargetDateChange(targetDate)
        asgVm.onCreateStatusChange(PlanAssignmentStatus.UPCOMING)

        asgVm.submitCreateAssignment()
        advanceUntilIdle()

        assertNotNull(asgVm.uiState.value.successMessage)
        assertFalse(asgVm.uiState.value.isCreateDialogVisible)
        assertEquals(1, asgVm.uiState.value.assignments.size)
        assertEquals("asg_001", asgVm.uiState.value.assignments.first().assignmentId)

        val supervisorAsgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            currentUser = supervisorUser,
            planId = "plan_east_01",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 10,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED
        )
        advanceUntilIdle()

        supervisorAsgVm.openCreateDialog()
        assertFalse(supervisorAsgVm.uiState.value.isCreateDialogVisible)
        assertEquals("الموجه لا يملك صلاحية إضافة تكليفات.", supervisorAsgVm.uiState.value.errorMessage)

        supervisorAsgVm.openEditDialog(asgVm.uiState.value.assignments.first())
        assertFalse(supervisorAsgVm.uiState.value.isEditDialogVisible)
        assertEquals("الموجه لا يملك صلاحية تعديل التكليفات.", supervisorAsgVm.uiState.value.errorMessage)
    }

    // -------------------------------------------------------------------------
    // 5. Plan History ViewModel Tests (Supervisor Block & Cross-Admin Block)
    // -------------------------------------------------------------------------
    @Test
    fun testSupervisorStrictlyBlockedFromPlanHistoryEvenWhenRoomHasLocalRecords() = runTest {
        setSessionUser(supervisorUser)

        runBlocking {
            db.planHistoryDao().insertPlanHistories(listOf(
                PlanHistoryEntity(
                    historyId = "hist_01",
                    planId = "plan_sup_east",
                    administrationId = "admin_east",
                    action = "PLAN_CREATED",
                    performedBy = "gen01",
                    details = "إنشاء الخطة مبدئيًا",
                    createdAt = now
                )
            ))
        }

        val histVm = PlanHistoryViewModel(
            observePlanHistoryUseCase = observePlanHistoryUseCase,
            refreshPlanHistoryUseCase = refreshPlanHistoryUseCase,
            currentUser = supervisorUser,
            planId = "plan_sup_east",
            planAdministrationId = "admin_east"
        )
        advanceUntilIdle()

        assertTrue(histVm.uiState.value.isAccessDenied)
        assertEquals("الموجه لا يملك صلاحية الاطلاع على سجل تغييرات الخطط الشهرية.", histVm.uiState.value.errorMessage)
        assertTrue(histVm.uiState.value.historyEntries.isEmpty())

        histVm.refresh()
        advanceUntilIdle()
        assertTrue(histVm.uiState.value.isAccessDenied)
        assertTrue(histVm.uiState.value.historyEntries.isEmpty())
    }

    @Test
    fun testAdministrationManagerBlockedFromOtherAdministrationHistory() = runTest {
        setSessionUser(managerUser)

        val histVm = PlanHistoryViewModel(
            observePlanHistoryUseCase = observePlanHistoryUseCase,
            refreshPlanHistoryUseCase = refreshPlanHistoryUseCase,
            currentUser = managerUser,
            planId = "plan_west_01",
            planAdministrationId = "admin_west"
        )
        advanceUntilIdle()

        assertTrue(histVm.uiState.value.isAccessDenied)
        assertEquals("مدير الإدارة لا يملك صلاحية عرض سجل تغييرات خطة تتبع إدارة تعليمية أخرى.", histVm.uiState.value.errorMessage)
        assertTrue(histVm.uiState.value.historyEntries.isEmpty())
    }

    // -------------------------------------------------------------------------
    // 6. UI States (Loading, Success, Empty, Error)
    // -------------------------------------------------------------------------
    @Test
    fun testUiStatesLoadingSuccessEmptyAndError() = runTest {
        setSessionUser(adminUser)

        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser,
            initialAdministrationFilter = null
        )
        advanceUntilIdle()

        assertTrue(vm.uiState.value.plans.isEmpty())

        vm.openCreateDialog()
        vm.onCreatePlanIdChange("plan_test_01")
        vm.onCreateMonthChange(5)
        vm.onCreateYearChange(2026)
        vm.onCreateAdministrationChange("admin_east")
        vm.onCreateSupervisorChange("supeast1")
        vm.submitCreatePlan()
        advanceUntilIdle()

        assertNotNull(vm.uiState.value.successMessage)
        assertEquals(1, vm.uiState.value.plans.size)

        fakePlanGateway.listPlansError = com.example.data.remote.PlanRemoteNetworkException("Network disconnected")
        vm.refresh()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.errorMessage!!.contains("تعذر الاتصال بالخادم"))
        assertFalse(vm.uiState.value.isRefreshing)

        vm.clearMessages()
        assertNull(vm.uiState.value.errorMessage)
        assertNull(vm.uiState.value.successMessage)
    }

    // -------------------------------------------------------------------------
    // 7. User Switching with Active Flows
    // -------------------------------------------------------------------------
    @Test
    fun testUserSwitchingFlowIsolationWithoutStateBleed() = runTest {
        setSessionUser(adminUser)
        putRemotePlan("plan_west_secret", "admin_west", "supwest1")
        runBlocking {
            db.monthlyPlanDao().insertMonthlyPlans(listOf(
                MonthlyPlanEntity(
                    planId = "plan_west_secret",
                    month = 10,
                    year = 2026,
                    administrationId = "admin_west",
                    supervisorId = "supwest1",
                    status = MonthlyPlanStatus.APPROVED,
                    version = 1,
                    adminNotes = null,
                    createdBy = "gen01",
                    createdAt = now,
                    updatedAt = now
                )
            ))
        }

        val adminVm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser,
            initialAdministrationFilter = null
        )
        advanceUntilIdle()
        assertEquals(1, adminVm.uiState.value.plans.size)

        setSessionUser(managerUser)
        val managerVm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = managerUser,
            initialAdministrationFilter = managerUser.administrationId
        )
        advanceUntilIdle()

        assertTrue(managerVm.uiState.value.plans.isEmpty())
        assertEquals("admin_east", managerVm.uiState.value.selectedAdministrationFilter)
    }

    // -------------------------------------------------------------------------
    // 8. Refresh Job Cancellation & Stale Response Prevention
    // -------------------------------------------------------------------------
    @Test
    fun testRefreshJobCancellationAndStaleResponsePrevention() = runTest {
        setSessionUser(adminUser)

        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser,
            initialAdministrationFilter = null
        )
        advanceUntilIdle()

        fakePlanGateway.delayMillis = 500L

        vm.refresh()
        testScheduler.runCurrent()
        assertTrue(vm.uiState.value.isRefreshing)

        vm.refresh()
        testScheduler.runCurrent()
        assertTrue(vm.uiState.value.isRefreshing)

        advanceUntilIdle()
        assertFalse(vm.uiState.value.isRefreshing)
    }

    // -------------------------------------------------------------------------
    // 9. Validation Rejections & Invariants
    // -------------------------------------------------------------------------
    @Test
    fun testInvalidPlanAndAssignmentValidationAndDuplicatePrevention() = runTest {
        setSessionUser(adminUser)

        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser,
            initialAdministrationFilter = null
        )
        advanceUntilIdle()

        // 1. Invalid Month
        vm.openCreateDialog()
        vm.onCreatePlanIdChange("plan_valid_id")
        vm.onCreateMonthChange(13)
        vm.onCreateYearChange(2026)
        vm.onCreateAdministrationChange("admin_east")
        vm.onCreateSupervisorChange("supeast1")
        vm.submitCreatePlan()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.createFormError!!.contains("الشهر"))

        // 2. Invalid Year
        vm.onCreateMonthChange(5)
        vm.onCreateYearChange(2010)
        vm.submitCreatePlan()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.createFormError!!.contains("السنة"))

        // 3. Duplicate assignment validation
        vm.onCreateYearChange(2026)
        vm.submitCreatePlan()
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.plans.find { it.planId == "plan_valid_id" })

        val asgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            currentUser = adminUser,
            planId = "plan_valid_id",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 5,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED
        )
        advanceUntilIdle()

        val targetDate = Date(126, 4, 10).time
        asgVm.openCreateDialog()
        asgVm.onCreateAssignmentIdChange("asg_valid_1")
        asgVm.onCreateSchoolIdChange("sch_east_1")
        asgVm.onCreateTargetDateChange(targetDate)
        asgVm.submitCreateAssignment()
        advanceUntilIdle()
        assertEquals(1, asgVm.uiState.value.assignments.size)

        asgVm.openCreateDialog()
        asgVm.onCreateAssignmentIdChange("asg_valid_2")
        asgVm.onCreateSchoolIdChange("sch_east_1")
        asgVm.onCreateTargetDateChange(targetDate)
        asgVm.submitCreateAssignment()
        advanceUntilIdle()

        assertTrue(asgVm.uiState.value.createFormError!!.contains("يوجد تكليف مسجل بالفعل لهذه المدرسة في نفس التاريخ"))
        assertEquals(1, asgVm.uiState.value.assignments.size)

        // 4. Completed assignment editing blocked
        runBlocking {
            db.planAssignmentDao().insertAssignments(listOf(
                PlanAssignmentEntity(
                    assignmentId = "asg_completed",
                    planId = "plan_valid_id",
                    schoolId = "sch_east_2",
                    supervisorId = "supeast1",
                    administrationId = "admin_east",
                    targetDate = targetDate,
                    status = PlanAssignmentStatus.COMPLETED,
                    version = 1,
                    completedVisitId = "visit_123",
                    updatedAt = now
                )
            ))
        }
        advanceUntilIdle()

        val completedAsg = asgVm.uiState.value.assignments.find { it.assignmentId == "asg_completed" }
        assertNotNull(completedAsg)
        asgVm.openEditDialog(completedAsg!!)
        assertFalse(asgVm.uiState.value.isEditDialogVisible)
        assertTrue(asgVm.uiState.value.errorMessage!!.contains("لا يمكن تعديل تكليف مكتمل"))
    }

    @Test
    fun testSchoolFilteringAndEmptyWarningInPlanAssignments() = runTest {
        setSessionUser(adminUser)

        runBlocking {
            db.supervisionDao().insertSchool(
                SchoolEntity("sch_west_1", "مدرسة غرب الأولى", "ابتدائي", "admin_west", "شارع النصر", 31.0, 32.0, true)
            )
            db.supervisionDao().insertSchool(
                SchoolEntity("sch_east_inactive", "مدرسة شرق معطلة", "ابتدائي", "admin_east", "شارع الهرم", 30.0, 31.0, false)
            )
        }

        val asgVmEast = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            currentUser = adminUser,
            planId = "plan_east_01",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 10,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED
        )
        advanceUntilIdle()

        // Verify active schools for admin_east are only sch_east_1 and sch_east_2 (sch_west_1 excluded, inactive excluded)
        val schoolsEast = asgVmEast.uiState.value.availableSchools
        assertEquals(2, schoolsEast.size)
        assertTrue(schoolsEast.all { it.administrationId == "admin_east" && it.isActive })
        assertTrue(schoolsEast.any { it.schoolId == "sch_east_1" })
        assertTrue(schoolsEast.any { it.schoolId == "sch_east_2" })
        assertFalse(schoolsEast.any { it.schoolId == "sch_west_1" })
        assertFalse(schoolsEast.any { it.schoolId == "sch_east_inactive" })

        // Test administration with zero schools
        val asgVmEmpty = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            currentUser = adminUser,
            planId = "plan_empty_01",
            planAdministrationId = "admin_empty_admin",
            planSupervisorId = "supeast1",
            planMonth = 10,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED
        )
        advanceUntilIdle()

        assertTrue(asgVmEmpty.uiState.value.availableSchools.isEmpty())
    }

    @Test
    fun testPlanAssignmentsRefreshesSchoolsForPlanAdministrationWhenRoomInitiallyEmpty() = runTest {
        setSessionUser(adminUser)
        // Clear pre-seeded local schools to simulate opening Plans tab before Schools tab
        db.supervisionDao().insertSchool(
            SchoolEntity("sch_east_1", "مدرسة النور شرق", "ابتدائي", "admin_east", "شارع التحرير", 30.0, 31.0, false)
        )
        val localDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        try {
            localDb.userDao().insertUser(
                UserEntity(
                    employeeId = adminUser.employeeId,
                    uid = adminUser.uid,
                    fullName = adminUser.fullName,
                    role = adminUser.role.name,
                    administrationId = adminUser.administrationId,
                    specialization = null,
                    phone = adminUser.phone,
                    internalEmail = adminUser.internalEmail,
                    isActive = true,
                    isApproved = true,
                    createdAt = now
                )
            )

            val recordedFilters = mutableListOf<String?>()
            val schoolGateway = object : SchoolFirestoreGateway {
                override suspend fun getCallerProfileDocument(employeeId: String) =
                    fakePlanGateway.getCallerProfileDocument(employeeId)

                override suspend fun listSchools(administrationIdFilter: String?): List<School> {
                    recordedFilters.add(administrationIdFilter)
                    val allRemote = listOf(
                        School("sch_east_remote_1", "مدرسة النور شرق", "SCHOOL", "admin_east", "", 30.0, 31.0, true),
                        School("sch_west_remote_1", "مدرسة غرب", "SCHOOL", "admin_west", "", 31.0, 32.0, true)
                    )
                    return if (administrationIdFilter == null) allRemote else allRemote.filter { it.administrationId == administrationIdFilter }
                }

                override suspend fun administrationExists(administrationId: String) = true
                override suspend fun schoolExistsByQuery(schoolId: String, administrationIdFilter: String?) = false
                override suspend fun getSchoolMetadata(schoolId: String) = RemoteSchoolServerMetadata(false, null, null, false)
                override suspend fun createSchool(school: School) {}
                override suspend fun updateSchool(school: School) {}
            }

            val remoteSchoolSource = SchoolRemoteDataSource(schoolGateway, testAuthSessionProvider)
            val localUserRepo = UserRepositoryImpl(localDb.userDao(), testAuthSessionProvider, userRemote)
            val scopedSupervisionRepo = SupervisionRepositoryImpl(
                supervisionDao = localDb.supervisionDao(),
                userRepository = localUserRepo,
                authSessionProvider = testAuthSessionProvider,
                schoolRemoteDataSource = remoteSchoolSource
            )

            val asgVm = PlanAssignmentsViewModel(
                observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
                fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
                createPlanAssignmentUseCase = createPlanAssignmentUseCase,
                updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
                getSchoolsUseCase = GetSchoolsUseCase(scopedSupervisionRepo),
                currentUser = adminUser,
                planId = "plan_east_01",
                planAdministrationId = " admin_east ",
                planSupervisorId = "supeast1",
                planMonth = 10,
                planYear = 2026,
                planStatus = MonthlyPlanStatus.APPROVED,
                refreshSchoolsUseCase = RefreshSchoolsUseCase(scopedSupervisionRepo)
            )
            advanceUntilIdle()

            assertTrue(recordedFilters.isNotEmpty())
            assertTrue(recordedFilters.all { it == "admin_east" })
            assertEquals(1, asgVm.uiState.value.availableSchools.size)
            assertEquals("sch_east_remote_1", asgVm.uiState.value.availableSchools.first().schoolId)
            assertEquals(SchoolsLoadDiagnosticStatus.LOADED_WITH_RESULTS, asgVm.uiState.value.schoolsLoadStatus)
            assertNull(asgVm.uiState.value.schoolsErrorMessage)

            asgVm.openCreateDialog()
            assertEquals("sch_east_remote_1", asgVm.uiState.value.createSchoolId)
        } finally {
            localDb.close()
        }
    }

    @Test
    fun testPlanAssignmentsDistinguishesNetworkDnsVsPermissionDeniedVsEmptyVsFilteredOut() = runTest {
        setSessionUser(adminUser)
        val localDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        try {
            localDb.userDao().insertUser(
                UserEntity(
                    employeeId = adminUser.employeeId,
                    uid = adminUser.uid,
                    fullName = adminUser.fullName,
                    role = adminUser.role.name,
                    administrationId = adminUser.administrationId,
                    specialization = null,
                    phone = adminUser.phone,
                    internalEmail = adminUser.internalEmail,
                    isActive = true,
                    isApproved = true,
                    createdAt = now
                )
            )

            var throwOnList: Throwable? = null
            var remoteSchools: List<School> = emptyList()
            val schoolGateway = object : SchoolFirestoreGateway {
                override suspend fun getCallerProfileDocument(employeeId: String) =
                    fakePlanGateway.getCallerProfileDocument(employeeId)

                override suspend fun listSchools(administrationIdFilter: String?): List<School> {
                    throwOnList?.let { throw it }
                    return if (administrationIdFilter == null) remoteSchools
                    else remoteSchools.filter { it.administrationId == administrationIdFilter }
                }

                override suspend fun administrationExists(administrationId: String) = true
                override suspend fun schoolExistsByQuery(schoolId: String, administrationIdFilter: String?) = false
                override suspend fun getSchoolMetadata(schoolId: String) = RemoteSchoolServerMetadata(false, null, null, false)
                override suspend fun createSchool(school: School) {}
                override suspend fun updateSchool(school: School) {}
            }

            val remoteSchoolSource = SchoolRemoteDataSource(schoolGateway, testAuthSessionProvider)
            val localUserRepo = UserRepositoryImpl(localDb.userDao(), testAuthSessionProvider, userRemote)
            val scopedSupervisionRepo = SupervisionRepositoryImpl(
                supervisionDao = localDb.supervisionDao(),
                userRepository = localUserRepo,
                authSessionProvider = testAuthSessionProvider,
                schoolRemoteDataSource = remoteSchoolSource
            )
            val scopedGetSchools = GetSchoolsUseCase(scopedSupervisionRepo)
            val scopedRefreshSchools = RefreshSchoolsUseCase(scopedSupervisionRepo)

            // 1. Network / DNS error (UNAVAILABLE, e.g., ManagedChannelImpl name resolution failure)
            throwOnList = FirebaseFirestoreException(
                "UNAVAILABLE: Unable to resolve host firestore.googleapis.com",
                FirebaseFirestoreException.Code.UNAVAILABLE
            )
            val vmDnsError = PlanAssignmentsViewModel(
                observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
                fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
                createPlanAssignmentUseCase = createPlanAssignmentUseCase,
                updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
                getSchoolsUseCase = scopedGetSchools,
                currentUser = adminUser,
                planId = "plan_dns",
                planAdministrationId = "admin_east",
                planSupervisorId = "supeast1",
                planMonth = 10,
                planYear = 2026,
                planStatus = MonthlyPlanStatus.APPROVED,
                refreshSchoolsUseCase = scopedRefreshSchools
            )
            advanceUntilIdle()
            assertEquals(SchoolsLoadDiagnosticStatus.NETWORK_OR_DNS_ERROR, vmDnsError.uiState.value.schoolsLoadStatus)
            assertEquals("UNAVAILABLE", vmDnsError.uiState.value.schoolsErrorCode)
            assertNotNull(vmDnsError.uiState.value.schoolsErrorMessage)

            // 2. PERMISSION_DENIED error
            throwOnList = FirebaseFirestoreException(
                "PERMISSION_DENIED: Missing or insufficient permissions.",
                FirebaseFirestoreException.Code.PERMISSION_DENIED
            )
            vmDnsError.refreshSchools()
            advanceUntilIdle()
            assertEquals(SchoolsLoadDiagnosticStatus.PERMISSION_DENIED_ERROR, vmDnsError.uiState.value.schoolsLoadStatus)
            assertEquals("PERMISSION_DENIED", vmDnsError.uiState.value.schoolsErrorCode)
            assertNotNull(vmDnsError.uiState.value.schoolsErrorMessage)

            // 3. Query succeeds with 0 schools
            throwOnList = null
            remoteSchools = emptyList()
            vmDnsError.refreshSchools()
            advanceUntilIdle()
            assertEquals(SchoolsLoadDiagnosticStatus.EMPTY_FROM_SERVER, vmDnsError.uiState.value.schoolsLoadStatus)
            assertNull(vmDnsError.uiState.value.schoolsErrorMessage)
            assertEquals(0, vmDnsError.uiState.value.schoolsRetrievedCount)
            assertEquals(0, vmDnsError.uiState.value.schoolsFilteredCount)

            // 4. Query succeeds with inactive school(s) filtered out in-app
            remoteSchools = listOf(
                School("sch_east_inactive_1", "مدرسة شرق معطلة", "SCHOOL", "admin_east", "", 30.0, 31.0, false)
            )
            vmDnsError.refreshSchools()
            advanceUntilIdle()
            assertEquals(SchoolsLoadDiagnosticStatus.FILTERED_OUT_IN_APP, vmDnsError.uiState.value.schoolsLoadStatus)
            assertNull(vmDnsError.uiState.value.schoolsErrorMessage)
            assertEquals(1, vmDnsError.uiState.value.schoolsRetrievedCount)
            assertEquals(0, vmDnsError.uiState.value.schoolsFilteredCount)
            assertTrue(vmDnsError.uiState.value.availableSchools.isEmpty())
        } finally {
            localDb.close()
        }
    }

    @Test
    fun testPlanAssignmentsPreservesCachedSchoolsWhenRemoteRefreshHitsUnavailableAndDeduplicatesCallerReads() = runTest {
        setSessionUser(adminUser)
        putRemotePlan("plan_cached_east", "admin_east", "supeast1", status = MonthlyPlanStatus.APPROVED)

        val localDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        try {
            localDb.userDao().insertUser(
                UserEntity(
                    employeeId = adminUser.employeeId,
                    uid = adminUser.uid,
                    fullName = adminUser.fullName,
                    role = adminUser.role.name,
                    administrationId = adminUser.administrationId,
                    specialization = null,
                    phone = adminUser.phone,
                    internalEmail = adminUser.internalEmail,
                    isActive = true,
                    isApproved = true,
                    createdAt = now
                )
            )
            localDb.supervisionDao().insertSchool(
                SchoolEntity("sch_cached_east_1", "مدرسة شرق المحفوظة", "SCHOOL", "admin_east", "", 30.0, 31.0, true)
            )

            val failingGateway = object : SchoolFirestoreGateway {
                override suspend fun getCallerProfileDocument(employeeId: String) =
                    fakePlanGateway.getCallerProfileDocument(employeeId)
                override suspend fun listSchools(administrationIdFilter: String?): List<School> {
                    throw FirebaseFirestoreException(
                        "UNAVAILABLE: DNS host unreachable",
                        FirebaseFirestoreException.Code.UNAVAILABLE
                    )
                }
                override suspend fun administrationExists(administrationId: String) = true
                override suspend fun schoolExistsByQuery(schoolId: String, administrationIdFilter: String?) = false
                override suspend fun getSchoolMetadata(schoolId: String) = RemoteSchoolServerMetadata(false, null, null, false)
                override suspend fun createSchool(school: School) {}
                override suspend fun updateSchool(school: School) {}
            }

            val remoteSchoolSource = SchoolRemoteDataSource(failingGateway, testAuthSessionProvider)
            val localUserRepo = UserRepositoryImpl(localDb.userDao(), testAuthSessionProvider, userRemote)
            val scopedSupervisionRepo = SupervisionRepositoryImpl(
                supervisionDao = localDb.supervisionDao(),
                userRepository = localUserRepo,
                authSessionProvider = testAuthSessionProvider,
                schoolRemoteDataSource = remoteSchoolSource
            )

            fakePlanGateway.callerProfileReads = 0
            val asgVm = PlanAssignmentsViewModel(
                observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
                fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
                createPlanAssignmentUseCase = createPlanAssignmentUseCase,
                updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
                getSchoolsUseCase = GetSchoolsUseCase(scopedSupervisionRepo),
                currentUser = adminUser,
                planId = "plan_cached_east",
                planAdministrationId = "admin_east",
                planSupervisorId = "supeast1",
                planMonth = 10,
                planYear = 2026,
                planStatus = MonthlyPlanStatus.APPROVED,
                refreshSchoolsUseCase = RefreshSchoolsUseCase(scopedSupervisionRepo)
            )
            advanceUntilIdle()

            // Verify caller profile was read only ONCE (not duplicated across RepositoryImpl + RemoteDataSource)
            assertEquals(1, fakePlanGateway.callerProfileReads)

            // Verify valid cached schools are preserved instead of surfacing NETWORK_OR_DNS_ERROR
            assertEquals(1, asgVm.uiState.value.availableSchools.size)
            assertEquals("sch_cached_east_1", asgVm.uiState.value.availableSchools.first().schoolId)
            assertEquals(SchoolsLoadDiagnosticStatus.LOADED_WITH_RESULTS, asgVm.uiState.value.schoolsLoadStatus)
            assertNull(asgVm.uiState.value.schoolsErrorMessage)
            assertNotNull(asgVm.uiState.value.schoolsOfflineNotice)
        } finally {
            localDb.close()
        }
    }
}
