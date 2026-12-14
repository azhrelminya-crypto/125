package com.example.data.repository

import android.database.sqlite.SQLiteConstraintException
import com.example.data.local.AdministrationEntity
import com.example.data.local.SchoolEntity
import com.example.data.local.SupervisionDao
import com.example.data.local.UserDao
import com.example.data.local.UserEntity
import com.example.data.local.VisitEntity
import com.example.data.remote.AdministrationRemoteDataSource
import com.example.data.remote.SchoolRemoteDataSource
import com.example.domain.model.Administration
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.School
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.SaveVisitFailureReason
import com.example.domain.repository.SaveVisitResult
import com.example.domain.repository.SupervisionRepository
import com.example.domain.repository.UserRepository
import com.example.security.EmployeeIdAuthMapper
import com.example.security.SchoolValidationResult
import com.example.security.SchoolValidator
import com.example.security.VisitValidationResult
import com.example.security.VisitValidator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

internal class UserRepositoryImpl(
    private val userDao: UserDao
) : UserRepository {
    override suspend fun getUser(employeeId: String): User? {
        val entity = userDao.getUser(employeeId) ?: return null
        return entityToDomain(entity)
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

    private fun entityToDomain(e: UserEntity): User {
        return User(
            uid = e.uid,
            employeeId = e.employeeId,
            fullName = e.fullName,
            role = UserRole.valueOf(e.role),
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
            list.map { e ->
                Visit(
                    visitId = e.visitId,
                    uid = e.uid,
                    employeeId = e.employeeId,
                    supervisorName = e.supervisorName,
                    administrationId = e.administrationId,
                    schoolId = e.schoolId,
                    schoolName = e.schoolName,
                    planId = e.planId,
                    assignmentId = e.assignmentId,
                    visitDate = e.visitDate,
                    latitude = e.latitude,
                    longitude = e.longitude,
                    gpsAccuracyMeters = e.gpsAccuracyMeters,
                    googleMapsUrl = e.googleMapsUrl,
                    notes = e.notes,
                    status = e.status,
                    isExempted = e.isExempted,
                    createdAt = e.createdAt,
                    syncStatus = e.syncStatus
                )
            }
        }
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

        return try {
            supervisionDao.insertVisit(entity)
            SaveVisitResult.Success
        } catch (_: SQLiteConstraintException) {
            val latestExisting = supervisionDao.getVisitById(visit.visitId)
            if (latestExisting != null) {
                rejectExistingConflict(existing = latestExisting, incoming = entity)
            } else {
                SaveVisitResult.Rejected(
                    reason = SaveVisitFailureReason.DUPLICATE_VISIT_ID,
                    message = "رفض الحفظ لمنع استبدال سجل زيارة موجود بنفس المعرّف."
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
        val result = remote.fetchAdministrations()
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
            val existing = supervisionDao.getAdministrationById(administration.administrationId)
            if (existing != null) {
                return Result.failure(IllegalArgumentException("الإدارة برقم المعرّف '${administration.administrationId}' موجودة مسبقًا."))
            }
        }

        val entity = AdministrationEntity(
            administrationId = administration.administrationId.trim(),
            name = administration.name.trim(),
            managerName = administration.managerName.trim(),
            contactInfo = administration.contactInfo.trim(),
            isActive = administration.isActive
        )

        if (administrationRemoteDataSource != null) {
            val remoteResult = administrationRemoteDataSource.saveAdministration(administration, isNew)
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
        val flow = if (administrationId.isNullOrBlank() || administrationId == "ALL") {
            supervisionDao.getAllSchools()
        } else {
            supervisionDao.getSchools(administrationId)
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
        val result = remote.fetchSchools()
        if (result.isFailure) {
            return Result.failure(result.exceptionOrNull() ?: Exception("Unknown error"))
        }
        return try {
            val list = result.getOrNull() ?: emptyList()
            for (school in list) {
                if (administrationId.isNullOrBlank() || administrationId == "ALL" || school.administrationId == administrationId) {
                    supervisionDao.insertSchool(
                        SchoolEntity(
                            schoolId = school.schoolId,
                            name = school.name,
                            type = school.type,
                            administrationId = school.administrationId,
                            address = school.address,
                            latitude = school.latitude,
                            longitude = school.longitude,
                            isActive = school.isActive
                        )
                    )
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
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

        when (user.role) {
            UserRole.GENERAL_ADMIN -> {
                val admin = supervisionDao.getAdministrationById(school.administrationId)
                if (admin == null) {
                    return Result.failure(IllegalArgumentException("الإدارة التعليمية المحددة '${school.administrationId}' غير موجودة."))
                }
            }
            UserRole.ADMINISTRATION_MANAGER -> {
                if (school.administrationId != user.administrationId) {
                    return Result.failure(SecurityException("مدير الإدارة يمكنه فقط إدارة المدارس التابعة لإدارته (${user.administrationId})."))
                }
            }
            UserRole.SUPERVISOR -> {
                return Result.failure(SecurityException("الموجهون لا يملكون صلاحية إضافة أو تعديل المدارس."))
            }
        }

        val validation = SchoolValidator.validate(
            schoolId = school.schoolId,
            name = school.name,
            type = school.type,
            administrationId = school.administrationId,
            address = school.address,
            latitude = school.latitude,
            longitude = school.longitude
        )
        if (validation is SchoolValidationResult.Invalid) {
            return Result.failure(IllegalArgumentException(validation.message))
        }

        if (isNew) {
            val existing = supervisionDao.getSchoolById(school.schoolId)
            if (existing != null) {
                return Result.failure(IllegalArgumentException("المدرسة برقم المعرّف '${school.schoolId}' موجودة مسبقًا."))
            }
        }

        val entity = SchoolEntity(
            schoolId = school.schoolId.trim(),
            name = school.name.trim(),
            type = school.type,
            administrationId = school.administrationId.trim(),
            address = school.address.trim(),
            latitude = school.latitude,
            longitude = school.longitude,
            isActive = school.isActive
        )

        if (schoolRemoteDataSource != null) {
            val remoteResult = schoolRemoteDataSource.saveSchool(school, isNew)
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

    override fun getMonthlyPlans(administrationId: String): Flow<List<MonthlyPlan>> {
        return supervisionDao.getMonthlyPlans(administrationId).map { list ->
            list.map { MonthlyPlan(it.planId, it.month, it.year, it.administrationId, it.supervisorId, it.status, it.version, it.adminNotes) }
        }
    }
}
