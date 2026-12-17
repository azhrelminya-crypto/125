package com.example.data.remote

import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.PlanHistory
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.security.PlanValidationError
import com.example.security.PlanValidationResult
import com.example.security.PlanValidator
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException

class MonthlyPlanRemoteDataSource internal constructor(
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

    suspend fun fetchMonthlyPlans(
        administrationIdFilter: String? = null,
        supervisorIdFilter: String? = null,
        preVerifiedCaller: User? = null
    ): Result<List<MonthlyPlan>> {
        val cleanAdminFilter = administrationIdFilter?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val cleanSupervisorFilter = supervisorIdFilter?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        if (!connectivityChecker.isNetworkAvailable()) {
            return Result.failure(
                PlanRemoteNetworkException("تعذر الاتصال بالخادم أثناء معالجة الخطط الشهرية؛ يرجى التحقق من الشبكة والمحاولة مجددًا.")
            )
        }

        return try {
            val caller = preVerifiedCaller ?: PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            val (queryAdminId, querySupervisorId) = when (caller.role) {
                UserRole.GENERAL_ADMIN -> cleanAdminFilter to cleanSupervisorFilter
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (cleanAdminFilter != null && cleanAdminFilter != caller.administrationId) {
                        throw PlanRemotePermissionException(
                            "مدير الإدارة لا يملك صلاحية قراءة خطط إدارة تعليمية أخرى."
                        )
                    }
                    caller.administrationId to cleanSupervisorFilter
                }
                UserRole.SUPERVISOR -> {
                    if (cleanAdminFilter != null && cleanAdminFilter != caller.administrationId) {
                        throw PlanRemotePermissionException(
                            "الموجه لا يملك صلاحية قراءة خطط إدارة تعليمية أخرى."
                        )
                    }
                    if (cleanSupervisorFilter != null && cleanSupervisorFilter != caller.employeeId) {
                        throw PlanRemotePermissionException(
                            "الموجه لا يملك صلاحية قراءة خطط موجه آخر."
                        )
                    }
                    caller.administrationId to caller.employeeId
                }
            }

            val rawDocs = gateway.listMonthlyPlanDocuments(
                administrationId = queryAdminId,
                supervisorId = querySupervisorId
            )
            val mapped = rawDocs.mapNotNull(PlanFirestoreSupport::mapDocumentToMonthlyPlan)
            val scoped = PlanFirestoreSupport.enforceMonthlyPlanScope(mapped, caller)
                .sortedWith(compareByDescending<MonthlyPlan> { it.year }.thenByDescending { it.month }.thenBy { it.planId })
            Result.success(scoped)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS)
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "الخطط الشهرية"))
        }
    }

    suspend fun fetchMonthlyPlanById(
        planId: String,
        preVerifiedCaller: User? = null
    ): Result<MonthlyPlan?> {
        val trimmedPlanId = planId.trim()
        if (!PlanValidator.isValidId(trimmedPlanId)) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "معرّف الخطة الشهرية غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                )
            )
        }

        if (!connectivityChecker.isNetworkAvailable()) {
            return Result.failure(
                PlanRemoteNetworkException("تعذر الاتصال بالخادم أثناء معالجة الخطة الشهرية؛ يرجى التحقق من الشبكة والمحاولة مجددًا.")
            )
        }

        return try {
            val caller = preVerifiedCaller ?: PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            if (caller.role == UserRole.SUPERVISOR) {
                val scopedList = gateway.listMonthlyPlanDocuments(
                    administrationId = caller.administrationId,
                    supervisorId = caller.employeeId
                ).mapNotNull(PlanFirestoreSupport::mapDocumentToMonthlyPlan)
                return Result.success(scopedList.firstOrNull { it.planId == trimmedPlanId })
            }

            val rawDoc = gateway.getMonthlyPlanDocument(trimmedPlanId)
                ?: return Result.success(null)
            val plan = PlanFirestoreSupport.mapDocumentToMonthlyPlan(rawDoc)
                ?: return Result.failure(
                    PlanRemoteValidationException(
                        message = "مستند الخطة الشهرية على الخادم غير مكتمل أو غير صالح.",
                        validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                    )
                )

            if (caller.role == UserRole.ADMINISTRATION_MANAGER && plan.administrationId != caller.administrationId) {
                throw PlanRemotePermissionException("مدير الإدارة لا يملك صلاحية عرض خطة إدارة أخرى.")
            }

            Result.success(plan)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/$trimmedPlanId")
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "الخطة الشهرية"))
        }
    }

    suspend fun createMonthlyPlan(
        plan: MonthlyPlan,
        details: String = "إنشاء خطة شهرية جديدة",
        historyId: String? = null,
        preVerifiedCaller: User? = null
    ): Result<MonthlyPlan> {
        if (!connectivityChecker.isNetworkAvailable()) {
            return Result.failure(
                PlanRemoteNetworkException("تعذر الاتصال بالخادم أثناء معالجة الخطة الشهرية؛ يرجى التحقق من الشبكة والمحاولة مجددًا.")
            )
        }
        return try {
            val caller = preVerifiedCaller ?: PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            PlanFirestoreSupport.requireWriteAuthority(caller, plan.administrationId)

            val planValidation = PlanValidator.validatePlanForCreation(plan, caller.employeeId)
            if (planValidation is PlanValidationResult.Invalid) {
                throw PlanRemoteValidationException(planValidation.message, planValidation.errors)
            }

            val effectiveHistoryId = (historyId?.trim()?.takeIf { it.isNotEmpty() })
                ?: PlanFirestoreSupport.generateHistoryId()
            val historyRecord = PlanHistory(
                historyId = effectiveHistoryId,
                planId = plan.planId,
                administrationId = plan.administrationId,
                action = "PLAN_CREATED",
                performedBy = caller.employeeId,
                details = details,
                createdAt = plan.createdAt ?: 1L
            )
            val historyValidation = PlanValidator.validatePlanHistoryForCreation(historyRecord, caller.employeeId)
            if (historyValidation is PlanValidationResult.Invalid) {
                throw PlanRemoteValidationException(historyValidation.message, historyValidation.errors)
            }

            // تحقق من عدم تكرار خطة نشطة لنفس الموجه في نفس الشهر والسنة داخل نفس الإدارة
            val existingSameScope = gateway.listMonthlyPlanDocuments(
                administrationId = plan.administrationId,
                supervisorId = plan.supervisorId
            ).mapNotNull(PlanFirestoreSupport::mapDocumentToMonthlyPlan)
            if (existingSameScope.any {
                    it.month == plan.month &&
                        it.year == plan.year &&
                        it.status != MonthlyPlanStatus.CANCELLED
                }
            ) {
                throw PlanRemoteConflictException(
                    "توجد خطة شهرية قائمة بالفعل لهذا الموجه في الشهر والسنة المحددين."
                )
            }

            val planPayload = PlanFirestoreSupport.buildMonthlyPlanCreatePayload(plan, caller.employeeId)
            val historyPayload = PlanFirestoreSupport.buildPlanHistoryCreatePayload(
                historyId = effectiveHistoryId,
                planId = plan.planId,
                administrationId = plan.administrationId,
                action = historyRecord.action,
                performedBy = caller.employeeId,
                details = details
            )

            gateway.runTransaction { tx ->
                if (tx.getMonthlyPlan(plan.planId) != null) {
                    throw PlanRemoteConflictException("الخطة الشهرية بالمعرّف '${plan.planId}' موجودة مسبقًا.")
                }
                if (tx.getPlanHistory(effectiveHistoryId) != null) {
                    throw PlanRemoteConflictException("سجل التغييرات بالمعرّف '$effectiveHistoryId' موجود مسبقًا.")
                }
                PlanFirestoreSupport.validateActiveAdministrationInTransaction(tx, plan.administrationId)
                PlanFirestoreSupport.validateSupervisorInTransaction(tx, plan.supervisorId, plan.administrationId)

                tx.setMonthlyPlan(plan.planId, planPayload)
                tx.setPlanHistory(effectiveHistoryId, historyPayload)
            }

            Result.success(plan.copy(version = 1, createdBy = caller.employeeId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/${plan.planId}")
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "الخطة الشهرية"))
        }
    }

    suspend fun updateMonthlyPlan(
        plan: MonthlyPlan,
        expectedVersion: Int,
        details: String = "تحديث الخطة الشهرية",
        historyId: String? = null,
        preVerifiedCaller: User? = null
    ): Result<MonthlyPlan> {
        if (!connectivityChecker.isNetworkAvailable()) {
            return Result.failure(
                PlanRemoteNetworkException("تعذر الاتصال بالخادم أثناء معالجة الخطة الشهرية؛ يرجى التحقق من الشبكة والمحاولة مجددًا.")
            )
        }
        return try {
            val caller = preVerifiedCaller ?: PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            PlanFirestoreSupport.requireWriteAuthority(caller, plan.administrationId)

            if (expectedVersion < 1) {
                throw PlanRemoteValidationException(
                    message = "الإصدار المتوقع غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_VERSION)
                )
            }

            val baseValidation = PlanValidator.validatePlanForUpdate(plan)
            if (baseValidation is PlanValidationResult.Invalid) {
                throw PlanRemoteValidationException(baseValidation.message, baseValidation.errors)
            }

            val effectiveHistoryId = (historyId?.trim()?.takeIf { it.isNotEmpty() })
                ?: PlanFirestoreSupport.generateHistoryId()

            val updatedPlan = gateway.runTransaction { tx ->
                val existingRaw = tx.getMonthlyPlan(plan.planId)
                    ?: throw PlanRemoteConflictException("الخطة الشهرية المطلوب تحديثها غير موجودة على الخادم.")
                val existing = PlanFirestoreSupport.mapDocumentToMonthlyPlan(existingRaw)
                    ?: throw PlanRemoteValidationException(
                        message = "بيانات الخطة الحالية على الخادم غير مكتملة.",
                        validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                    )

                if (existing.administrationId != plan.administrationId) {
                    throw PlanRemotePermissionException("لا يمكن نقل الخطة الشهرية إلى إدارة تعليمية أخرى.")
                }
                if (existing.createdBy != plan.createdBy) {
                    throw PlanRemoteValidationException(
                        message = "لا يمكن تعديل منشئ الخطة (createdBy).",
                        validationErrors = listOf(PlanValidationError.INVALID_CREATED_BY)
                    )
                }
                if (existing.version != expectedVersion) {
                    throw PlanRemoteConflictException(
                        "تم تعديل الخطة من جلسة أخرى؛ الإصدار الحالي (${existing.version}) لا يطابق المتوقع ($expectedVersion)."
                    )
                }

                val transitionValidation = PlanValidator.validatePlanForUpdate(plan, currentServerStatus = existing.status)
                if (transitionValidation is PlanValidationResult.Invalid) {
                    throw PlanRemoteValidationException(transitionValidation.message, transitionValidation.errors)
                }

                if (tx.getPlanHistory(effectiveHistoryId) != null) {
                    throw PlanRemoteConflictException("سجل التغييرات بالمعرّف '$effectiveHistoryId' موجود مسبقًا.")
                }

                PlanFirestoreSupport.validateActiveAdministrationInTransaction(tx, existing.administrationId)
                PlanFirestoreSupport.validateSupervisorInTransaction(tx, plan.supervisorId, existing.administrationId)

                val action = if (existing.status != plan.status) "PLAN_STATUS_CHANGED" else "PLAN_UPDATED"
                val historyRecord = PlanHistory(
                    historyId = effectiveHistoryId,
                    planId = existing.planId,
                    administrationId = existing.administrationId,
                    action = action,
                    performedBy = caller.employeeId,
                    details = details,
                    createdAt = plan.updatedAt ?: 1L
                )
                val historyValidation = PlanValidator.validatePlanHistoryForCreation(historyRecord, caller.employeeId)
                if (historyValidation is PlanValidationResult.Invalid) {
                    throw PlanRemoteValidationException(historyValidation.message, historyValidation.errors)
                }

                val nextVersion = existing.version + 1
                val updatePayload = PlanFirestoreSupport.buildMonthlyPlanUpdatePayload(
                    plan = plan,
                    nextVersion = nextVersion,
                    existingHasAdminNotes = existingRaw.hasAdminNotesField
                )
                val historyPayload = PlanFirestoreSupport.buildPlanHistoryCreatePayload(
                    historyId = effectiveHistoryId,
                    planId = existing.planId,
                    administrationId = existing.administrationId,
                    action = action,
                    performedBy = caller.employeeId,
                    details = details
                )

                tx.updateMonthlyPlan(existing.planId, updatePayload)
                tx.setPlanHistory(effectiveHistoryId, historyPayload)

                plan.copy(
                    version = nextVersion,
                    createdBy = existing.createdBy,
                    createdAt = existing.createdAt
                )
            }

            Result.success(updatedPlan)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/${plan.planId}")
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "الخطة الشهرية"))
        }
    }

    suspend fun changeMonthlyPlanStatus(
        planId: String,
        expectedAdministrationId: String,
        targetStatus: String,
        expectedVersion: Int,
        adminNotes: String? = null,
        details: String = "تغيير حالة الخطة الشهرية إلى $targetStatus",
        historyId: String? = null,
        preVerifiedCaller: User? = null
    ): Result<MonthlyPlan> {
        if (!connectivityChecker.isNetworkAvailable()) {
            return Result.failure(
                PlanRemoteNetworkException("تعذر الاتصال بالخادم أثناء معالجة الخطة الشهرية؛ يرجى التحقق من الشبكة والمحاولة مجددًا.")
            )
        }
        return try {
            val caller = preVerifiedCaller ?: PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            PlanFirestoreSupport.requireWriteAuthority(caller, expectedAdministrationId)

            if (!PlanValidator.isValidId(planId)) {
                throw PlanRemoteValidationException(
                    message = "معرّف الخطة الشهرية غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                )
            }
            if (expectedVersion < 1) {
                throw PlanRemoteValidationException(
                    message = "الإصدار المتوقع غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_VERSION)
                )
            }

            val effectiveHistoryId = (historyId?.trim()?.takeIf { it.isNotEmpty() })
                ?: PlanFirestoreSupport.generateHistoryId()

            val updatedPlan = gateway.runTransaction { tx ->
                val existingRaw = tx.getMonthlyPlan(planId)
                    ?: throw PlanRemoteConflictException("الخطة الشهرية غير موجودة على الخادم.")
                val existing = PlanFirestoreSupport.mapDocumentToMonthlyPlan(existingRaw)
                    ?: throw PlanRemoteValidationException(
                        message = "بيانات الخطة الحالية على الخادم غير مكتملة.",
                        validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                    )

                if (existing.administrationId != expectedAdministrationId) {
                    throw PlanRemotePermissionException("لا يمكن تغيير حالة خطة تتبع إدارة أخرى.")
                }
                if (existing.version != expectedVersion) {
                    throw PlanRemoteConflictException(
                        "تعذر تغيير الحالة لوجود إصدار أحدث على الخادم (${existing.version} مقابل $expectedVersion)."
                    )
                }

                val candidate = existing.copy(
                    status = targetStatus,
                    adminNotes = adminNotes ?: existing.adminNotes
                )
                val transitionValidation = PlanValidator.validatePlanForUpdate(
                    plan = candidate,
                    currentServerStatus = existing.status
                )
                if (transitionValidation is PlanValidationResult.Invalid) {
                    throw PlanRemoteValidationException(transitionValidation.message, transitionValidation.errors)
                }

                if (tx.getPlanHistory(effectiveHistoryId) != null) {
                    throw PlanRemoteConflictException("سجل التغييرات بالمعرّف '$effectiveHistoryId' موجود مسبقًا.")
                }

                PlanFirestoreSupport.validateActiveAdministrationInTransaction(tx, existing.administrationId)
                PlanFirestoreSupport.validateSupervisorInTransaction(tx, existing.supervisorId, existing.administrationId)

                val historyRecord = PlanHistory(
                    historyId = effectiveHistoryId,
                    planId = existing.planId,
                    administrationId = existing.administrationId,
                    action = "PLAN_STATUS_CHANGED",
                    performedBy = caller.employeeId,
                    details = details,
                    createdAt = existing.updatedAt ?: 1L
                )
                val historyValidation = PlanValidator.validatePlanHistoryForCreation(historyRecord, caller.employeeId)
                if (historyValidation is PlanValidationResult.Invalid) {
                    throw PlanRemoteValidationException(historyValidation.message, historyValidation.errors)
                }

                val nextVersion = existing.version + 1
                val updatePayload = PlanFirestoreSupport.buildMonthlyPlanUpdatePayload(
                    plan = candidate,
                    nextVersion = nextVersion,
                    existingHasAdminNotes = existingRaw.hasAdminNotesField
                )
                val historyPayload = PlanFirestoreSupport.buildPlanHistoryCreatePayload(
                    historyId = effectiveHistoryId,
                    planId = existing.planId,
                    administrationId = existing.administrationId,
                    action = "PLAN_STATUS_CHANGED",
                    performedBy = caller.employeeId,
                    details = details
                )

                tx.updateMonthlyPlan(existing.planId, updatePayload)
                tx.setPlanHistory(effectiveHistoryId, historyPayload)
                candidate.copy(version = nextVersion)
            }

            Result.success(updatedPlan)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/$planId")
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "الخطة الشهرية"))
        }
    }
}
