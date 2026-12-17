package com.example.data.remote

import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.PlanHistory
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.security.PlanValidationError
import com.example.security.PlanValidationResult
import com.example.security.PlanValidator
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException

class PlanAssignmentRemoteDataSource internal constructor(
    private val gateway: PlanFirestoreGateway,
    private val authSessionProvider: AuthSessionProvider,
    private val connectivityChecker: NetworkConnectivityChecker = NetworkConnectivityChecker.AlwaysAvailable
) {
    constructor(
        firestore: FirebaseFirestore,
        authSessionProvider: AuthSessionProvider,
        connectivityChecker: NetworkConnectivityChecker = NetworkConnectivityChecker.AlwaysAvailable
    ) : this(
        gateway = FirebasePlanFirestoreGateway(firestore),
        authSessionProvider = authSessionProvider,
        connectivityChecker = connectivityChecker
    )

    suspend fun fetchAssignments(
        planIdFilter: String? = null,
        administrationIdFilter: String? = null,
        supervisorIdFilter: String? = null,
        preVerifiedCaller: User? = null
    ): Result<List<PlanAssignment>> {
        val cleanPlanId = planIdFilter?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAdminId = administrationIdFilter?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val cleanSupervisorId = supervisorIdFilter?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        if (!connectivityChecker.isNetworkAvailable()) {
            return Result.failure(
                PlanRemoteNetworkException("تعذر الاتصال بالخادم أثناء معالجة تكليفات الخطة؛ يرجى التحقق من الشبكة والمحاولة مجددًا.")
            )
        }

        return try {
            val caller = preVerifiedCaller ?: PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            val (queryAdminId, querySupervisorId) = when (caller.role) {
                UserRole.GENERAL_ADMIN -> cleanAdminId to cleanSupervisorId
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                        throw PlanRemotePermissionException(
                            "مدير الإدارة لا يملك صلاحية قراءة تكليفات إدارة تعليمية أخرى."
                        )
                    }
                    caller.administrationId to cleanSupervisorId
                }
                UserRole.SUPERVISOR -> {
                    if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                        throw PlanRemotePermissionException(
                            "الموجه لا يملك صلاحية قراءة تكليفات إدارة تعليمية أخرى."
                        )
                    }
                    if (cleanSupervisorId != null && cleanSupervisorId != caller.employeeId) {
                        throw PlanRemotePermissionException(
                            "الموجه لا يملك صلاحية قراءة تكليفات موجه آخر."
                        )
                    }
                    caller.administrationId to caller.employeeId
                }
            }

            val rawDocs = gateway.listPlanAssignmentDocuments(
                planId = cleanPlanId,
                administrationId = queryAdminId,
                supervisorId = querySupervisorId
            )
            val mapped = rawDocs.mapNotNull(PlanFirestoreSupport::mapDocumentToPlanAssignment)
            val scoped = PlanFirestoreSupport.enforcePlanAssignmentScope(mapped, caller)
                .sortedWith(compareBy<PlanAssignment> { it.targetDate }.thenBy { it.assignmentId })
            Result.success(scoped)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, PlanFirestoreSupport.COLLECTION_PLAN_ASSIGNMENTS)
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "تكليفات الخطة"))
        }
    }

    suspend fun createAssignment(
        assignment: PlanAssignment,
        details: String = "إضافة تكليف مدرسة إلى الخطة الشهرية",
        historyId: String? = null,
        preVerifiedCaller: User? = null
    ): Result<PlanAssignment> {
        if (!connectivityChecker.isNetworkAvailable()) {
            return Result.failure(
                PlanRemoteNetworkException("تعذر الاتصال بالخادم أثناء معالجة التكليف؛ يرجى التحقق من الشبكة والمحاولة مجددًا.")
            )
        }
        return try {
            val caller = preVerifiedCaller ?: PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)

            val validation = PlanValidator.validateAssignmentForCreation(assignment)
            if (validation is PlanValidationResult.Invalid) {
                throw PlanRemoteValidationException(validation.message, validation.errors)
            }

            val administrationId = assignment.administrationId!!
            val supervisorId = assignment.supervisorId!!
            PlanFirestoreSupport.requireWriteAuthority(caller, administrationId)

            val effectiveHistoryId = (historyId?.trim()?.takeIf { it.isNotEmpty() })
                ?: PlanFirestoreSupport.generateHistoryId()
            val historyRecord = PlanHistory(
                historyId = effectiveHistoryId,
                planId = assignment.planId,
                administrationId = administrationId,
                action = "ASSIGNMENT_CREATED",
                performedBy = caller.employeeId,
                details = details,
                createdAt = assignment.updatedAt ?: 1L
            )
            val historyValidation = PlanValidator.validatePlanHistoryForCreation(historyRecord, caller.employeeId)
            if (historyValidation is PlanValidationResult.Invalid) {
                throw PlanRemoteValidationException(historyValidation.message, historyValidation.errors)
            }

            // منع تكرار التكليف لنفس الخطة ونفس المدرسة في التاريخ المستهدف نفسه
            val existingForPlan = gateway.listPlanAssignmentDocuments(
                planId = assignment.planId,
                administrationId = administrationId,
                supervisorId = null
            ).mapNotNull(PlanFirestoreSupport::mapDocumentToPlanAssignment)
            if (existingForPlan.any {
                    it.schoolId == assignment.schoolId && it.targetDate == assignment.targetDate
                }
            ) {
                throw PlanRemoteConflictException(
                    "يوجد تكليف مسجل بالفعل لهذه المدرسة في نفس التاريخ داخل هذه الخطة."
                )
            }

            val assignmentPayload = PlanFirestoreSupport.buildPlanAssignmentCreatePayload(assignment)
            val historyPayload = PlanFirestoreSupport.buildPlanHistoryCreatePayload(
                historyId = effectiveHistoryId,
                planId = assignment.planId,
                administrationId = administrationId,
                action = historyRecord.action,
                performedBy = caller.employeeId,
                details = details
            )

            gateway.runTransaction { tx ->
                if (tx.getPlanAssignment(assignment.assignmentId) != null) {
                    throw PlanRemoteConflictException("التكليف بالمعرّف '${assignment.assignmentId}' موجود مسبقًا.")
                }
                if (tx.getPlanHistory(effectiveHistoryId) != null) {
                    throw PlanRemoteConflictException("سجل التغييرات بالمعرّف '$effectiveHistoryId' موجود مسبقًا.")
                }

                validateAssignmentRelationsInTransaction(
                    tx = tx,
                    planId = assignment.planId,
                    administrationId = administrationId,
                    supervisorId = supervisorId,
                    schoolId = assignment.schoolId
                )

                tx.setPlanAssignment(assignment.assignmentId, assignmentPayload)
                tx.setPlanHistory(effectiveHistoryId, historyPayload)
            }

            Result.success(assignment.copy(version = 1))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, "${PlanFirestoreSupport.COLLECTION_PLAN_ASSIGNMENTS}/${assignment.assignmentId}")
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "التكليف"))
        }
    }

    suspend fun updateAssignment(
        assignment: PlanAssignment,
        expectedVersion: Int,
        details: String = "تحديث بيانات التكليف",
        historyId: String? = null,
        preVerifiedCaller: User? = null
    ): Result<PlanAssignment> {
        if (!connectivityChecker.isNetworkAvailable()) {
            return Result.failure(
                PlanRemoteNetworkException("تعذر الاتصال بالخادم أثناء معالجة التكليف؛ يرجى التحقق من الشبكة والمحاولة مجددًا.")
            )
        }
        return try {
            val caller = preVerifiedCaller ?: PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)

            val baseValidation = PlanValidator.validateAssignmentForUpdate(assignment)
            if (baseValidation is PlanValidationResult.Invalid) {
                throw PlanRemoteValidationException(baseValidation.message, baseValidation.errors)
            }
            if (expectedVersion < 1) {
                throw PlanRemoteValidationException(
                    message = "الإصدار المتوقع غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_VERSION)
                )
            }

            val administrationId = assignment.administrationId!!
            val supervisorId = assignment.supervisorId!!
            PlanFirestoreSupport.requireWriteAuthority(caller, administrationId)

            val effectiveHistoryId = (historyId?.trim()?.takeIf { it.isNotEmpty() })
                ?: PlanFirestoreSupport.generateHistoryId()

            // منع تكرار التكليف مع تكليف آخر في الخطة نفسها لنفس المدرسة ونفس التاريخ
            val existingForPlan = gateway.listPlanAssignmentDocuments(
                planId = assignment.planId,
                administrationId = administrationId,
                supervisorId = null
            ).mapNotNull(PlanFirestoreSupport::mapDocumentToPlanAssignment)
            if (existingForPlan.any {
                    it.assignmentId != assignment.assignmentId &&
                        it.schoolId == assignment.schoolId &&
                        it.targetDate == assignment.targetDate
                }
            ) {
                throw PlanRemoteConflictException(
                    "يوجد تكليف آخر مسجل لهذه المدرسة في نفس التاريخ داخل هذه الخطة."
                )
            }

            val updatedAssignment = gateway.runTransaction { tx ->
                val existingRaw = tx.getPlanAssignment(assignment.assignmentId)
                    ?: throw PlanRemoteConflictException("التكليف المطلوب تحديثه غير موجود على الخادم.")
                val existing = PlanFirestoreSupport.mapDocumentToPlanAssignment(existingRaw)
                    ?: throw PlanRemoteValidationException(
                        message = "بيانات التكليف الحالية على الخادم غير مكتملة.",
                        validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                    )

                if (existing.administrationId != administrationId) {
                    throw PlanRemotePermissionException("لا يمكن نقل التكليف إلى إدارة تعليمية أخرى.")
                }
                if (existing.planId != assignment.planId) {
                    throw PlanRemoteValidationException(
                        message = "لا يمكن تغيير الخطة المرتبطة بتكليف قائم.",
                        validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                    )
                }

                val statusCheck = PlanValidator.validateAssignmentForUpdate(
                    assignment = assignment,
                    currentServerStatus = existing.status
                )
                if (statusCheck is PlanValidationResult.Invalid) {
                    throw PlanRemoteValidationException(statusCheck.message, statusCheck.errors)
                }

                val currentServerVersion = existing.version
                    ?: throw PlanRemoteValidationException(
                        message = "رقم إصدار التكليف الحالي مفقود على الخادم.",
                        validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                    )
                if (currentServerVersion != expectedVersion) {
                    throw PlanRemoteConflictException(
                        "تم تعديل التكليف من جلسة أخرى؛ الإصدار الحالي ($currentServerVersion) لا يطابق المتوقع ($expectedVersion)."
                    )
                }

                if (tx.getPlanHistory(effectiveHistoryId) != null) {
                    throw PlanRemoteConflictException("سجل التغييرات بالمعرّف '$effectiveHistoryId' موجود مسبقًا.")
                }

                validateAssignmentRelationsInTransaction(
                    tx = tx,
                    planId = existing.planId,
                    administrationId = administrationId,
                    supervisorId = supervisorId,
                    schoolId = assignment.schoolId
                )

                val historyRecord = PlanHistory(
                    historyId = effectiveHistoryId,
                    planId = existing.planId,
                    administrationId = administrationId,
                    action = "ASSIGNMENT_UPDATED",
                    performedBy = caller.employeeId,
                    details = details,
                    createdAt = assignment.updatedAt ?: 1L
                )
                val historyValidation = PlanValidator.validatePlanHistoryForCreation(historyRecord, caller.employeeId)
                if (historyValidation is PlanValidationResult.Invalid) {
                    throw PlanRemoteValidationException(historyValidation.message, historyValidation.errors)
                }

                val nextVersion = currentServerVersion + 1
                val updatePayload = PlanFirestoreSupport.buildPlanAssignmentUpdatePayload(
                    assignment = assignment,
                    nextVersion = nextVersion
                )
                val historyPayload = PlanFirestoreSupport.buildPlanHistoryCreatePayload(
                    historyId = effectiveHistoryId,
                    planId = existing.planId,
                    administrationId = existing.administrationId,
                    action = historyRecord.action,
                    performedBy = caller.employeeId,
                    details = details
                )

                tx.updatePlanAssignment(existing.assignmentId, updatePayload)
                tx.setPlanHistory(effectiveHistoryId, historyPayload)
                assignment.copy(version = nextVersion)
            }

            Result.success(updatedAssignment)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "${PlanFirestoreSupport.COLLECTION_PLAN_ASSIGNMENTS}/${assignment.assignmentId}")
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "التكليف"))
        }
    }

    private fun validateAssignmentRelationsInTransaction(
        tx: PlanTransactionScope,
        planId: String,
        administrationId: String,
        supervisorId: String,
        schoolId: String
    ) {
        PlanFirestoreSupport.validateActiveAdministrationInTransaction(tx, administrationId)

        val rawPlan = tx.getMonthlyPlan(planId)
            ?: throw PlanRemoteValidationException(
                message = "الخطة الشهرية المرتبطة بالتكليف غير موجودة على الخادم.",
                validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
            )
        val plan = PlanFirestoreSupport.mapDocumentToMonthlyPlan(rawPlan)
            ?: throw PlanRemoteValidationException(
                message = "بيانات الخطة الشهرية المرتبطة غير صالحة أو غير مكتملة.",
                validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
            )

        if (plan.administrationId != administrationId) {
            throw PlanRemoteValidationException(
                message = "التكليف يتبع إدارة تعليمية مختلفة عن الخطة الشهرية.",
                validationErrors = listOf(PlanValidationError.INVALID_ADMINISTRATION_ID)
            )
        }
        if (plan.supervisorId != supervisorId) {
            throw PlanRemoteValidationException(
                message = "الموجه المحدد للتكليف لا يطابق موجه الخطة الشهرية.",
                validationErrors = listOf(PlanValidationError.INVALID_SUPERVISOR_ID)
            )
        }
        if (plan.status == MonthlyPlanStatus.CANCELLED || plan.status == MonthlyPlanStatus.COMPLETED) {
            throw PlanRemoteValidationException(
                message = "لا يمكن إضافة أو تعديل تكليفات على خطة منتهية أو ملغاة.",
                validationErrors = listOf(PlanValidationError.INVALID_PLAN_STATUS)
            )
        }

        PlanFirestoreSupport.validateSupervisorInTransaction(tx, supervisorId, administrationId)
        PlanFirestoreSupport.validateSchoolInTransaction(tx, schoolId, administrationId)
    }
}
