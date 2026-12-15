package com.example.presentation.plans

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.remote.PlanRemoteNetworkException
import com.example.data.remote.PlanRemotePermissionException
import com.example.data.remote.PlanRemoteValidationException
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.School
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.usecase.CreatePlanAssignmentUseCase
import com.example.domain.usecase.FetchPlanAssignmentsForPlanUseCase
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.ObservePlanAssignmentsUseCase
import com.example.domain.usecase.UpdatePlanAssignmentUseCase
import com.example.security.PlanValidator
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.util.Calendar

data class PlanAssignmentsUiState(
    val currentUser: User,
    val planId: String,
    val planAdministrationId: String,
    val planSupervisorId: String,
    val planMonth: Int,
    val planYear: Int,
    val planStatus: String,
    val assignments: List<PlanAssignment> = emptyList(),
    val availableSchools: List<School> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val searchQuery: String = "",
    val selectedStatusFilter: String? = null,
    val errorMessage: String? = null,
    val successMessage: String? = null,
    val selectedAssignmentForDetail: PlanAssignment? = null,
    // Create Assignment Dialog
    val isCreateDialogVisible: Boolean = false,
    val createAssignmentId: String = "",
    val createSchoolId: String = "",
    val createTargetDateMillis: Long = System.currentTimeMillis() + 86400000L,
    val createStatus: String = PlanAssignmentStatus.UPCOMING,
    val createFormError: String? = null,
    val isCreateSubmitting: Boolean = false,
    // Edit Assignment Dialog
    val isEditDialogVisible: Boolean = false,
    val editingAssignment: PlanAssignment? = null,
    val editSchoolId: String = "",
    val editTargetDateMillis: Long = 0L,
    val editStatus: String = PlanAssignmentStatus.UPCOMING,
    val editFormError: String? = null,
    val isEditSubmitting: Boolean = false
)

class PlanAssignmentsViewModel(
    private val observePlanAssignmentsUseCase: ObservePlanAssignmentsUseCase,
    private val fetchPlanAssignmentsForPlanUseCase: FetchPlanAssignmentsForPlanUseCase,
    private val createPlanAssignmentUseCase: CreatePlanAssignmentUseCase,
    private val updatePlanAssignmentUseCase: UpdatePlanAssignmentUseCase,
    private val getSchoolsUseCase: GetSchoolsUseCase,
    private val currentUser: User,
    val planId: String,
    val planAdministrationId: String,
    val planSupervisorId: String,
    val planMonth: Int,
    val planYear: Int,
    val planStatus: String
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        PlanAssignmentsUiState(
            currentUser = currentUser,
            planId = planId,
            planAdministrationId = planAdministrationId,
            planSupervisorId = planSupervisorId,
            planMonth = planMonth,
            planYear = planYear,
            planStatus = planStatus
        )
    )
    val uiState: StateFlow<PlanAssignmentsUiState> = _uiState.asStateFlow()

    private var observeAssignmentsJob: Job? = null
    private var observeSchoolsJob: Job? = null
    private var refreshJob: Job? = null
    private val actionMutex = Mutex()

    init {
        observeSchools()
        observeAssignments()
        refresh()
    }

    private fun observeSchools() {
        observeSchoolsJob?.cancel()
        observeSchoolsJob = viewModelScope.launch {
            getSchoolsUseCase(planAdministrationId).collect { list ->
                _uiState.update { it.copy(availableSchools = list.filter { s -> s.isActive }) }
            }
        }
    }

    private fun observeAssignments() {
        observeAssignmentsJob?.cancel()
        observeAssignmentsJob = viewModelScope.launch {
            observePlanAssignmentsUseCase(planId = planId).collect { list ->
                _uiState.update { it.copy(assignments = list) }
            }
        }
    }

    fun refresh() {
        refreshJob?.cancel()
        val activeJob = viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, errorMessage = null) }
            val result = fetchPlanAssignmentsForPlanUseCase(planId)

            if (coroutineContext[Job]?.isActive == true) {
                if (result.isFailure) {
                    val ex = result.exceptionOrNull()
                    val msg = when (ex) {
                        is PlanRemoteNetworkException -> "تعذر الاتصال بالخادم؛ يتم عرض التكليفات المحفوظة محليًا."
                        is PlanRemotePermissionException -> ex.message ?: "ليس لديك صلاحية لتحديث هذه التكليفات."
                        else -> ex?.message ?: "حدث خطأ أثناء تحديث التكليفات من الخادم."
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

    fun setStatusFilter(status: String?) {
        _uiState.update { it.copy(selectedStatusFilter = status) }
    }

    fun selectAssignmentForDetail(assignment: PlanAssignment?) {
        _uiState.update { it.copy(selectedAssignmentForDetail = assignment) }
    }

    // --- Create Assignment Dialog ---

    fun openCreateDialog() {
        if (currentUser.role == UserRole.SUPERVISOR) {
            _uiState.update { it.copy(errorMessage = "الموجه لا يملك صلاحية إضافة تكليفات.") }
            return
        }
        if (planStatus == MonthlyPlanStatus.COMPLETED || planStatus == MonthlyPlanStatus.CANCELLED) {
            _uiState.update { it.copy(errorMessage = "لا يمكن إضافة تكليفات لخطة منتهية أو ملغاة.") }
            return
        }
        val defaultSchool = _uiState.value.availableSchools.firstOrNull()?.schoolId.orEmpty()
        val defaultDate = calculateDefaultTargetDate(planYear, planMonth)
        val generatedAsgId = "asg_${planId}_${System.currentTimeMillis() % 100000}"

        _uiState.update {
            it.copy(
                isCreateDialogVisible = true,
                createAssignmentId = generatedAsgId,
                createSchoolId = defaultSchool,
                createTargetDateMillis = defaultDate,
                createStatus = PlanAssignmentStatus.UPCOMING,
                createFormError = null
            )
        }
    }

    fun closeCreateDialog() {
        _uiState.update { it.copy(isCreateDialogVisible = false, createFormError = null) }
    }

    fun onCreateAssignmentIdChange(id: String) {
        _uiState.update { it.copy(createAssignmentId = id.trim()) }
    }

    fun onCreateSchoolIdChange(schoolId: String) {
        _uiState.update { it.copy(createSchoolId = schoolId) }
    }

    fun onCreateTargetDateChange(dateMillis: Long) {
        _uiState.update { it.copy(createTargetDateMillis = dateMillis) }
    }

    fun onCreateStatusChange(status: String) {
        if (status != PlanAssignmentStatus.COMPLETED && status in PlanAssignmentStatus.ALL) {
            _uiState.update { it.copy(createStatus = status) }
        }
    }

    fun submitCreateAssignment() {
        if (currentUser.role == UserRole.SUPERVISOR) return
        val state = _uiState.value
        val asgId = state.createAssignmentId.trim()
        val schoolId = state.createSchoolId.trim()
        val targetDate = state.createTargetDateMillis

        if (!PlanValidator.isValidId(asgId)) {
            _uiState.update { it.copy(createFormError = "معرّف التكليف غير صالح.") }
            return
        }
        if (schoolId.isBlank()) {
            _uiState.update { it.copy(createFormError = "يرجى اختيار مدرسة أو معهد للتكليف.") }
            return
        }
        if (targetDate <= 0L) {
            _uiState.update { it.copy(createFormError = "يرجى تحديد تاريخ مستهدف صالح للزيارة.") }
            return
        }
        if (state.createStatus == PlanAssignmentStatus.COMPLETED) {
            _uiState.update { it.copy(createFormError = "لا يمكن إنشاء تكليف بحالة مكتمل مباشرة (تتم فقط عبر اعتماد الزيارة).") }
            return
        }

        // Prevent duplicate school + targetDate in the same plan
        val duplicate = state.assignments.any { it.schoolId == schoolId && it.targetDate == targetDate }
        if (duplicate) {
            _uiState.update { it.copy(createFormError = "يوجد تكليف مسجل بالفعل لهذه المدرسة في نفس التاريخ ضمن هذه الخطة.") }
            return
        }

        val assignmentToCreate = PlanAssignment(
            assignmentId = asgId,
            planId = planId,
            administrationId = planAdministrationId,
            supervisorId = planSupervisorId,
            schoolId = schoolId,
            targetDate = targetDate,
            status = state.createStatus,
            version = 1,
            completedVisitId = null,
            updatedAt = System.currentTimeMillis()
        )

        viewModelScope.launch {
            if (!actionMutex.tryLock()) return@launch
            try {
                _uiState.update { it.copy(isCreateSubmitting = true, createFormError = null) }
                val result = createPlanAssignmentUseCase(
                    assignment = assignmentToCreate,
                    details = "إضافة تكليف زيارة للمدرسة '$schoolId' إلى الخطة '$planId'"
                )
                if (result.isSuccess) {
                    _uiState.update {
                        it.copy(
                            isCreateDialogVisible = false,
                            isCreateSubmitting = false,
                            successMessage = "تم إضافة التكليف بنجاح."
                        )
                    }
                } else {
                    val ex = result.exceptionOrNull()
                    _uiState.update {
                        it.copy(
                            isCreateSubmitting = false,
                            createFormError = ex?.message ?: "تعذر إضافة التكليف على الخادم."
                        )
                    }
                }
            } finally {
                actionMutex.unlock()
            }
        }
    }

    // --- Edit Assignment Dialog ---

    fun openEditDialog(assignment: PlanAssignment) {
        if (currentUser.role == UserRole.SUPERVISOR) {
            _uiState.update { it.copy(errorMessage = "الموجه لا يملك صلاحية تعديل التكليفات.") }
            return
        }
        if (assignment.status == PlanAssignmentStatus.COMPLETED) {
            _uiState.update { it.copy(errorMessage = "لا يمكن تعديل تكليف مكتمل (COMPLETED).") }
            return
        }
        if (planStatus == MonthlyPlanStatus.COMPLETED || planStatus == MonthlyPlanStatus.CANCELLED) {
            _uiState.update { it.copy(errorMessage = "لا يمكن تعديل تكليفات خطة منتهية أو ملغاة.") }
            return
        }

        _uiState.update {
            it.copy(
                isEditDialogVisible = true,
                editingAssignment = assignment,
                editSchoolId = assignment.schoolId,
                editTargetDateMillis = assignment.targetDate,
                editStatus = assignment.status,
                editFormError = null
            )
        }
    }

    fun closeEditDialog() {
        _uiState.update { it.copy(isEditDialogVisible = false, editingAssignment = null, editFormError = null) }
    }

    fun onEditSchoolIdChange(schoolId: String) {
        _uiState.update { it.copy(editSchoolId = schoolId) }
    }

    fun onEditTargetDateChange(dateMillis: Long) {
        _uiState.update { it.copy(editTargetDateMillis = dateMillis) }
    }

    fun onEditStatusChange(status: String) {
        if (status != PlanAssignmentStatus.COMPLETED && status in PlanAssignmentStatus.ALL) {
            _uiState.update { it.copy(editStatus = status) }
        }
    }

    fun submitUpdateAssignment() {
        if (currentUser.role == UserRole.SUPERVISOR) return
        val state = _uiState.value
        val assignment = state.editingAssignment ?: return
        val schoolId = state.editSchoolId.trim()
        val targetDate = state.editTargetDateMillis

        if (assignment.status == PlanAssignmentStatus.COMPLETED) {
            _uiState.update { it.copy(editFormError = "لا يمكن تعديل تكليف مكتمل (COMPLETED).") }
            return
        }
        if (schoolId.isBlank()) {
            _uiState.update { it.copy(editFormError = "يرجى تحديد مدرسة صالحة.") }
            return
        }
        if (targetDate <= 0L) {
            _uiState.update { it.copy(editFormError = "التاريخ المستهدف غير صالح.") }
            return
        }
        if (state.editStatus == PlanAssignmentStatus.COMPLETED) {
            _uiState.update { it.copy(editFormError = "لا يمكن تحويل التكليف إلى مكتمل مباشرة عبر التعديل.") }
            return
        }

        // Prevent duplicate with another assignment in the same plan
        val duplicate = state.assignments.any {
            it.assignmentId != assignment.assignmentId && it.schoolId == schoolId && it.targetDate == targetDate
        }
        if (duplicate) {
            _uiState.update { it.copy(editFormError = "يوجد تكليف آخر مسجل بالفعل لهذه المدرسة في نفس التاريخ ضمن هذه الخطة.") }
            return
        }

        val updatedAssignment = assignment.copy(
            schoolId = schoolId,
            targetDate = targetDate,
            status = state.editStatus,
            updatedAt = System.currentTimeMillis()
        )

        viewModelScope.launch {
            if (!actionMutex.tryLock()) return@launch
            try {
                _uiState.update { it.copy(isEditSubmitting = true, editFormError = null) }
                val result = updatePlanAssignmentUseCase(
                    assignment = updatedAssignment,
                    expectedVersion = assignment.version ?: 1,
                    details = "تعديل بيانات التكليف للمدرسة '$schoolId' إلى تاريخ $targetDate"
                )
                if (result.isSuccess) {
                    _uiState.update {
                        it.copy(
                            isEditDialogVisible = false,
                            isEditSubmitting = false,
                            editingAssignment = null,
                            successMessage = "تم تحديث التكليف بنجاح."
                        )
                    }
                } else {
                    val ex = result.exceptionOrNull()
                    _uiState.update {
                        it.copy(
                            isEditSubmitting = false,
                            editFormError = ex?.message ?: "تعذر تحديث بيانات التكليف."
                        )
                    }
                }
            } finally {
                actionMutex.unlock()
            }
        }
    }

    private fun calculateDefaultTargetDate(year: Int, month: Int): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.YEAR, year)
        cal.set(Calendar.MONTH, (month - 1).coerceIn(0, 11))
        cal.set(Calendar.DAY_OF_MONTH, 10.coerceAtMost(cal.getActualMaximum(Calendar.DAY_OF_MONTH)))
        cal.set(Calendar.HOUR_OF_DAY, 9)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, successMessage = null) }
    }
}
