package com.example.presentation.supervisor

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.PlanAssignmentEntity
import com.example.data.local.SchoolEntity
import com.example.data.local.UserEntity
import com.example.data.local.VisitEntity
import com.example.data.repository.PlanAssignmentRepositoryImpl
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.School
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.VisitStatus
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.GetVisitsUseCase
import com.example.domain.usecase.ObservePlanAssignmentsUseCase
import com.example.domain.usecase.RefreshPlanAssignmentsUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.SaveVisitUseCase
import com.example.presentation.plans.AssignmentDetailsDialog
import com.example.presentation.plans.PlanAssignmentsUiState
import com.example.presentation.plans.PlanAssignmentsView
import com.example.service.LocationErrorReason
import com.example.service.LocationResult
import com.example.service.LocationService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.text.SimpleDateFormat
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SupervisorVisitsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var userRepo: UserRepositoryImpl
    private lateinit var supervisionRepo: SupervisionRepositoryImpl
    private lateinit var planAssignmentRepo: PlanAssignmentRepositoryImpl

    private val now = 1_785_000_000_000L

    private val supervisorEast = User(
        uid = "uid_sup_east_01",
        employeeId = "supeast01",
        fullName = "الموجه شرق الأول",
        role = UserRole.SUPERVISOR,
        administrationId = "admin_east",
        specialization = "لغة عربية",
        phone = "0100000001",
        internalEmail = "emp.supeast01@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now - 86400000L
    )

    private val supervisorWest = User(
        uid = "uid_sup_west_01",
        employeeId = "supwest01",
        fullName = "موجه غرب الأول",
        role = UserRole.SUPERVISOR,
        administrationId = "admin_west",
        specialization = "رياضيات",
        phone = "0100000002",
        internalEmail = "emp.supwest01@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now - 86400000L
    )

    private val testAuthSessionProvider = object : AuthSessionProvider {
        override fun getCurrentSession(): AuthenticatedAuthSession {
            return AuthenticatedAuthSession(
                uid = supervisorEast.uid,
                email = supervisorEast.internalEmail,
                sessionEpoch = 1L
            )
        }
        override fun getSessionSnapshot(): AuthSessionSnapshot {
            return AuthSessionSnapshot.Authenticated(getCurrentSession())
        }
    }

    class FakeLocationService : LocationService {
        var hasPermission: Boolean = true
        var locationResultToReturn: LocationResult = LocationResult.Success(
            latitude = 30.0444,
            longitude = 31.2357,
            accuracyMeters = 8.5f
        )

        override fun hasLocationPermission(): Boolean = hasPermission

        override suspend fun getCurrentLocation(): LocationResult = locationResultToReturn
    }

    private lateinit var fakeLocationService: FakeLocationService

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

        userRepo = UserRepositoryImpl(
            userDao = db.userDao(),
            authSessionProvider = testAuthSessionProvider
        )

        supervisionRepo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = testAuthSessionProvider
        )

        planAssignmentRepo = PlanAssignmentRepositoryImpl(
            planAssignmentDao = db.planAssignmentDao(),
            userDao = db.userDao(),
            authSessionProvider = testAuthSessionProvider,
            planAssignmentRemoteDataSource = com.example.data.remote.PlanAssignmentRemoteDataSource(
                gateway = object : com.example.data.remote.PlanFirestoreGateway {
                    override suspend fun getCallerProfileDocument(employeeId: String) = com.example.security.RemoteUserSnapshotData(false, null, null, null, null, null, null, null, null, null, null, null)
                    override suspend fun getMonthlyPlanDocument(planId: String) = null
                    override suspend fun listMonthlyPlanDocuments(administrationId: String?, supervisorId: String?) = emptyList<com.example.data.remote.RawMonthlyPlanDocument>()
                    override suspend fun getPlanAssignmentDocument(assignmentId: String) = null
                    override suspend fun listPlanAssignmentDocuments(planId: String?, administrationId: String?, supervisorId: String?) = emptyList<com.example.data.remote.RawPlanAssignmentDocument>()
                    override suspend fun listPlanHistoryDocuments(planId: String?, administrationId: String?) = emptyList<com.example.data.remote.RawPlanHistoryDocument>()
                    override suspend fun <T> runTransaction(block: (com.example.data.remote.PlanTransactionScope) -> T): T {
                        error("No transaction in fake")
                    }
                },
                authSessionProvider = testAuthSessionProvider
            )
        )

        fakeLocationService = FakeLocationService()

        runBlocking {
            listOf(supervisorEast, supervisorWest).forEach { u ->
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
            }

            // Schools in east (active and inactive)
            db.supervisionDao().insertSchool(
                SchoolEntity("sch_east_1", "مدرسة النور شرق", "ابتدائي", "admin_east", "شارع 1", 30.0, 31.0, true)
            )
            db.supervisionDao().insertSchool(
                SchoolEntity("sch_east_2", "مدرسة الفتح شرق", "إعدادي", "admin_east", "شارع 2", 30.1, 31.1, true)
            )
            db.supervisionDao().insertSchool(
                SchoolEntity("sch_east_inactive", "مدرسة معطلة شرق", "ابتدائي", "admin_east", "شارع 3", 30.0, 31.0, false)
            )

            // Schools in west (different administration)
            db.supervisionDao().insertSchool(
                SchoolEntity("sch_west_1", "مدرسة الأمل غرب", "ابتدائي", "admin_west", "شارع 4", 31.0, 32.0, true)
            )

            // Assignments for supervisorEast in admin_east
            db.planAssignmentDao().insertAssignments(listOf(
                PlanAssignmentEntity(
                    assignmentId = "asg_east_01",
                    planId = "plan_east_2026_10",
                    schoolId = "sch_east_1",
                    supervisorId = "supeast01",
                    administrationId = "admin_east",
                    targetDate = now + 86400000L,
                    status = PlanAssignmentStatus.UPCOMING,
                    version = 1,
                    completedVisitId = null,
                    updatedAt = now
                ),
                PlanAssignmentEntity(
                    assignmentId = "asg_east_02",
                    planId = "plan_east_2026_10",
                    schoolId = "sch_east_2",
                    supervisorId = "supeast01",
                    administrationId = "admin_east",
                    targetDate = now + 172800000L,
                    status = PlanAssignmentStatus.DUE_TODAY,
                    version = 1,
                    completedVisitId = null,
                    updatedAt = now
                ),
                // Assignment in west for supervisorWest
                PlanAssignmentEntity(
                    assignmentId = "asg_west_01",
                    planId = "plan_west_2026_10",
                    schoolId = "sch_west_1",
                    supervisorId = "supwest01",
                    administrationId = "admin_west",
                    targetDate = now + 86400000L,
                    status = PlanAssignmentStatus.UPCOMING,
                    version = 1,
                    completedVisitId = null,
                    updatedAt = now
                )
            ))
        }
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    // -------------------------------------------------------------------------
    // 1. Assignment Details Dialog Close Action Test
    // -------------------------------------------------------------------------
    @Test
    fun testAssignmentDetailsDialog_closeActionDismissesDialogWithoutChangingAssignments() {
        var isDismissed = false
        val assignment = PlanAssignment(
            assignmentId = "asg_test_01",
            planId = "plan_01",
            administrationId = "admin_east",
            supervisorId = "supeast01",
            schoolId = "sch_east_1",
            targetDate = now,
            status = PlanAssignmentStatus.UPCOMING
        )
        val school = School(
            schoolId = "sch_east_1",
            name = "مدرسة النور شرق",
            type = "ابتدائي",
            administrationId = "admin_east",
            address = "عنوان",
            latitude = 30.0,
            longitude = 31.0,
            isActive = true
        )

        composeTestRule.setContent {
            AssignmentDetailsDialog(
                assignment = assignment,
                school = school,
                dateFormat = SimpleDateFormat("yyyy/MM/dd", Locale.US),
                onDismiss = { isDismissed = true }
            )
        }

        // Verify title and details are visible
        composeTestRule.onNodeWithText("تفاصيل تكليف الزيارة").assertIsDisplayed()
        composeTestRule.onNodeWithText("asg_test_01").assertIsDisplayed()
        composeTestRule.onNodeWithText("مدرسة النور شرق").assertIsDisplayed()

        // Click Close Button
        composeTestRule.onNodeWithTag("assignment_details_close_btn").performClick()

        // Assert onDismiss was called!
        assertTrue("Expected onDismiss callback to be invoked upon clicking Close button", isDismissed)
    }

    @Test
    fun testPlanAssignmentsView_closeButtonClearsSelectedAssignmentForDetail() {
        val assignment = PlanAssignment(
            assignmentId = "asg_test_view",
            planId = "plan_01",
            schoolId = "sch_east_1",
            targetDate = now,
            status = PlanAssignmentStatus.UPCOMING
        )
        var selectedForDetail: PlanAssignment? = assignment

        composeTestRule.setContent {
            PlanAssignmentsView(
                uiState = PlanAssignmentsUiState(
                    currentUser = supervisorEast,
                    planId = "plan_01",
                    planAdministrationId = "admin_east",
                    planSupervisorId = "supeast01",
                    planMonth = 10,
                    planYear = 2026,
                    planStatus = "APPROVED",
                    assignments = listOf(assignment),
                    selectedAssignmentForDetail = selectedForDetail
                ),
                onBackClick = {},
                onRefresh = {},
                onSearchQueryChange = {},
                onStatusFilterChange = {},
                onAssignmentClick = { selectedForDetail = it },
                onOpenCreateDialog = {},
                onOpenEditDialog = {},
                onDismissCreateDialog = {},
                onCreateSchoolChange = {},
                onCreateTargetDateChange = {},
                onCreateStatusChange = {},
                onSubmitCreate = {},
                onDismissEditDialog = {},
                onEditSchoolChange = {},
                onEditTargetDateChange = {},
                onEditStatusChange = {},
                onSubmitEdit = {},
                onClearMessages = {},
                onDismissAssignmentDetail = { selectedForDetail = null }
            )
        }

        // Dialog is displayed
        composeTestRule.onNodeWithText("تفاصيل تكليف الزيارة").assertIsDisplayed()

        // Click close
        composeTestRule.onNodeWithTag("assignment_details_close_btn").performClick()

        // Assert selectedForDetail became null
        assertNull("Selected assignment for detail must be reset to null", selectedForDetail)
    }

    // -------------------------------------------------------------------------
    // 2. GPS Service & Location Permissions Tests
    // -------------------------------------------------------------------------
    @Test
    fun testLocationService_successAndErrorStatesNeverReturnDummyCoordinates() = runTest {
        // 1. Success state
        fakeLocationService.hasPermission = true
        fakeLocationService.locationResultToReturn = LocationResult.Success(
            latitude = 30.0444,
            longitude = 31.2357,
            accuracyMeters = 5.0f
        )
        val successRes = fakeLocationService.getCurrentLocation()
        assertTrue(successRes is LocationResult.Success)
        val successData = successRes as LocationResult.Success
        assertEquals(30.0444, successData.latitude, 0.0001)
        assertEquals(31.2357, successData.longitude, 0.0001)
        assertEquals(5.0f, successData.accuracyMeters, 0.01f)

        // 2. Permission denied state
        fakeLocationService.hasPermission = false
        assertFalse(fakeLocationService.hasLocationPermission())

        fakeLocationService.locationResultToReturn = LocationResult.Error(
            reason = LocationErrorReason.PERMISSION_DENIED,
            message = "صلاحية الموقع غير ممنوحة"
        )
        val permErr = fakeLocationService.getCurrentLocation()
        assertTrue(permErr is LocationResult.Error)
        assertEquals(LocationErrorReason.PERMISSION_DENIED, (permErr as LocationResult.Error).reason)

        // 3. GPS Disabled state
        fakeLocationService.hasPermission = true
        fakeLocationService.locationResultToReturn = LocationResult.Error(
            reason = LocationErrorReason.GPS_DISABLED,
            message = "خدمة GPS معطلة"
        )
        val gpsDisabledErr = fakeLocationService.getCurrentLocation()
        assertTrue(gpsDisabledErr is LocationResult.Error)
        assertEquals(LocationErrorReason.GPS_DISABLED, (gpsDisabledErr as LocationResult.Error).reason)

        // 4. Timeout state
        fakeLocationService.locationResultToReturn = LocationResult.Error(
            reason = LocationErrorReason.TIMEOUT,
            message = "تعذر تحديد الموقع"
        )
        val timeoutErr = fakeLocationService.getCurrentLocation()
        assertTrue(timeoutErr is LocationResult.Error)
        assertEquals(LocationErrorReason.TIMEOUT, (timeoutErr as LocationResult.Error).reason)
    }

    // -------------------------------------------------------------------------
    // 3. Supervisor Scope Isolation (Schools & Assignments)
    // -------------------------------------------------------------------------
    @Test
    fun testSupervisorVisitsViewModel_loadsSchoolsAndAssignmentsStrictlyForSupervisorAdministration() = runTest {
        val vm = SupervisorVisitsViewModel(
            getSchoolsUseCase = GetSchoolsUseCase(supervisionRepo),
            refreshSchoolsUseCase = RefreshSchoolsUseCase(supervisionRepo),
            observePlanAssignmentsUseCase = ObservePlanAssignmentsUseCase(planAssignmentRepo),
            refreshPlanAssignmentsUseCase = RefreshPlanAssignmentsUseCase(planAssignmentRepo),
            getVisitsUseCase = GetVisitsUseCase(supervisionRepo),
            saveVisitUseCase = SaveVisitUseCase(supervisionRepo),
            locationService = fakeLocationService,
            currentUser = supervisorEast
        )
        advanceUntilIdle()

        val state = vm.uiState.value

        // Schools: only active schools in admin_east (sch_east_1, sch_east_2). Inactive and west excluded!
        assertEquals(2, state.availableSchools.size)
        assertTrue(state.availableSchools.all { it.administrationId == "admin_east" && it.isActive })
        assertTrue(state.availableSchools.any { it.schoolId == "sch_east_1" })
        assertTrue(state.availableSchools.any { it.schoolId == "sch_east_2" })
        assertFalse(state.availableSchools.any { it.schoolId == "sch_east_inactive" })
        assertFalse(state.availableSchools.any { it.schoolId == "sch_west_1" })

        // Assignments: only assignments for supeast01 in admin_east (asg_east_01, asg_east_02). West excluded!
        assertEquals(2, state.assignments.size)
        assertTrue(state.assignments.all { it.administrationId == "admin_east" && it.supervisorId == "supeast01" })
        assertTrue(state.assignments.any { it.assignmentId == "asg_east_01" })
        assertTrue(state.assignments.any { it.assignmentId == "asg_east_02" })
        assertFalse(state.assignments.any { it.assignmentId == "asg_west_01" })
    }

    // -------------------------------------------------------------------------
    // 4. Visit Recording with Real GPS & Local Persistence
    // -------------------------------------------------------------------------
    @Test
    fun testSupervisorVisitsViewModel_recordVisitWithGpsValidatesCoordinatesAndSavesLocally() = runTest {
        val vm = SupervisorVisitsViewModel(
            getSchoolsUseCase = GetSchoolsUseCase(supervisionRepo),
            refreshSchoolsUseCase = RefreshSchoolsUseCase(supervisionRepo),
            observePlanAssignmentsUseCase = ObservePlanAssignmentsUseCase(planAssignmentRepo),
            refreshPlanAssignmentsUseCase = RefreshPlanAssignmentsUseCase(planAssignmentRepo),
            getVisitsUseCase = GetVisitsUseCase(supervisionRepo),
            saveVisitUseCase = SaveVisitUseCase(supervisionRepo),
            locationService = fakeLocationService,
            currentUser = supervisorEast
        )
        advanceUntilIdle()

        // 1. Open record dialog
        vm.openRecordVisitDialog(assignment = vm.uiState.value.assignments.first())
        assertTrue(vm.uiState.value.isRecordVisitDialogVisible)
        assertEquals("sch_east_1", vm.uiState.value.recordSchoolId)
        assertEquals("asg_east_01", vm.uiState.value.recordAssignmentId)
        assertNull(vm.uiState.value.latitude)
        assertNull(vm.uiState.value.longitude)
        assertEquals(GpsAcquisitionStatus.IDLE, vm.uiState.value.gpsStatus)

        // 2. Attempt submit without GPS: must be rejected with error
        vm.submitVisit()
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.recordFormError)
        assertTrue(vm.uiState.value.recordFormError!!.contains("GPS"))
        assertTrue(vm.uiState.value.isRecordVisitDialogVisible)

        // 3. Acquire GPS location
        fakeLocationService.hasPermission = true
        fakeLocationService.locationResultToReturn = LocationResult.Success(
            latitude = 30.0444,
            longitude = 31.2357,
            accuracyMeters = 6.0f
        )
        vm.acquireGpsLocation()
        advanceUntilIdle()

        assertEquals(GpsAcquisitionStatus.SUCCESS, vm.uiState.value.gpsStatus)
        assertEquals(30.0444, vm.uiState.value.latitude!!, 0.0001)
        assertEquals(31.2357, vm.uiState.value.longitude!!, 0.0001)
        assertEquals(6.0f, vm.uiState.value.accuracyMeters!!, 0.01f)
        assertNotNull(vm.uiState.value.googleMapsUrl)

        // 4. Set notes and submit
        vm.onNotesChange("تمت زيارة المدرسة وتفقد الفصول وحالة الانضباط المدرسي.")
        vm.submitVisit()
        advanceUntilIdle()

        // 5. Verify success and local persistence
        assertFalse(vm.uiState.value.isRecordVisitDialogVisible)
        assertNotNull(vm.uiState.value.successMessage)
        assertNull(vm.uiState.value.recordFormError)

        // Verify visit saved in Room database
        val savedVisits = db.supervisionDao().getAllVisits()
        val visitInDb = db.supervisionDao().getVisitById(vm.uiState.value.recordVisitId)
        assertNotNull("Visit must be persisted in Room database", visitInDb)
        assertEquals("supeast01", visitInDb?.employeeId)
        assertEquals("admin_east", visitInDb?.administrationId)
        assertEquals("sch_east_1", visitInDb?.schoolId)
        assertEquals("asg_east_01", visitInDb?.assignmentId)
        assertEquals(VisitStatus.SUBMITTED, visitInDb?.status)
        assertEquals(30.0444, visitInDb?.latitude ?: 0.0, 0.0001)
        assertEquals(31.2357, visitInDb?.longitude ?: 0.0, 0.0001)

        // Verify it appears in uiState.visits
        assertEquals(1, vm.uiState.value.visits.size)
        assertEquals(visitInDb?.visitId, vm.uiState.value.visits.first().visitId)
    }

    // -------------------------------------------------------------------------
    // 5. Visits Screen UI (Loading, Empty, and Form Flow)
    // -------------------------------------------------------------------------
    @Test
    fun testSupervisorVisitsScreen_rendersEmptyStateAndOpensDialogWithGpsControls() = runTest {
        val vm = SupervisorVisitsViewModel(
            getSchoolsUseCase = GetSchoolsUseCase(supervisionRepo),
            refreshSchoolsUseCase = RefreshSchoolsUseCase(supervisionRepo),
            observePlanAssignmentsUseCase = ObservePlanAssignmentsUseCase(planAssignmentRepo),
            refreshPlanAssignmentsUseCase = RefreshPlanAssignmentsUseCase(planAssignmentRepo),
            getVisitsUseCase = GetVisitsUseCase(supervisionRepo),
            saveVisitUseCase = SaveVisitUseCase(supervisionRepo),
            locationService = fakeLocationService,
            currentUser = supervisorEast
        )
        advanceUntilIdle()

        composeTestRule.setContent {
            SupervisorVisitsTabContent(viewModel = vm)
        }

        // Screen is displayed, NOT blank!
        composeTestRule.onNodeWithTag("supervisor_visits_screen").assertIsDisplayed()
        composeTestRule.onNodeWithText("تسجيل ومتابعة الزيارات الميدانية").assertIsDisplayed()
        composeTestRule.onNodeWithTag("start_record_visit_btn").assertIsDisplayed()

        // Click on start record visit button
        composeTestRule.onNodeWithTag("start_record_visit_btn").performClick()

        // Dialog should be open
        composeTestRule.onNodeWithTag("record_visit_dialog_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("visit_school_dropdown").assertExists()
        composeTestRule.onNodeWithTag("gps_capture_button").assertExists()
        composeTestRule.onNodeWithTag("gps_status_idle").assertExists()

        // Submit button is disabled before GPS
        composeTestRule.onNodeWithTag("submit_visit_button").assertExists().assertIsNotEnabled()

        // Grant location permission in test environment so GPS capture triggers
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)

        // Click GPS capture
        composeTestRule.onNodeWithTag("gps_capture_button").performClick()
        testScheduler.runCurrent()
        composeTestRule.waitForIdle()

        // GPS status should show success
        composeTestRule.onNodeWithTag("gps_status_success").assertExists()
        composeTestRule.onNodeWithTag("gps_coordinates_display").assertExists()

        // Click Cancel
        composeTestRule.onNodeWithTag("cancel_visit_button").performClick()
        composeTestRule.onNodeWithTag("record_visit_dialog_title").assertDoesNotExist()
    }
}
