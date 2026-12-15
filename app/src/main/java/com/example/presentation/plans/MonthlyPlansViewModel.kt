package com.example.presentation.plans

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.remote.PlanRemoteNetworkException
import com.example.data.remote.PlanRemotePermissionException
import com.example.data.remote.PlanRemoteValidationException
import com.example.domain.model.Administration
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.usecase.ChangeMonthlyPlanStatusUseCase
import com.example.domain.usecase.CreateMonthlyPlanUseCase
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.ObserveMonthlyPlanByIdUseCase
import com.example.domain.usecase.ObserveMonthlyPlansUseCase
import com.example.domain.usecase.RefreshMonthlyPlansUseCase
import com.example.domain.usecase.UpdateMonthlyPlanUseCase
import com.example.security.PlanValidator
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.util.Calendar
import java.util.Locale

enum class PlanViewMode {
    PLANS_LIST,
    ASSIGNMENTS,
    HISTORY
}

data class MonthlyPlansUiState(
    val currentUser: User,
    val plans: List<MonthlyPlan> = emptyList(),
    val administrations: List<Administration> = emptyList(),
    val supervisors: List<User> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isAccessDenied: Boolean = false,
    val searchQuery: String = "",
    val selectedMonthFilter: Int? = null,
    val selectedYearFilter: Int? = null,
    val selectedAdministrationFilter: String? = null,
    val selectedSupervisorFilter: String? = null,
    val selectedStatusFilter: String? = null,
    val errorMessage: String? = null,
    val successMessage: String? = null,
    val selectedPlanForDetail: MonthlyPlan? = null,
    val activePlanForSubView: MonthlyPlan? = null,
    val currentViewMode: PlanViewMode = PlanViewMode.PLANS_LIST,
    // Create Plan Dialog
    val isCreateDialogVisible: Boolean = false,
    val createPlanId: String = "",
    val createPlanMonth: Int = Calendar.getInstance().get(Calendar.MONTH) + 1,
    val createPlanYear: Int = Calendar.getInstance().get(Calendar.YEAR),
    val createPlanAdministrationId: String = "",
    val createPlanSupervisorId: String = "",
    val createPlanStatus: String = MonthlyPlanStatus.DRAFT,
    val createPlanAdminNotes: String = "",
    val createFormError: String? = null,
    val isCreateSubmitting: Boolean = false,
    // Edit Plan Dialog
    val isEditDialogVisible: Boolean = false,
    val editingPlan: MonthlyPlan? = null,
    val editPlanMonth: Int = 1,
    val editPlanYear: Int = 2026,
    val editPlanSupervisorId: String = "",
    val editPlanAdminNotes: String = "",
    val editFormError: String? = null,
    val isEditSubmitting: Boolean = false,
    // Change Status Dialog
    val isChangeStatusDialogVisible: Boolean = false,
    val statusTargetPlan: MonthlyPlan? = null,
    val targetStatus: String = "",
    val statusAdminNotes: String = "",
    val statusFormError: String? = null,
    val isStatusSubmitting: Boolean = false
)

class MonthlyPlansViewModel(
    private val observeMonthlyPlansUseCase: ObserveMonthlyPlansUseCase,
    private val observeMonthlyPlanByIdUseCase: ObserveMonthlyPlanByIdUseCase,
    private val refreshMonthlyPlansUseCase: RefreshMonthlyPlansUseCase,
    private val createMonthlyPlanUseCase: CreateMonthlyPlanUseCase,
    private val updateMonthlyPlanUseCase: UpdateMonthlyPlanUseCase,
    private val changeMonthlyPlanStatusUseCase: ChangeMonthlyPlanStatusUseCase,
    private val getAdministrationsUseCase: GetAdministrationsUseCase,
    private val getUsersUseCase: GetUsersUseCase,
    private val currentUser: User,
    initialAdministrationFilter: String? = null,
    initialSupervisorFilter: String? = null
) : ViewModel() {

    private val lockedAdminFilter: String? = when (currentUser.role) {
        UserRole.GENERAL_ADMIN -> initialAdministrationFilter
        UserRole.ADMINISTRATION_MANAGER -> currentUser.administrationId
        UserRole.SUPERVISOR -> currentUser.administrationId
    }

    private val lockedSupervisorFilter: String? = when (currentUser.role) {
        UserRole.GENERAL_ADMIN -> initialSupervisorFilter
        UserRole.ADMINISTRATION_MANAGER -> initialSupervisorFilter
        UserRole.SUPERVISOR -> currentUser.employeeId
    }

    private val _uiState = MutableStateFlow(
        MonthlyPlansUiState(
            currentUser = currentUser,
            selectedAdministrationFilter = lockedAdminFilter,
            selectedSupervisorFilter = lockedSupervisorFilter,
            isAccessDenied = !currentUser.isActive || !currentUser.isApproved,
            errorMessage = if (!currentUser.isActive || !currentUser.isApproved) {
                "الحساب الحالي غير نشط أو غير معتمد للوصول إلى الخطط الشهرية."
            } else null
        )
    )
    val uiState: StateFlow<MonthlyPlansUiState> = _uiState.asStateFlow()

    private var observePlansJob: Job? = null
    private var observeAdminJob: Job? = null
    private var observeSupervisorsJob: Job? = null
    private var refreshJob: Job? = null
    private val actionMutex = Mutex()

    init {
        if (currentUser.isActive && currentUser.isApproved) {
            observeAdministrations()
            observeSupervisors()
            observePlans()
            refresh()
        }
    }

    private fun observeAdministrations() {
        if (currentUser.role != UserRole.GENERAL_ADMIN) return
        observeAdminJob?.cancel()
        observeAdminJob = viewModelScope.launch {
            getAdministrationsUseCase().collect { list ->
                _uiState.update { it.copy(administrations = list) }
            }
        }
    }

    private fun observeSupervisors() {
        if (currentUser.role == UserRole.SUPERVISOR) return
        observeSupervisorsJob?.cancel()
        val targetAdmin = lockedAdminFilter ?: _uiState.value.selectedAdministrationFilter
        observeSupervisorsJob = viewModelScope.launch {
            getUsersUseCase(
                roleFilter = UserRole.SUPERVISOR,
                administrationFilter = targetAdmin
            ).collect { list ->
                _uiState.update { it.copy(supervisors = list) }
            }
        }
    }

    private fun observePlans() {
        if (!currentUser.isActive || !currentUser.isApproved) {
            _uiState.update { it.copy(plans = emptyList(), isAccessDenied = true) }
            return
        }
        observePlansJob?.cancel()
        val state = _uiState.value
        val effectiveAdmin = when (currentUser.role) {
            UserRole.GENERAL_ADMIN -> state.selectedAdministrationFilter
            UserRole.ADMINISTRATION_MANAGER -> currentUser.administrationId
            UserRole.SUPERVISOR -> currentUser.administrationId
        }
        val effectiveSupervisor = when (currentUser.role) {
            UserRole.GENERAL_ADMIN -> state.selectedSupervisorFilter
            UserRole.ADMINISTRATION_MANAGER -> state.selectedSupervisorFilter
            UserRole.SUPERVISOR -> currentUser.employeeId
        }

        observePlansJob = viewModelScope.launch {
            observeMonthlyPlansUseCase(
                administrationId = effectiveAdmin,
                supervisorId = effectiveSupervisor
            ).collect { list ->
                _uiState.update { current ->
                    current.copy(
                        plans = if (current.isAccessDenied) emptyList() else list
                    )
                }
            }
        }
    }

    fun refresh() {
        if (_uiState.value.isAccessDenied) return
        refreshJob?.cancel()
        val activeJob = viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, errorMessage = null) }
            val state = _uiState.value
            val effectiveAdmin = when (currentUser.role) {
                UserRole.GENERAL_ADMIN -> state.selectedAdministrationFilter
                UserRole.ADMINISTRATION_MANAGER -> currentUser.administrationId
                UserRole.SUPERVISOR -> currentUser.administrationId
            }
            val effectiveSupervisor = when (currentUser.role) {
                UserRole.GENERAL_ADMIN -> state.selectedSupervisorFilter
                UserRole.ADMINISTRATION_MANAGER -> state.selectedSupervisorFilter
                UserRole.SUPERVISOR -> currentUser.employeeId
            }

            val result = refreshMonthlyPlansUseCase(
                administrationId = effectiveAdmin,
                supervisorId = effectiveSupervisor
            )

            // Only commit result if this coroutine is still the active refreshJob
            if (coroutineContext[Job]?.isActive == true) {
                if (result.isFailure) {
                    val ex = result.exceptionOrNull()
                    val msg = when (ex) {
                        is PlanRemoteNetworkException -> "تعذر الاتصال بالخادم؛ تم عرض البيانات المحفوظة محليًا."
                        is PlanRemotePermissionException -> ex.message ?: "ليس لديك صلاحية لتحديث هذه الخطط."
                        else -> ex?.message ?: "حدث خطأ أثناء تحديث الخطط من الخادم."
                    }
                    _uiState.update { it.copy(isRefreshing = false, errorMessage = msg) }
                } else {
                    _uiState.update { it.copy(isRefreshing = false) }
                }
            }
        }
        refreshJob = activeJob
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setMonthFilter(month: Int?) {
        _uiState.update { it.copy(selectedMonthFilter = month) }
    }

    fun setYearFilter(year: Int?) {
        _uiState.update { it.copy(selectedYearFilter = year) }
    }

    fun setAdministrationFilter(adminId: String?) {
        if (currentUser.role != UserRole.GENERAL_ADMIN) return
        _uiState.update { it.copy(selectedAdministrationFilter = adminId) }
        observeSupervisors()
        observePlans()
        refresh()
    }

    fun setSupervisorFilter(supervisorId: String?) {
        if (currentUser.role == UserRole.SUPERVISOR) return
        _uiState.update { it.copy(selectedSupervisorFilter = supervisorId) }
        observePlans()
        refresh()
    }

    fun setStatusFilter(status: String?) {
        _uiState.update { it.copy(selectedStatusFilter = status) }
    }

    fun selectPlanForDetail(plan: MonthlyPlan?) {
        _uiState.update { it.copy(selectedPlanForDetail = plan) }
    }

    fun navigateToAssignments(plan: MonthlyPlan) {
        _uiState.update {
            it.copy(
                activePlanForSubView = plan,
                currentViewMode = PlanViewMode.ASSIGNMENTS,
                selectedPlanForDetail = null
            )
        }
    }

    fun navigateToHistory(plan: MonthlyPlan) {
        if (currentUser.role == UserRole.SUPERVISOR) {
            _uiState.update { it.copy(errorMessage = "الموجه لا يملك صلاحية الاطلاع على سجل تغييرات الخطط.") }
            return
        }
        _uiState.update {
            it.copy(
                activePlanForSubView = plan,
                currentViewMode = PlanViewMode.HISTORY,
                selectedPlanForDetail = null
            )
        }
    }

    fun navigateBackToPlansList() {
        _uiState.update {
            it.copy(
                currentViewMode = PlanViewMode.PLANS_LIST,
                activePlanForSubView = null
            )
        }
    }

    // --- Create Plan Dialog Management ---

    fun openCreateDialog() {
        if (currentUser.role == UserRole.SUPERVISOR) {
            _uiState.update { it.copy(errorMessage = "الموجه لا يملك صلاحية إنشاء خطة شهرية.") }
            return
        }
        val cal = Calendar.getInstance()
        val defaultAdmin = if (currentUser.role == UserRole.ADMINISTRATION_MANAGER) {
            currentUser.administrationId
        } else {
            _uiState.value.selectedAdministrationFilter ?: _uiState.value.administrations.firstOrNull()?.administrationId.orEmpty()
        }
        val generatedPlanId = "plan_${defaultAdmin}_${cal.get(Calendar.YEAR)}_${cal.get(Calendar.MONTH) + 1}_${System.currentTimeMillis() % 10000}"

        _uiState.update {
            it.copy(
                isCreateDialogVisible = true,
                createPlanId = generatedPlanId,
                createPlanMonth = cal.get(Calendar.MONTH) + 1,
                createPlanYear = cal.get(Calendar.YEAR),
                createPlanAdministrationId = defaultAdmin,
                createPlanSupervisorId = _uiState.value.supervisors.firstOrNull { s -> s.administrationId == defaultAdmin }?.employeeId.orEmpty(),
                createPlanStatus = MonthlyPlanStatus.DRAFT,
                createPlanAdminNotes = "",
                createFormError = null
            )
        }
    }

    fun closeCreateDialog() {
        _uiState.update { it.copy(isCreateDialogVisible = false, createFormError = null) }
    }

    fun onCreatePlanIdChange(id: String) {
        _uiState.update { it.copy(createPlanId = id.trim()) }
    }

    fun onCreateMonthChange(month: Int) {
        _uiState.update { it.copy(createPlanMonth = month) }
    }

    fun onCreateYearChange(year: Int) {
        _uiState.update { it.copy(createPlanYear = year) }
    }

    fun onCreateAdministrationChange(adminId: String) {
        if (currentUser.role != UserRole.GENERAL_ADMIN) return
        val matchingSupervisor = _uiState.value.supervisors.firstOrNull { it.administrationId == adminId }?.employeeId.orEmpty()
        _uiState.update {
            it.copy(
                createPlanAdministrationId = adminId,
                createPlanSupervisorId = matchingSupervisor
            )
        }
    }

    fun onCreateSupervisorChange(supervisorId: String) {
        _uiState.update { it.copy(createPlanSupervisorId = supervisorId) }
    }

    fun onCreateStatusChange(status: String) {
        if (status in PlanValidator.ALLOWED_CREATION_STATUSES) {
            _uiState.update { it.copy(createPlanStatus = status) }
        }
    }

    fun onCreateAdminNotesChange(notes: String) {
        _uiState.update { it.copy(createPlanAdminNotes = notes) }
    }

    fun submitCreatePlan() {
        if (currentUser.role == UserRole.SUPERVISOR) return
        val state = _uiState.value
        val planId = state.createPlanId.trim()
        val adminId = if (currentUser.role == UserRole.ADMINISTRATION_MANAGER) currentUser.administrationId else state.createPlanAdministrationId.trim()
        val supervisorId = state.createPlanSupervisorId.trim().lowercase(Locale.ROOT)

        if (!PlanValidator.isValidId(planId)) {
            _uiState.update { it.copy(createFormError = "معرّف الخطة غير صالح (يجب أن يتكون من 2 إلى 64 حرفًا أو رقمًا).") }
            return
        }
        if (state.createPlanMonth !in 1..12) {
            _uiState.update { it.copy(createFormError = "الشهر يجب أن يكون بين 1 و12.") }
            return
        }
        if (state.createPlanYear !in 2024..2100) {
            _uiState.update { it.copy(createFormError = "السنة يجب أن تكون بين 2024 و2100.") }
            return
        }
        if (!PlanValidator.isValidNonAllAdministrationId(adminId)) {
            _uiState.update { it.copy(createFormError = "يرجى تحديد إدارة تعليمية صالحة.") }
            return
        }
        if (supervisorId.isBlank()) {
            _uiState.update { it.copy(createFormError = "يرجى اختيار الموجه المكلف بالخطة.") }
            return
        }
        if (state.createPlanAdminNotes.length > 500) {
            _uiState.update { it.copy(createFormError = "الملاحظات الإدارية يجب ألا تتجاوز 500 حرف.") }
            return
        }

        val now = System.currentTimeMillis()
        val planToCreate = MonthlyPlan(
            planId = planId,
            month = state.createPlanMonth,
            year = state.createPlanYear,
            administrationId = adminId,
            supervisorId = supervisorId,
            status = state.createPlanStatus,
            version = 1,
            adminNotes = state.createPlanAdminNotes.trim().takeIf { it.isNotEmpty() },
            createdBy = currentUser.employeeId,
            createdAt = now,
            updatedAt = now
        )

        viewModelScope.launch {
            if (!actionMutex.tryLock()) return@launch
            try {
                _uiState.update { it.copy(isCreateSubmitting = true, createFormError = null) }
                val result = createMonthlyPlanUseCase(
                    plan = planToCreate,
                    details = "إنشاء خطة شهرية جديدة لشهر ${planToCreate.month}/${planToCreate.year}"
                )
                if (result.isSuccess) {
                    _uiState.update {
                        it.copy(
                            isCreateDialogVisible = false,
                            isCreateSubmitting = false,
                            successMessage = "تم إنشاء الخطة الشهرية '${planToCreate.planId}' بنجاح."
                        )
                    }
                } else {
                    val ex = result.exceptionOrNull()
                    _uiState.update {
                        it.copy(
                            isCreateSubmitting = false,
                            createFormError = ex?.message ?: "تعذر إنشاء الخطة الشهرية على الخادم."
                        )
                    }
                }
            } finally {
                actionMutex.unlock()
            }
        }
    }

    // --- Edit Plan Dialog Management ---

    fun openEditDialog(plan: MonthlyPlan) {
        if (currentUser.role == UserRole.SUPERVISOR) {
            _uiState.update { it.copy(errorMessage = "الموجه لا يملك صلاحية تعديل الخطة الشهرية.") }
            return
        }
        if (currentUser.role == UserRole.ADMINISTRATION_MANAGER && plan.administrationId != currentUser.administrationId) {
            _uiState.update { it.copy(errorMessage = "لا يمكن تعديل خطة تتبع إدارة أخرى.") }
            return
        }
        if (plan.status == MonthlyPlanStatus.COMPLETED || plan.status == MonthlyPlanStatus.CANCELLED) {
            _uiState.update { it.copy(errorMessage = "لا يمكن تعديل خطة منتهية أو ملغاة.") }
            return
        }

        _uiState.update {
            it.copy(
                isEditDialogVisible = true,
                editingPlan = plan,
                editPlanMonth = plan.month,
                editPlanYear = plan.year,
                editPlanSupervisorId = plan.supervisorId,
                editPlanAdminNotes = plan.adminNotes.orEmpty(),
                editFormError = null
            )
        }
    }

    fun closeEditDialog() {
        _uiState.update { it.copy(isEditDialogVisible = false, editingPlan = null, editFormError = null) }
    }

    fun onEditMonthChange(month: Int) {
        _uiState.update { it.copy(editPlanMonth = month) }
    }

    fun onEditYearChange(year: Int) {
        _uiState.update { it.copy(editPlanYear = year) }
    }

    fun onEditSupervisorChange(supervisorId: String) {
        _uiState.update { it.copy(editPlanSupervisorId = supervisorId) }
    }

    fun onEditAdminNotesChange(notes: String) {
        _uiState.update { it.copy(editPlanAdminNotes = notes) }
    }

    fun submitUpdatePlan() {
        if (currentUser.role == UserRole.SUPERVISOR) return
        val state = _uiState.value
        val plan = state.editingPlan ?: return
        val supervisorId = state.editPlanSupervisorId.trim().lowercase(Locale.ROOT)

        if (state.editPlanMonth !in 1..12) {
            _uiState.update { it.copy(editFormError = "الشهر يجب أن يكون بين 1 و12.") }
            return
        }
        if (state.editPlanYear !in 2024..2100) {
            _uiState.update { it.copy(editFormError = "السنة يجب أن تكون بين 2024 و2100.") }
            return
        }
        if (supervisorId.isBlank()) {
            _uiState.update { it.copy(editFormError = "يرجى تحديد الموجه المكلف بالخطة.") }
            return
        }
        if (state.editPlanAdminNotes.length > 500) {
            _uiState.update { it.copy(editFormError = "الملاحظات الإدارية يجب ألا تتجاوز 500 حرف.") }
            return
        }

        val updatedPlan = plan.copy(
            month = state.editPlanMonth,
            year = state.editPlanYear,
            supervisorId = supervisorId,
            adminNotes = state.editPlanAdminNotes.trim().takeIf { it.isNotEmpty() },
            updatedAt = System.currentTimeMillis()
        )

        viewModelScope.launch {
            if (!actionMutex.tryLock()) return@launch
            try {
                _uiState.update { it.copy(isEditSubmitting = true, editFormError = null) }
                val result = updateMonthlyPlanUseCase(
                    plan = updatedPlan,
                    expectedVersion = plan.version,
                    details = "تعديل بيانات الخطة الشهرية إلى ${updatedPlan.month}/${updatedPlan.year}"
                )
                if (result.isSuccess) {
                    _uiState.update {
                        it.copy(
                            isEditDialogVisible = false,
                            isEditSubmitting = false,
                            editingPlan = null,
                            successMessage = "تم تحديث الخطة الشهرية بنجاح."
                        )
                    }
                } else {
                    val ex = result.exceptionOrNull()
                    _uiState.update {
                        it.copy(
                            isEditSubmitting = false,
                            editFormError = ex?.message ?: "تعذر تحديث الخطة الشهرية."
                        )
                    }
                }
            } finally {
                actionMutex.unlock()
            }
        }
    }

    // --- Change Status Dialog Management ---

    fun openChangeStatusDialog(plan: MonthlyPlan) {
        if (currentUser.role == UserRole.SUPERVISOR) {
            _uiState.update { it.copy(errorMessage = "الموجه لا يملك صلاحية تغيير حالة الخطة الشهرية.") }
            return
        }
        if (currentUser.role == UserRole.ADMINISTRATION_MANAGER && plan.administrationId != currentUser.administrationId) {
            _uiState.update { it.copy(errorMessage = "لا يمكن تغيير حالة خطة تتبع إدارة أخرى.") }
            return
        }
        if (plan.status == MonthlyPlanStatus.COMPLETED || plan.status == MonthlyPlanStatus.CANCELLED) {
            _uiState.update { it.copy(errorMessage = "لا يمكن تغيير حالة خطة منتهية أو ملغاة.") }
            return
        }

        _uiState.update {
            it.copy(
                isChangeStatusDialogVisible = true,
                statusTargetPlan = plan,
                targetStatus = "",
                statusAdminNotes = plan.adminNotes.orEmpty(),
                statusFormError = null
            )
        }
    }

    fun closeChangeStatusDialog() {
        _uiState.update {
            it.copy(
                isChangeStatusDialogVisible = false,
                statusTargetPlan = null,
                statusFormError = null
            )
        }
    }

    fun onTargetStatusSelected(target: String) {
        _uiState.update { it.copy(targetStatus = target, statusFormError = null) }
    }

    fun onStatusAdminNotesChange(notes: String) {
        _uiState.update { it.copy(statusAdminNotes = notes) }
    }

    fun submitChangePlanStatus() {
        if (currentUser.role == UserRole.SUPERVISOR) return
        val state = _uiState.value
        val plan = state.statusTargetPlan ?: return
        val target = state.targetStatus

        if (target.isBlank() || target !in MonthlyPlanStatus.ALL) {
            _uiState.update { it.copy(statusFormError = "يرجى اختيار الحالة المستهدفة.") }
            return
        }
        if (!PlanValidator.isValidPlanStatusTransition(plan.status, target)) {
            _uiState.update { it.copy(statusFormError = "الانتقال من ${plan.status} إلى $target غير مسموح به نظاميًا.") }
            return
        }
        if (state.statusAdminNotes.length > 500) {
            _uiState.update { it.copy(statusFormError = "الملاحظات الإدارية يجب ألا تتجاوز 500 حرف.") }
            return
        }

        viewModelScope.launch {
            if (!actionMutex.tryLock()) return@launch
            try {
                _uiState.update { it.copy(isStatusSubmitting = true, statusFormError = null) }
                val result = changeMonthlyPlanStatusUseCase(
                    planId = plan.planId,
                    expectedAdministrationId = plan.administrationId,
                    targetStatus = target,
                    expectedVersion = plan.version,
                    adminNotes = state.statusAdminNotes.trim().takeIf { it.isNotEmpty() },
                    details = "تغيير حالة الخطة الشهرية من ${plan.status} إلى $target"
                )
                if (result.isSuccess) {
                    _uiState.update {
                        it.copy(
                            isChangeStatusDialogVisible = false,
                            isStatusSubmitting = false,
                            statusTargetPlan = null,
                            successMessage = "تم تغيير حالة الخطة الشهرية إلى '$target' بنجاح."
                        )
                    }
                } else {
                    val ex = result.exceptionOrNull()
                    _uiState.update {
                        it.copy(
                            isStatusSubmitting = false,
                            statusFormError = ex?.message ?: "تعذر تغيير حالة الخطة الشهرية."
                        )
                    }
                }
            } finally {
                actionMutex.unlock()
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, successMessage = null) }
    }
}
