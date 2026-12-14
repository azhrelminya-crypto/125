package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AdministrationEntity
import com.example.data.local.AppDatabase
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.Administration
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.security.AdministrationValidationResult
import com.example.security.AdministrationValidator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdministrationsManagementTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var userRepo: UserRepositoryImpl
    private lateinit var repo: SupervisionRepositoryImpl
    private var currentSession: AuthenticatedAuthSession? = null
    private val now = 1_780_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        userRepo = UserRepositoryImpl(db.userDao())
        repo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = object : AuthSessionProvider {
                override fun getCurrentSession(): AuthenticatedAuthSession? = currentSession
            }
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun saveUser(user: User) {
        val proof = AuthVerificationState.ServerVerified(
            uid = user.uid,
            employeeId = user.employeeId,
            internalEmail = user.internalEmail,
            sessionEpoch = 1L
        )
        userRepo.saveVerifiedUser(ServerVerifiedUser.fromServerVerification(user, proof))
    }

    private fun makeGeneralAdmin(
        uid: String = "uid_admin_001",
        employeeId: String = "admin001"
    ) = User(
        uid = uid,
        employeeId = employeeId,
        fullName = "المدير العام",
        role = UserRole.GENERAL_ADMIN,
        administrationId = "ALL",
        specialization = null,
        phone = null,
        internalEmail = "emp.$employeeId@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now - 86_400_000L
    )

    private fun makeSupervisor(
        uid: String = "uid_sup_001",
        employeeId: String = "sup001"
    ) = User(
        uid = uid,
        employeeId = employeeId,
        fullName = "موجه",
        role = UserRole.SUPERVISOR,
        administrationId = "admin_a",
        specialization = null,
        phone = null,
        internalEmail = "emp.$employeeId@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now - 86_400_000L
    )

    @Test
    fun validator_acceptsValidAndRejectsInvalidAdministrations() {
        val valid = AdministrationValidator.validate(
            administrationId = "admin_east",
            name = "إدارة شرق التعليمية",
            managerName = "أحمد محمد",
            contactInfo = "01000000000"
        )
        assertTrue(valid is AdministrationValidationResult.Valid)

        val invalidId = AdministrationValidator.validate("a", "إدارة شرق", "مدير", null)
        assertTrue(invalidId is AdministrationValidationResult.Invalid)

        val invalidName = AdministrationValidator.validate("admin_1", "م", "مدير", null)
        assertTrue(invalidName is AdministrationValidationResult.Invalid)

        val invalidManager = AdministrationValidator.validate("admin_1", "إدارة شرق", "م", null)
        assertTrue(invalidManager is AdministrationValidationResult.Invalid)

        val invalidContact = AdministrationValidator.validate("admin_1", "إدارة شرق", "مدير", "ت".repeat(201))
        assertTrue(invalidContact is AdministrationValidationResult.Invalid)
    }

    @Test
    fun saveAdministration_succeedsForGeneralAdminAndPersistsLocally() = runBlocking {
        val adminUser = makeGeneralAdmin()
        saveUser(adminUser)
        currentSession = AuthenticatedAuthSession(uid = adminUser.uid, email = adminUser.internalEmail, sessionEpoch = 1L)

        val newAdmin = Administration(
            administrationId = "admin_east",
            name = "إدارة شرق التعليمية",
            managerName = "محمود حسن",
            contactInfo = "01111111111",
            isActive = true
        )

        val result = repo.saveAdministration(newAdmin, isNew = true)
        assertTrue(result.isSuccess)

        val list = repo.getAdministrations().first()
        assertEquals(1, list.size)
        assertEquals("إدارة شرق التعليمية", list[0].name)
        assertEquals("محمود حسن", list[0].managerName)
    }

    @Test
    fun saveAdministration_preventsDuplicatesWhenAddingNew() = runBlocking {
        val adminUser = makeGeneralAdmin()
        saveUser(adminUser)
        currentSession = AuthenticatedAuthSession(uid = adminUser.uid, email = adminUser.internalEmail, sessionEpoch = 1L)

        val admin = Administration(
            administrationId = "admin_central",
            name = "الإدارة المركزية",
            managerName = "علي إبراهيم",
            contactInfo = "",
            isActive = true
        )

        assertTrue(repo.saveAdministration(admin, isNew = true).isSuccess)

        // Attempt duplicate add
        val duplicateResult = repo.saveAdministration(admin, isNew = true)
        assertTrue(duplicateResult.isFailure)
        assertTrue(duplicateResult.exceptionOrNull()?.message?.contains("موجودة مسبقًا") == true)

        val list = repo.getAdministrations().first()
        assertEquals(1, list.size)
    }

    @Test
    fun saveAdministration_rejectsUnauthorizedUsersLikeSupervisors() = runBlocking {
        val supUser = makeSupervisor()
        saveUser(supUser)
        currentSession = AuthenticatedAuthSession(uid = supUser.uid, email = supUser.internalEmail, sessionEpoch = 1L)

        val admin = Administration(
            administrationId = "admin_unauthorized",
            name = "إدارة محظورة",
            managerName = "شخص ما",
            contactInfo = "",
            isActive = true
        )

        val result = repo.saveAdministration(admin, isNew = true)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SecurityException)
        assertEquals(0, repo.getAdministrations().first().size)
    }

    @Test
    fun saveAdministration_allowsEditingExistingAdministration() = runBlocking {
        val adminUser = makeGeneralAdmin()
        saveUser(adminUser)
        currentSession = AuthenticatedAuthSession(uid = adminUser.uid, email = adminUser.internalEmail, sessionEpoch = 1L)

        val admin = Administration(
            administrationId = "admin_west",
            name = "إدارة غرب",
            managerName = "مدير قديم",
            contactInfo = "",
            isActive = true
        )
        assertTrue(repo.saveAdministration(admin, isNew = true).isSuccess)

        val updated = admin.copy(managerName = "مدير جديد", isActive = false)
        assertTrue(repo.saveAdministration(updated, isNew = false).isSuccess)

        val stored = repo.getAdministrations().first().single()
        assertEquals("مدير جديد", stored.managerName)
        assertFalse(stored.isActive)
    }

    @Test
    fun getAdministrations_displaysRoomCacheWhenOffline() = runBlocking {
        // Pre-insert into Room directly via DAO
        db.supervisionDao().insertAdministration(
            AdministrationEntity(
                administrationId = "admin_offline",
                name = "إدارة غير متصلة",
                managerName = "مدير أوفلاين",
                contactInfo = "123",
                isActive = true
            )
        )

        val list = repo.getAdministrations().first()
        assertEquals(1, list.size)
        assertEquals("إدارة غير متصلة", list[0].name)
    }
}
