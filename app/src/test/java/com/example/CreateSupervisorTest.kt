package com.example

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AdministrationEntity
import com.example.data.local.AppDatabase
import com.example.data.remote.CreatedAuthAccountResult
import com.example.data.remote.RawUserDocument
import com.example.data.remote.SupervisorAuthCreationSession
import com.example.data.remote.SupervisorAuthProvisioner
import com.example.data.remote.SupervisorAuthRollbackHandle
import com.example.data.remote.SupervisorCreationDuplicateException
import com.example.data.remote.SupervisorCreationPersistenceException
import com.example.data.remote.SupervisorCreationValidationException
import com.example.data.remote.SupervisorProvisioningFirestoreGateway
import com.example.data.remote.UserDirectoryFirestoreGateway
import com.example.data.remote.UserDirectoryPermissionException
import com.example.data.remote.UserRemoteDataSource
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.usecase.CreateSupervisorUseCase
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshUsersUseCase
import com.example.presentation.admin.UsersTabContent
import com.example.presentation.admin.UsersViewModel
import com.example.security.CreateSupervisorRequest
import com.example.security.RemoteUserSnapshotData
import com.example.security.UserAccountCreationPolicy
import com.example.security.UserCreationFieldError
import com.example.security.UserCreationValidationResult
import com.example.security.UserCreationValidator
import com.example.security.ValidatedSupervisorInput
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CreateSupervisorTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private var sessionSnapshot: AuthSessionSnapshot =
        AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)

    private val testAuthSessionProvider = object : AuthSessionProvider {
        override fun getCurrentSession(): AuthenticatedAuthSession? =
            (sessionSnapshot as? AuthSessionSnapshot.Authenticated)?.session

        override fun getSessionSnapshot(): AuthSessionSnapshot = sessionSnapshot
    }

    private class FakeSupervisorProvisioningGateway :
        UserDirectoryFirestoreGateway,
        SupervisorProvisioningFirestoreGateway {

        val callerProfiles = mutableMapOf<String, RemoteUserSnapshotData>()
        val activeAdministrations = mutableMapOf<String, Boolean>()
        val storedUsers = mutableMapOf<String, RawUserDocument>()
        var createDocError: Throwable? = null
        var checkExistsError: Throwable? = null
        val createdPayloads = mutableListOf<Pair<ValidatedSupervisorInput, String>>()

        override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData {
            return callerProfiles[employeeId] ?: RemoteUserSnapshotData(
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

        override suspend fun listAllUserDocuments(): List<RawUserDocument> =
            storedUsers.values.toList()

        override suspend fun listUserDocumentsByAdministration(administrationId: String): List<RawUserDocument> =
            storedUsers.values.filter { it.administrationId == administrationId }

        override suspend fun userDocumentExists(employeeId: String): Boolean {
            checkExistsError?.let { throw it }
            return storedUsers.containsKey(employeeId)
        }

        override suspend fun isAdministrationActive(administrationId: String): Boolean? {
            return activeAdministrations[administrationId] ?: false
        }

        override suspend fun createSupervisorDocument(input: ValidatedSupervisorInput, uid: String): User {
            createDocError?.let { throw it }
            val createdAt = 1_785_000_000_000L
            createdPayloads += input to uid
            storedUsers[input.employeeId] = RawUserDocument(
                documentId = input.employeeId,
                uid = uid,
                employeeId = input.employeeId,
                fullName = input.fullName,
                roleRaw = UserRole.SUPERVISOR.name,
                administrationId = input.administrationId,
                specialization = input.specialization,
                phone = input.phone,
                internalEmail = input.internalEmail,
                isActive = input.isActive,
                isApproved = input.isApproved,
                rawCreatedAt = Timestamp(Date(createdAt))
            )
            return User(
                uid = uid,
                employeeId = input.employeeId,
                fullName = input.fullName,
                role = UserRole.SUPERVISOR,
                administrationId = input.administrationId,
                specialization = input.specialization,
                phone = input.phone,
                internalEmail = input.internalEmail,
                isActive = input.isActive,
                isApproved = input.isApproved,
                createdAt = createdAt
            )
        }
    }

    private class FakeSupervisorAuthProvisioner : SupervisorAuthProvisioner {
        val createdEmails = mutableListOf<String>()
        var nextUid = "uid_new_sup_001"
        var authError: Throwable? = null
        var deleteCreatedUserError: Throwable? = null
        var deleteCalls = 0
        var cleanupCalls = 0
        var invocationCount = 0

        override suspend fun createSupervisorAccount(
            internalEmail: String,
            initialPassword: String
        ): Result<SupervisorAuthCreationSession> {
            invocationCount++
            authError?.let { return Result.failure(it) }
            createdEmails += internalEmail
            val account = CreatedAuthAccountResult(
                uid = nextUid,
                internalEmail = internalEmail
            )
            val rollback = object : SupervisorAuthRollbackHandle {
                override suspend fun deleteCreatedUser(): Result<Unit> {
                    deleteCalls++
                    deleteCreatedUserError?.let { return Result.failure(it) }
                    return Result.success(Unit)
                }

                override suspend fun cleanup() {
                    cleanupCalls++
                }
            }
            return Result.success(
                object : SupervisorAuthCreationSession {
                    override val account = account
                    override val rollbackHandle = rollback
                }
            )
        }
    }

    private lateinit var fakeGateway: FakeSupervisorProvisioningGateway
    private lateinit var fakeProvisioner: FakeSupervisorAuthProvisioner
    private lateinit var remoteDataSource: UserRemoteDataSource
    private lateinit var userRepository: UserRepositoryImpl
    private lateinit var supervisionRepository: SupervisionRepositoryImpl
    private lateinit var createSupervisorUseCase: CreateSupervisorUseCase

    private val createdTs = Timestamp(Date(1_780_000_000_000L))

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        fakeGateway = FakeSupervisorProvisioningGateway()
        fakeProvisioner = FakeSupervisorAuthProvisioner()
        remoteDataSource = UserRemoteDataSource(
            gateway = fakeGateway,
            provisioningGateway = fakeGateway,
            supervisorAuthProvisioner = fakeProvisioner
        )
        userRepository = UserRepositoryImpl(
            userDao = db.userDao(),
            authSessionProvider = testAuthSessionProvider,
            userRemoteDataSource = remoteDataSource
        )
        supervisionRepository = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepository,
            authSessionProvider = testAuthSessionProvider
        )
        createSupervisorUseCase = CreateSupervisorUseCase(userRepository)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun makeAdminUser(): User = User(
        uid = "uid_admin_001",
        employeeId = "admin001",
        fullName = "المدير العام",
        role = UserRole.GENERAL_ADMIN,
        administrationId = "ALL",
        specialization = null,
        phone = null,
        internalEmail = "emp.admin001@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = 1_780_000_000_000L
    )

    private fun makeManagerUser(): User = User(
        uid = "uid_mgr_001",
        employeeId = "mgra001",
        fullName = "مدير إدارة شرق",
        role = UserRole.ADMINISTRATION_MANAGER,
        administrationId = "admin_a",
        specialization = null,
        phone = null,
        internalEmail = "emp.mgra001@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = 1_780_000_000_000L
    )

    private fun seedAdminSessionAndProfiles() = runBlocking {
        val admin = makeAdminUser()
        val adminSession = AuthenticatedAuthSession(
            uid = admin.uid,
            email = admin.internalEmail,
            sessionEpoch = 1L
        )
        sessionSnapshot = AuthSessionSnapshot.Authenticated(adminSession)
        userRepository.saveVerifiedUser(
            ServerVerifiedUser.fromServerVerification(
                admin,
                AuthVerificationState.ServerVerified(
                    uid = admin.uid,
                    employeeId = admin.employeeId,
                    internalEmail = admin.internalEmail,
                    sessionEpoch = 1L
                )
            )
        )
        fakeGateway.callerProfiles[admin.employeeId] = RemoteUserSnapshotData(
            exists = true,
            uid = admin.uid,
            employeeId = admin.employeeId,
            fullName = admin.fullName,
            roleRaw = UserRole.GENERAL_ADMIN.name,
            administrationId = "ALL",
            specialization = null,
            phone = null,
            internalEmail = admin.internalEmail,
            isActive = true,
            isApproved = true,
            rawCreatedAt = createdTs
        )
        fakeGateway.storedUsers[admin.employeeId] = RawUserDocument(
            documentId = admin.employeeId,
            uid = admin.uid,
            employeeId = admin.employeeId,
            fullName = admin.fullName,
            roleRaw = UserRole.GENERAL_ADMIN.name,
            administrationId = "ALL",
            specialization = null,
            phone = null,
            internalEmail = admin.internalEmail,
            isActive = true,
            isApproved = true,
            rawCreatedAt = createdTs
        )
        fakeGateway.activeAdministrations["admin_a"] = true
        fakeGateway.activeAdministrations["admin_inactive"] = false
        db.supervisionDao().insertAdministration(
            AdministrationEntity("admin_a", "إدارة شرق التعليمية", "أحمد", "0100", true)
        )
        db.supervisionDao().insertAdministration(
            AdministrationEntity("admin_inactive", "إدارة معطلة", "خالد", "0200", false)
        )
    }

    @Test
    fun `01 validator normalizes employeeId derives email enforces approval policy and redacts password`() {
        val request = CreateSupervisorRequest(
            employeeId = "  SUP_099 ",
            fullName = "  سالم محمد عبد الله  ",
            administrationId = " admin_a ",
            specialization = "  الرياضيات ",
            phone = " 01012345678 ",
            initialPassword = "Secret@123"
        )
        assertFalse(request.toString().contains("Secret@123"))
        assertTrue(request.toString().contains("[REDACTED]"))

        val result = UserCreationValidator.validate(
            request = request,
            validActiveAdministrationIds = setOf("admin_a")
        )
        assertTrue(result is UserCreationValidationResult.Valid)
        val valid = (result as UserCreationValidationResult.Valid).input
        assertEquals("sup_099", valid.employeeId)
        assertEquals("emp.sup_099@system.internal", valid.internalEmail)
        assertEquals("سالم محمد عبد الله", valid.fullName)
        assertEquals(UserRole.SUPERVISOR, valid.role)
        assertEquals("admin_a", valid.administrationId)
        assertEquals("الرياضيات", valid.specialization)
        assertEquals("01012345678", valid.phone)
        assertEquals(UserAccountCreationPolicy.NEW_SUPERVISOR_IS_ACTIVE, valid.isActive)
        assertEquals(UserAccountCreationPolicy.NEW_SUPERVISOR_IS_APPROVED, valid.isApproved)
        assertTrue(valid.isActive)
        assertFalse("Supervisor must NOT be auto-approved", valid.isApproved)
        assertFalse(valid.toString().contains("Secret@123"))
    }

    @Test
    fun `02 validator rejects invalid fields short password bad admin bad phone and oversized spec`() {
        val invalid = UserCreationValidator.validate(
            request = CreateSupervisorRequest(
                employeeId = "ab",
                fullName = "أ",
                administrationId = "ALL",
                specialization = "س".repeat(101),
                phone = "abc12",
                initialPassword = "12345"
            ),
            validActiveAdministrationIds = setOf("admin_a")
        )
        assertTrue(invalid is UserCreationValidationResult.Invalid)
        val errors = (invalid as UserCreationValidationResult.Invalid).fieldErrors
        assertTrue(errors.containsKey(UserCreationFieldError.INVALID_EMPLOYEE_ID))
        assertTrue(errors.containsKey(UserCreationFieldError.INVALID_FULL_NAME))
        assertTrue(errors.containsKey(UserCreationFieldError.INVALID_ADMINISTRATION_ID))
        assertTrue(errors.containsKey(UserCreationFieldError.INVALID_SPECIALIZATION))
        assertTrue(errors.containsKey(UserCreationFieldError.INVALID_PHONE))
        assertTrue(errors.containsKey(UserCreationFieldError.INVALID_PASSWORD))

        val inactiveAdminResult = UserCreationValidator.validate(
            request = CreateSupervisorRequest(
                employeeId = "sup100",
                fullName = "سالم علي",
                administrationId = "admin_inactive",
                specialization = "",
                phone = "",
                initialPassword = "Strong123"
            ),
            validActiveAdministrationIds = setOf("admin_a")
        )
        assertTrue(inactiveAdminResult is UserCreationValidationResult.Invalid)
        assertTrue(
            (inactiveAdminResult as UserCreationValidationResult.Invalid).fieldErrors
                .containsKey(UserCreationFieldError.INVALID_ADMINISTRATION_ID)
        )
    }

    @Test
    fun `03 successful creation uses derived email secondary provisioner keeps admin session intact and caches user`() = runBlocking {
        seedAdminSessionAndProfiles()
        val beforeSession = testAuthSessionProvider.getCurrentSession()

        val result = createSupervisorUseCase(
            CreateSupervisorRequest(
                employeeId = "SUP_NEW_01",
                fullName = "أحمد منصور",
                administrationId = "admin_a",
                specialization = "العلوم",
                phone = "01099887766",
                initialPassword = "InitPass#1"
            )
        )

        assertTrue("Expected creation to succeed, got: ${result.exceptionOrNull()}", result.isSuccess)
        val created = result.getOrThrow()
        assertEquals("sup_new_01", created.employeeId)
        assertEquals("emp.sup_new_01@system.internal", created.internalEmail)
        assertEquals(UserRole.SUPERVISOR, created.role)
        assertEquals("admin_a", created.administrationId)
        assertEquals("uid_new_sup_001", created.uid)
        assertTrue(created.isActive)
        assertFalse("Created supervisor must await administrative approval", created.isApproved)

        assertEquals(listOf("emp.sup_new_01@system.internal"), fakeProvisioner.createdEmails)
        assertEquals(1, fakeProvisioner.cleanupCalls)
        assertEquals(0, fakeProvisioner.deleteCalls)

        // Primary GENERAL_ADMIN session must remain untouched
        val afterSession = testAuthSessionProvider.getCurrentSession()
        assertEquals(beforeSession, afterSession)

        // Cached in Room immediately
        val cached = userRepository.getUser("sup_new_01")
        assertNotNull(cached)
        assertEquals("أحمد منصور", cached?.fullName)
        assertFalse(cached?.isApproved ?: true)
    }

    @Test
    fun `04 duplicate employeeId rejected locally and on server BEFORE creating Auth account`() = runBlocking {
        seedAdminSessionAndProfiles()

        // Existing user on server only (not yet in local Room)
        fakeGateway.storedUsers["sup_exist"] = RawUserDocument(
            documentId = "sup_exist",
            uid = "uid_sup_exist",
            employeeId = "sup_exist",
            fullName = "موجه مسجل",
            roleRaw = UserRole.SUPERVISOR.name,
            administrationId = "admin_a",
            specialization = null,
            phone = null,
            internalEmail = "emp.sup_exist@system.internal",
            isActive = true,
            isApproved = true,
            rawCreatedAt = createdTs
        )

        val dupServerResult = createSupervisorUseCase(
            CreateSupervisorRequest(
                employeeId = "sup_exist",
                fullName = "موجه مكرر",
                administrationId = "admin_a",
                specialization = null,
                phone = null,
                initialPassword = "Password123"
            )
        )
        assertTrue(dupServerResult.isFailure)
        assertTrue(dupServerResult.exceptionOrNull() is SupervisorCreationDuplicateException)
        assertEquals("Must NOT create Auth account for duplicate Firestore user", 0, fakeProvisioner.invocationCount)

        // Auth collision mapped cleanly
        fakeProvisioner.authError = SupervisorCreationDuplicateException(
            "يوجد حساب مصادقة مسجل مسبقًا لهذا الرقم الوظيفي."
        )
        val authCollisionResult = createSupervisorUseCase(
            CreateSupervisorRequest(
                employeeId = "sup_auth_dup",
                fullName = "موجه متعارض",
                administrationId = "admin_a",
                specialization = null,
                phone = null,
                initialPassword = "Password123"
            )
        )
        assertTrue(authCollisionResult.isFailure)
        assertTrue(authCollisionResult.exceptionOrNull() is SupervisorCreationDuplicateException)
    }

    @Test
    fun `05 firestore write failure after Auth success rolls back Auth user keeps Room clean and does not leak secrets`() = runBlocking {
        seedAdminSessionAndProfiles()
        val secretPass = "SuperSecret!9988"
        fakeGateway.createDocError = FirebaseFirestoreException(
            "Simulated Firestore write failure",
            FirebaseFirestoreException.Code.PERMISSION_DENIED
        )

        val result = createSupervisorUseCase(
            CreateSupervisorRequest(
                employeeId = "sup_fail_01",
                fullName = "موجه متعثر",
                administrationId = "admin_a",
                specialization = "لغة عربية",
                phone = null,
                initialPassword = secretPass
            )
        )

        assertTrue(result.isFailure)
        val err = result.exceptionOrNull()
        assertTrue(err is SupervisorCreationPersistenceException)
        val persistenceEx = err as SupervisorCreationPersistenceException
        assertTrue("Expected Auth rollback to be executed", persistenceEx.authRollbackSucceeded)
        assertEquals(1, fakeProvisioner.deleteCalls)
        assertNull("Unpersisted supervisor must NOT be saved in Room", userRepository.getUser("sup_fail_01"))

        val msg = persistenceEx.message.orEmpty()
        assertFalse("Error message must never leak password", msg.contains(secretPass))
        assertFalse("Error message must never leak UID", msg.contains("uid_new_sup_001"))
        assertFalse("Error message must never leak email", msg.contains("emp.sup_fail_01@system.internal"))
        assertTrue("Admin session must stay intact after rollback", testAuthSessionProvider.getCurrentSession()?.uid == "uid_admin_001")
    }

    @Test
    fun `06 non general admin roles and server-demoted caller blocked at repository and remote source`() = runBlocking {
        val manager = makeManagerUser()
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession(manager.uid, manager.internalEmail, 2L)
        )
        userRepository.saveVerifiedUser(
            ServerVerifiedUser.fromServerVerification(
                manager,
                AuthVerificationState.ServerVerified(manager.uid, manager.employeeId, manager.internalEmail, 2L)
            )
        )
        fakeGateway.callerProfiles[manager.employeeId] = RemoteUserSnapshotData(
            exists = true,
            uid = manager.uid,
            employeeId = manager.employeeId,
            fullName = manager.fullName,
            roleRaw = UserRole.ADMINISTRATION_MANAGER.name,
            administrationId = "admin_a",
            specialization = null,
            phone = null,
            internalEmail = manager.internalEmail,
            isActive = true,
            isApproved = true,
            rawCreatedAt = createdTs
        )
        fakeGateway.activeAdministrations["admin_a"] = true

        val repoResult = createSupervisorUseCase(
            CreateSupervisorRequest(
                employeeId = "sup_unauth",
                fullName = "محاولة غير مصرحة",
                administrationId = "admin_a",
                specialization = null,
                phone = null,
                initialPassword = "Password123"
            )
        )
        assertTrue(repoResult.isFailure)
        assertTrue(repoResult.exceptionOrNull() is UserDirectoryPermissionException)
        assertEquals(0, fakeProvisioner.invocationCount)

        // Direct remote source guard check as well
        val directRemoteResult = remoteDataSource.createSupervisor(
            requesterRole = UserRole.ADMINISTRATION_MANAGER,
            input = (UserCreationValidator.validate(
                CreateSupervisorRequest(
                    employeeId = "sup_unauth2",
                    fullName = "محاولة مباشرة",
                    administrationId = "admin_a",
                    specialization = null,
                    phone = null,
                    initialPassword = "Password123"
                )
            ) as UserCreationValidationResult.Valid).input
        )
        assertTrue(directRemoteResult.isFailure)
        assertTrue(directRemoteResult.exceptionOrNull() is UserDirectoryPermissionException)
        assertEquals(0, fakeProvisioner.invocationCount)
    }

    @Test
    fun `07 ViewModel and UserFormDialog create supervisor refresh list and clear password`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            seedAdminSessionAndProfiles()
            val admin = makeAdminUser()
            val viewModel = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = admin,
                createSupervisorUseCase = createSupervisorUseCase
            )
            advanceUntilIdle()

            composeTestRule.setContent {
                val state by viewModel.uiState.collectAsState()
                UsersTabContent(
                    uiState = state,
                    onSearchQueryChange = viewModel::onSearchQueryChange,
                    onRoleFilterChange = viewModel::setRoleFilter,
                    onAdministrationFilterChange = viewModel::setAdministrationFilter,
                    onRefresh = viewModel::refresh,
                    onUserClick = viewModel::selectUserForDetail,
                    onDismissDetail = { viewModel.selectUserForDetail(null) },
                    onClearError = viewModel::clearError,
                    canCreateSupervisor = true,
                    onDismissAddDialog = viewModel::closeAddSupervisorDialog,
                    onFormEmployeeIdChange = viewModel::onFormEmployeeIdChange,
                    onFormFullNameChange = viewModel::onFormFullNameChange,
                    onFormAdministrationChange = viewModel::onFormAdministrationChange,
                    onFormSpecializationChange = viewModel::onFormSpecializationChange,
                    onFormPhoneChange = viewModel::onFormPhoneChange,
                    onFormPasswordChange = viewModel::onFormPasswordChange,
                    onToggleFormPasswordVisibility = viewModel::onToggleFormPasswordVisibility,
                    onSubmitCreateSupervisor = viewModel::submitCreateSupervisor,
                    onClearSuccess = viewModel::clearSuccessMessage
                )
            }

            // Open dialog via ViewModel (matches clicking add_supervisor_fab in GeneralAdminScreen)
            viewModel.openAddSupervisorDialog()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("user_form_dialog").assertIsDisplayed()

            // First try invalid submit (short employeeId)
            composeTestRule.onNodeWithTag("user_form_employee_id_input").performScrollTo().performTextInput("ab")
            composeTestRule.onNodeWithTag("user_form_submit_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("user_form_error_text").assertIsDisplayed()
            assertEquals(0, fakeProvisioner.invocationCount)

            // Exercise administration dropdown & password toggle, then fill valid details
            composeTestRule.onNodeWithTag("user_form_administration_dropdown").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("user_form_admin_option_admin_a").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("user_form_toggle_password_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()

            viewModel.onFormEmployeeIdChange("sup_ui_01")
            viewModel.onFormFullNameChange("خالد محمود")
            viewModel.onFormAdministrationChange("admin_a")
            viewModel.onFormSpecializationChange("الفيزياء")
            viewModel.onFormPhoneChange("01055443322")
            viewModel.onFormPasswordChange("Strong@2026")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("user_form_submit_button").performClick()
            advanceUntilIdle()
            composeTestRule.waitForIdle()

            assertFalse(viewModel.uiState.value.isAddDialogVisible)
            assertEquals("", viewModel.uiState.value.formInitialPassword)
            composeTestRule.onNodeWithTag("users_success_banner").assertIsDisplayed()
            composeTestRule.onNodeWithTag("users_list")
                .performScrollToNode(hasTestTag("user_item_sup_ui_01"))
            composeTestRule.onNodeWithTag("user_item_sup_ui_01").assertIsDisplayed()
            assertEquals(1, fakeGateway.createdPayloads.size)
            assertFalse(viewModel.uiState.value.users.first { it.employeeId == "sup_ui_01" }.isApproved)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `08 Administration Manager never sees UserFormDialog and cannot submit creation via ViewModel`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val manager = makeManagerUser()
            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession(manager.uid, manager.internalEmail, 3L)
            )
            userRepository.saveVerifiedUser(
                ServerVerifiedUser.fromServerVerification(
                    manager,
                    AuthVerificationState.ServerVerified(manager.uid, manager.employeeId, manager.internalEmail, 3L)
                )
            )
            fakeGateway.callerProfiles[manager.employeeId] = RemoteUserSnapshotData(
                exists = true,
                uid = manager.uid,
                employeeId = manager.employeeId,
                fullName = manager.fullName,
                roleRaw = UserRole.ADMINISTRATION_MANAGER.name,
                administrationId = "admin_a",
                specialization = null,
                phone = null,
                internalEmail = manager.internalEmail,
                isActive = true,
                isApproved = true,
                rawCreatedAt = createdTs
            )

            val managerVm = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = manager,
                initialAdministrationFilter = manager.administrationId,
                createSupervisorUseCase = createSupervisorUseCase
            )
            advanceUntilIdle()

            composeTestRule.setContent {
                val state by managerVm.uiState.collectAsState()
                UsersTabContent(
                    uiState = state,
                    onSearchQueryChange = managerVm::onSearchQueryChange,
                    onRoleFilterChange = managerVm::setRoleFilter,
                    onAdministrationFilterChange = managerVm::setAdministrationFilter,
                    onRefresh = managerVm::refresh,
                    onUserClick = managerVm::selectUserForDetail,
                    onDismissDetail = { managerVm.selectUserForDetail(null) },
                    onClearError = managerVm::clearError,
                    canCreateSupervisor = false
                )
            }

            managerVm.openAddSupervisorDialog()
            managerVm.submitCreateSupervisor()
            advanceUntilIdle()
            composeTestRule.waitForIdle()

            assertFalse(managerVm.uiState.value.isAddDialogVisible)
            composeTestRule.onNodeWithTag("user_form_dialog").assertDoesNotExist()
            composeTestRule.onNodeWithTag("add_supervisor_fab").assertDoesNotExist()
            assertEquals(0, fakeProvisioner.invocationCount)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
