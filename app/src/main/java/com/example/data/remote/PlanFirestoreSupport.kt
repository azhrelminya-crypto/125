package com.example.data.remote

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
import com.example.security.EmployeeIdAuthMapper
import com.example.security.PlanValidationError
import com.example.security.PlanValidator
import com.example.security.RemoteUserSnapshotData
import com.example.security.UserProfileValidationResult
import com.example.security.UserProfileValidator
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.util.Date
import java.util.Locale
import java.util.UUID

class PlanRemotePermissionException(message: String) : SecurityException(message)

class PlanRemoteNetworkException(message: String, cause: Throwable? = null) : Exception(message, cause)

class PlanRemoteConflictException(message: String, cause: Throwable? = null) : Exception(message, cause)

class PlanRemoteValidationException(
    message: String,
    val validationErrors: List<PlanValidationError> = emptyList()
) : IllegalArgumentException(message)

class PlanRemoteServerException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal data class RawMonthlyPlanDocument(
    val documentId: String,
    val planId: String?,
    val monthRaw: Any?,
    val yearRaw: Any?,
    val administrationId: String?,
    val supervisorId: String?,
    val status: String?,
    val versionRaw: Any?,
    val hasAdminNotesField: Boolean,
    val adminNotesRaw: Any?,
    val createdBy: String?,
    val rawCreatedAt: Any?,
    val rawUpdatedAt: Any?
)

internal data class RawPlanAssignmentDocument(
    val documentId: String,
    val assignmentId: String?,
    val planId: String?,
    val administrationId: String?,
    val supervisorId: String?,
    val schoolId: String?,
    val targetDateRaw: Any?,
    val status: String?,
    val versionRaw: Any?,
    val hasCompletedVisitIdField: Boolean,
    val completedVisitIdRaw: Any?,
    val rawUpdatedAt: Any?
)

internal data class RawPlanHistoryDocument(
    val documentId: String,
    val historyId: String?,
    val planId: String?,
    val administrationId: String?,
    val action: String?,
    val performedBy: String?,
    val details: String?,
    val rawCreatedAt: Any?
)

internal data class RawAdministrationReference(
    val exists: Boolean,
    val administrationId: String?,
    val isActive: Boolean?
)

internal data class RawSchoolReference(
    val exists: Boolean,
    val schoolId: String?,
    val administrationId: String?,
    val isActive: Boolean?
)

internal interface PlanTransactionScope {
    fun getMonthlyPlan(planId: String): RawMonthlyPlanDocument?
    fun getPlanAssignment(assignmentId: String): RawPlanAssignmentDocument?
    fun getPlanHistory(historyId: String): RawPlanHistoryDocument?
    fun getAdministration(administrationId: String): RawAdministrationReference
    fun getUser(employeeId: String): RemoteUserSnapshotData
    fun getSchool(schoolId: String): RawSchoolReference

    fun setMonthlyPlan(planId: String, data: Map<String, Any>)
    fun updateMonthlyPlan(planId: String, data: Map<String, Any>)
    fun setPlanAssignment(assignmentId: String, data: Map<String, Any>)
    fun updatePlanAssignment(assignmentId: String, data: Map<String, Any>)
    fun setPlanHistory(historyId: String, data: Map<String, Any>)
}

internal interface PlanFirestoreGateway {
    suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData
    suspend fun getMonthlyPlanDocument(planId: String): RawMonthlyPlanDocument?
    suspend fun listMonthlyPlanDocuments(
        administrationId: String?,
        supervisorId: String?
    ): List<RawMonthlyPlanDocument>

    suspend fun getPlanAssignmentDocument(assignmentId: String): RawPlanAssignmentDocument?
    suspend fun listPlanAssignmentDocuments(
        planId: String?,
        administrationId: String?,
        supervisorId: String?
    ): List<RawPlanAssignmentDocument>

    suspend fun listPlanHistoryDocuments(
        planId: String?,
        administrationId: String?
    ): List<RawPlanHistoryDocument>

    suspend fun <T> runTransaction(block: (PlanTransactionScope) -> T): T
}

private class FirebasePlanTransactionScope(
    private val firestore: FirebaseFirestore,
    private val transaction: Transaction
) : PlanTransactionScope {

    override fun getMonthlyPlan(planId: String): RawMonthlyPlanDocument? {
        val snap = transaction.get(firestore.collection("monthly_plans").document(planId))
        return if (snap.exists()) mapSnapshotToRawMonthlyPlan(snap) else null
    }

    override fun getPlanAssignment(assignmentId: String): RawPlanAssignmentDocument? {
        val snap = transaction.get(firestore.collection("plan_assignments").document(assignmentId))
        return if (snap.exists()) mapSnapshotToRawPlanAssignment(snap) else null
    }

    override fun getPlanHistory(historyId: String): RawPlanHistoryDocument? {
        val snap = transaction.get(firestore.collection("plan_history").document(historyId))
        return if (snap.exists()) mapSnapshotToRawPlanHistory(snap) else null
    }

    override fun getAdministration(administrationId: String): RawAdministrationReference {
        val snap = transaction.get(firestore.collection("administrations").document(administrationId))
        return RawAdministrationReference(
            exists = snap.exists(),
            administrationId = snap.get("administrationId") as? String,
            isActive = snap.get("isActive") as? Boolean
        )
    }

    override fun getUser(employeeId: String): RemoteUserSnapshotData {
        val snap = transaction.get(firestore.collection("users").document(employeeId))
        return mapSnapshotToRemoteUser(snap)
    }

    override fun getSchool(schoolId: String): RawSchoolReference {
        val snap = transaction.get(firestore.collection("schools").document(schoolId))
        return RawSchoolReference(
            exists = snap.exists(),
            schoolId = snap.get("schoolId") as? String,
            administrationId = snap.get("administrationId") as? String,
            isActive = snap.get("isActive") as? Boolean
        )
    }

    override fun setMonthlyPlan(planId: String, data: Map<String, Any>) {
        transaction.set(firestore.collection("monthly_plans").document(planId), data)
    }

    override fun updateMonthlyPlan(planId: String, data: Map<String, Any>) {
        transaction.update(firestore.collection("monthly_plans").document(planId), data)
    }

    override fun setPlanAssignment(assignmentId: String, data: Map<String, Any>) {
        transaction.set(firestore.collection("plan_assignments").document(assignmentId), data)
    }

    override fun updatePlanAssignment(assignmentId: String, data: Map<String, Any>) {
        transaction.update(firestore.collection("plan_assignments").document(assignmentId), data)
    }

    override fun setPlanHistory(historyId: String, data: Map<String, Any>) {
        transaction.set(firestore.collection("plan_history").document(historyId), data)
    }
}

internal class FirebasePlanFirestoreGateway(
    private val firestore: FirebaseFirestore
) : PlanFirestoreGateway {

    override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData {
        val snapshot = retryOnceOnTransientUnavailable {
            firestore.collection("users")
                .document(employeeId)
                .get(Source.SERVER)
                .await()
        }
        return mapSnapshotToRemoteUser(snapshot)
    }

    override suspend fun getMonthlyPlanDocument(planId: String): RawMonthlyPlanDocument? {
        val snapshot = retryOnceOnTransientUnavailable {
            firestore.collection("monthly_plans")
                .document(planId)
                .get(Source.SERVER)
                .await()
        }
        return if (snapshot.exists()) mapSnapshotToRawMonthlyPlan(snapshot) else null
    }

    override suspend fun listMonthlyPlanDocuments(
        administrationId: String?,
        supervisorId: String?
    ): List<RawMonthlyPlanDocument> {
        var query: Query = firestore.collection("monthly_plans")
        if (!administrationId.isNullOrBlank()) {
            query = query.whereEqualTo("administrationId", administrationId)
        }
        if (!supervisorId.isNullOrBlank()) {
            query = query.whereEqualTo("supervisorId", supervisorId)
        }
        val snapshot = retryOnceOnTransientUnavailable {
            query.get(Source.SERVER).await()
        }
        return snapshot.documents.map(::mapSnapshotToRawMonthlyPlan)
    }

    override suspend fun getPlanAssignmentDocument(assignmentId: String): RawPlanAssignmentDocument? {
        val snapshot = retryOnceOnTransientUnavailable {
            firestore.collection("plan_assignments")
                .document(assignmentId)
                .get(Source.SERVER)
                .await()
        }
        return if (snapshot.exists()) mapSnapshotToRawPlanAssignment(snapshot) else null
    }

    override suspend fun listPlanAssignmentDocuments(
        planId: String?,
        administrationId: String?,
        supervisorId: String?
    ): List<RawPlanAssignmentDocument> {
        var query: Query = firestore.collection("plan_assignments")
        if (!administrationId.isNullOrBlank()) {
            query = query.whereEqualTo("administrationId", administrationId)
        }
        if (!supervisorId.isNullOrBlank()) {
            query = query.whereEqualTo("supervisorId", supervisorId)
        }
        if (!planId.isNullOrBlank()) {
            query = query.whereEqualTo("planId", planId)
        }
        val snapshot = retryOnceOnTransientUnavailable {
            query.get(Source.SERVER).await()
        }
        return snapshot.documents.map(::mapSnapshotToRawPlanAssignment)
    }

    override suspend fun listPlanHistoryDocuments(
        planId: String?,
        administrationId: String?
    ): List<RawPlanHistoryDocument> {
        var query: Query = firestore.collection("plan_history")
        if (!administrationId.isNullOrBlank()) {
            query = query.whereEqualTo("administrationId", administrationId)
        }
        if (!planId.isNullOrBlank()) {
            query = query.whereEqualTo("planId", planId)
        }
        val snapshot = retryOnceOnTransientUnavailable {
            query.get(Source.SERVER).await()
        }
        return snapshot.documents.map(::mapSnapshotToRawPlanHistory)
    }

    override suspend fun <T> runTransaction(block: (PlanTransactionScope) -> T): T {
        return firestore.runTransaction { tx ->
            block(FirebasePlanTransactionScope(firestore, tx))
        }.await()
    }
}

internal fun mapSnapshotToRemoteUser(snapshot: DocumentSnapshot): RemoteUserSnapshotData {
    return RemoteUserSnapshotData(
        exists = snapshot.exists(),
        uid = snapshot.get("uid") as? String,
        employeeId = snapshot.get("employeeId") as? String,
        fullName = snapshot.get("fullName"),
        roleRaw = snapshot.get("role") as? String,
        administrationId = snapshot.get("administrationId") as? String,
        specialization = snapshot.get("specialization"),
        phone = snapshot.get("phone"),
        internalEmail = snapshot.get("internalEmail") as? String,
        isActive = snapshot.get("isActive") as? Boolean,
        isApproved = snapshot.get("isApproved") as? Boolean,
        rawCreatedAt = snapshot.get("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE),
        rawUpdatedAt = snapshot.get("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    )
}

internal fun mapSnapshotToRawMonthlyPlan(doc: DocumentSnapshot): RawMonthlyPlanDocument {
    return RawMonthlyPlanDocument(
        documentId = doc.id,
        planId = doc.get("planId") as? String,
        monthRaw = doc.get("month"),
        yearRaw = doc.get("year"),
        administrationId = doc.get("administrationId") as? String,
        supervisorId = doc.get("supervisorId") as? String,
        status = doc.get("status") as? String,
        versionRaw = doc.get("version"),
        hasAdminNotesField = doc.contains("adminNotes"),
        adminNotesRaw = doc.get("adminNotes"),
        createdBy = doc.get("createdBy") as? String,
        rawCreatedAt = doc.get("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE),
        rawUpdatedAt = doc.get("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    )
}

internal fun mapSnapshotToRawPlanAssignment(doc: DocumentSnapshot): RawPlanAssignmentDocument {
    return RawPlanAssignmentDocument(
        documentId = doc.id,
        assignmentId = doc.get("assignmentId") as? String,
        planId = doc.get("planId") as? String,
        administrationId = doc.get("administrationId") as? String,
        supervisorId = doc.get("supervisorId") as? String,
        schoolId = doc.get("schoolId") as? String,
        targetDateRaw = doc.get("targetDate"),
        status = doc.get("status") as? String,
        versionRaw = doc.get("version"),
        hasCompletedVisitIdField = doc.contains("completedVisitId"),
        completedVisitIdRaw = doc.get("completedVisitId"),
        rawUpdatedAt = doc.get("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    )
}

internal fun mapSnapshotToRawPlanHistory(doc: DocumentSnapshot): RawPlanHistoryDocument {
    return RawPlanHistoryDocument(
        documentId = doc.id,
        historyId = doc.get("historyId") as? String,
        planId = doc.get("planId") as? String,
        administrationId = doc.get("administrationId") as? String,
        action = doc.get("action") as? String,
        performedBy = doc.get("performedBy") as? String,
        details = doc.get("details") as? String,
        rawCreatedAt = doc.get("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    )
}

internal object PlanFirestoreSupport {
    const val COLLECTION_MONTHLY_PLANS = "monthly_plans"
    const val COLLECTION_PLAN_ASSIGNMENTS = "plan_assignments"
    const val COLLECTION_PLAN_HISTORY = "plan_history"

    fun coerceStrictInt(raw: Any?): Int? {
        return when (raw) {
            is Int -> raw
            is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) raw.toInt() else null
            else -> null
        }
    }

    fun coerceStrictLong(raw: Any?): Long? {
        return when (raw) {
            is Long -> raw
            is Int -> raw.toLong()
            else -> null
        }
    }

    fun coerceTimestampMillis(raw: Any?): Long? {
        return when (raw) {
            is Timestamp -> raw.toDate().time
            is Date -> raw.time
            is Number -> raw.toLong()
            else -> null
        }?.takeIf { it > 0L }
    }

    fun generateHistoryId(): String {
        return "hist_${UUID.randomUUID().toString().replace("-", "").take(24)}"
    }

    fun mapDocumentToMonthlyPlan(doc: RawMonthlyPlanDocument): MonthlyPlan? {
        val docId = doc.documentId.trim()
        val planId = doc.planId?.trim() ?: return null
        if (docId != planId || !PlanValidator.isValidId(planId)) return null

        val month = coerceStrictInt(doc.monthRaw)?.takeIf { it in 1..12 } ?: return null
        val year = coerceStrictInt(doc.yearRaw)?.takeIf { it in 2024..2100 } ?: return null

        val administrationId = doc.administrationId?.trim() ?: return null
        if (!PlanValidator.isValidNonAllAdministrationId(administrationId)) return null

        val supervisorId = doc.supervisorId?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (!EmployeeIdAuthMapper.isValidNormalizedId(supervisorId)) return null

        val status = doc.status?.trim() ?: return null
        if (status !in MonthlyPlanStatus.ALL) return null

        val version = coerceStrictInt(doc.versionRaw)?.takeIf { it >= 1 } ?: return null

        val adminNotes = if (doc.hasAdminNotesField) {
            val noteStr = doc.adminNotesRaw as? String ?: return null
            if (noteStr.length > 500) return null
            noteStr
        } else {
            null
        }

        val createdBy = doc.createdBy?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (!EmployeeIdAuthMapper.isValidNormalizedId(createdBy)) return null

        val createdAt = coerceTimestampMillis(doc.rawCreatedAt) ?: return null
        val updatedAt = coerceTimestampMillis(doc.rawUpdatedAt) ?: return null

        return MonthlyPlan(
            planId = planId,
            month = month,
            year = year,
            administrationId = administrationId,
            supervisorId = supervisorId,
            status = status,
            version = version,
            adminNotes = adminNotes,
            createdBy = createdBy,
            createdAt = createdAt,
            updatedAt = updatedAt
        )
    }

    fun mapDocumentToPlanAssignment(doc: RawPlanAssignmentDocument): PlanAssignment? {
        val docId = doc.documentId.trim()
        val assignmentId = doc.assignmentId?.trim() ?: return null
        if (docId != assignmentId || !PlanValidator.isValidId(assignmentId)) return null

        val planId = doc.planId?.trim() ?: return null
        if (!PlanValidator.isValidId(planId)) return null

        val administrationId = doc.administrationId?.trim() ?: return null
        if (!PlanValidator.isValidNonAllAdministrationId(administrationId)) return null

        val supervisorId = doc.supervisorId?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (!EmployeeIdAuthMapper.isValidNormalizedId(supervisorId)) return null

        val schoolId = doc.schoolId?.trim() ?: return null
        if (!PlanValidator.isValidId(schoolId)) return null

        val targetDate = coerceStrictLong(doc.targetDateRaw)?.takeIf { it > 0L } ?: return null

        val status = doc.status?.trim() ?: return null
        if (status !in PlanAssignmentStatus.ALL) return null

        val version = coerceStrictInt(doc.versionRaw)?.takeIf { it >= 1 } ?: return null

        val completedVisitId = if (doc.hasCompletedVisitIdField) {
            val visitIdStr = (doc.completedVisitIdRaw as? String)?.trim() ?: return null
            if (!PlanValidator.isValidId(visitIdStr)) return null
            visitIdStr
        } else {
            null
        }

        val updatedAt = coerceTimestampMillis(doc.rawUpdatedAt) ?: return null

        return PlanAssignment(
            assignmentId = assignmentId,
            planId = planId,
            administrationId = administrationId,
            supervisorId = supervisorId,
            schoolId = schoolId,
            targetDate = targetDate,
            status = status,
            version = version,
            completedVisitId = completedVisitId,
            updatedAt = updatedAt
        )
    }

    fun mapDocumentToPlanHistory(doc: RawPlanHistoryDocument): PlanHistory? {
        val docId = doc.documentId.trim()
        val historyId = doc.historyId?.trim() ?: return null
        if (docId != historyId || !PlanValidator.isValidId(historyId)) return null

        val planId = doc.planId?.trim() ?: return null
        if (!PlanValidator.isValidId(planId)) return null

        val administrationId = doc.administrationId?.trim() ?: return null
        if (!PlanValidator.isValidNonAllAdministrationId(administrationId)) return null

        val action = doc.action?.trim() ?: return null
        if (action.length !in 2..80) return null

        val performedBy = doc.performedBy?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (!EmployeeIdAuthMapper.isValidNormalizedId(performedBy)) return null

        val details = doc.details ?: return null
        if (details.length > 1000) return null

        val createdAt = coerceTimestampMillis(doc.rawCreatedAt) ?: return null

        return PlanHistory(
            historyId = historyId,
            planId = planId,
            administrationId = administrationId,
            action = action,
            performedBy = performedBy,
            details = details,
            createdAt = createdAt
        )
    }

    suspend fun verifyCallerFromServer(
        authSessionProvider: AuthSessionProvider,
        gateway: PlanFirestoreGateway
    ): User {
        val session = when (val snapshot = authSessionProvider.getSessionSnapshot()) {
            is AuthSessionSnapshot.Authenticated -> snapshot.session
            is AuthSessionSnapshot.Blocked -> {
                val message = when (snapshot.reason) {
                    AuthSessionReadBlockReason.PENDING_VERIFICATION ->
                        "جلسة المصادقة الحالية قيد التحقق السحابي؛ يرجى الانتظار قبل الوصول إلى الخطط."
                    AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS ->
                        "توجد عملية مصادقة قيد التنفيذ حاليًا؛ تعذر الوصول إلى الخطط الآن."
                    AuthSessionReadBlockReason.UNAUTHENTICATED ->
                        "يجب تسجيل الدخول بحساب معتمد للوصول إلى الخطط الشهرية."
                }
                throw PlanRemotePermissionException(message)
            }
        }

        val employeeId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email)
            ?: throw PlanRemotePermissionException("بريد جلسة المصادقة غير صالح.")
        val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(employeeId)
        if (EmployeeIdAuthMapper.normalizeEmailOrNull(session.email) != expectedEmail) {
            throw PlanRemotePermissionException("بريد جلسة المصادقة لا يطابق الصيغة المؤسسية المعتمدة.")
        }

        val profileSnapshot = gateway.getCallerProfileDocument(employeeId)
        val validation = UserProfileValidator.validate(
            data = profileSnapshot,
            expectedAuthUid = session.uid,
            expectedEmployeeId = employeeId,
            expectedInternalEmail = expectedEmail
        )
        return when (validation) {
            is UserProfileValidationResult.Valid -> validation.user
            is UserProfileValidationResult.Invalid -> {
                throw PlanRemotePermissionException(validation.message)
            }
        }
    }

    fun requireWriteAuthority(caller: User, targetAdministrationId: String) {
        if (!PlanValidator.isValidNonAllAdministrationId(targetAdministrationId)) {
            throw PlanRemoteValidationException(
                message = "معرّف الإدارة التعليمية غير صالح.",
                validationErrors = listOf(PlanValidationError.INVALID_ADMINISTRATION_ID)
            )
        }
        when (caller.role) {
            UserRole.GENERAL_ADMIN -> Unit
            UserRole.ADMINISTRATION_MANAGER -> {
                if (caller.administrationId != targetAdministrationId) {
                    throw PlanRemotePermissionException(
                        "مدير الإدارة لا يملك صلاحية التعديل أو الإنشاء لإدارة تعليمية أخرى."
                    )
                }
            }
            UserRole.SUPERVISOR -> {
                throw PlanRemotePermissionException(
                    "الموجه لا يملك صلاحية إنشاء أو تعديل الخطط الشهرية أو التكليفات أو سجل التغييرات."
                )
            }
        }
    }

    fun validateActiveAdministrationInTransaction(
        tx: PlanTransactionScope,
        administrationId: String
    ) {
        val adminRef = tx.getAdministration(administrationId)
        if (!adminRef.exists || adminRef.administrationId != administrationId) {
            throw PlanRemoteValidationException(
                message = "الإدارة التعليمية المحددة غير موجودة على الخادم.",
                validationErrors = listOf(PlanValidationError.INVALID_ADMINISTRATION_ID)
            )
        }
        if (adminRef.isActive != true) {
            throw PlanRemoteValidationException(
                message = "الإدارة التعليمية المحددة غير نشطة.",
                validationErrors = listOf(PlanValidationError.INVALID_ADMINISTRATION_ID)
            )
        }
    }

    fun validateSupervisorInTransaction(
        tx: PlanTransactionScope,
        supervisorId: String,
        expectedAdministrationId: String
    ) {
        val snapshot = tx.getUser(supervisorId)
        if (!snapshot.exists) {
            throw PlanRemoteValidationException(
                message = "حساب الموجه المحدد غير موجود على الخادم.",
                validationErrors = listOf(PlanValidationError.INVALID_SUPERVISOR_ID)
            )
        }
        val uid = snapshot.uid?.trim().orEmpty()
        val email = EmployeeIdAuthMapper.normalizeEmailOrNull(snapshot.internalEmail).orEmpty()
        if (uid.isEmpty() || email.isEmpty()) {
            throw PlanRemoteValidationException(
                message = "بيانات حساب الموجه غير مكتملة.",
                validationErrors = listOf(PlanValidationError.INVALID_SUPERVISOR_ID)
            )
        }
        val validated = UserProfileValidator.validate(
            data = snapshot,
            expectedAuthUid = uid,
            expectedEmployeeId = supervisorId,
            expectedInternalEmail = EmployeeIdAuthMapper.deriveInternalEmail(supervisorId)
        )
        val user = (validated as? UserProfileValidationResult.Valid)?.user
            ?: throw PlanRemoteValidationException(
                message = "حساب الموجه غير نشط أو غير معتمد أو بياناته غير صالحة.",
                validationErrors = listOf(PlanValidationError.INVALID_SUPERVISOR_ID)
            )
        if (!PlanValidator.canSupervisorBeAssignedToPlan(
                role = user.role,
                supervisorAdministrationId = user.administrationId,
                isActive = user.isActive,
                isApproved = user.isApproved,
                targetAdministrationId = expectedAdministrationId
            )
        ) {
            throw PlanRemoteValidationException(
                message = "الموجه المحدد لا يتبع الإدارة نفسها أو لا يحمل دور موجه نشط ومعتمد.",
                validationErrors = listOf(PlanValidationError.INVALID_SUPERVISOR_ID)
            )
        }
    }

    fun validateSchoolInTransaction(
        tx: PlanTransactionScope,
        schoolId: String,
        expectedAdministrationId: String
    ) {
        val school = tx.getSchool(schoolId)
        if (!school.exists || school.schoolId != schoolId) {
            throw PlanRemoteValidationException(
                message = "المدرسة المحددة غير موجودة على الخادم.",
                validationErrors = listOf(PlanValidationError.INVALID_SCHOOL_ID)
            )
        }
        if (school.administrationId != expectedAdministrationId) {
            throw PlanRemoteValidationException(
                message = "المدرسة المحددة تتبع إدارة تعليمية مختلفة عن الخطة.",
                validationErrors = listOf(PlanValidationError.INVALID_SCHOOL_ID)
            )
        }
        if (school.isActive != true) {
            throw PlanRemoteValidationException(
                message = "المدرسة المحددة غير نشطة.",
                validationErrors = listOf(PlanValidationError.INVALID_SCHOOL_ID)
            )
        }
    }

    fun buildMonthlyPlanCreatePayload(plan: MonthlyPlan, creatorEmployeeId: String): Map<String, Any> {
        val map = linkedMapOf<String, Any>(
            "planId" to plan.planId,
            "month" to plan.month,
            "year" to plan.year,
            "administrationId" to plan.administrationId,
            "supervisorId" to plan.supervisorId,
            "status" to plan.status,
            "version" to 1,
            "createdBy" to creatorEmployeeId,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        if (plan.adminNotes != null) {
            map["adminNotes"] = plan.adminNotes
        }
        return map
    }

    fun buildMonthlyPlanUpdatePayload(
        plan: MonthlyPlan,
        nextVersion: Int,
        existingHasAdminNotes: Boolean
    ): Map<String, Any> {
        val map = linkedMapOf<String, Any>(
            "month" to plan.month,
            "year" to plan.year,
            "supervisorId" to plan.supervisorId,
            "status" to plan.status,
            "version" to nextVersion,
            "updatedAt" to FieldValue.serverTimestamp()
        )
        if (plan.adminNotes != null) {
            map["adminNotes"] = plan.adminNotes
        } else if (existingHasAdminNotes) {
            map["adminNotes"] = FieldValue.delete()
        }
        return map
    }

    fun buildPlanAssignmentCreatePayload(assignment: PlanAssignment): Map<String, Any> {
        return linkedMapOf(
            "assignmentId" to assignment.assignmentId,
            "planId" to assignment.planId,
            "administrationId" to assignment.administrationId!!,
            "supervisorId" to assignment.supervisorId!!,
            "schoolId" to assignment.schoolId,
            "targetDate" to assignment.targetDate,
            "status" to assignment.status,
            "version" to 1,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    fun buildPlanAssignmentUpdatePayload(
        assignment: PlanAssignment,
        nextVersion: Int
    ): Map<String, Any> {
        return linkedMapOf(
            "schoolId" to assignment.schoolId,
            "supervisorId" to assignment.supervisorId!!,
            "targetDate" to assignment.targetDate,
            "status" to assignment.status,
            "version" to nextVersion,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    fun buildPlanHistoryCreatePayload(
        historyId: String,
        planId: String,
        administrationId: String,
        action: String,
        performedBy: String,
        details: String
    ): Map<String, Any> {
        return linkedMapOf(
            "historyId" to historyId,
            "planId" to planId,
            "administrationId" to administrationId,
            "action" to action.trim(),
            "performedBy" to performedBy,
            "details" to details,
            "createdAt" to FieldValue.serverTimestamp()
        )
    }

    fun enforceMonthlyPlanScope(plans: List<MonthlyPlan>, caller: User): List<MonthlyPlan> {
        return when (caller.role) {
            UserRole.GENERAL_ADMIN -> plans
            UserRole.ADMINISTRATION_MANAGER -> plans.filter { it.administrationId == caller.administrationId }
            UserRole.SUPERVISOR -> plans.filter {
                it.administrationId == caller.administrationId && it.supervisorId == caller.employeeId
            }
        }
    }

    fun enforcePlanAssignmentScope(assignments: List<PlanAssignment>, caller: User): List<PlanAssignment> {
        return when (caller.role) {
            UserRole.GENERAL_ADMIN -> assignments
            UserRole.ADMINISTRATION_MANAGER -> assignments.filter { it.administrationId == caller.administrationId }
            UserRole.SUPERVISOR -> assignments.filter {
                it.administrationId == caller.administrationId && it.supervisorId == caller.employeeId
            }
        }
    }

    fun enforcePlanHistoryScope(historyList: List<PlanHistory>, caller: User): List<PlanHistory> {
        return when (caller.role) {
            UserRole.GENERAL_ADMIN -> historyList
            UserRole.ADMINISTRATION_MANAGER -> historyList.filter { it.administrationId == caller.administrationId }
            UserRole.SUPERVISOR -> emptyList()
        }
    }

    fun mapSanitizedException(exception: Throwable, resourceLabelAr: String): Exception {
        if (exception is CancellationException) throw exception

        val causes = generateSequence(exception) { it.cause }
        val firestoreException = causes.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
        val networkException = causes.filterIsInstance<FirebaseNetworkException>().firstOrNull()

        return when {
            exception is PlanRemotePermissionException -> exception
            exception is PlanRemoteConflictException -> exception
            exception is PlanRemoteValidationException -> exception
            exception is PlanRemoteNetworkException -> exception
            firestoreException != null -> when (firestoreException.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED,
                FirebaseFirestoreException.Code.UNAUTHENTICATED -> {
                    PlanRemotePermissionException(
                        "ليس لديك صلاحية للوصول إلى $resourceLabelAr أو انتهت صلاحية الجلسة."
                    )
                }
                FirebaseFirestoreException.Code.UNAVAILABLE,
                FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> {
                    PlanRemoteNetworkException(
                        "تعذر الاتصال بالخادم أثناء معالجة $resourceLabelAr؛ يرجى التحقق من الشبكة والمحاولة مجددًا.",
                        firestoreException
                    )
                }
                FirebaseFirestoreException.Code.ABORTED,
                FirebaseFirestoreException.Code.ALREADY_EXISTS,
                FirebaseFirestoreException.Code.FAILED_PRECONDITION -> {
                    PlanRemoteConflictException(
                        "تعذر إتمام العملية على $resourceLabelAr بسبب تعارض مع نسخة أحدث أو حالة حالية على الخادم.",
                        firestoreException
                    )
                }
                else -> {
                    PlanRemoteServerException(
                        "تعذر إتمام العملية على $resourceLabelAr عبر الخادم حاليًا.",
                        firestoreException
                    )
                }
            }
            networkException != null -> {
                PlanRemoteNetworkException(
                    "تعذر الاتصال بالخادم أثناء معالجة $resourceLabelAr؛ يرجى التحقق من الشبكة والمحاولة مجددًا.",
                    networkException
                )
            }
            exception is SecurityException -> {
                PlanRemotePermissionException("ليس لديك صلاحية للوصول إلى $resourceLabelAr.")
            }
            else -> {
                PlanRemoteServerException("تعذر إتمام العملية على $resourceLabelAr عبر الخادم حاليًا.", exception)
            }
        }
    }
}
