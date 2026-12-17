package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.room.Room
import com.example.data.local.AdministrationEntity
import com.example.data.local.AppDatabase
import com.example.data.remote.NetworkConnectivityChecker
import com.example.data.remote.RemoteSchoolServerMetadata
import com.example.data.remote.SchoolFirestoreGateway
import com.example.data.remote.SchoolRemoteDataSource
import com.example.data.remote.SchoolRemoteDuplicateException
import com.example.data.remote.SchoolRemoteNetworkException
import com.example.data.remote.SchoolRemotePermissionException
import com.example.data.remote.SchoolRemoteValidationException
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.Administration
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.School
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.presentation.admin.SchoolDialog
import com.example.presentation.admin.SchoolsUiState
import com.example.security.RemoteUserSnapshotData
import com.example.security.SchoolValidationResult
import com.example.security.SchoolValidator
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SchoolsManagementTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: AppDatabase
    private lateinit var userRepository: UserRepositoryImpl
    private lateinit var repository: SupervisionRepositoryImpl
    private var currentSession: AuthenticatedAuthSession? = null

    private val testAuthSessionProvider = object : AuthSessionProvider {
        override fun getCurrentSession(): AuthenticatedAuthSession? = currentSession
        override fun getSessionSnapshot(): AuthSessionSnapshot {
            val session = currentSession
            return if (session != null) {
                AuthSessionSnapshot.Authenticated(session)
            } else {
                AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)
            }
        }
    }

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        userRepository = UserRepositoryImpl(db.userDao())
        repository = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepository,
            authSessionProvider = testAuthSessionProvider
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun testSchoolValidatorValidAndInvalid() {
        val validResult = SchoolValidator.validate(
            schoolId = "sch_101",
            name = "مدرسة النيل الثانوية",
            type = "SCHOOL",
            administrationId = "admin_cairo",
            address = "شارع التحرير، القاهرة",
            latitude = 30.0444,
            longitude = 31.2357
        )
        assertTrue(validResult is SchoolValidationResult.Valid)

        val invalidIdResult = SchoolValidator.validate(
            schoolId = "sch 101!",
            name = "مدرسة",
            type = "INVALID",
            administrationId = "admin_cairo",
            address = "",
            latitude = 100.0,
            longitude = 200.0
        )
        assertTrue(invalidIdResult is SchoolValidationResult.Invalid)

        val nanLatResult = SchoolValidator.validate(
            schoolId = "sch_102",
            name = "مدرسة النور",
            type = "SCHOOL",
            administrationId = "admin_cairo",
            address = "",
            latitude = Double.NaN,
            longitude = 31.0
        )
        assertTrue(nanLatResult is SchoolValidationResult.Invalid)
    }

    @Test
    fun testGeneralAdminCanSaveAndGetSchool() = runBlocking {
        db.supervisionDao().insertAdministration(
            AdministrationEntity("admin_cairo", "إدارة القاهرة التعليمية", "أحمد مدير", "0123456789", true)
        )

        currentSession = AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        userRepository.saveVerifiedUser(
            ServerVerifiedUser.fromServerVerification(
                User(
                    uid = "uid_admin",
                    employeeId = "admin01",
                    fullName = "مدير عام النظام",
                    role = UserRole.GENERAL_ADMIN,
                    administrationId = "ALL",
                    specialization = null,
                    phone = null,
                    internalEmail = "emp.admin01@system.internal",
                    isActive = true,
                    isApproved = true,
                    createdAt = System.currentTimeMillis()
                ),
                AuthVerificationState.ServerVerified("uid_admin", "admin01", "emp.admin01@system.internal", 100L)
            )
        )

        val school = School(
            schoolId = "sch_201",
            name = "مدرسة الأهرام الابتدائية",
            type = "SCHOOL",
            administrationId = "admin_cairo",
            address = "الجيزة",
            latitude = 30.0,
            longitude = 31.0,
            isActive = true
        )

        val saveResult = repository.saveSchool(school, isNew = true)
        assertTrue(saveResult.isSuccess)

        val schools = repository.getSchools("admin_cairo").first()
        assertEquals(1, schools.size)
        assertEquals("مدرسة الأهرام الابتدائية", schools[0].name)
    }

    @Test
    fun testAdministrationManagerCanOnlySaveSchoolInOwnAdmin() = runBlocking {
        db.supervisionDao().insertAdministration(
            AdministrationEntity("admin_cairo", "إدارة القاهرة", "مدير", "", true)
        )
        db.supervisionDao().insertAdministration(
            AdministrationEntity("admin_giza", "إدارة الجيزة", "مدير", "", true)
        )

        currentSession = AuthenticatedAuthSession("uid_mgr", "emp.mgr01@system.internal", 100L)
        userRepository.saveVerifiedUser(
            ServerVerifiedUser.fromServerVerification(
                User(
                    uid = "uid_mgr",
                    employeeId = "mgr01",
                    fullName = "مدير إدارة القاهرة",
                    role = UserRole.ADMINISTRATION_MANAGER,
                    administrationId = "admin_cairo",
                    specialization = null,
                    phone = null,
                    internalEmail = "emp.mgr01@system.internal",
                    isActive = true,
                    isApproved = true,
                    createdAt = System.currentTimeMillis()
                ),
                AuthVerificationState.ServerVerified("uid_mgr", "mgr01", "emp.mgr01@system.internal", 100L)
            )
        )

        val schoolCairo = School("sch_cairo_1", "مدرسة القاهرة", "SCHOOL", "admin_cairo", "Cairo", 30.0, 31.0, true)
        assertTrue(repository.saveSchool(schoolCairo, isNew = true).isSuccess)

        val schoolGiza = School("sch_giza_1", "مدرسة الجيزة", "SCHOOL", "admin_giza", "Giza", 30.0, 31.0, true)
        val failResult = repository.saveSchool(schoolGiza, isNew = true)
        assertTrue(failResult.isFailure)
    }

    @Test
    fun testSchoolRemotePreCheckPreventsDuplicateSetOverwriteAndMissingAdmin() = runBlocking {
        currentSession = AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        val fakeGateway = FakeSchoolFirestoreGateway(
            callerProfile = validAdminProfile("uid_admin", "admin01"),
            existingAdmins = setOf("admin_cairo"),
            existingSchoolIds = setOf("sch_existing")
        )
        val remote = SchoolRemoteDataSource(fakeGateway, testAuthSessionProvider)

        val dupResult = remote.saveSchool(
            School(" sch_existing ", "مدرسة مكررة", "SCHOOL", "admin_cairo", "عنوان", 30.0, 31.0, true),
            isNew = true
        )
        assertTrue(dupResult.isFailure)
        assertTrue(dupResult.exceptionOrNull() is SchoolRemoteDuplicateException)
        assertEquals(0, fakeGateway.createCalls)

        val missingAdminResult = remote.saveSchool(
            School("sch_new_2", "مدرسة جديدة", "SCHOOL", "admin_missing", "عنوان", 30.0, 31.0, true),
            isNew = true
        )
        assertTrue(missingAdminResult.isFailure)
        assertTrue(missingAdminResult.exceptionOrNull() is SchoolRemoteValidationException)
        assertEquals(0, fakeGateway.createCalls)
    }

    @Test
    fun testSchoolRemoteUpdateRejectsAdministrationChangeAndTrimsPayload() = runBlocking {
        currentSession = AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        val fakeGateway = FakeSchoolFirestoreGateway(
            callerProfile = validAdminProfile("uid_admin", "admin01"),
            existingAdmins = setOf("admin_cairo", "admin_giza"),
            existingMetadataById = mapOf(
                "sch_101" to RemoteSchoolServerMetadata(
                    exists = true,
                    schoolId = "sch_101",
                    administrationId = "admin_cairo",
                    hasCreatedAt = true
                )
            )
        )
        val remote = SchoolRemoteDataSource(fakeGateway, testAuthSessionProvider)

        val changeAdminResult = remote.saveSchool(
            School("sch_101", "مدرسة معدلة", "SCHOOL", "admin_giza", "عنوان", 30.0, 31.0, true),
            isNew = false
        )
        assertTrue(changeAdminResult.isFailure)
        assertTrue(changeAdminResult.exceptionOrNull() is SchoolRemoteValidationException)
        assertEquals(0, fakeGateway.updateCalls)

        val validUpdateResult = remote.saveSchool(
            School(" sch_101 ", " مدرسة معدلة ", "SCHOOL", " admin_cairo ", " عنوان ", 30.0, 31.0, true),
            isNew = false
        )
        assertTrue(validUpdateResult.isSuccess)
        assertEquals(1, fakeGateway.updateCalls)
        assertEquals("sch_101", fakeGateway.lastUpdatedSchool?.schoolId)
        assertEquals("مدرسة معدلة", fakeGateway.lastUpdatedSchool?.name)
    }

    @Test
    fun testSchoolRemotePermissionDeniedProducesSanitizedArabicError() = runBlocking {
        currentSession = AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        val fakeGateway = FakeSchoolFirestoreGateway(
            callerProfile = validAdminProfile("uid_admin", "admin01"),
            existingAdmins = setOf("admin_cairo"),
            throwOnWrite = FirebaseFirestoreException("PERMISSION_DENIED: Missing or insufficient permissions.", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        )
        val remote = SchoolRemoteDataSource(fakeGateway, testAuthSessionProvider)

        val result = remote.saveSchool(
            School("sch_300", "مدرسة النجاح", "SCHOOL", "admin_cairo", "عنوان", 30.0, 31.0, true),
            isNew = true
        )
        assertTrue(result.isFailure)
        val ex = result.exceptionOrNull()
        assertTrue(ex is SchoolRemotePermissionException)
        assertEquals("PERMISSION_DENIED", (ex as SchoolRemotePermissionException).firebaseCode)
        assertFalse(ex.message.orEmpty().contains("PERMISSION_DENIED"))
        assertFalse(ex.message.orEmpty().contains("Missing or insufficient"))
    }

    @Test
    fun testSchoolRemoteFetchPreservesNetworkCodeAndTrimsFilter() = runBlocking {
        currentSession = AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        val failingGateway = FakeSchoolFirestoreGateway(
            callerProfile = validAdminProfile("uid_admin", "admin01"),
            throwOnList = FirebaseFirestoreException(
                "UNAVAILABLE: DNS resolution failed",
                FirebaseFirestoreException.Code.UNAVAILABLE
            )
        )
        val failingRemote = SchoolRemoteDataSource(failingGateway, testAuthSessionProvider)
        val failResult = failingRemote.fetchSchools(" admin_cairo ")
        assertTrue(failResult.isFailure)
        val ex = failResult.exceptionOrNull()
        assertTrue(ex is SchoolRemoteNetworkException)
        assertEquals("UNAVAILABLE", (ex as SchoolRemoteNetworkException).firebaseCode)
        assertEquals("admin_cairo", failingGateway.lastListFilter)
    }

    @Test
    fun testSchoolRemoteOfflineFastPathUsesNonEmptyCacheAndFailsCleanlyWhenEmpty() = runBlocking {
        var listCalls = 0
        var cachedResult = listOf(
            School("sch_cached_1", "مدرسة محفوظة", "SCHOOL", "abokorkas01", "", 28.0, 30.8, true)
        )
        val offlineGateway = object : SchoolFirestoreGateway {
            override suspend fun getCallerProfileDocument(employeeId: String) = validAdminProfile("uid_admin", "admin01")
            override suspend fun listSchools(administrationIdFilter: String?): List<School> {
                listCalls++
                error("Should not hit Source.SERVER while offline")
            }
            override suspend fun listCachedSchools(administrationIdFilter: String?): List<School> = cachedResult
            override suspend fun administrationExists(administrationId: String) = true
            override suspend fun schoolExistsByQuery(schoolId: String, administrationIdFilter: String?) = false
            override suspend fun getSchoolMetadata(schoolId: String) = RemoteSchoolServerMetadata(false, null, null, false)
            override suspend fun createSchool(school: School) {}
            override suspend fun updateSchool(school: School) {}
        }

        val remoteOffline = SchoolRemoteDataSource(
            gateway = offlineGateway,
            authSessionProvider = testAuthSessionProvider,
            connectivityChecker = NetworkConnectivityChecker { false }
        )

        val cachedSuccess = remoteOffline.fetchSchools("abokorkas01")
        assertTrue(cachedSuccess.isSuccess)
        assertEquals(1, cachedSuccess.getOrNull()?.size)
        assertEquals("sch_cached_1", cachedSuccess.getOrNull()?.first()?.schoolId)
        assertEquals(0, listCalls)

        cachedResult = emptyList()
        val emptyOfflineFail = remoteOffline.fetchSchools("abokorkas01")
        assertTrue(emptyOfflineFail.isFailure)
        val ex = emptyOfflineFail.exceptionOrNull()
        assertTrue(ex is SchoolRemoteNetworkException)
        assertEquals("UNAVAILABLE", (ex as SchoolRemoteNetworkException).firebaseCode)
        assertEquals(0, listCalls)
    }

    @Test
    fun testAdministrationManagerRefreshSchoolsIsScopedToOwnAdministration() = runBlocking {
        currentSession = AuthenticatedAuthSession("uid_mgr", "emp.mgr01@system.internal", 100L)
        userRepository.saveVerifiedUser(
            ServerVerifiedUser.fromServerVerification(
                User(
                    uid = "uid_mgr",
                    employeeId = "mgr01",
                    fullName = "مدير إدارة القاهرة",
                    role = UserRole.ADMINISTRATION_MANAGER,
                    administrationId = "admin_cairo",
                    specialization = null,
                    phone = null,
                    internalEmail = "emp.mgr01@system.internal",
                    isActive = true,
                    isApproved = true,
                    createdAt = System.currentTimeMillis()
                ),
                AuthVerificationState.ServerVerified("uid_mgr", "mgr01", "emp.mgr01@system.internal", 100L)
            )
        )

        val fakeGateway = FakeSchoolFirestoreGateway(
            callerProfile = validManagerProfile("uid_mgr", "mgr01", "admin_cairo"),
            listedSchools = listOf(
                School("sch_c1", "مدرسة القاهرة 1", "SCHOOL", "admin_cairo", "", 30.0, 31.0, true)
            )
        )
        val remote = SchoolRemoteDataSource(fakeGateway, testAuthSessionProvider)
        val scopedRepo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepository,
            authSessionProvider = testAuthSessionProvider,
            schoolRemoteDataSource = remote
        )

        val refreshResult = scopedRepo.refreshSchools(null)
        assertTrue(refreshResult.isSuccess)
        assertEquals("admin_cairo", fakeGateway.lastListFilter)

        val crossAdminResult = scopedRepo.refreshSchools("admin_giza")
        assertTrue(crossAdminResult.isFailure)
    }

    @Test
    fun testSchoolDialogDisablesAdministrationWhenEditingAndShowsErrorBanner() {
        composeRule.setContent {
            SchoolDialog(
                uiState = SchoolsUiState(
                    isDialogVisible = true,
                    isEditing = true,
                    dialogSchoolId = "sch_101",
                    dialogName = "مدرسة النيل",
                    dialogAdministrationId = "admin_cairo",
                    administrations = listOf(
                        Administration("admin_cairo", "إدارة القاهرة", "مدير", "", true),
                        Administration("admin_giza", "إدارة الجيزة", "مدير", "", true)
                    ),
                    errorMessage = "فشل حفظ المدرسة بسبب خطأ تجريبي."
                ),
                canSelectAdministration = true,
                onDismiss = {},
                onSchoolIdChange = {},
                onNameChange = {},
                onTypeChange = {},
                onAdministrationIdChange = {},
                onAddressChange = {},
                onLatitudeChange = {},
                onLongitudeChange = {},
                onActiveChange = {},
                onSave = {}
            )
        }

        composeRule.onNodeWithTag("dialog_school_admin_dropdown").assertIsNotEnabled()
        composeRule.onNodeWithTag("dialog_school_error_banner").assertIsDisplayed()
    }

    private fun validAdminProfile(uid: String, empId: String) = RemoteUserSnapshotData(
        exists = true,
        uid = uid,
        employeeId = empId,
        fullName = "مدير عام",
        roleRaw = "GENERAL_ADMIN",
        administrationId = "ALL",
        specialization = null,
        phone = null,
        internalEmail = "emp.$empId@system.internal",
        isActive = true,
        isApproved = true,
        rawCreatedAt = Timestamp.now()
    )

    private fun validManagerProfile(uid: String, empId: String, adminId: String) = RemoteUserSnapshotData(
        exists = true,
        uid = uid,
        employeeId = empId,
        fullName = "مدير إدارة",
        roleRaw = "ADMINISTRATION_MANAGER",
        administrationId = adminId,
        specialization = null,
        phone = null,
        internalEmail = "emp.$empId@system.internal",
        isActive = true,
        isApproved = true,
        rawCreatedAt = Timestamp.now()
    )

    private class FakeSchoolFirestoreGateway(
        private val callerProfile: RemoteUserSnapshotData,
        private val existingAdmins: Set<String> = emptySet(),
        private val existingSchoolIds: Set<String> = emptySet(),
        private val existingMetadataById: Map<String, RemoteSchoolServerMetadata> = emptyMap(),
        private val listedSchools: List<School> = emptyList(),
        private val throwOnWrite: Throwable? = null,
        private val throwOnList: Throwable? = null
    ) : SchoolFirestoreGateway {
        var createCalls = 0
        var updateCalls = 0
        var lastUpdatedSchool: School? = null
        var lastListFilter: String? = null

        override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData = callerProfile

        override suspend fun listSchools(administrationIdFilter: String?): List<School> {
            lastListFilter = administrationIdFilter
            throwOnList?.let { throw it }
            return listedSchools
        }

        override suspend fun administrationExists(administrationId: String): Boolean {
            return administrationId in existingAdmins
        }

        override suspend fun schoolExistsByQuery(schoolId: String, administrationIdFilter: String?): Boolean {
            return schoolId in existingSchoolIds
        }

        override suspend fun getSchoolMetadata(schoolId: String): RemoteSchoolServerMetadata {
            return existingMetadataById[schoolId] ?: RemoteSchoolServerMetadata(false, null, null, false)
        }

        override suspend fun createSchool(school: School) {
            throwOnWrite?.let { throw it }
            createCalls++
        }

        override suspend fun updateSchool(school: School) {
            throwOnWrite?.let { throw it }
            updateCalls++
            lastUpdatedSchool = school
        }
    }
}
