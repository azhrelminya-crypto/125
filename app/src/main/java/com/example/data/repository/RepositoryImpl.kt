package com.example.data.repository

import android.database.sqlite.SQLiteConstraintException
import com.example.data.local.SupervisionDao
import com.example.data.local.UserDao
import com.example.data.local.UserEntity
import com.example.data.local.VisitEntity
import com.example.domain.model.Administration
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.School
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.SaveVisitFailureReason
import com.example.domain.repository.SaveVisitResult
import com.example.domain.repository.SupervisionRepository
import com.example.domain.repository.UserRepository
import com.example.security.EmployeeIdAuthMapper
import com.example.security.VisitValidationResult
import com.example.security.VisitValidator
import kotlinx.coroutines.flow.Flow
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
    private val authSessionProvider: AuthSessionProvider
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
        val session = authSessionProvider.getCurrentSession()
            ?: return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.UNAUTHENTICATED,
                message = "يجب تسجيل الدخول بحساب Firebase مصادق عليه قبل حفظ زيارة جديدة."
            )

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

    override fun getSchools(administrationId: String): Flow<List<School>> {
        return supervisionDao.getSchools(administrationId).map { list ->
            list.map { School(it.schoolId, it.name, it.type, it.administrationId, it.address, it.latitude, it.longitude, it.isActive) }
        }
    }

    override fun getMonthlyPlans(administrationId: String): Flow<List<MonthlyPlan>> {
        return supervisionDao.getMonthlyPlans(administrationId).map { list ->
            list.map { MonthlyPlan(it.planId, it.month, it.year, it.administrationId, it.supervisorId, it.status, it.version, it.adminNotes) }
        }
    }
}
