package com.example

import com.example.data.local.AdministrationEntity
import com.example.data.local.AppDatabase
import com.example.data.local.SchoolEntity
import com.example.data.local.UserEntity
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.School
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionSnapshot
import com.example.security.SchoolValidationResult
import com.example.security.SchoolValidator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import androidx.room.Room

@RunWith(RobolectricTestRunner::class)
class SchoolsManagementTest {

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
                AuthSessionSnapshot.Blocked(com.example.domain.repository.AuthSessionReadBlockReason.UNAUTHENTICATED)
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
    }

    @Test
    fun testGeneralAdminCanSaveAndGetSchool() = runBlocking {
        // Insert admin entity in db
        db.supervisionDao().insertAdministration(
            AdministrationEntity("admin_cairo", "إدارة القاهرة التعليمية", "أحمد مدير", "0123456789", true)
        )

        // Setup General Admin session & user
        currentSession = AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        userRepository.saveVerifiedUser(
            com.example.domain.model.ServerVerifiedUser.fromServerVerification(
                com.example.domain.model.User(
                    uid = "uid_admin",
                    employeeId = "admin01",
                    fullName = "مدير عام النظام",
                    role = com.example.domain.model.UserRole.GENERAL_ADMIN,
                    administrationId = "ALL",
                    specialization = null,
                    phone = null,
                    internalEmail = "emp.admin01@system.internal",
                    isActive = true,
                    isApproved = true,
                    createdAt = System.currentTimeMillis()
                ),
                com.example.domain.model.AuthVerificationState.ServerVerified("uid_admin", "admin01", "emp.admin01@system.internal", 100L)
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

        // Setup Manager of Cairo
        currentSession = AuthenticatedAuthSession("uid_mgr", "emp.mgr01@system.internal", 100L)
        userRepository.saveVerifiedUser(
            com.example.domain.model.ServerVerifiedUser.fromServerVerification(
                com.example.domain.model.User(
                    uid = "uid_mgr",
                    employeeId = "mgr01",
                    fullName = "مدير إدارة القاهرة",
                    role = com.example.domain.model.UserRole.ADMINISTRATION_MANAGER,
                    administrationId = "admin_cairo",
                    specialization = null,
                    phone = null,
                    internalEmail = "emp.mgr01@system.internal",
                    isActive = true,
                    isApproved = true,
                    createdAt = System.currentTimeMillis()
                ),
                com.example.domain.model.AuthVerificationState.ServerVerified("uid_mgr", "mgr01", "emp.mgr01@system.internal", 100L)
            )
        )

        // Can save school in admin_cairo
        val schoolCairo = School("sch_cairo_1", "مدرسة القاهرة", "SCHOOL", "admin_cairo", "Cairo", 30.0, 31.0, true)
        assertTrue(repository.saveSchool(schoolCairo, isNew = true).isSuccess)

        // Cannot save school in admin_giza
        val schoolGiza = School("sch_giza_1", "مدرسة الجيزة", "SCHOOL", "admin_giza", "Giza", 30.0, 31.0, true)
        val failResult = repository.saveSchool(schoolGiza, isNew = true)
        assertTrue(failResult.isFailure)
    }
}
