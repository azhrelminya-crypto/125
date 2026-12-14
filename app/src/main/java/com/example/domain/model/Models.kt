package com.example.domain.model

enum class UserRole {
    GENERAL_ADMIN,
    ADMINISTRATION_MANAGER,
    SUPERVISOR
}

enum class AuthFailureReason {
    INVALID_INPUT,
    INVALID_CREDENTIALS,
    NETWORK_UNAVAILABLE,
    PERMISSION_DENIED,
    OPERATION_ABORTED,
    PROFILE_NOT_FOUND,
    UID_MISMATCH,
    EMPLOYEE_ID_MISMATCH,
    EMAIL_MISMATCH,
    ACCOUNT_INACTIVE,
    ACCOUNT_NOT_APPROVED,
    UNKNOWN_ROLE,
    INVALID_ADMINISTRATION,
    AUTH_OPERATION_IN_PROGRESS,
    UNKNOWN_ERROR
}

sealed interface AuthVerificationState {
    /**
     * Verified locally against the last server-verified Room profile while offline.
     * Can NEVER be used for Firestore sync or to mint [ServerVerifiedUser].
     */
    data object OfflineCached : AuthVerificationState

    /**
     * Restricted proof issued ONLY after a live Firestore Source.SERVER read and
     * full profile validation, bound to the verified user identity and session epoch.
     * Note: `internal` restricts construction outside this Gradle module, while within
     * the same module production minting is confined to `AuthRemoteDataSource`.
     */
    class ServerVerified internal constructor(
        val uid: String,
        val employeeId: String,
        val internalEmail: String,
        val sessionEpoch: Long
    ) : AuthVerificationState {
        init {
            require(uid.isNotBlank()) { "ServerVerified requires a non-blank uid." }
            require(employeeId.isNotBlank()) { "ServerVerified requires a non-blank employeeId." }
            require(internalEmail.isNotBlank()) { "ServerVerified requires a non-blank internalEmail." }
            require(sessionEpoch > 0L) { "ServerVerified requires a positive sessionEpoch." }
        }

        override fun equals(other: Any?): Boolean =
            other is ServerVerified &&
                uid == other.uid &&
                employeeId == other.employeeId &&
                internalEmail == other.internalEmail &&
                sessionEpoch == other.sessionEpoch

        override fun hashCode(): Int {
            var result = uid.hashCode()
            result = 31 * result + employeeId.hashCode()
            result = 31 * result + internalEmail.hashCode()
            result = 31 * result + sessionEpoch.hashCode()
            return result
        }

        override fun toString(): String =
            "ServerVerified(uid=$uid, employeeId=$employeeId, sessionEpoch=$sessionEpoch)"
    }
}

sealed interface AuthOutcome {
    data class Success(
        val user: User,
        val verificationState: AuthVerificationState
    ) : AuthOutcome {
        val isServerVerifiedInSession: Boolean
            get() = verificationState is AuthVerificationState.ServerVerified &&
                verificationState.uid == user.uid &&
                verificationState.employeeId == user.employeeId &&
                verificationState.internalEmail == user.internalEmail &&
                verificationState.sessionEpoch > 0L
    }
    data class Failure(val reason: AuthFailureReason, val message: String) : AuthOutcome
}

sealed interface SignOutResult {
    data object Completed : SignOutResult
    data class OperationInProgress(
        val reason: AuthFailureReason = AuthFailureReason.AUTH_OPERATION_IN_PROGRESS,
        val message: String = "توجد عملية مصادقة قيد التنفيذ حاليًا؛ تعذر تأكيد اكتمال تسجيل الخروج بعد."
    ) : SignOutResult
}

data class User(
    val uid: String,
    val employeeId: String,
    val fullName: String,
    val role: UserRole,
    val administrationId: String,
    val specialization: String?,
    val phone: String?,
    val internalEmail: String,
    val isActive: Boolean,
    val isApproved: Boolean,
    val createdAt: Long
)

class ServerVerifiedUser private constructor(
    val user: User
) {
    companion object {
        internal fun fromServerVerification(
            user: User,
            proof: AuthVerificationState.ServerVerified
        ): ServerVerifiedUser {
            require(
                proof.uid.isNotBlank() &&
                    proof.employeeId.isNotBlank() &&
                    proof.internalEmail.isNotBlank() &&
                    proof.uid == user.uid &&
                    proof.employeeId == user.employeeId &&
                    proof.internalEmail == user.internalEmail &&
                    proof.sessionEpoch > 0L
            ) {
                "ServerVerifiedUser requires a matching Source.SERVER verification proof."
            }
            return ServerVerifiedUser(user)
        }
    }
}

data class Administration(
    val administrationId: String,
    val name: String,
    val managerName: String,
    val contactInfo: String,
    val isActive: Boolean
)

data class School(
    val schoolId: String,
    val name: String,
    val type: String, // SCHOOL or INSTITUTE
    val administrationId: String,
    val address: String,
    val latitude: Double,
    val longitude: Double,
    val isActive: Boolean
)

data class MonthlyPlan(
    val planId: String,
    val month: Int,
    val year: Int,
    val administrationId: String,
    val supervisorId: String,
    val status: String,
    val version: Int,
    val adminNotes: String?
)

object VisitStatus {
    const val SUBMITTED = "SUBMITTED"
    const val APPROVED = "APPROVED"
}

object VisitSyncStatus {
    const val LOCAL_ONLY = "LOCAL_ONLY"
    const val PENDING = "PENDING"
    const val SYNCED = "SYNCED"
    const val FAILED = "FAILED"
}

data class Visit(
    val visitId: String,
    val uid: String?,
    val employeeId: String,
    val supervisorName: String,
    val administrationId: String,
    val schoolId: String,
    val schoolName: String,
    val planId: String,
    val assignmentId: String?,
    val visitDate: Long,
    val latitude: Double,
    val longitude: Double,
    val gpsAccuracyMeters: Float,
    val googleMapsUrl: String,
    val notes: String,
    val status: String?,
    val isExempted: Boolean?,
    val createdAt: Long?,
    val syncStatus: String // LOCAL_ONLY, PENDING, SYNCED, FAILED
) {
    val hasCompleteFirestoreFields: Boolean
        get() = uid != null &&
            assignmentId != null &&
            status != null &&
            isExempted != null &&
            createdAt != null

    companion object {
        fun createNew(
            visitId: String,
            uid: String,
            employeeId: String,
            supervisorName: String,
            administrationId: String,
            schoolId: String,
            schoolName: String,
            planId: String,
            assignmentId: String,
            visitDate: Long,
            latitude: Double,
            longitude: Double,
            gpsAccuracyMeters: Float,
            googleMapsUrl: String,
            notes: String,
            isExempted: Boolean,
            createdAt: Long,
            syncStatus: String = VisitSyncStatus.PENDING
        ): Visit = Visit(
            visitId = visitId,
            uid = uid,
            employeeId = employeeId,
            supervisorName = supervisorName,
            administrationId = administrationId,
            schoolId = schoolId,
            schoolName = schoolName,
            planId = planId,
            assignmentId = assignmentId,
            visitDate = visitDate,
            latitude = latitude,
            longitude = longitude,
            gpsAccuracyMeters = gpsAccuracyMeters,
            googleMapsUrl = googleMapsUrl,
            notes = notes,
            status = VisitStatus.SUBMITTED,
            isExempted = isExempted,
            createdAt = createdAt,
            syncStatus = syncStatus
        )
    }
}

