package com.example.domain.repository

import com.example.domain.model.Administration
import com.example.domain.model.AuthOutcome
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.School
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.User
import com.example.domain.model.Visit
import com.example.security.VisitValidationError
import kotlinx.coroutines.flow.Flow

data class AuthenticatedAuthSession(
    val uid: String,
    val email: String?,
    val sessionEpoch: Long
) {
    init {
        require(uid.isNotBlank()) { "AuthenticatedAuthSession requires a non-blank uid." }
        require(sessionEpoch > 0L) { "AuthenticatedAuthSession requires a positive sessionEpoch." }
    }
}

fun interface AuthSessionProvider {
    fun getCurrentSession(): AuthenticatedAuthSession?
}

interface AuthRemoteGateway {
    suspend fun signInAndVerify(rawEmployeeId: String, password: String): AuthOutcome
    suspend fun verifyCurrentSession(): AuthOutcome?
    fun getCurrentSession(): AuthenticatedAuthSession?
    suspend fun safeSignOut()
    suspend fun safeSignOutIfMatches(
        expectedUid: String,
        expectedEmail: String?,
        expectedSessionEpoch: Long
    ): Boolean
    fun isSessionOwnedOrEndedWithoutReplacement(
        expectedUid: String,
        expectedSessionEpoch: Long
    ): Boolean
}

enum class SaveVisitFailureReason {
    UNAUTHENTICATED,
    INVALID_AUTH_SESSION,
    VERIFIED_USER_NOT_FOUND,
    USER_IDENTITY_MISMATCH,
    UNAUTHORIZED_USER,
    VALIDATION_FAILED,
    EXISTING_VISIT_IDENTITY_CONFLICT,
    EXISTING_VISIT_IMMUTABLE_FIELD_CONFLICT,
    DUPLICATE_VISIT_ID
}

sealed interface SaveVisitResult {
    data object Success : SaveVisitResult
    data class Rejected(
        val reason: SaveVisitFailureReason,
        val message: String,
        val validationErrors: List<VisitValidationError> = emptyList()
    ) : SaveVisitResult
}

interface AuthRepository {
    suspend fun login(
        employeeId: String,
        password: String,
        rememberEmployeeId: Boolean,
        keepSignedIn: Boolean
    ): AuthOutcome

    suspend fun restorePersistentSession(): AuthOutcome?
    suspend fun verifyActiveSession(): AuthOutcome?
    suspend fun signOut()
    fun getRememberedEmployeeId(): String
    fun isRememberEmployeeIdEnabled(): Boolean
    fun isKeepSignedInEnabled(): Boolean
}

interface UserRepository {
    suspend fun getUser(employeeId: String): User?
    suspend fun saveVerifiedUser(verifiedUser: ServerVerifiedUser)
    suspend fun updateLocalVerificationFlags(
        employeeId: String,
        isActive: Boolean? = null,
        isApproved: Boolean? = null
    )
}

interface SupervisionRepository {
    fun getVisits(): Flow<List<Visit>>
    suspend fun saveVisit(visit: Visit, assignmentStatus: String? = null): SaveVisitResult
    fun getAdministrations(): Flow<List<Administration>>
    fun getSchools(administrationId: String): Flow<List<School>>
    fun getMonthlyPlans(administrationId: String): Flow<List<MonthlyPlan>>
}
