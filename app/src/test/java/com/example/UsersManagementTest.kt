package com.example

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.remote.RawUserDocument
import com.example.data.remote.UserDirectoryFirestoreGateway
import com.example.data.remote.UserDirectoryNetworkException
import com.example.data.remote.UserDirectoryPermissionException
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.remote.UserDirectoryServerException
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
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshUsersUseCase
import com.example.presentation.admin.UserStatusFilter
import com.example.presentation.admin.UsersTabContent
import com.example.presentation.admin.UsersUiState
import com.example.presentation.admin.UsersViewModel
import com.example.security.RemoteUserSnapshotData
import com.google.firebase.FirebaseNetworkException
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
class UsersManagementTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private var sessionSnapshot: AuthSessionSnapshot =
        AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)

    private val testAuthSessionProvider = object : AuthSessionProvider {
        override fun getCurrentSession(): AuthenticatedAuthSession? {
            return (sessionSnapshot as? AuthSessionSnapshot.Authenticated)?.session
        }

        override fun getSessionSnapshot(): AuthSessionSnapshot = sessionSnapshot
    }

    private class FakeUserDirectoryFirestoreGateway : UserDirectoryFirestoreGateway {
        var callerProfiles: MutableMap<String, RemoteUserSnapshotData> = mutableMapOf()
        var allDocs: List<RawUserDocument> = emptyList()
        var callerProfileError: Throwable? = null
        var listUsersError: Throwable? = null
        var listAllCalls = 0
        var listByAdminCalls = mutableListOf<String>()

        override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData {
            callerProfileError?.let { throw it }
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

        override suspend fun listAllUserDocuments(): List<RawUserDocument> {
            listAllCalls++
            listUsersError?.let { throw it }
            return allDocs
        }

        override suspend fun listUserDocumentsByAdministration(administrationId: String): List<RawUserDocument> {
            listByAdminCalls.add(administrationId)
            listUsersError?.let { throw it }
            return allDocs.filter { it.administrationId == administrationId }
        }
    }

    private lateinit var fakeGateway: FakeUserDirectoryFirestoreGateway
    private lateinit var remoteDataSource: UserRemoteDataSource
    private lateinit var userRepository: UserRepositoryImpl
    private lateinit var supervisionRepository: SupervisionRepositoryImpl

    private val createdTs = Timestamp(Date(1_780_000_000_000L))

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        fakeGateway = FakeUserDirectoryFirestoreGateway()
        remoteDataSource = UserRemoteDataSource(fakeGateway)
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
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun makeRawDoc(
        employeeId: String,
        uid: String,
        fullName: String,
        role: UserRole,
        administrationId: String,
        specialization: String? = null,
        phone: String? = null,
        isActive: Boolean = true,
        isApproved: Boolean = true
    ): RawUserDocument {
        return RawUserDocument(
            documentId = employeeId,
            uid = uid,
            employeeId = employeeId,
            fullName = fullName,
            roleRaw = role.name,
            administrationId = administrationId,
            specialization = specialization,
            phone = phone,
            internalEmail = "emp.$employeeId@system.internal",
            isActive = isActive,
            isApproved = isApproved,
            rawCreatedAt = createdTs
        )
    }

    private fun makeSnapshot(
        employeeId: String,
        uid: String,
        fullName: String,
        role: UserRole,
        administrationId: String,
        isActive: Boolean = true,
        isApproved: Boolean = true
    ): RemoteUserSnapshotData {
        return RemoteUserSnapshotData(
            exists = true,
            uid = uid,
            employeeId = employeeId,
            fullName = fullName,
            roleRaw = role.name,
            administrationId = administrationId,
            specialization = null,
            phone = null,
            internalEmail = "emp.$employeeId@system.internal",
            isActive = isActive,
            isApproved = isApproved,
            rawCreatedAt = createdTs
        )
    }

    private fun makeDomainUser(
        employeeId: String,
        uid: String,
        fullName: String,
        role: UserRole,
        administrationId: String,
        specialization: String? = null,
        phone: String? = null,
        isActive: Boolean = true,
        isApproved: Boolean = true
    ): User {
        return User(
            uid = uid,
            employeeId = employeeId,
            fullName = fullName,
            role = role,
            administrationId = administrationId,
            specialization = specialization,
            phone = phone,
            internalEmail = "emp.$employeeId@system.internal",
            isActive = isActive,
            isApproved = isApproved,
            createdAt = 1_780_000_000_000L
        )
    }

    private suspend fun seedVerifiedLocalUser(user: User) {
        userRepository.saveVerifiedUser(
            ServerVerifiedUser.fromServerVerification(
                user,
                AuthVerificationState.ServerVerified(
                    uid = user.uid,
                    employeeId = user.employeeId,
                    internalEmail = user.internalEmail,
                    sessionEpoch = 100L
                )
            )
        )
    }

    // 1. GENERAL_ADMIN reads users within scope
    @Test
    fun scenario1_generalAdminCanReadAllUsersWithinScope() = runBlocking {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        )
        fakeGateway.callerProfiles["admin01"] = makeSnapshot(
            "admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"
        )
        fakeGateway.allDocs = listOf(
            makeRawDoc("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"),
            makeRawDoc("mgr01", "uid_mgr1", "مدير إدارة القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"),
            makeRawDoc("sup01", "uid_sup1", "موجه رياضيات", UserRole.SUPERVISOR, "admin_cairo", "رياضيات", "0100111222"),
            makeRawDoc("sup02", "uid_sup2", "موجه علوم", UserRole.SUPERVISOR, "admin_giza", "علوم", "0100333444")
        )

        val refreshResult = userRepository.refreshUsers()
        assertTrue(refreshResult.isSuccess)
        assertEquals(1, fakeGateway.listAllCalls)
        assertTrue(fakeGateway.listByAdminCalls.isEmpty())

        val allUsers = userRepository.getUsers().first()
        assertEquals(4, allUsers.size)
        assertTrue(allUsers.any { it.role == UserRole.GENERAL_ADMIN })
        assertTrue(allUsers.any { it.role == UserRole.ADMINISTRATION_MANAGER })
        assertTrue(allUsers.count { it.role == UserRole.SUPERVISOR } == 2)
    }

    // 2. Search by name or employeeId only (and never expose/search internalEmail or uid)
    @Test
    fun scenario2_searchMatchesNameAndEmployeeIdOnly_andDetailHidesSensitiveCredentials() {
        val admin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
        val sup1 = makeDomainUser("sup101", "uid_sup101", "أحمد محمود", UserRole.SUPERVISOR, "admin_cairo", "رياضيات", "01012345678")
        val sup2 = makeDomainUser("sup202", "uid_sup202", "سارة حسن", UserRole.SUPERVISOR, "admin_giza", "علوم", "01087654321")

        var searchQueryState = ""
        composeTestRule.setContent {
            var query by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
            var selectedUser by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<User?>(null) }
            UsersTabContent(
                uiState = UsersUiState(
                    users = listOf(sup1, sup2),
                    currentUser = admin,
                    searchQuery = query,
                    selectedUserForDetail = selectedUser
                ),
                onSearchQueryChange = {
                    query = it
                    searchQueryState = it
                },
                onRoleFilterChange = {},
                onAdministrationFilterChange = {},
                onRefresh = {},
                onUserClick = { selectedUser = it },
                onDismissDetail = { selectedUser = null },
                onClearError = {}
            )
        }

        // Search by fullName
        composeTestRule.onNodeWithTag("user_search_input").performTextInput("أحمد")
        assertEquals("أحمد", searchQueryState)
        composeTestRule.onNodeWithTag("user_item_sup101").assertIsDisplayed()
        composeTestRule.onNodeWithTag("user_item_sup202").assertDoesNotExist()

        // Clear search and search by employeeId
        composeTestRule.onNodeWithTag("clear_user_search_button").performClick()
        composeTestRule.onNodeWithTag("user_search_input").performTextInput("sup202")
        composeTestRule.onNodeWithTag("user_item_sup202").assertIsDisplayed()
        composeTestRule.onNodeWithTag("user_item_sup101").assertDoesNotExist()

        // Searching by internalEmail must NOT match
        composeTestRule.onNodeWithTag("clear_user_search_button").performClick()
        composeTestRule.onNodeWithTag("user_search_input").performTextInput("system.internal")
        composeTestRule.onNodeWithTag("users_empty_state").assertIsDisplayed()

        // Clear search, open detail dialog, assert sensitive fields are NOT displayed
        composeTestRule.onNodeWithTag("clear_user_search_button").performClick()
        composeTestRule.onNodeWithTag("user_item_sup101").performClick()
        composeTestRule.onNodeWithTag("user_detail_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithText("01012345678").assertIsDisplayed()
        assertTrue(composeTestRule.onAllNodesWithText("emp.sup101@system.internal").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("uid_sup101").fetchSemanticsNodes().isEmpty())
    }

    // 3. Filter by role and administration (plus collector cancellation in ViewModel)
    @Test
    fun scenario3_generalAdminFiltersByRoleAndAdministration() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val admin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
            )
            fakeGateway.callerProfiles["admin01"] = makeSnapshot(
                "admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"
            )
            fakeGateway.allDocs = listOf(
                makeRawDoc("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"),
                makeRawDoc("mgr01", "uid_mgr1", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"),
                makeRawDoc("sup01", "uid_sup1", "موجه القاهرة", UserRole.SUPERVISOR, "admin_cairo", "رياضيات"),
                makeRawDoc("sup02", "uid_sup2", "موجه الجيزة", UserRole.SUPERVISOR, "admin_giza", "علوم")
            )

            val vmStore = ViewModelStore()
            val viewModel = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = admin
            )
            vmStore.put("users", viewModel)
            try {
                advanceUntilIdle()
                assertEquals(4, viewModel.uiState.value.users.size)

                viewModel.setRoleFilter(UserRole.SUPERVISOR)
                advanceUntilIdle()
                assertEquals(2, viewModel.uiState.value.users.size)
                assertTrue(viewModel.uiState.value.users.all { it.role == UserRole.SUPERVISOR })

                viewModel.setAdministrationFilter("admin_cairo")
                advanceUntilIdle()
                assertEquals(1, viewModel.uiState.value.users.size)
                assertEquals("sup01", viewModel.uiState.value.users.first().employeeId)
            } finally {
                vmStore.clear()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    // 4. ADMINISTRATION_MANAGER isolation across RemoteDataSource & Repository
    @Test
    fun scenario4_administrationManagerIsolatedAtRemoteAndRepositoryLayers() = runBlocking {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession("uid_mgr_cairo", "emp.mgrcairo@system.internal", 100L)
        )
        fakeGateway.callerProfiles["mgrcairo"] = makeSnapshot(
            "mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"
        )
        fakeGateway.allDocs = listOf(
            makeRawDoc("mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"),
            makeRawDoc("sup_cairo", "uid_sup_c", "موجه القاهرة", UserRole.SUPERVISOR, "admin_cairo", "رياضيات"),
            makeRawDoc("mgr_cairo_2", "uid_mgr_c2", "مدير إدارة آخر", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"),
            makeRawDoc("sup_giza", "uid_sup_g", "موجه الجيزة", UserRole.SUPERVISOR, "admin_giza", "علوم")
        )

        // Direct RemoteDataSource enforcement: must query by administrationId and strip non-supervisors
        val remoteFetch = remoteDataSource.fetchUsers(UserRole.ADMINISTRATION_MANAGER, "admin_cairo")
        assertTrue(remoteFetch.isSuccess)
        assertEquals(listOf("admin_cairo"), fakeGateway.listByAdminCalls)
        assertEquals(0, fakeGateway.listAllCalls)
        val remoteUsers = remoteFetch.getOrThrow()
        assertEquals(1, remoteUsers.size)
        assertEquals("sup_cairo", remoteUsers.first().employeeId)

        // Repository refresh & Room query enforcement
        val refreshResult = userRepository.refreshUsers()
        assertTrue(refreshResult.isSuccess)
        val visible = userRepository.getUsers(
            roleFilter = UserRole.GENERAL_ADMIN,
            administrationFilter = "admin_giza"
        ).first()
        assertEquals(1, visible.size)
        assertEquals("sup_cairo", visible.first().employeeId)
        assertEquals("admin_cairo", visible.first().administrationId)
        assertEquals(UserRole.SUPERVISOR, visible.first().role)
    }

    // 5. ADMINISTRATION_MANAGER cannot change role or administration filter in ViewModel
    @Test
    fun scenario5_administrationManagerCannotAlterRoleOrAdministrationFilter() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val manager = makeDomainUser(
                "mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"
            )
            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession("uid_mgr_cairo", "emp.mgrcairo@system.internal", 100L)
            )
            fakeGateway.callerProfiles["mgrcairo"] = makeSnapshot(
                "mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"
            )
            fakeGateway.allDocs = listOf(
                makeRawDoc("mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"),
                makeRawDoc("sup_cairo", "uid_sup_c", "موجه القاهرة", UserRole.SUPERVISOR, "admin_cairo"),
                makeRawDoc("sup_giza", "uid_sup_g", "موجه الجيزة", UserRole.SUPERVISOR, "admin_giza")
            )

            val vmStore = ViewModelStore()
            val viewModel = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = manager
            )
            vmStore.put("users", viewModel)
            try {
                advanceUntilIdle()

                // Attempt to widen scope in ViewModel
                viewModel.setRoleFilter(UserRole.GENERAL_ADMIN)
                viewModel.setAdministrationFilter("admin_giza")
                advanceUntilIdle()

                assertEquals(UserRole.SUPERVISOR, viewModel.uiState.value.selectedRoleFilter)
                assertEquals("admin_cairo", viewModel.uiState.value.selectedAdministrationFilter)
                assertEquals(1, viewModel.uiState.value.users.size)
                assertEquals("sup_cairo", viewModel.uiState.value.users.first().employeeId)
            } finally {
                vmStore.clear()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    // 6. SUPERVISOR blocked at RemoteDataSource, Repository, ViewModel, and UI
    @Test
    fun scenario6_supervisorBlockedAcrossAllLayers() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val supervisor = makeDomainUser(
                "sup01", "uid_sup1", "موجه", UserRole.SUPERVISOR, "admin_cairo"
            )
            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession("uid_sup1", "emp.sup01@system.internal", 100L)
            )
            seedVerifiedLocalUser(supervisor)
            fakeGateway.callerProfiles["sup01"] = makeSnapshot(
                "sup01", "uid_sup1", "موجه", UserRole.SUPERVISOR, "admin_cairo"
            )

            // Remote layer blocks immediately without querying Firestore
            val remoteResult = remoteDataSource.fetchUsers(UserRole.SUPERVISOR, "admin_cairo")
            assertTrue(remoteResult.isFailure)
            assertTrue(remoteResult.exceptionOrNull() is UserDirectoryPermissionException)
            assertEquals(0, fakeGateway.listAllCalls)
            assertTrue(fakeGateway.listByAdminCalls.isEmpty())

            // Repository blocks both Flow and refresh
            assertTrue(userRepository.getUsers().first().isEmpty())
            val repoRefresh = userRepository.refreshUsers()
            assertTrue(repoRefresh.isFailure)
            assertTrue(repoRefresh.exceptionOrNull() is UserDirectoryPermissionException)

            // ViewModel blocks immediately
            val viewModel = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = supervisor
            )
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.isAccessDenied)
            assertTrue(viewModel.uiState.value.users.isEmpty())

            // UI shows access denied state
            composeTestRule.setContent {
                UsersTabContent(
                    uiState = viewModel.uiState.value,
                    onSearchQueryChange = {},
                    onRoleFilterChange = {},
                    onAdministrationFilterChange = {},
                    onRefresh = {},
                    onUserClick = {},
                    onDismissDetail = {},
                    onClearError = {}
                )
            }
            composeTestRule.onNodeWithTag("users_access_denied_state").assertIsDisplayed()
        } finally {
            Dispatchers.resetMain()
        }
    }

    // 7. Unauthorized read attempts & stale Room privilege rejection
    @Test
    fun scenario7_unauthorizedAndStaleRoomPrivilegeRejected() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val cachedAdmin = makeDomainUser(
                "admin01", "uid_admin", "مدير سابق", UserRole.GENERAL_ADMIN, "ALL"
            )
            val cachedSupervisor = makeDomainUser(
                "sup01", "uid_sup1", "موجه", UserRole.SUPERVISOR, "admin_cairo"
            )
            seedVerifiedLocalUser(cachedAdmin)
            seedVerifiedLocalUser(cachedSupervisor)

            // 7a. Unauthenticated or blocked session emits emptyList & rejects refresh
            sessionSnapshot = AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)
            assertTrue(userRepository.getUsers().first().isEmpty())
            assertTrue(userRepository.refreshUsers().exceptionOrNull() is UserDirectoryPermissionException)

            sessionSnapshot = AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.PENDING_VERIFICATION)
            assertTrue(userRepository.getUsers().first().isEmpty())
            assertTrue(userRepository.refreshUsers().exceptionOrNull() is UserDirectoryPermissionException)

            // 7b. Stale Room claims GENERAL_ADMIN, but server reports deactivated (isActive = false)
            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
            )
            fakeGateway.callerProfiles["admin01"] = makeSnapshot(
                "admin01", "uid_admin", "مدير سابق", UserRole.GENERAL_ADMIN, "ALL",
                isActive = false, isApproved = true
            )

            val vmStore = ViewModelStore()
            val viewModel = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = cachedAdmin
            )
            vmStore.put("users", viewModel)
            try {
                advanceUntilIdle()

                assertTrue(viewModel.uiState.value.isAccessDenied)
                assertTrue(viewModel.uiState.value.users.isEmpty())
                assertEquals(0, fakeGateway.listAllCalls)
                // Room must also be updated so getUsers() stops trusting stale privilege
                assertTrue(userRepository.getUsers().first().isEmpty())
                assertFalse(userRepository.getUser("admin01")!!.isActive)
            } finally {
                vmStore.clear()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    // 8. Offline / network failure preserves Room data and marks cached data as stale/unverified
    @Test
    fun scenario8_networkFailurePreservesRoomCacheWithWarningNotice() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val admin = makeDomainUser(
                "admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"
            )
            val cachedSupervisor = makeDomainUser(
                "sup01", "uid_sup1", "موجه محفوظ محليًا", UserRole.SUPERVISOR, "admin_cairo"
            )
            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
            )
            seedVerifiedLocalUser(admin)
            seedVerifiedLocalUser(cachedSupervisor)

            fakeGateway.callerProfileError = FirebaseNetworkException("Network unreachable")

            val vmStore = ViewModelStore()
            val viewModel = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = admin
            )
            vmStore.put("users", viewModel)
            try {
                advanceUntilIdle()

                assertTrue(viewModel.uiState.value.isOfflineCachedNotice)
                assertFalse(viewModel.uiState.value.isAccessDenied)
                assertEquals(2, viewModel.uiState.value.users.size)

                composeTestRule.setContent {
                    UsersTabContent(
                        uiState = viewModel.uiState.value,
                        onSearchQueryChange = {},
                        onRoleFilterChange = {},
                        onAdministrationFilterChange = {},
                        onRefresh = {},
                        onUserClick = {},
                        onDismissDetail = {},
                        onClearError = {}
                    )
                }
                composeTestRule.onNodeWithTag("offline_cache_banner").assertIsDisplayed()
                composeTestRule.onNodeWithTag("users_list")
                    .performScrollToNode(hasTestTag("user_item_sup01"))
                composeTestRule.onNodeWithTag("user_item_sup01").assertIsDisplayed()
            } finally {
                vmStore.clear()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    // 9. Firestore error sanitization: no PII / UID / internalEmail / paths leaked
    @Test
    fun scenario9_firestoreErrorsSanitizedWithoutLeakingPii() = runBlocking {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        )
        fakeGateway.callerProfiles["admin01"] = makeSnapshot(
            "admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"
        )

        // Case A: PERMISSION_DENIED with sensitive PII in underlying exception
        fakeGateway.listUsersError = FirebaseFirestoreException(
            "PERMISSION_DENIED for uid_secret_12345 email emp.secret@system.internal at /users/secret99",
            FirebaseFirestoreException.Code.PERMISSION_DENIED
        )
        val permResult = userRepository.refreshUsers()
        val permEx = permResult.exceptionOrNull()
        assertTrue(permEx is UserDirectoryPermissionException)
        val permMsg = permEx?.message.orEmpty()
        assertFalse(permMsg.contains("uid_secret"))
        assertFalse(permMsg.contains("system.internal"))
        assertFalse(permMsg.contains("/users/secret99"))

        // Case B: UNAVAILABLE -> sanitized network exception
        fakeGateway.listUsersError = FirebaseFirestoreException(
            "UNAVAILABLE at project gen-lang-client-0219230483",
            FirebaseFirestoreException.Code.UNAVAILABLE
        )
        val netResult = userRepository.refreshUsers()
        val netEx = netResult.exceptionOrNull()
        assertTrue(netEx is UserDirectoryNetworkException)
        assertFalse(netEx?.message.orEmpty().contains("gen-lang-client"))

        // Case C: Generic exception -> sanitized server exception
        fakeGateway.listUsersError = IllegalStateException("Unexpected uid_xyz emp.abc@system.internal")
        val srvResult = userRepository.refreshUsers()
        val srvEx = srvResult.exceptionOrNull()
        assertTrue(srvEx is UserDirectoryServerException)
        assertFalse(srvEx?.message.orEmpty().contains("uid_xyz"))
        assertFalse(srvEx?.message.orEmpty().contains("system.internal"))
    }

    @Test
    fun staleSync1_generalAdminRemovesDeletedUsersAfterSuccessfulRefresh() = runBlocking {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        )
        val admin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
        val keptSup = makeDomainUser("sup01", "uid_sup1", "موجه قديم", UserRole.SUPERVISOR, "admin_cairo")
        val deletedSup = makeDomainUser("sup_del", "uid_sup_del", "موجه محذوف", UserRole.SUPERVISOR, "admin_cairo")
        val deletedMgr = makeDomainUser("mgr_del", "uid_mgr_del", "مدير محذوف", UserRole.ADMINISTRATION_MANAGER, "admin_giza")
        seedVerifiedLocalUser(admin)
        seedVerifiedLocalUser(keptSup)
        seedVerifiedLocalUser(deletedSup)
        seedVerifiedLocalUser(deletedMgr)

        fakeGateway.callerProfiles["admin01"] = makeSnapshot(
            "admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"
        )
        fakeGateway.allDocs = listOf(
            makeRawDoc("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"),
            makeRawDoc("sup01", "uid_sup1", "موجه محدّث", UserRole.SUPERVISOR, "admin_cairo")
        )

        val result = userRepository.refreshUsers()
        assertTrue(result.isSuccess)

        val rawRoomUsers = db.userDao().getAllUsers().first()
        assertEquals(2, rawRoomUsers.size)
        assertEquals(setOf("admin01", "sup01"), rawRoomUsers.map { it.employeeId }.toSet())
        assertEquals("موجه محدّث", db.userDao().getUser("sup01")?.fullName)
        assertEquals(null, db.userDao().getUser("sup_del"))
        assertEquals(null, db.userDao().getUser("mgr_del"))
    }

    @Test
    fun staleSync2_adminManagerRemovesDeletedSupervisorsInOwnAdminWithoutTouchingOtherAdmins() = runBlocking {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession("uid_mgr_cairo", "emp.mgrcairo@system.internal", 100L)
        )
        val mgrCairo = makeDomainUser("mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo")
        val keptCairoSup = makeDomainUser("sup_c1", "uid_sup_c1", "موجه القاهرة الباقي", UserRole.SUPERVISOR, "admin_cairo")
        val deletedCairoSup = makeDomainUser("sup_c_del", "uid_sup_c_del", "موجه القاهرة المحذوف", UserRole.SUPERVISOR, "admin_cairo")
        val otherAdminSup = makeDomainUser("sup_g1", "uid_sup_g1", "موجه الجيزة", UserRole.SUPERVISOR, "admin_giza")
        val otherAdminMgr = makeDomainUser("mgr_g1", "uid_mgr_g1", "مدير الجيزة", UserRole.ADMINISTRATION_MANAGER, "admin_giza")
        val generalAdmin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")

        seedVerifiedLocalUser(mgrCairo)
        seedVerifiedLocalUser(keptCairoSup)
        seedVerifiedLocalUser(deletedCairoSup)
        seedVerifiedLocalUser(otherAdminSup)
        seedVerifiedLocalUser(otherAdminMgr)
        seedVerifiedLocalUser(generalAdmin)

        fakeGateway.callerProfiles["mgrcairo"] = makeSnapshot(
            "mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"
        )
        fakeGateway.allDocs = listOf(
            makeRawDoc("mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"),
            makeRawDoc("sup_c1", "uid_sup_c1", "موجه القاهرة المحدث", UserRole.SUPERVISOR, "admin_cairo"),
            makeRawDoc("sup_g1", "uid_sup_g1", "موجه الجيزة", UserRole.SUPERVISOR, "admin_giza")
        )

        val result = userRepository.refreshUsers()
        assertTrue(result.isSuccess)

        // Deleted supervisor in own administration is removed
        assertEquals(null, db.userDao().getUser("sup_c_del"))
        // Kept supervisor in own administration is updated
        assertEquals("موجه القاهرة المحدث", db.userDao().getUser("sup_c1")?.fullName)
        // Caller manager and all other administrations' records remain untouched in Room
        val allRoomIds = db.userDao().getAllUsers().first().map { it.employeeId }.toSet()
        assertEquals(setOf("mgrcairo", "sup_c1", "sup_g1", "mgr_g1", "admin01"), allRoomIds)
        // Visible users through repository remain strictly scoped to admin_cairo supervisors
        val visible = userRepository.getUsers().first()
        assertEquals(listOf("sup_c1"), visible.map { it.employeeId })
    }

    @Test
    fun staleSync3_networkFailureDuringListFetchPreservesAllLocalRecords() = runBlocking {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        )
        val admin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
        val cachedSup = makeDomainUser("sup01", "uid_sup1", "موجه محفوظ", UserRole.SUPERVISOR, "admin_cairo")
        val cachedMgr = makeDomainUser("mgr01", "uid_mgr1", "مدير محفوظ", UserRole.ADMINISTRATION_MANAGER, "admin_giza")
        seedVerifiedLocalUser(admin)
        seedVerifiedLocalUser(cachedSup)
        seedVerifiedLocalUser(cachedMgr)

        fakeGateway.callerProfiles["admin01"] = makeSnapshot(
            "admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"
        )
        fakeGateway.listUsersError = FirebaseFirestoreException(
            "UNAVAILABLE",
            FirebaseFirestoreException.Code.UNAVAILABLE
        )

        val result = userRepository.refreshUsers()
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is UserDirectoryNetworkException)

        val preservedIds = db.userDao().getAllUsers().first().map { it.employeeId }.toSet()
        assertEquals(setOf("admin01", "sup01", "mgr01"), preservedIds)
    }

    @Test
    fun staleSync4_adminManagerNeverOverwritesOrDeletesOutOfScopeRecords() = runBlocking {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession("uid_mgr_cairo", "emp.mgrcairo@system.internal", 100L)
        )
        val mgrCairo = makeDomainUser("mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo")
        val outOfScopeSup = makeDomainUser("sup_giza", "uid_sup_g", "موجه الجيزة الأصلي", UserRole.SUPERVISOR, "admin_giza")
        val outOfScopeMgr = makeDomainUser("mgr_giza", "uid_mgr_g", "مدير الجيزة الأصلي", UserRole.ADMINISTRATION_MANAGER, "admin_giza")
        seedVerifiedLocalUser(mgrCairo)
        seedVerifiedLocalUser(outOfScopeSup)
        seedVerifiedLocalUser(outOfScopeMgr)

        val rogueRemoteSource = object : UserDirectoryRemoteSource {
            override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> {
                return Result.success(
                    makeSnapshot("mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo")
                )
            }

            override suspend fun fetchUsers(
                requesterRole: UserRole,
                requesterAdministrationId: String
            ): Result<List<User>> {
                return Result.success(
                    listOf(
                        makeDomainUser("sup_cairo", "uid_sup_c", "موجه القاهرة", UserRole.SUPERVISOR, "admin_cairo"),
                        makeDomainUser("sup_giza", "uid_sup_g", "اسم مزيف خارج النطاق", UserRole.SUPERVISOR, "admin_giza"),
                        makeDomainUser("mgr_cairo_other", "uid_mgr_c2", "مدير آخر", UserRole.ADMINISTRATION_MANAGER, "admin_cairo")
                    )
                )
            }
        }

        val repoWithRogueRemote = UserRepositoryImpl(
            userDao = db.userDao(),
            authSessionProvider = testAuthSessionProvider,
            userRemoteDataSource = rogueRemoteSource
        )

        val result = repoWithRogueRemote.refreshUsers()
        assertTrue(result.isSuccess)

        // Out-of-scope records in Room were neither overwritten nor deleted
        assertEquals("موجه الجيزة الأصلي", db.userDao().getUser("sup_giza")?.fullName)
        assertEquals("مدير الجيزة الأصلي", db.userDao().getUser("mgr_giza")?.fullName)
        // Non-supervisor in own admin returned by rogue remote was NOT inserted
        assertEquals(null, db.userDao().getUser("mgr_cairo_other"))
        // Valid in-scope supervisor WAS inserted
        assertEquals("موجه القاهرة", db.userDao().getUser("sup_cairo")?.fullName)
    }

    // 10. ADMINISTRATION_MANAGER filters supervisors by specialization and status when data is available
    @Test
    fun scenario10_administrationManagerFiltersSupervisorsBySpecializationAndStatus() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val manager = makeDomainUser(
                "mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"
            )
            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession("uid_mgr_cairo", "emp.mgrcairo@system.internal", 100L)
            )
            fakeGateway.callerProfiles["mgrcairo"] = makeSnapshot(
                "mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"
            )
            fakeGateway.allDocs = listOf(
                makeRawDoc("mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"),
                makeRawDoc("sup_math", "uid_sup_m", "موجه رياضيات نشط", UserRole.SUPERVISOR, "admin_cairo", "رياضيات", isActive = true, isApproved = true),
                makeRawDoc("sup_sci_inactive", "uid_sup_s", "موجه علوم معطل", UserRole.SUPERVISOR, "admin_cairo", "علوم", isActive = false, isApproved = true),
                makeRawDoc("sup_pending", "uid_sup_p", "موجه رياضيات بانتظار الاعتماد", UserRole.SUPERVISOR, "admin_cairo", "رياضيات", isActive = true, isApproved = false),
                makeRawDoc("sup_giza_physics", "uid_sup_g", "موجه فيزياء الجيزة", UserRole.SUPERVISOR, "admin_giza", "فيزياء", isActive = true, isApproved = true)
            )

            val vmStore = ViewModelStore()
            val viewModel = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = manager
            )
            vmStore.put("users", viewModel)
            try {
                advanceUntilIdle()
                assertEquals(listOf("رياضيات", "علوم"), viewModel.uiState.value.availableSpecializations)

                composeTestRule.setContent {
                    var state by remember { mutableStateOf(viewModel.uiState.value) }
                    UsersTabContent(
                        uiState = state,
                        onSearchQueryChange = {
                            viewModel.onSearchQueryChange(it)
                            state = viewModel.uiState.value
                        },
                        onRoleFilterChange = {
                            viewModel.setRoleFilter(it)
                            state = viewModel.uiState.value
                        },
                        onAdministrationFilterChange = {
                            viewModel.setAdministrationFilter(it)
                            state = viewModel.uiState.value
                        },
                        onRefresh = viewModel::refresh,
                        onUserClick = {
                            viewModel.selectUserForDetail(it)
                            state = viewModel.uiState.value
                        },
                        onDismissDetail = {
                            viewModel.selectUserForDetail(null)
                            state = viewModel.uiState.value
                        },
                        onClearError = {
                            viewModel.clearError()
                            state = viewModel.uiState.value
                        },
                        onSpecializationFilterChange = {
                            viewModel.setSpecializationFilter(it)
                            state = viewModel.uiState.value
                        },
                        onStatusFilterChange = {
                            viewModel.setStatusFilter(it)
                            state = viewModel.uiState.value
                        }
                    )
                }

                // Role and administration filters must NOT be shown to ADMINISTRATION_MANAGER
                composeTestRule.onNodeWithTag("role_filter_dropdown").assertDoesNotExist()
                composeTestRule.onNodeWithTag("admin_filter_dropdown").assertDoesNotExist()
                // Specialization and status filters ARE shown
                composeTestRule.onNodeWithTag("specialization_filter_dropdown").assertIsDisplayed()
                composeTestRule.onNodeWithTag("status_filter_dropdown").assertIsDisplayed()

                // All 3 scoped supervisors visible initially, Giza supervisor excluded
                composeTestRule.onNodeWithTag("users_list").performScrollToNode(hasTestTag("user_item_sup_math"))
                composeTestRule.onNodeWithTag("user_item_sup_math").assertIsDisplayed()
                composeTestRule.onNodeWithTag("user_item_sup_giza_physics").assertDoesNotExist()

                // Filter by specialization "رياضيات" via UI dropdown click
                composeTestRule.onNodeWithTag("specialization_filter_dropdown").performClick()
                composeTestRule.onNodeWithTag("specialization_option_رياضيات").performScrollTo().performClick()
                composeTestRule.waitForIdle()
                assertEquals("رياضيات", viewModel.uiState.value.selectedSpecializationFilter)
                composeTestRule.onNodeWithTag("users_list").performScrollToNode(hasTestTag("user_item_sup_math"))
                composeTestRule.onNodeWithTag("user_item_sup_math").assertIsDisplayed()
                composeTestRule.onNodeWithTag("users_list").performScrollToNode(hasTestTag("user_item_sup_pending"))
                composeTestRule.onNodeWithTag("user_item_sup_pending").assertIsDisplayed()
                composeTestRule.onNodeWithTag("user_item_sup_sci_inactive").assertDoesNotExist()

                // Combine with status filter PENDING_APPROVAL via UI dropdown click
                composeTestRule.onNodeWithTag("status_filter_dropdown").performClick()
                composeTestRule.onNodeWithTag("status_option_PENDING_APPROVAL").performScrollTo().performClick()
                composeTestRule.waitForIdle()
                assertEquals(UserStatusFilter.PENDING_APPROVAL, viewModel.uiState.value.selectedStatusFilter)
                composeTestRule.onNodeWithTag("user_item_sup_pending").assertIsDisplayed()
                composeTestRule.onNodeWithTag("user_item_sup_math").assertDoesNotExist()

                // Filter by status INACTIVE across all specializations
                composeTestRule.onNodeWithTag("specialization_filter_dropdown").performClick()
                composeTestRule.onNodeWithTag("specialization_option_all").performScrollTo().performClick()
                composeTestRule.onNodeWithTag("status_filter_dropdown").performClick()
                composeTestRule.onNodeWithTag("status_option_INACTIVE").performScrollTo().performClick()
                composeTestRule.waitForIdle()
                assertEquals(null, viewModel.uiState.value.selectedSpecializationFilter)
                assertEquals(UserStatusFilter.INACTIVE, viewModel.uiState.value.selectedStatusFilter)
                composeTestRule.onNodeWithTag("user_item_sup_sci_inactive").assertIsDisplayed()
                composeTestRule.onNodeWithTag("user_item_sup_math").assertDoesNotExist()
                composeTestRule.onNodeWithTag("user_item_sup_pending").assertDoesNotExist()
            } finally {
                vmStore.clear()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    // 11. Protected fields remain read-only; no escalation or mutation controls exposed
    @Test
    fun scenario11_protectedFieldsReadOnlyAndNoMutationControlsExposed() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val admin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
            val manager = makeDomainUser("mgr01", "uid_mgr1", "مدير إدارة القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo")
            val outOfScopeSup = makeDomainUser("sup_giza", "uid_sup_g", "موجه الجيزة", UserRole.SUPERVISOR, "admin_giza")

            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession("uid_mgr1", "emp.mgr01@system.internal", 100L)
            )
            fakeGateway.callerProfiles["mgr01"] = makeSnapshot(
                "mgr01", "uid_mgr1", "مدير إدارة القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"
            )
            fakeGateway.allDocs = listOf(
                makeRawDoc("mgr01", "uid_mgr1", "مدير إدارة القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"),
                makeRawDoc("sup_cairo", "uid_sup_c", "موجه القاهرة", UserRole.SUPERVISOR, "admin_cairo", "لغة عربية", "01099887766")
            )

            val managerVmStore = ViewModelStore()
            val managerVm = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = manager
            )
            managerVmStore.put("users", managerVm)
            try {
                advanceUntilIdle()
                // Manager cannot open detail dialog for out-of-scope user
                managerVm.selectUserForDetail(outOfScopeSup)
                assertEquals(null, managerVm.uiState.value.selectedUserForDetail)
            } finally {
                managerVmStore.clear()
            }

            // Detail dialog for GENERAL_ADMIN must only display read-only info with no edit/escalation controls
            val inspected = makeDomainUser(
                "mgr01", "uid_mgr1", "مدير إدارة القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo",
                specialization = "إدارة تربوية", phone = "01055566677", isActive = true, isApproved = true
            )
            composeTestRule.setContent {
                UsersTabContent(
                    uiState = UsersUiState(
                        users = listOf(inspected),
                        currentUser = admin,
                        selectedUserForDetail = inspected
                    ),
                    onSearchQueryChange = {},
                    onRoleFilterChange = {},
                    onAdministrationFilterChange = {},
                    onRefresh = {},
                    onUserClick = {},
                    onDismissDetail = {},
                    onClearError = {}
                )
            }

            composeTestRule.onNodeWithTag("user_detail_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithTag("close_user_detail_button").assertIsDisplayed()
            assertEquals(2, composeTestRule.onAllNodesWithText("مدير إدارة القاهرة").fetchSemanticsNodes().size)
            composeTestRule.onNodeWithText("01055566677").assertIsDisplayed()
            composeTestRule.onNodeWithText("إدارة تربوية").assertIsDisplayed()
            // Sensitive credentials remain hidden
            assertTrue(composeTestRule.onAllNodesWithText("uid_mgr1").fetchSemanticsNodes().isEmpty())
            assertTrue(composeTestRule.onAllNodesWithText("emp.mgr01@system.internal").fetchSemanticsNodes().isEmpty())
            // No mutation / escalation controls exist
            assertTrue(composeTestRule.onAllNodesWithText("تعديل").fetchSemanticsNodes().isEmpty())
            assertTrue(composeTestRule.onAllNodesWithText("حفظ").fetchSemanticsNodes().isEmpty())
            assertTrue(composeTestRule.onAllNodesWithText("ترقية").fetchSemanticsNodes().isEmpty())
            assertTrue(composeTestRule.onAllNodesWithText("حذف").fetchSemanticsNodes().isEmpty())
            assertTrue(composeTestRule.onAllNodesWithText("تغيير كلمة المرور").fetchSemanticsNodes().isEmpty())
        } finally {
            Dispatchers.resetMain()
        }
    }
}
