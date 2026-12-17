package com.example.data.repository

import android.database.sqlite.SQLiteConstraintException
import android.util.Log
import com.example.data.local.AdministrationEntity
import com.example.data.local.MonthlyPlanDao
import com.example.data.local.PlanAssignmentDao
import com.example.data.local.PlanHistoryDao
import com.example.data.local.SchoolEntity
import com.example.data.local.SupervisionDao
import com.example.data.local.SyncQueueEntity
import com.example.data.local.SyncQueueEntityType
import com.example.data.local.SyncQueueOperationType
import com.example.data.local.SyncQueueStatus
import com.example.data.local.UserDao
import com.example.data.local.UserEntity
import com.example.data.local.VisitEntity
import com.example.data.remote.AdministrationRemoteDataSource
import com.example.data.remote.MonthlyPlanRemoteDataSource
import com.example.data.remote.PlanAssignmentRemoteDataSource
import com.example.data.remote.PlanFirestoreSupport
import com.example.data.remote.PlanHistoryRemoteDataSource
import com.example.data.remote.PlanRemotePermissionException
import com.example.data.remote.PlanRemoteServerException
import com.example.data.remote.PlanRemoteValidationException
import com.example.data.remote.SchoolRemoteDataSource
import com.example.data.remote.SchoolRemoteNetworkException
import com.example.data.remote.SupervisorCreationDuplicateException
import com.example.data.remote.SupervisorCreationRemoteSource
import com.example.data.remote.SupervisorCreationValidationException
import com.example.data.remote.UserDirectoryNetworkException
import com.example.data.remote.UserDirectoryPermissionException
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.remote.UserDirectoryServerException
import com.example.domain.model.Administration
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.PlanHistory
import com.example.domain.model.School
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.MonthlyPlanRepository
import com.example.domain.repository.PlanAssignmentRepository
import com.example.domain.repository.PlanHistoryRepository
import com.example.domain.repository.SaveVisitFailureReason
import com.example.domain.repository.SaveVisitResult
import com.example.domain.repository.SupervisionRepository
import com.example.domain.repository.UserRepository
import com.example.security.CreateSupervisorRequest
import com.example.security.EmployeeIdAuthMapper
import com.example.security.PlanValidationError
import com.example.security.PlanValidationResult
import com.example.security.PlanValidator
import com.example.security.SchoolValidationResult
import com.example.security.SchoolValidator
import com.example.security.UserCreationValidationResult
import com.example.security.UserCreationValidator
import com.example.security.UserProfileValidationResult
import com.example.security.UserProfileValidator
import com.example.security.VisitValidationError
import com.example.security.VisitValidationResult
import com.example.security.VisitValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import java.util.Locale

internal class UserRepositoryImpl(
    private val userDao: UserDao,
    private val authSessionProvider: AuthSessionProvider? = null,
    private val userRemoteDataSource: UserDirectoryRemoteSource? = null,
    private val supervisorCreationRemoteSource: SupervisorCreationRemoteSource? = userRemoteDataSource as? SupervisorCreationRemoteSource
) : UserRepository {
    override suspend fun getUser(employeeId: String): User? {
        val entity = userDao.getUser(employeeId) ?: return null
        return entityToDomainOrNull(entity)
    }

    override suspend fun saveVerifiedUser(verifiedUser: ServerVerifiedUser) {
        userDao.insertUser(domainToEntity(verifiedUser.user))
    }

    override suspend fun updateLocalVerificationFlags(
        employeeId: String,
        isActive: Boolean?,
        isApproved: Boolean?
    ) {
        val existing = userDao.getUser(employeeId) ?: return
        userDao.updateVerificationFlags(
            employeeId = employeeId,
            isActive = isActive ?: existing.isActive,
            isApproved = isApproved ?: existing.isApproved
        )
    }

    override fun getUsers(roleFilter: UserRole?, administrationFilter: String?): Flow<List<User>> {
        return userDao.getAllUsers().map { entities ->
            val session = (authSessionProvider?.getSessionSnapshot() as? AuthSessionSnapshot.Authenticated)?.session
                ?: return@map emptyList()
            val empId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email)
                ?: return@map emptyList()
            val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(empId)
            if (EmployeeIdAuthMapper.normalizeEmailOrNull(session.email) != expectedEmail) {
                return@map emptyList()
            }

            val currentUser = userDao.getUser(empId) ?: return@map emptyList()
            if (currentUser.uid != session.uid ||
                currentUser.employeeId != empId ||
                currentUser.internalEmail != expectedEmail
            ) {
                return@map emptyList()
            }

            val currentRole = UserRole.entries.firstOrNull { it.name == currentUser.role }
                ?: return@map emptyList()
            if (!currentUser.isActive ||
                !currentUser.isApproved ||
                !EmployeeIdAuthMapper.isValidAdministrationBinding(currentRole, currentUser.administrationId)
            ) {
                return@map emptyList()
            }

            val allUsers = entities.mapNotNull(::entityToDomainOrNull)
            when (currentRole) {
                UserRole.SUPERVISOR -> emptyList()
                UserRole.ADMINISTRATION_MANAGER -> {
                    allUsers.filter {
                        it.role == UserRole.SUPERVISOR && it.administrationId == currentUser.administrationId
                    }
                }
                UserRole.GENERAL_ADMIN -> {
                    var filtered = allUsers
                    if (roleFilter != null) {
                        filtered = filtered.filter { it.role == roleFilter }
                    }
                    if (!administrationFilter.isNullOrBlank() && administrationFilter != "ALL") {
                        filtered = filtered.filter { it.administrationId == administrationFilter }
                    }
                    filtered
                }
            }
        }
    }

    override suspend fun refreshUsers(): Result<Unit> {
        val session = when (val snapshot = authSessionProvider?.getSessionSnapshot()) {
            is AuthSessionSnapshot.Authenticated -> snapshot.session
            is AuthSessionSnapshot.Blocked -> {
                val message = when (snapshot.reason) {
                    AuthSessionReadBlockReason.PENDING_VERIFICATION ->
                        "جلسة المصادقة قيد التحقق السحابي حاليًا؛ تعذر تحديث دليل المستخدمين."
                    AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS ->
                        "توجد عملية مصادقة قيد التنفيذ حاليًا؛ يرجى المحاولة بعد لحظات."
                    AuthSessionReadBlockReason.UNAUTHENTICATED ->
                        "يجب تسجيل الدخول بحساب معتمد لتحديث دليل المستخدمين."
                }
                return Result.failure(UserDirectoryPermissionException(message))
            }
            null -> return Result.failure(
                UserDirectoryPermissionException("يجب تسجيل الدخول بحساب معتمد لتحديث دليل المستخدمين.")
            )
        }

        val empId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email)
            ?: return Result.failure(UserDirectoryPermissionException("بريد جلسة المصادقة غير صالح."))
        val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(empId)
        if (EmployeeIdAuthMapper.normalizeEmailOrNull(session.email) != expectedEmail) {
            return Result.failure(UserDirectoryPermissionException("بريد جلسة المصادقة غير مطابق للصيغة المعتمدة."))
        }

        val remote = userRemoteDataSource
        if (remote == null) {
            val localUser = userDao.getUser(empId)
                ?: return Result.failure(UserDirectoryPermissionException("الملف الوظيفي غير موجود محليًا."))
            val localRole = UserRole.entries.firstOrNull { it.name == localUser.role }
                ?: return Result.failure(UserDirectoryPermissionException("الدور الوظيفي غير معروف."))
            if (localUser.uid != session.uid ||
                localUser.internalEmail != expectedEmail ||
                !localUser.isActive ||
                !localUser.isApproved ||
                localRole == UserRole.SUPERVISOR
            ) {
                return Result.failure(UserDirectoryPermissionException("ليس لديك صلاحية للوصول إلى دليل المستخدمين."))
            }
            return Result.success(Unit)
        }

        val profileResult = remote.fetchCallerProfile(empId)
        if (profileResult.isFailure) {
            val error = profileResult.exceptionOrNull()
                ?: UserDirectoryServerException("تعذر التحقق من الصلاحيات عبر الخادم.")
            if (error is UserDirectoryNetworkException) {
                val localUser = userDao.getUser(empId)
                val localRole = localUser?.let { row -> UserRole.entries.firstOrNull { it.name == row.role } }
                if (localUser == null ||
                    localUser.uid != session.uid ||
                    localUser.internalEmail != expectedEmail ||
                    !localUser.isActive ||
                    !localUser.isApproved ||
                    localRole == null ||
                    localRole == UserRole.SUPERVISOR
                ) {
                    return Result.failure(
                        UserDirectoryPermissionException("ليس لديك صلاحية للوصول إلى دليل المستخدمين.")
                    )
                }
            }
            return Result.failure(error)
        }

        val snapshotData = profileResult.getOrNull()
            ?: return Result.failure(UserDirectoryServerException("تعذر قراءة الملف الوظيفي من الخادم."))

        val validation = UserProfileValidator.validate(
            data = snapshotData,
            expectedAuthUid = session.uid,
            expectedEmployeeId = empId,
            expectedInternalEmail = expectedEmail
        )
        if (validation is UserProfileValidationResult.Invalid) {
            if (snapshotData.exists &&
                snapshotData.uid == session.uid &&
                snapshotData.employeeId == empId
            ) {
                updateLocalVerificationFlags(
                    employeeId = empId,
                    isActive = snapshotData.isActive ?: false,
                    isApproved = snapshotData.isApproved ?: false
                )
            }
            return Result.failure(UserDirectoryPermissionException(validation.message))
        }

        val verifiedCaller = (validation as UserProfileValidationResult.Valid).user
        userDao.insertUser(domainToEntity(verifiedCaller))

        if (verifiedCaller.role == UserRole.SUPERVISOR) {
            return Result.failure(
                UserDirectoryPermissionException("الموجه لا يملك صلاحية عرض أو تحديث دليل المستخدمين.")
            )
        }

        val fetchResult = remote.fetchUsers(
            requesterRole = verifiedCaller.role,
            requesterAdministrationId = verifiedCaller.administrationId
        )
        if (fetchResult.isFailure) {
            return Result.failure(
                fetchResult.exceptionOrNull()
                    ?: UserDirectoryServerException("تعذر جلب بيانات المستخدمين من الخادم.")
            )
        }

        return try {
            val list = fetchResult.getOrNull()
                ?: return Result.failure(UserDirectoryServerException("تعذر قراءة قائمة المستخدمين من الخادم."))

            when (verifiedCaller.role) {
                UserRole.GENERAL_ADMIN -> {
                    userDao.replaceAllUsers(list.map(::domainToEntity))
                }
                UserRole.ADMINISTRATION_MANAGER -> {
                    val scopedSupervisors = list.filter {
                        it.role == UserRole.SUPERVISOR && it.administrationId == verifiedCaller.administrationId
                    }
                    userDao.replaceSupervisorsForAdministration(
                        administrationId = verifiedCaller.administrationId,
                        supervisors = scopedSupervisors.map(::domainToEntity)
                    )
                }
                UserRole.SUPERVISOR -> {
                    return Result.failure(
                        UserDirectoryPermissionException("الموجه لا يملك صلاحية عرض أو تحديث دليل المستخدمين.")
                    )
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(UserDirectoryServerException("تعذر تحديث التخزين المحلي لدليل المستخدمين.", e))
        }
    }

    override suspend fun createSupervisor(request: CreateSupervisorRequest): Result<User> {
        val session = when (val snapshot = authSessionProvider?.getSessionSnapshot()) {
            is AuthSessionSnapshot.Authenticated -> snapshot.session
            is AuthSessionSnapshot.Blocked -> {
                val message = when (snapshot.reason) {
                    AuthSessionReadBlockReason.PENDING_VERIFICATION ->
                        "جلسة المصادقة قيد التحقق السحابي حاليًا؛ تعذر إنشاء حساب الموجه."
                    AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS ->
                        "توجد عملية مصادقة قيد التنفيذ حاليًا؛ يرجى المحاولة بعد لحظات."
                    AuthSessionReadBlockReason.UNAUTHENTICATED ->
                        "يجب تسجيل الدخول بحساب المدير العام المعتمد لإنشاء حساب موجه."
                }
                return Result.failure(UserDirectoryPermissionException(message))
            }
            null -> return Result.failure(
                UserDirectoryPermissionException("يجب تسجيل الدخول بحساب المدير العام المعتمد لإنشاء حساب موجه.")
            )
        }

        val empId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email)
            ?: return Result.failure(UserDirectoryPermissionException("بريد جلسة المصادقة غير صالح."))
        val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(empId)
        if (EmployeeIdAuthMapper.normalizeEmailOrNull(session.email) != expectedEmail) {
            return Result.failure(UserDirectoryPermissionException("بريد جلسة المصادقة غير مطابق للصيغة المعتمدة."))
        }

        val remote = userRemoteDataSource
            ?: return Result.failure(UserDirectoryServerException("الاتصال بالخادم غير متاح لإنشاء حساب الموجه."))
        val creationRemote = supervisorCreationRemoteSource
            ?: return Result.failure(UserDirectoryServerException("خدمة إنشاء الموجهين عبر الخادم غير مهيأة."))

        // Verify caller live profile from Source.SERVER before allowing creation
        val profileResult = remote.fetchCallerProfile(empId)
        if (profileResult.isFailure) {
            return Result.failure(
                profileResult.exceptionOrNull()
                    ?: UserDirectoryServerException("تعذر التحقق من صلاحيات المدير العام عبر الخادم.")
            )
        }

        val snapshotData = profileResult.getOrNull()
            ?: return Result.failure(UserDirectoryServerException("تعذر قراءة الملف الوظيفي للتحقق من الصلاحية."))

        val callerValidation = UserProfileValidator.validate(
            data = snapshotData,
            expectedAuthUid = session.uid,
            expectedEmployeeId = empId,
            expectedInternalEmail = expectedEmail
        )
        if (callerValidation is UserProfileValidationResult.Invalid) {
            if (snapshotData.exists &&
                snapshotData.uid == session.uid &&
                snapshotData.employeeId == empId
            ) {
                updateLocalVerificationFlags(
                    employeeId = empId,
                    isActive = snapshotData.isActive ?: false,
                    isApproved = snapshotData.isApproved ?: false
                )
            }
            return Result.failure(UserDirectoryPermissionException(callerValidation.message))
        }

        val verifiedCaller = (callerValidation as UserProfileValidationResult.Valid).user
        userDao.insertUser(domainToEntity(verifiedCaller))

        if (verifiedCaller.role != UserRole.GENERAL_ADMIN) {
            return Result.failure(
                UserDirectoryPermissionException("فقط المدير العام يملك صلاحية إضافة موجه جديد.")
            )
        }

        val inputValidation = UserCreationValidator.validate(request)
        if (inputValidation is UserCreationValidationResult.Invalid) {
            return Result.failure(SupervisorCreationValidationException(inputValidation.message))
        }

        val validatedInput = (inputValidation as UserCreationValidationResult.Valid).input
        if (userDao.getUser(validatedInput.employeeId) != null) {
            return Result.failure(
                SupervisorCreationDuplicateException("الرقم الوظيفي مسجل مسبقًا في النظام؛ لا يمكن تكراره.")
            )
        }

        val createResult = creationRemote.createSupervisor(
            requesterRole = verifiedCaller.role,
            input = validatedInput
        )
        if (createResult.isFailure) {
            return createResult
        }

        val createdUser = createResult.getOrThrow()
        userDao.insertUser(domainToEntity(createdUser))
        return Result.success(createdUser)
    }

    private fun entityToDomainOrNull(e: UserEntity): User? {
        val role = UserRole.entries.firstOrNull { it.name == e.role } ?: return null
        return User(
            uid = e.uid,
            employeeId = e.employeeId,
            fullName = e.fullName,
            role = role,
            administrationId = e.administrationId,
            specialization = e.specialization,
            phone = e.phone,
            internalEmail = e.internalEmail,
            isActive = e.isActive,
            isApproved = e.isApproved,
            createdAt = e.createdAt
        )
    }

    private fun domainToEntity(u: User): UserEntity {
        return UserEntity(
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
    }
}

internal class SupervisionRepositoryImpl(
    private val supervisionDao: SupervisionDao,
    private val userRepository: UserRepository,
    private val authSessionProvider: AuthSessionProvider,
    private val administrationRemoteDataSource: AdministrationRemoteDataSource? = null,
    private val schoolRemoteDataSource: SchoolRemoteDataSource? = null
) : SupervisionRepository {
    override fun getVisits(): Flow<List<Visit>> {
        return supervisionDao.getAllVisits().map { list ->
            list.map { it.toDomain() }
        }
    }

    override suspend fun getVisitById(visitId: String): Visit? {
        return supervisionDao.getVisitById(visitId)?.toDomain()
    }

    override suspend fun getUnsyncedVisits(): List<Visit> {
        return supervisionDao.getUnsyncedVisits().map { it.toDomain() }
    }

    override fun observeUnsyncedVisits(): Flow<List<Visit>> {
        return supervisionDao.observeUnsyncedVisits().map { list ->
            list.map { it.toDomain() }
        }
    }

    override suspend fun updateVisitSyncStatus(visitId: String, syncStatus: String): Boolean {
        if (!VisitSyncStatus.isValid(syncStatus)) return false
        return supervisionDao.updateVisitSyncStatus(visitId = visitId, syncStatus = syncStatus) > 0
    }

    override suspend fun recordVisitSyncAttemptFailure(
        visitId: String,
        errorMessage: String,
        attemptAtMillis: Long,
        nextVisitSyncStatus: String
    ): Boolean {
        if (!VisitSyncStatus.isValid(nextVisitSyncStatus) || nextVisitSyncStatus == VisitSyncStatus.SYNCED) {
            return false
        }
        val visit = supervisionDao.getVisitById(visitId) ?: return false
        val fallbackQueue = buildVisitSyncQueueEntity(visit)
        return try {
            supervisionDao.recordVisitSyncAttemptFailureAtomically(
                visitId = visit.visitId,
                nextVisitSyncStatus = nextVisitSyncStatus,
                errorMessage = errorMessage,
                attemptAtMillis = attemptAtMillis,
                fallbackQueueItem = fallbackQueue
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun resetVisitForRetry(visitId: String): Boolean {
        val visit = supervisionDao.getVisitById(visitId) ?: return false
        if (visit.syncStatus == VisitSyncStatus.SYNCED) return false
        val fallbackQueue = buildVisitSyncQueueEntity(visit)
        return try {
            supervisionDao.resetVisitForRetryAtomically(
                visitId = visit.visitId,
                fallbackQueueItem = fallbackQueue
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun VisitEntity.toDomain(): Visit = Visit(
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
        status = status,
        isExempted = isExempted,
        createdAt = createdAt,
        syncStatus = syncStatus
    )

    private fun buildVisitSyncQueueEntity(entity: VisitEntity): SyncQueueEntity {
        val payloadJson = JSONObject().apply {
            put("visitId", entity.visitId)
            put("uid", entity.uid ?: "")
            put("employeeId", entity.employeeId)
            put("administrationId", entity.administrationId)
            put("schoolId", entity.schoolId)
            put("planId", entity.planId)
            put("assignmentId", entity.assignmentId ?: "")
            put("visitDate", entity.visitDate)
            put("createdAt", entity.createdAt ?: entity.visitDate)
        }.toString()
        return SyncQueueEntity(
            queueId = "sync_visit_${entity.visitId}",
            operationType = SyncQueueOperationType.CREATE_VISIT,
            entityType = SyncQueueEntityType.VISIT,
            entityId = entity.visitId,
            payloadJson = payloadJson,
            status = SyncQueueStatus.PENDING,
            retryCount = 0,
            lastError = null,
            lastAttemptAt = null,
            createdAt = entity.createdAt ?: System.currentTimeMillis()
        )
    }

    override suspend fun saveVisit(visit: Visit, assignmentStatus: String?): SaveVisitResult {
        val session = when (val snapshot = authSessionProvider.getSessionSnapshot()) {
            is AuthSessionSnapshot.Authenticated -> snapshot.session
            is AuthSessionSnapshot.Blocked -> {
                val (reason, message) = when (snapshot.reason) {
                    AuthSessionReadBlockReason.PENDING_VERIFICATION ->
                        SaveVisitFailureReason.PENDING_AUTH_VERIFICATION to
                            "جلسة المصادقة الحالية لا تزال بانتظار التحقق السحابي؛ تعذر حفظ الزيارة قبل استقرار الحساب."
                    AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS ->
                        SaveVisitFailureReason.AUTH_OPERATION_IN_PROGRESS to
                            "توجد عملية مصادقة قيد التنفيذ حاليًا؛ يرجى الانتظار حتى تستقر الجلسة قبل حفظ الزيارة."
                    AuthSessionReadBlockReason.UNAUTHENTICATED ->
                        SaveVisitFailureReason.UNAUTHENTICATED to
                            "يجب تسجيل الدخول بحساب Firebase مصادق عليه قبل حفظ زيارة جديدة."
                }
                return SaveVisitResult.Rejected(
                    reason = reason,
                    message = message
                )
            }
        }

        val sessionEmployeeId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email)
            ?: return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.INVALID_AUTH_SESSION,
                message = "جلسة المصادقة الحالية لا تحمل بريدًا مؤسسيًا صالحًا."
            )

        val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(sessionEmployeeId)
        if (session.email != expectedEmail) {
            return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.INVALID_AUTH_SESSION,
                message = "البريد المؤسسي في جلسة المصادقة غير مطابق للصيغة القياسية المعتمدة."
            )
        }

        val verifiedUser = userRepository.getUser(sessionEmployeeId)
            ?: return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.VERIFIED_USER_NOT_FOUND,
                message = "لا يوجد ملف وظيفي موثق محليًا للمستخدم الحالي؛ أعد التحقق من الجلسة."
            )

        if (verifiedUser.uid != session.uid ||
            verifiedUser.employeeId != sessionEmployeeId ||
            verifiedUser.internalEmail != expectedEmail
        ) {
            return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.USER_IDENTITY_MISMATCH,
                message = "بيانات الملف الوظيفي الموثق لا تتطابق مع جلسة Firebase Auth الحالية."
            )
        }

        if (verifiedUser.role != UserRole.SUPERVISOR ||
            !verifiedUser.isActive ||
            !verifiedUser.isApproved ||
            !EmployeeIdAuthMapper.isValidAdministrationBinding(verifiedUser.role, verifiedUser.administrationId)
        ) {
            return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.UNAUTHORIZED_USER,
                message = "الحساب الحالي غير نشط أو غير معتمد أو لا يملك صلاحية موجه لحفظ الزيارات."
            )
        }

        val validation = VisitValidator.validateForAuthenticatedSave(
            visit = visit,
            verifiedUser = verifiedUser,
            currentAuthUid = session.uid,
            assignmentStatus = assignmentStatus
        )

        if (validation is VisitValidationResult.Invalid) {
            return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.VALIDATION_FAILED,
                message = validation.message,
                validationErrors = validation.errors
            )
        }

        val entity = VisitEntity(
            visitId = visit.visitId,
            uid = visit.uid,
            employeeId = visit.employeeId,
            supervisorName = visit.supervisorName.trim(),
            administrationId = visit.administrationId,
            schoolId = visit.schoolId,
            schoolName = visit.schoolName.trim(),
            planId = visit.planId,
            assignmentId = visit.assignmentId,
            visitDate = visit.visitDate,
            latitude = visit.latitude,
            longitude = visit.longitude,
            gpsAccuracyMeters = visit.gpsAccuracyMeters,
            googleMapsUrl = visit.googleMapsUrl,
            notes = visit.notes,
            status = visit.status,
            isExempted = visit.isExempted,
            createdAt = visit.createdAt,
            syncStatus = visit.syncStatus
        )

        val existing = supervisionDao.getVisitById(visit.visitId)
        if (existing != null) {
            return rejectExistingConflict(existing = existing, incoming = entity)
        }

        if (visit.syncStatus !in VisitSyncStatus.UNSYNCED_STATUSES) {
            return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.VALIDATION_FAILED,
                message = "لا يمكن حفظ زيارة محلية بحالة مزامنة مكتملة أو غير صالحة قبل رفعها الفعلي.",
                validationErrors = listOf(VisitValidationError.INVALID_STATUS)
            )
        }

        val queueItem = buildVisitSyncQueueEntity(entity)

        return try {
            supervisionDao.insertVisitWithSyncQueue(entity, queueItem)
            SaveVisitResult.Success
        } catch (_: SQLiteConstraintException) {
            val latestExisting = supervisionDao.getVisitById(visit.visitId)
            if (latestExisting != null) {
                rejectExistingConflict(existing = latestExisting, incoming = entity)
            } else {
                SaveVisitResult.Rejected(
                    reason = SaveVisitFailureReason.DUPLICATE_VISIT_ID,
                    message = "رفض الحفظ لمنع استبدال سجل زيارة أو عنصر انتظار موجود بنفس المعرّف."
                )
            }
        }
    }

    private fun rejectExistingConflict(existing: VisitEntity, incoming: VisitEntity): SaveVisitResult.Rejected {
        if (existing.uid != incoming.uid ||
            existing.employeeId != incoming.employeeId ||
            existing.administrationId != incoming.administrationId
        ) {
            return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.EXISTING_VISIT_IDENTITY_CONFLICT,
                message = "ممنوع استبدال سجل زيارة موجود بسجل تختلف هويته أو هوية منشئه."
            )
        }

        if (existing != incoming) {
            return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.EXISTING_VISIT_IMMUTABLE_FIELD_CONFLICT,
                message = "ممنوع تعديل بيانات أو حقول سجل زيارة موجود محليًا."
            )
        }

        return SaveVisitResult.Rejected(
            reason = SaveVisitFailureReason.DUPLICATE_VISIT_ID,
            message = "سجل الزيارة موجود مسبقًا ولا يُسمح بالاستبدال الصامت."
        )
    }

    override fun getAdministrations(): Flow<List<Administration>> {
        return supervisionDao.getAdministrations().map { list ->
            list.map { Administration(it.administrationId, it.name, it.managerName, it.contactInfo, it.isActive) }
        }
    }

    override suspend fun refreshAdministrations(): Result<Unit> {
        val remote = administrationRemoteDataSource ?: return Result.success(Unit)
        val caller = resolveLocalAuthenticatedCallerOrNull()
        val filter = if (caller != null && caller.role != UserRole.GENERAL_ADMIN) {
            caller.administrationId
        } else {
            null
        }
        val result = remote.fetchAdministrations(filter)
        if (result.isFailure) {
            return Result.failure(result.exceptionOrNull() ?: Exception("Unknown error"))
        }
        return try {
            val list = result.getOrNull() ?: emptyList()
            for (admin in list) {
                supervisionDao.insertAdministration(
                    AdministrationEntity(
                        administrationId = admin.administrationId,
                        name = admin.name,
                        managerName = admin.managerName,
                        contactInfo = admin.contactInfo,
                        isActive = admin.isActive
                    )
                )
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun saveAdministration(administration: Administration, isNew: Boolean): Result<Unit> {
        val session = when (val snapshot = authSessionProvider.getSessionSnapshot()) {
            is AuthSessionSnapshot.Authenticated -> snapshot.session
            is AuthSessionSnapshot.Blocked -> return Result.failure(SecurityException("يجب تسجيل الدخول بحساب معتمد لإدارة الإدارات."))
        }
        val sessionEmpId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email)
            ?: return Result.failure(SecurityException("بريد المستخدم غير صالح."))
        val user = userRepository.getUser(sessionEmpId)
            ?: return Result.failure(SecurityException("الملف الوظيفي غير موجود محليًا."))
        if (user.role != UserRole.GENERAL_ADMIN || !user.isActive || !user.isApproved) {
            return Result.failure(SecurityException("فقط المدير العام (GENERAL_ADMIN) يمكنه إضافة أو تعديل الإدارات التعليمية."))
        }

        if (isNew) {
            val existing = supervisionDao.getAdministrationById(administration.administrationId.trim())
            if (existing != null) {
                return Result.failure(IllegalArgumentException("الإدارة برقم المعرّف '${administration.administrationId.trim()}' موجودة مسبقًا."))
            }
        }

        val cleanAdmin = administration.copy(
            administrationId = administration.administrationId.trim(),
            name = administration.name.trim(),
            managerName = administration.managerName.trim(),
            contactInfo = administration.contactInfo.trim()
        )

        val entity = AdministrationEntity(
            administrationId = cleanAdmin.administrationId,
            name = cleanAdmin.name,
            managerName = cleanAdmin.managerName,
            contactInfo = cleanAdmin.contactInfo,
            isActive = cleanAdmin.isActive
        )

        if (administrationRemoteDataSource != null) {
            val remoteResult = administrationRemoteDataSource.saveAdministration(cleanAdmin, isNew)
            if (remoteResult.isFailure) {
                return Result.failure(remoteResult.exceptionOrNull() ?: Exception("فشل الحفظ السحابي في Firestore."))
            }
        }

        return try {
            supervisionDao.insertAdministration(entity)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override fun getSchools(administrationId: String?): Flow<List<School>> {
        val cleanAdminId = administrationId?.trim()
        val flow = if (cleanAdminId.isNullOrBlank() || cleanAdminId == "ALL") {
            supervisionDao.getAllSchools()
        } else {
            supervisionDao.getSchools(cleanAdminId)
        }
        return flow.map { list ->
            list.map { e ->
                School(
                    schoolId = e.schoolId,
                    name = e.name,
                    type = e.type,
                    administrationId = e.administrationId,
                    address = e.address,
                    latitude = e.latitude,
                    longitude = e.longitude,
                    isActive = e.isActive
                )
            }
        }
    }

    override suspend fun refreshSchools(administrationId: String?): Result<Unit> {
        val remote = schoolRemoteDataSource ?: return Result.success(Unit)
        val cleanRequestedAdmin = administrationId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val caller = resolveLocalAuthenticatedCallerOrNull()
        val effectiveFilter = when (caller?.role) {
            UserRole.GENERAL_ADMIN -> cleanRequestedAdmin
            UserRole.ADMINISTRATION_MANAGER, UserRole.SUPERVISOR -> {
                if (cleanRequestedAdmin != null && cleanRequestedAdmin != caller.administrationId) {
                    return Result.failure(SecurityException("لا تملك صلاحية قراءة مدارس إدارة تعليمية أخرى."))
                }
                caller.administrationId
            }
            null -> cleanRequestedAdmin
        }

        Log.i(
            "SupervisionRepo",
            "refreshSchools start: requestedAdmin=${cleanRequestedAdmin ?: "ALL"}, effectiveFilter=${effectiveFilter ?: "ALL"}"
        )

        val result = remote.fetchSchools(effectiveFilter)
        if (result.isFailure) {
            val err = result.exceptionOrNull() ?: Exception("Unknown error")
            val logMsg = "refreshSchools failed: effectiveFilter=${effectiveFilter ?: "ALL"}, errorType=${err.javaClass.simpleName}"
            if (err is SchoolRemoteNetworkException) {
                Log.w("SupervisionRepo", logMsg)
            } else {
                Log.e("SupervisionRepo", logMsg)
            }
            return Result.failure(err)
        }
        return try {
            val list = result.getOrNull() ?: emptyList()
            var savedCount = 0
            var mismatchCount = 0
            var activeSavedCount = 0
            for (school in list) {
                val cleanSchoolAdmin = school.administrationId.trim()
                if (effectiveFilter == null || cleanSchoolAdmin == effectiveFilter) {
                    supervisionDao.insertSchool(
                        SchoolEntity(
                            schoolId = school.schoolId.trim(),
                            name = school.name.trim(),
                            type = school.type.trim(),
                            administrationId = cleanSchoolAdmin,
                            address = school.address.trim(),
                            latitude = school.latitude,
                            longitude = school.longitude,
                            isActive = school.isActive
                        )
                    )
                    savedCount++
                    if (school.isActive) activeSavedCount++
                } else {
                    mismatchCount++
                }
            }
            Log.i(
                "SupervisionRepo",
                "refreshSchools persisted: effectiveFilter=${effectiveFilter ?: "ALL"}, retrieved=${list.size}, saved=$savedCount, activeSaved=$activeSavedCount, adminMismatchSkipped=$mismatchCount"
            )
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e("SupervisionRepo", "refreshSchools local save failed: errorType=${e.javaClass.simpleName}")
            Result.failure(e)
        }
    }

    override suspend fun saveSchool(school: School, isNew: Boolean): Result<Unit> {
        val session = when (val snapshot = authSessionProvider.getSessionSnapshot()) {
            is AuthSessionSnapshot.Authenticated -> snapshot.session
            is AuthSessionSnapshot.Blocked -> return Result.failure(SecurityException("يجب تسجيل الدخول بحساب معتمد لإدارة المدارس."))
        }
        val sessionEmpId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email)
            ?: return Result.failure(SecurityException("بريد المستخدم غير صالح."))
        val user = userRepository.getUser(sessionEmpId)
            ?: return Result.failure(SecurityException("الملف الوظيفي غير موجود محليًا."))

        if (!user.isActive || !user.isApproved) {
            return Result.failure(SecurityException("الحساب الحالي غير نشط أو غير معتمد."))
        }

        val cleanSchool = school.copy(
            schoolId = school.schoolId.trim(),
            name = school.name.trim(),
            type = school.type.trim(),
            administrationId = school.administrationId.trim(),
            address = school.address.trim()
        )

        when (user.role) {
            UserRole.GENERAL_ADMIN -> {
                if (schoolRemoteDataSource == null) {
                    val admin = supervisionDao.getAdministrationById(cleanSchool.administrationId)
                    if (admin == null) {
                        return Result.failure(IllegalArgumentException("الإدارة التعليمية المحددة '${cleanSchool.administrationId}' غير موجودة."))
                    }
                }
            }
            UserRole.ADMINISTRATION_MANAGER -> {
                if (cleanSchool.administrationId != user.administrationId) {
                    return Result.failure(SecurityException("مدير الإدارة يمكنه فقط إدارة المدارس التابعة لإدارته (${user.administrationId})."))
                }
            }
            UserRole.SUPERVISOR -> {
                return Result.failure(SecurityException("الموجهون لا يملكون صلاحية إضافة أو تعديل المدارس."))
            }
        }

        val validation = SchoolValidator.validate(
            schoolId = cleanSchool.schoolId,
            name = cleanSchool.name,
            type = cleanSchool.type,
            administrationId = cleanSchool.administrationId,
            address = cleanSchool.address,
            latitude = cleanSchool.latitude,
            longitude = cleanSchool.longitude
        )
        if (validation is SchoolValidationResult.Invalid) {
            return Result.failure(IllegalArgumentException(validation.message))
        }

        if (isNew) {
            val existing = supervisionDao.getSchoolById(cleanSchool.schoolId)
            if (existing != null) {
                return Result.failure(IllegalArgumentException("المدرسة برقم المعرّف '${cleanSchool.schoolId}' موجودة مسبقًا."))
            }
        }

        val entity = SchoolEntity(
            schoolId = cleanSchool.schoolId,
            name = cleanSchool.name,
            type = cleanSchool.type,
            administrationId = cleanSchool.administrationId,
            address = cleanSchool.address,
            latitude = cleanSchool.latitude,
            longitude = cleanSchool.longitude,
            isActive = cleanSchool.isActive
        )

        if (schoolRemoteDataSource != null) {
            val remoteResult = schoolRemoteDataSource.saveSchool(
                school = cleanSchool,
                isNew = isNew,
                callerRole = user.role,
                callerAdministrationId = user.administrationId
            )
            if (remoteResult.isFailure) {
                return Result.failure(remoteResult.exceptionOrNull() ?: Exception("فشل الحفظ السحابي للمدرسة في Firestore."))
            }
        }

        return try {
            supervisionDao.insertSchool(entity)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun resolveLocalAuthenticatedCallerOrNull(): User? {
        val session = (authSessionProvider.getSessionSnapshot() as? AuthSessionSnapshot.Authenticated)?.session
            ?: return null
        val sessionEmpId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email) ?: return null
        val user = userRepository.getUser(sessionEmpId) ?: return null
        return if (user.uid == session.uid && user.isActive && user.isApproved) user else null
    }

    override fun getMonthlyPlans(administrationId: String): Flow<List<MonthlyPlan>> {
        return supervisionDao.getMonthlyPlans(administrationId).map { list ->
            list.map {
                MonthlyPlan(
                    planId = it.planId,
                    month = it.month,
                    year = it.year,
                    administrationId = it.administrationId,
                    supervisorId = it.supervisorId,
                    status = it.status,
                    version = it.version,
                    adminNotes = it.adminNotes,
                    createdBy = it.createdBy,
                    createdAt = it.createdAt,
                    updatedAt = it.updatedAt
                )
            }
        }
    }
}

internal class MonthlyPlanRepositoryImpl(
    private val monthlyPlanDao: MonthlyPlanDao,
    private val userDao: UserDao,
    private val authSessionProvider: AuthSessionProvider,
    private val monthlyPlanRemoteDataSource: MonthlyPlanRemoteDataSource,
    private val userRemoteDataSource: UserDirectoryRemoteSource? = null
) : MonthlyPlanRepository {

    override fun observeMonthlyPlans(
        administrationId: String?,
        supervisorId: String?
    ): Flow<List<MonthlyPlan>> {
        val cleanAdminId = administrationId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val cleanSupervisorId = supervisorId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

        return combine(monthlyPlanDao.getAllMonthlyPlans(), userDao.getAllUsers()) { entities, users ->
            val caller = PlanRepositoryAuthSupport.resolveVerifiedLocalCaller(authSessionProvider, users)
                ?: return@combine emptyList()

            when (caller.role) {
                UserRole.GENERAL_ADMIN -> Unit
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                        return@combine emptyList()
                    }
                }
                UserRole.SUPERVISOR -> {
                    if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                        return@combine emptyList()
                    }
                    if (cleanSupervisorId != null && cleanSupervisorId != caller.employeeId) {
                        return@combine emptyList()
                    }
                }
            }

            PlanFirestoreSupport.enforceMonthlyPlanScope(entities.map { it.toDomain() }, caller)
                .filter { plan ->
                    (cleanAdminId == null || plan.administrationId == cleanAdminId) &&
                        (cleanSupervisorId == null || plan.supervisorId == cleanSupervisorId)
                }
        }
    }

    override fun observeMonthlyPlanById(planId: String): Flow<MonthlyPlan?> {
        val trimmedPlanId = planId.trim()
        if (!PlanValidator.isValidId(trimmedPlanId)) {
            return flowOf(null)
        }
        return combine(monthlyPlanDao.observeMonthlyPlanById(trimmedPlanId), userDao.getAllUsers()) { entity, users ->
            val caller = PlanRepositoryAuthSupport.resolveVerifiedLocalCaller(authSessionProvider, users)
                ?: return@combine null
            val plan = entity?.toDomain() ?: return@combine null
            PlanFirestoreSupport.enforceMonthlyPlanScope(listOf(plan), caller).firstOrNull()
        }
    }

    override suspend fun refreshMonthlyPlans(
        administrationId: String?,
        supervisorId: String?
    ): Result<Unit> {
        val cleanAdminId = administrationId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val cleanSupervisorId = supervisorId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        when (caller.role) {
            UserRole.GENERAL_ADMIN -> Unit
            UserRole.ADMINISTRATION_MANAGER -> {
                if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                    return Result.failure(
                        PlanRemotePermissionException("مدير الإدارة لا يملك صلاحية تحديث خطط إدارة تعليمية أخرى.")
                    )
                }
            }
            UserRole.SUPERVISOR -> {
                if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                    return Result.failure(
                        PlanRemotePermissionException("الموجه لا يملك صلاحية تحديث خطط إدارة تعليمية أخرى.")
                    )
                }
                if (cleanSupervisorId != null && cleanSupervisorId != caller.employeeId) {
                    return Result.failure(
                        PlanRemotePermissionException("الموجه لا يملك صلاحية تحديث خطط موجه آخر.")
                    )
                }
            }
        }

        val remoteResult = monthlyPlanRemoteDataSource.fetchMonthlyPlans(
            administrationIdFilter = cleanAdminId,
            supervisorIdFilter = cleanSupervisorId,
            preVerifiedCaller = caller
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر تحديث الخطط الشهرية من الخادم.")
            )
        }

        return try {
            val fetched = remoteResult.getOrNull().orEmpty()
            val scopedEntities = PlanFirestoreSupport.enforceMonthlyPlanScope(fetched, caller)
                .map { it.toEntity() }

            when (caller.role) {
                UserRole.GENERAL_ADMIN -> {
                    when {
                        cleanAdminId == null && cleanSupervisorId == null -> {
                            monthlyPlanDao.replaceAllMonthlyPlans(scopedEntities)
                        }
                        cleanAdminId != null && cleanSupervisorId == null -> {
                            monthlyPlanDao.replaceMonthlyPlansForAdministration(cleanAdminId, scopedEntities)
                        }
                        cleanAdminId != null && cleanSupervisorId != null -> {
                            monthlyPlanDao.replaceMonthlyPlansForSupervisor(cleanAdminId, cleanSupervisorId, scopedEntities)
                        }
                        else -> {
                            monthlyPlanDao.replaceMonthlyPlansBySupervisorOnly(cleanSupervisorId!!, scopedEntities)
                        }
                    }
                }
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (cleanSupervisorId == null) {
                        monthlyPlanDao.replaceMonthlyPlansForAdministration(caller.administrationId, scopedEntities)
                    } else {
                        monthlyPlanDao.replaceMonthlyPlansForSupervisor(
                            administrationId = caller.administrationId,
                            supervisorId = cleanSupervisorId,
                            plans = scopedEntities
                        )
                    }
                }
                UserRole.SUPERVISOR -> {
                    monthlyPlanDao.replaceMonthlyPlansForSupervisor(
                        administrationId = caller.administrationId,
                        supervisorId = caller.employeeId,
                        plans = scopedEntities
                    )
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(PlanRemoteServerException("تعذر حفظ الخطط الشهرية محليًا.", e))
        }
    }

    override suspend fun fetchMonthlyPlanDetails(planId: String): Result<MonthlyPlan?> {
        val trimmedPlanId = planId.trim()
        if (!PlanValidator.isValidId(trimmedPlanId)) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "معرّف الخطة الشهرية غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                )
            )
        }

        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        val remoteResult = monthlyPlanRemoteDataSource.fetchMonthlyPlanById(
            planId = trimmedPlanId,
            preVerifiedCaller = caller
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر جلب تفاصيل الخطة الشهرية من الخادم.")
            )
        }

        val fetchedPlan = remoteResult.getOrNull() ?: return Result.success(null)
        val scopedPlan = PlanFirestoreSupport.enforceMonthlyPlanScope(listOf(fetchedPlan), caller).firstOrNull()
            ?: return Result.failure(
                PlanRemotePermissionException("ليس لديك صلاحية عرض هذه الخطة الشهرية.")
            )

        return try {
            monthlyPlanDao.insertMonthlyPlan(scopedPlan.toEntity())
            Result.success(scopedPlan)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(PlanRemoteServerException("تعذر حفظ تفاصيل الخطة الشهرية محليًا.", e))
        }
    }

    override suspend fun createMonthlyPlan(
        plan: MonthlyPlan,
        details: String,
        historyId: String?
    ): Result<MonthlyPlan> {
        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        try {
            PlanFirestoreSupport.requireWriteAuthority(caller, plan.administrationId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }

        val validation = PlanValidator.validatePlanForCreation(plan, caller.employeeId)
        if (validation is PlanValidationResult.Invalid) {
            return Result.failure(PlanRemoteValidationException(validation.message, validation.errors))
        }

        val remoteResult = monthlyPlanRemoteDataSource.createMonthlyPlan(
            plan = plan,
            details = details,
            historyId = historyId,
            preVerifiedCaller = caller
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر إنشاء الخطة الشهرية على الخادم.")
            )
        }

        val createdPlan = remoteResult.getOrNull()
            ?: return Result.failure(PlanRemoteServerException("استجابة غير مكتملة بعد إنشاء الخطة الشهرية."))

        return try {
            monthlyPlanDao.insertMonthlyPlan(createdPlan.toEntity())
            Result.success(createdPlan)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(PlanRemoteServerException("تمت مزامنة الخطة سحابيًا ولكن تعذر حفظها محليًا.", e))
        }
    }

    override suspend fun updateMonthlyPlan(
        plan: MonthlyPlan,
        expectedVersion: Int,
        details: String,
        historyId: String?
    ): Result<MonthlyPlan> {
        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        try {
            PlanFirestoreSupport.requireWriteAuthority(caller, plan.administrationId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }

        if (expectedVersion < 1) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "الإصدار المتوقع غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_VERSION)
                )
            )
        }

        val validation = PlanValidator.validatePlanForUpdate(plan)
        if (validation is PlanValidationResult.Invalid) {
            return Result.failure(PlanRemoteValidationException(validation.message, validation.errors))
        }

        val remoteResult = monthlyPlanRemoteDataSource.updateMonthlyPlan(
            plan = plan,
            expectedVersion = expectedVersion,
            details = details,
            historyId = historyId,
            preVerifiedCaller = caller
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر تحديث الخطة الشهرية على الخادم.")
            )
        }

        val updatedPlan = remoteResult.getOrNull()
            ?: return Result.failure(PlanRemoteServerException("استجابة غير مكتملة بعد تحديث الخطة الشهرية."))

        return try {
            monthlyPlanDao.insertMonthlyPlan(updatedPlan.toEntity())
            Result.success(updatedPlan)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(PlanRemoteServerException("تم تحديث الخطة سحابيًا ولكن تعذر حفظها محليًا.", e))
        }
    }

    override suspend fun changeMonthlyPlanStatus(
        planId: String,
        expectedAdministrationId: String,
        targetStatus: String,
        expectedVersion: Int,
        adminNotes: String?,
        details: String,
        historyId: String?
    ): Result<MonthlyPlan> {
        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        try {
            PlanFirestoreSupport.requireWriteAuthority(caller, expectedAdministrationId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }

        if (!PlanValidator.isValidId(planId)) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "معرّف الخطة الشهرية غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                )
            )
        }
        if (expectedVersion < 1) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "الإصدار المتوقع غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_VERSION)
                )
            )
        }
        if (targetStatus !in MonthlyPlanStatus.ALL) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "حالة الخطة الشهرية غير صالحة.",
                    validationErrors = listOf(PlanValidationError.INVALID_PLAN_STATUS)
                )
            )
        }
        if (adminNotes != null && adminNotes.length > 500) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "ملاحظات الإدارة يجب ألا تتجاوز 500 حرف.",
                    validationErrors = listOf(PlanValidationError.INVALID_ADMIN_NOTES)
                )
            )
        }

        val remoteResult = monthlyPlanRemoteDataSource.changeMonthlyPlanStatus(
            planId = planId,
            expectedAdministrationId = expectedAdministrationId,
            targetStatus = targetStatus,
            expectedVersion = expectedVersion,
            adminNotes = adminNotes,
            details = details,
            historyId = historyId,
            preVerifiedCaller = caller
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر تغيير حالة الخطة الشهرية على الخادم.")
            )
        }

        val updatedPlan = remoteResult.getOrNull()
            ?: return Result.failure(PlanRemoteServerException("استجابة غير مكتملة بعد تغيير حالة الخطة الشهرية."))

        return try {
            monthlyPlanDao.insertMonthlyPlan(updatedPlan.toEntity())
            Result.success(updatedPlan)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(PlanRemoteServerException("تم تغيير حالة الخطة سحابيًا ولكن تعذر حفظها محليًا.", e))
        }
    }
}

internal class PlanAssignmentRepositoryImpl(
    private val planAssignmentDao: PlanAssignmentDao,
    private val userDao: UserDao,
    private val authSessionProvider: AuthSessionProvider,
    private val planAssignmentRemoteDataSource: PlanAssignmentRemoteDataSource,
    private val userRemoteDataSource: UserDirectoryRemoteSource? = null
) : PlanAssignmentRepository {

    override fun observeAssignments(
        planId: String?,
        administrationId: String?,
        supervisorId: String?
    ): Flow<List<PlanAssignment>> {
        val cleanPlanId = planId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAdminId = administrationId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val cleanSupervisorId = supervisorId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

        return combine(planAssignmentDao.getAllAssignments(), userDao.getAllUsers()) { entities, users ->
            val caller = PlanRepositoryAuthSupport.resolveVerifiedLocalCaller(authSessionProvider, users)
                ?: return@combine emptyList()

            when (caller.role) {
                UserRole.GENERAL_ADMIN -> Unit
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                        return@combine emptyList()
                    }
                }
                UserRole.SUPERVISOR -> {
                    if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                        return@combine emptyList()
                    }
                    if (cleanSupervisorId != null && cleanSupervisorId != caller.employeeId) {
                        return@combine emptyList()
                    }
                }
            }

            PlanFirestoreSupport.enforcePlanAssignmentScope(entities.map { it.toDomain() }, caller)
                .filter { assignment ->
                    (cleanPlanId == null || assignment.planId == cleanPlanId) &&
                        (cleanAdminId == null || assignment.administrationId == cleanAdminId) &&
                        (cleanSupervisorId == null || assignment.supervisorId == cleanSupervisorId)
                }
        }
    }

    override suspend fun refreshAssignments(
        planId: String?,
        administrationId: String?,
        supervisorId: String?
    ): Result<Unit> {
        val cleanPlanId = planId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAdminId = administrationId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val cleanSupervisorId = supervisorId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        when (caller.role) {
            UserRole.GENERAL_ADMIN -> Unit
            UserRole.ADMINISTRATION_MANAGER -> {
                if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                    return Result.failure(
                        PlanRemotePermissionException("مدير الإدارة لا يملك صلاحية تحديث تكليفات إدارة تعليمية أخرى.")
                    )
                }
            }
            UserRole.SUPERVISOR -> {
                if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                    return Result.failure(
                        PlanRemotePermissionException("الموجه لا يملك صلاحية تحديث تكليفات إدارة تعليمية أخرى.")
                    )
                }
                if (cleanSupervisorId != null && cleanSupervisorId != caller.employeeId) {
                    return Result.failure(
                        PlanRemotePermissionException("الموجه لا يملك صلاحية تحديث تكليفات موجه آخر.")
                    )
                }
            }
        }

        val remoteResult = planAssignmentRemoteDataSource.fetchAssignments(
            planIdFilter = cleanPlanId,
            administrationIdFilter = cleanAdminId,
            supervisorIdFilter = cleanSupervisorId,
            preVerifiedCaller = caller
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر تحديث تكليفات الخطط من الخادم.")
            )
        }

        return try {
            val fetched = remoteResult.getOrNull().orEmpty()
            val scopedEntities = PlanFirestoreSupport.enforcePlanAssignmentScope(fetched, caller)
                .map { it.toEntity() }

            when (caller.role) {
                UserRole.GENERAL_ADMIN -> {
                    when {
                        cleanPlanId == null && cleanAdminId == null && cleanSupervisorId == null -> {
                            planAssignmentDao.replaceAllAssignments(scopedEntities)
                        }
                        cleanPlanId != null && cleanAdminId == null && cleanSupervisorId == null -> {
                            planAssignmentDao.replaceAssignmentsForPlan(cleanPlanId, scopedEntities)
                        }
                        cleanPlanId == null && cleanAdminId != null && cleanSupervisorId == null -> {
                            planAssignmentDao.replaceAssignmentsForAdministration(cleanAdminId, scopedEntities)
                        }
                        cleanPlanId == null && cleanAdminId == null && cleanSupervisorId != null -> {
                            planAssignmentDao.replaceAssignmentsBySupervisorOnly(cleanSupervisorId, scopedEntities)
                        }
                        cleanPlanId != null && cleanAdminId != null && cleanSupervisorId == null -> {
                            planAssignmentDao.replaceAssignmentsForPlanInAdministration(
                                planId = cleanPlanId,
                                administrationId = cleanAdminId,
                                assignments = scopedEntities
                            )
                        }
                        cleanPlanId != null && cleanAdminId == null && cleanSupervisorId != null -> {
                            planAssignmentDao.replaceAssignmentsForPlanAndSupervisor(
                                planId = cleanPlanId,
                                supervisorId = cleanSupervisorId,
                                assignments = scopedEntities
                            )
                        }
                        cleanPlanId == null && cleanAdminId != null && cleanSupervisorId != null -> {
                            planAssignmentDao.replaceAssignmentsForSupervisor(
                                administrationId = cleanAdminId,
                                supervisorId = cleanSupervisorId,
                                assignments = scopedEntities
                            )
                        }
                        else -> {
                            planAssignmentDao.replaceAssignmentsForPlanInAdministrationForSupervisor(
                                planId = cleanPlanId!!,
                                administrationId = cleanAdminId!!,
                                supervisorId = cleanSupervisorId!!,
                                assignments = scopedEntities
                            )
                        }
                    }
                }
                UserRole.ADMINISTRATION_MANAGER -> {
                    when {
                        cleanPlanId == null && cleanSupervisorId == null -> {
                            planAssignmentDao.replaceAssignmentsForAdministration(
                                administrationId = caller.administrationId,
                                assignments = scopedEntities
                            )
                        }
                        cleanPlanId != null && cleanSupervisorId == null -> {
                            planAssignmentDao.replaceAssignmentsForPlanInAdministration(
                                planId = cleanPlanId,
                                administrationId = caller.administrationId,
                                assignments = scopedEntities
                            )
                        }
                        cleanPlanId == null && cleanSupervisorId != null -> {
                            planAssignmentDao.replaceAssignmentsForSupervisor(
                                administrationId = caller.administrationId,
                                supervisorId = cleanSupervisorId,
                                assignments = scopedEntities
                            )
                        }
                        else -> {
                            planAssignmentDao.replaceAssignmentsForPlanInAdministrationForSupervisor(
                                planId = cleanPlanId!!,
                                administrationId = caller.administrationId,
                                supervisorId = cleanSupervisorId!!,
                                assignments = scopedEntities
                            )
                        }
                    }
                }
                UserRole.SUPERVISOR -> {
                    if (cleanPlanId == null) {
                        planAssignmentDao.replaceAssignmentsForSupervisor(
                            administrationId = caller.administrationId,
                            supervisorId = caller.employeeId,
                            assignments = scopedEntities
                        )
                    } else {
                        planAssignmentDao.replaceAssignmentsForPlanInAdministrationForSupervisor(
                            planId = cleanPlanId,
                            administrationId = caller.administrationId,
                            supervisorId = caller.employeeId,
                            assignments = scopedEntities
                        )
                    }
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(PlanRemoteServerException("تعذر حفظ تكليفات الخطط محليًا.", e))
        }
    }

    override suspend fun fetchAssignmentsForPlan(planId: String): Result<List<PlanAssignment>> {
        val trimmedPlanId = planId.trim()
        if (!PlanValidator.isValidId(trimmedPlanId)) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "معرّف الخطة الشهرية غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                )
            )
        }

        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        val remoteResult = planAssignmentRemoteDataSource.fetchAssignments(
            planIdFilter = trimmedPlanId,
            preVerifiedCaller = caller
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر جلب تكليفات الخطة من الخادم.")
            )
        }

        return try {
            val scoped = PlanFirestoreSupport.enforcePlanAssignmentScope(remoteResult.getOrNull().orEmpty(), caller)
            val entities = scoped.map { it.toEntity() }
            when (caller.role) {
                UserRole.GENERAL_ADMIN -> {
                    planAssignmentDao.replaceAssignmentsForPlan(trimmedPlanId, entities)
                }
                UserRole.ADMINISTRATION_MANAGER -> {
                    planAssignmentDao.replaceAssignmentsForPlanInAdministration(
                        planId = trimmedPlanId,
                        administrationId = caller.administrationId,
                        assignments = entities
                    )
                }
                UserRole.SUPERVISOR -> {
                    planAssignmentDao.replaceAssignmentsForPlanInAdministrationForSupervisor(
                        planId = trimmedPlanId,
                        administrationId = caller.administrationId,
                        supervisorId = caller.employeeId,
                        assignments = entities
                    )
                }
            }
            Result.success(scoped)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(PlanRemoteServerException("تعذر حفظ تكليفات الخطة محليًا.", e))
        }
    }

    override suspend fun createAssignment(
        assignment: PlanAssignment,
        details: String,
        historyId: String?
    ): Result<PlanAssignment> {
        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        val validation = PlanValidator.validateAssignmentForCreation(assignment)
        if (validation is PlanValidationResult.Invalid) {
            return Result.failure(PlanRemoteValidationException(validation.message, validation.errors))
        }

        try {
            PlanFirestoreSupport.requireWriteAuthority(caller, assignment.administrationId!!)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }

        val remoteResult = planAssignmentRemoteDataSource.createAssignment(
            assignment = assignment,
            details = details,
            historyId = historyId,
            preVerifiedCaller = caller
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر إنشاء التكليف على الخادم.")
            )
        }

        val created = remoteResult.getOrNull()
            ?: return Result.failure(PlanRemoteServerException("استجابة غير مكتملة بعد إنشاء التكليف."))

        return try {
            planAssignmentDao.insertAssignment(created.toEntity())
            Result.success(created)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(PlanRemoteServerException("تم إنشاء التكليف سحابيًا ولكن تعذر حفظه محليًا.", e))
        }
    }

    override suspend fun updateAssignment(
        assignment: PlanAssignment,
        expectedVersion: Int,
        details: String,
        historyId: String?
    ): Result<PlanAssignment> {
        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        val existingLocal = planAssignmentDao.getAssignmentById(assignment.assignmentId)
        val validation = PlanValidator.validateAssignmentForUpdate(
            assignment = assignment,
            currentServerStatus = existingLocal?.status
        )
        if (validation is PlanValidationResult.Invalid) {
            return Result.failure(PlanRemoteValidationException(validation.message, validation.errors))
        }
        if (expectedVersion < 1) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "الإصدار المتوقع غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_VERSION)
                )
            )
        }

        try {
            PlanFirestoreSupport.requireWriteAuthority(caller, assignment.administrationId!!)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }

        val remoteResult = planAssignmentRemoteDataSource.updateAssignment(
            assignment = assignment,
            expectedVersion = expectedVersion,
            details = details,
            historyId = historyId,
            preVerifiedCaller = caller
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر تحديث التكليف على الخادم.")
            )
        }

        val updated = remoteResult.getOrNull()
            ?: return Result.failure(PlanRemoteServerException("استجابة غير مكتملة بعد تحديث التكليف."))

        return try {
            planAssignmentDao.insertAssignment(updated.toEntity())
            Result.success(updated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(PlanRemoteServerException("تم تحديث التكليف سحابيًا ولكن تعذر حفظه محليًا.", e))
        }
    }
}

internal class PlanHistoryRepositoryImpl(
    private val planHistoryDao: PlanHistoryDao,
    private val userDao: UserDao,
    private val authSessionProvider: AuthSessionProvider,
    private val planHistoryRemoteDataSource: PlanHistoryRemoteDataSource,
    private val userRemoteDataSource: UserDirectoryRemoteSource? = null
) : PlanHistoryRepository {

    override fun observePlanHistory(
        planId: String?,
        administrationId: String?
    ): Flow<List<PlanHistory>> {
        val cleanPlanId = planId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAdminId = administrationId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }

        return combine(planHistoryDao.getAllPlanHistory(), userDao.getAllUsers()) { entities, users ->
            val caller = PlanRepositoryAuthSupport.resolveVerifiedLocalCaller(authSessionProvider, users)
                ?: return@combine emptyList()

            when (caller.role) {
                UserRole.GENERAL_ADMIN -> Unit
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                        return@combine emptyList()
                    }
                }
                UserRole.SUPERVISOR -> return@combine emptyList()
            }

            PlanFirestoreSupport.enforcePlanHistoryScope(entities.map { it.toDomain() }, caller)
                .filter { entry ->
                    (cleanPlanId == null || entry.planId == cleanPlanId) &&
                        (cleanAdminId == null || entry.administrationId == cleanAdminId)
                }
        }
    }

    override suspend fun refreshPlanHistory(
        planId: String?,
        administrationId: String?
    ): Result<Unit> {
        val cleanPlanId = planId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAdminId = administrationId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }

        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        when (caller.role) {
            UserRole.GENERAL_ADMIN -> Unit
            UserRole.ADMINISTRATION_MANAGER -> {
                if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                    return Result.failure(
                        PlanRemotePermissionException("مدير الإدارة لا يملك صلاحية قراءة سجل تغييرات إدارة أخرى.")
                    )
                }
            }
            UserRole.SUPERVISOR -> {
                return Result.failure(
                    PlanRemotePermissionException("الموجه لا يملك صلاحية الاطلاع على سجل تغييرات الخطط الشهرية.")
                )
            }
        }

        val remoteResult = planHistoryRemoteDataSource.fetchPlanHistory(
            planIdFilter = cleanPlanId,
            administrationIdFilter = cleanAdminId,
            preVerifiedCaller = caller
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر تحديث سجل تغييرات الخطط من الخادم.")
            )
        }

        return try {
            val scopedEntities = PlanFirestoreSupport.enforcePlanHistoryScope(remoteResult.getOrNull().orEmpty(), caller)
                .map { it.toEntity() }

            when (caller.role) {
                UserRole.GENERAL_ADMIN -> {
                    when {
                        cleanPlanId == null && cleanAdminId == null -> {
                            planHistoryDao.replaceAllHistory(scopedEntities)
                        }
                        cleanPlanId != null && cleanAdminId == null -> {
                            planHistoryDao.replaceHistoryForPlan(cleanPlanId, scopedEntities)
                        }
                        cleanPlanId == null && cleanAdminId != null -> {
                            planHistoryDao.replaceHistoryForAdministration(cleanAdminId, scopedEntities)
                        }
                        else -> {
                            planHistoryDao.replaceHistoryForPlanInAdministration(
                                planId = cleanPlanId!!,
                                administrationId = cleanAdminId!!,
                                entries = scopedEntities
                            )
                        }
                    }
                }
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (cleanPlanId == null) {
                        planHistoryDao.replaceHistoryForAdministration(caller.administrationId, scopedEntities)
                    } else {
                        planHistoryDao.replaceHistoryForPlanInAdministration(
                            planId = cleanPlanId,
                            administrationId = caller.administrationId,
                            entries = scopedEntities
                        )
                    }
                }
                UserRole.SUPERVISOR -> {
                    return Result.failure(
                        PlanRemotePermissionException("الموجه لا يملك صلاحية الاطلاع على سجل تغييرات الخطط الشهرية.")
                    )
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(PlanRemoteServerException("تعذر حفظ سجل تغييرات الخطط محليًا.", e))
        }
    }
}
