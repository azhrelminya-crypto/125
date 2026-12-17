package com.example.presentation.plans

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.remote.PlanRemoteNetworkException
import com.example.data.remote.PlanRemotePermissionException
import com.example.data.remote.SchoolRemoteNetworkException
import com.example.data.remote.SchoolRemotePermissionException
import com.example.data.remote.SchoolRemoteServerException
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
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.UpdatePlanAssignmentUseCase
import com.example.security.PlanValidator
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.util.Calendar

enum class SchoolsLoadDiagnosticStatus {
    IDLE,
    LOADING,
    LOADED_WITH_RESULTS,
    EMPTY_FROM_SERVER,
    FILTERED_OUT_IN_APP,
    NETWORK_OR_DNS_ERROR,
    PERMISSION_DENIED_ERROR,
    UNKNOWN_ERROR
}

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
    val isSchoolsLoading: Boolean = false,
    val schoolsLoadStatus: SchoolsLoadDiagnosticStatus = SchoolsLoadDiagnosticStatus.IDLE,
    val schoolsErrorMessage: String? = null,
    val schoolsErrorCode: String? = null,
    val schoolsOfflineNotice: String? = null,
    val schoolsRetrievedCount: Int = 0,
    val schoolsFilteredCount: Int = 0,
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
    val planStatus: String,
    private val refreshSchoolsUseCase: RefreshSchoolsUseCase? = null
) : ViewModel() {

    private val targetAdministrationId: String = planAdministrationId.trim()

    private val _uiState = MutableStateFlow(
        PlanAssignmentsUiState(
            currentUser = currentUser,
            planId = planId,
            planAdministrationId = targetAdministrationId,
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
    private var refreshSchoolsJob: Job? = null
    private var hasCompletedRemoteSchoolsRefresh: Boolean = refreshSchoolsUseCase == null
    private val actionMutex = Mutex()

    init {
        observeSchools()
        observeAssignments()
        refresh()
    }

    private fun observeSchools() {
        observeSchoolsJob?.cancel()
        if (!PlanValidator.isValidNonAllAdministrationId(targetAdministrationId)) {
            Log.e(
                TAG,
                "Invalid plan administrationId for schools query: planId=$planId, administrationId=$targetAdministrationId"
            )
            _uiState.update {
                it.copy(
                    availableSchools = emptyList(),
                    isSchoolsLoading = false,
                    schoolsLoadStatus = SchoolsLoadDiagnosticStatus.UNKNOWN_ERROR,
                    schoolsErrorMessage = "معرّف الإدارة المرتبط بالخطة غير صالح ($targetAdministrationId).",
                    schoolsErrorCode = "INVALID_ADMINISTRATION_ID",
                    schoolsRetrievedCount = 0,
                    schoolsFilteredCount = 0
                )
            }
            return
        }

        Log.i(TAG, "Starting schools observation: planId=$planId, administrationId=$targetAdministrationId")
        observeSchoolsJob = viewModelScope.launch {
            getSchoolsUseCase(targetAdministrationId).collect { list ->
                val retrievedCount = list.size
                val adminMatched = list.filter { it.administrationId.trim() == targetAdministrationId }
                val adminMismatchCount = retrievedCount - adminMatched.size
                val activeFiltered = adminMatched.filter { it.isActive }
                val inactiveCount = adminMatched.size - activeFiltered.size

                Log.i(
                    TAG,
                    "Schools observed & filtered: planId=$planId, administrationId=$targetAdministrationId, retrievedCount=$retrievedCount, adminMatchedCount=${adminMatched.size}, activeFilteredCount=${activeFiltered.size}, inactiveExcluded=$inactiveCount, adminMismatchExcluded=$adminMismatchCount"
                )

                _uiState.update { current ->
                    val promoteNetworkErrorToNotice =
                        activeFiltered.isNotEmpty() &&
                            current.schoolsLoadStatus == SchoolsLoadDiagnosticStatus.NETWORK_OR_DNS_ERROR
                    val resolvedStatus = when {
                        current.schoolsLoadStatus == SchoolsLoadDiagnosticStatus.PERMISSION_DENIED_ERROR ->
                            SchoolsLoadDiagnosticStatus.PERMISSION_DENIED_ERROR
                        activeFiltered.isNotEmpty() -> SchoolsLoadDiagnosticStatus.LOADED_WITH_RESULTS
                        current.isSchoolsLoading -> SchoolsLoadDiagnosticStatus.LOADING
                        current.schoolsErrorMessage != null -> current.schoolsLoadStatus
                        retrievedCount > 0 -> SchoolsLoadDiagnosticStatus.FILTERED_OUT_IN_APP
                        hasCompletedRemoteSchoolsRefresh -> SchoolsLoadDiagnosticStatus.EMPTY_FROM_SERVER
                        else -> current.schoolsLoadStatus
                    }
                    val updatedCreateSchoolId = if (
                        current.isCreateDialogVisible &&
                        current.createSchoolId.isBlank() &&
                        activeFiltered.isNotEmpty()
                    ) {
                        activeFiltered.first().schoolId
                    } else {
                        current.createSchoolId
                    }
                    current.copy(
                        availableSchools = activeFiltered,
                        schoolsRetrievedCount = retrievedCount,
                        schoolsFilteredCount = activeFiltered.size,
                        schoolsLoadStatus = resolvedStatus,
                        schoolsErrorMessage = if (promoteNetworkErrorToNotice) null else current.schoolsErrorMessage,
                        schoolsOfflineNotice = if (promoteNetworkErrorToNotice) {
                            "تعذر تحديث المدارس من الخادم؛ يتم عرض المدارس المحفوظة محليًا (${activeFiltered.size})."
                        } else {
                            current.schoolsOfflineNotice
                        },
                        createSchoolId = updatedCreateSchoolId
                    )
                }
            }
        }
    }

    fun refreshSchools() {
        if (!PlanValidator.isValidNonAllAdministrationId(targetAdministrationId)) return
        val refresher = refreshSchoolsUseCase ?: return

        refreshSchoolsJob?.cancel()
        val activeJob = viewModelScope.launch {
            Log.i(
                TAG,
                "Starting remote schools load: planId=$planId, administrationId=$targetAdministrationId"
            )
            _uiState.update {
                it.copy(
                    isSchoolsLoading = true,
                    schoolsLoadStatus = SchoolsLoadDiagnosticStatus.LOADING,
                    schoolsErrorMessage = null,
                    schoolsErrorCode = null,
                    schoolsOfflineNotice = null
                )
            }

            val result = try {
                refresher(targetAdministrationId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }

            if (coroutineContext[Job]?.isActive != true) return@launch

            if (result.isSuccess) {
                hasCompletedRemoteSchoolsRefresh = true
                _uiState.update { current ->
                    val status = when {
                        current.availableSchools.isNotEmpty() -> SchoolsLoadDiagnosticStatus.LOADED_WITH_RESULTS
                        current.schoolsRetrievedCount > 0 -> SchoolsLoadDiagnosticStatus.FILTERED_OUT_IN_APP
                        else -> SchoolsLoadDiagnosticStatus.EMPTY_FROM_SERVER
                    }
                    Log.i(
                        TAG,
                        "Remote schools load completed: planId=$planId, administrationId=$targetAdministrationId, retrievedCount=${current.schoolsRetrievedCount}, filteredCount=${current.availableSchools.size}, status=$status"
                    )
                    current.copy(
                        isSchoolsLoading = false,
                        schoolsLoadStatus = status,
                        schoolsErrorMessage = null,
                        schoolsErrorCode = null,
                        schoolsOfflineNotice = null
                    )
                }
            } else {
                val ex = result.exceptionOrNull()
                val (status, message, code) = classifySchoolLoadError(ex, targetAdministrationId)
                val logMsg = "Remote schools load failed: planId=$planId, administrationId=$targetAdministrationId, errorType=${ex?.javaClass?.simpleName}, firebaseCode=$code, status=$status"
                if (status == SchoolsLoadDiagnosticStatus.NETWORK_OR_DNS_ERROR) {
                    Log.w(TAG, logMsg)
                } else {
                    Log.e(TAG, logMsg)
                }
                _uiState.update { current ->
                    if (status == SchoolsLoadDiagnosticStatus.NETWORK_OR_DNS_ERROR &&
                        current.availableSchools.isNotEmpty()
                    ) {
                        current.copy(
                            isSchoolsLoading = false,
                            schoolsLoadStatus = SchoolsLoadDiagnosticStatus.LOADED_WITH_RESULTS,
                            schoolsErrorMessage = null,
                            schoolsErrorCode = code,
                            schoolsOfflineNotice = "تعذر تحديث المدارس من الخادم؛ يتم عرض المدارس المحفوظة محليًا (${current.availableSchools.size})."
                        )
                    } else {
                        current.copy(
                            isSchoolsLoading = false,
                            schoolsLoadStatus = status,
                            schoolsErrorMessage = message,
                            schoolsErrorCode = code,
                            schoolsOfflineNotice = null
                        )
                    }
                }
            }
        }
        refreshSchoolsJob = activeJob
    }

    private fun classifySchoolLoadError(
        exception: Throwable?,
        administrationId: String
    ): Triple<SchoolsLoadDiagnosticStatus, String, String> {
        if (exception == null) {
            return Triple(
                SchoolsLoadDiagnosticStatus.UNKNOWN_ERROR,
                "تعذر تحميل مدارس الإدارة ($administrationId) بسبب خطأ غير معروف.",
                "UNKNOWN"
            )
        }
        val causes = generateSequence(exception) { it.cause }.toList()
        val firestoreEx = causes.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
        val networkEx = causes.filterIsInstance<FirebaseNetworkException>().firstOrNull()
        val remoteNetworkEx = causes.filterIsInstance<SchoolRemoteNetworkException>().firstOrNull()
        val remotePermissionEx = causes.filterIsInstance<SchoolRemotePermissionException>().firstOrNull()
        val remoteServerEx = causes.filterIsInstance<SchoolRemoteServerException>().firstOrNull()

        val firebaseCode = firestoreEx?.code?.name
            ?: remoteNetworkEx?.firebaseCode
            ?: remotePermissionEx?.firebaseCode
            ?: remoteServerEx?.firebaseCode
            ?: if (networkEx != null) "FIREBASE_NETWORK_EXCEPTION" else exception.javaClass.simpleName

        return when {
            remoteNetworkEx != null ||
                networkEx != null ||
                firestoreEx?.code == FirebaseFirestoreException.Code.UNAVAILABLE ||
                firestoreEx?.code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> {
                Triple(
                    SchoolsLoadDiagnosticStatus.NETWORK_OR_DNS_ERROR,
                    "فشل الاتصال بالخادم أو تعذر حل اسم النطاق (DNS) أثناء تحميل مدارس الإدارة ($administrationId).",
                    firebaseCode
                )
            }
            remotePermissionEx != null ||
                exception is SecurityException ||
                firestoreEx?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                firestoreEx?.code == FirebaseFirestoreException.Code.UNAUTHENTICATED -> {
                Triple(
                    SchoolsLoadDiagnosticStatus.PERMISSION_DENIED_ERROR,
                    "تم رفض الوصول لقائمة مدارس الإدارة ($administrationId) بسبب الصلاحيات أو حالة الجلسة.",
                    firebaseCode
                )
            }
            else -> {
                Triple(
                    SchoolsLoadDiagnosticStatus.UNKNOWN_ERROR,
                    exception.message ?: "حدث خطأ غير متوقع أثناء تحميل مدارس الإدارة ($administrationId).",
                    firebaseCode
                )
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
        refreshSchools()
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

        if (_uiState.value.availableSchools.isEmpty() ||
            _uiState.value.schoolsErrorMessage != null ||
            _uiState.value.schoolsOfflineNotice != null
        ) {
            refreshSchools()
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

        if (_uiState.value.availableSchools.isEmpty() || _uiState.value.schoolsErrorMessage != null) {
            refreshSchools()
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

    private companion object {
        private const val TAG = "PlanAssignmentsVM"
    }
}
