package com.example.presentation.supervisor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.PlanAssignment
import com.example.domain.model.School
import com.example.domain.model.User
import com.example.domain.model.Visit
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.SaveVisitResult
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.GetVisitsUseCase
import com.example.domain.usecase.ObservePlanAssignmentsUseCase
import com.example.domain.usecase.RefreshPlanAssignmentsUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.SaveVisitUseCase
import com.example.domain.usecase.SyncVisitsUseCase
import com.example.domain.usecase.RetryVisitSyncUseCase
import com.example.data.repository.VisitSyncEngineResult
import com.example.security.PlanValidator
import com.example.security.VisitValidator
import com.example.service.LocationErrorReason
import com.example.service.LocationResult
import com.example.service.LocationService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

enum class GpsAcquisitionStatus {
    IDLE,
    ACQUIRING,
    SUCCESS,
    PERMISSION_DENIED,
    GPS_DISABLED,
    FAILED
}

data class SupervisorVisitsUiState(
    val currentUser: User,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null,
    val successMessage: String? = null,
    val availableSchools: List<School> = emptyList(),
    val assignments: List<PlanAssignment> = emptyList(),
    val visits: List<Visit> = emptyList(),
    val selectedSubTab: Int = 0, // 0: التكليفات القائمة, 1: الزيارات المسجلة
    val searchQuery: String = "",
    val schoolFilter: String? = null,
    // Record Visit Dialog Form
    val isRecordVisitDialogVisible: Boolean = false,
    val recordVisitId: String = "",
    val recordSchoolId: String = "",
    val recordSchoolName: String = "",
    val recordAssignmentId: String = "",
    val recordPlanId: String = "",
    val recordTargetDateMillis: Long = 0L,
    val recordVisitDateMillis: Long = System.currentTimeMillis(),
    val recordNotes: String = "",
    val recordIsExempted: Boolean = false,
    val recordFormError: String? = null,
    val isRecordSubmitting: Boolean = false,
    // GPS State
    val gpsStatus: GpsAcquisitionStatus = GpsAcquisitionStatus.IDLE,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val accuracyMeters: Float? = null,
    val googleMapsUrl: String? = null,
    val gpsErrorMessage: String? = null,
    // Detail Dialog
    val selectedVisitForDetails: Visit? = null
)

class SupervisorVisitsViewModel(
    private val getSchoolsUseCase: GetSchoolsUseCase,
    private val refreshSchoolsUseCase: RefreshSchoolsUseCase,
    private val observePlanAssignmentsUseCase: ObservePlanAssignmentsUseCase,
    private val refreshPlanAssignmentsUseCase: RefreshPlanAssignmentsUseCase,
    private val getVisitsUseCase: GetVisitsUseCase,
    private val saveVisitUseCase: SaveVisitUseCase,
    private val syncVisitsUseCase: SyncVisitsUseCase? = null,
    private val retryVisitSyncUseCase: RetryVisitSyncUseCase? = null,
    private val locationService: LocationService,
    private val currentUser: User
) : ViewModel() {

    private val _uiState = MutableStateFlow(SupervisorVisitsUiState(currentUser = currentUser))
    val uiState: StateFlow<SupervisorVisitsUiState> = _uiState.asStateFlow()

    private var observeSchoolsJob: Job? = null
    private var observeAssignmentsJob: Job? = null
    private var observeVisitsJob: Job? = null
    private var refreshJob: Job? = null
    private val actionMutex = Mutex()

    init {
        observeSchools()
        observeAssignments()
        observeVisits()
        refresh()
        syncVisits()
    }

    fun syncVisits() {
        if (syncVisitsUseCase == null) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, errorMessage = null) }
            try {
                val res = syncVisitsUseCase.invoke()
                when (res) {
                    is VisitSyncEngineResult.Success -> {
                        _uiState.update {
                            it.copy(
                                isRefreshing = false,
                                successMessage = if (res.syncedCount > 0) "تمت مزامنة ${res.syncedCount} زيارة بنجاح مع الخادم." else null
                            )
                        }
                    }
                    is VisitSyncEngineResult.Unauthenticated -> {
                        _uiState.update {
                            it.copy(
                                isRefreshing = false,
                                errorMessage = "انتهت صلاحية الجلسة؛ يرجى تسجيل الدخول مجددًا لمزامنة الزيارات."
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isRefreshing = false,
                        errorMessage = e.message ?: "حدث خطأ أثناء مزامنة الزيارات."
                    )
                }
            }
        }
    }

    fun retryVisit(visitId: String) {
        if (retryVisitSyncUseCase == null) return
        viewModelScope.launch {
            try {
                retryVisitSyncUseCase.invoke(visitId)
                syncVisits()
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "تعذر إعادة محاولة المزامنة.") }
            }
        }
    }

    private fun observeSchools() {
        observeSchoolsJob?.cancel()
        val targetAdmin = currentUser.administrationId.trim()
        observeSchoolsJob = viewModelScope.launch {
            getSchoolsUseCase(targetAdmin).collect { list ->
                val filtered = list.filter {
                    it.isActive && it.administrationId.trim() == targetAdmin
                }
                _uiState.update { it.copy(availableSchools = filtered) }
            }
        }
    }

    private fun observeAssignments() {
        observeAssignmentsJob?.cancel()
        val targetAdmin = currentUser.administrationId.trim()
        val targetSupervisor = currentUser.employeeId.trim()
        observeAssignmentsJob = viewModelScope.launch {
            observePlanAssignmentsUseCase(
                administrationId = targetAdmin,
                supervisorId = targetSupervisor
            ).collect { list ->
                val filtered = list.filter {
                    it.administrationId?.trim() == targetAdmin &&
                        it.supervisorId?.trim() == targetSupervisor
                }
                _uiState.update { it.copy(assignments = filtered) }
            }
        }
    }

    private fun observeVisits() {
        observeVisitsJob?.cancel()
        val targetSupervisor = currentUser.employeeId.trim()
        val targetAdmin = currentUser.administrationId.trim()
        observeVisitsJob = viewModelScope.launch {
            getVisitsUseCase().collect { list ->
                val filtered = list.filter {
                    it.employeeId.trim() == targetSupervisor &&
                        it.administrationId.trim() == targetAdmin
                }
                _uiState.update { it.copy(visits = filtered) }
            }
        }
    }

    fun refresh() {
        refreshJob?.cancel()
        val activeJob = viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, errorMessage = null) }
            val targetAdmin = currentUser.administrationId.trim()
            val targetSupervisor = currentUser.employeeId.trim()

            val schoolsRes = try {
                refreshSchoolsUseCase(targetAdmin)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }

            val asgRes = try {
                refreshPlanAssignmentsUseCase(
                    administrationId = targetAdmin,
                    supervisorId = targetSupervisor
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }

            if (coroutineContext[Job]?.isActive == true) {
                val hasError = schoolsRes.isFailure || asgRes.isFailure
                val errorMsg = if (hasError) {
                    val ex = schoolsRes.exceptionOrNull() ?: asgRes.exceptionOrNull()
                    ex?.message ?: "تعذر تحديث البيانات من الخادم؛ يتم عرض البيانات المحفوظة محليًا."
                } else null

                _uiState.update {
                    it.copy(
                        isRefreshing = false,
                        errorMessage = errorMsg
                    )
                }
            }
        }
        refreshJob = activeJob
    }

    fun onSubTabSelected(tabIndex: Int) {
        _uiState.update { it.copy(selectedSubTab = tabIndex) }
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun onSchoolFilterChange(schoolId: String?) {
        _uiState.update { it.copy(schoolFilter = schoolId) }
    }

    // --- Record Visit Form Actions ---

    fun openRecordVisitDialog(assignment: PlanAssignment? = null, schoolId: String? = null) {
        val state = _uiState.value
        val generatedVisitId = VisitValidator.generateVisitId()

        val defaultSchoolId = assignment?.schoolId
            ?: schoolId
            ?: state.availableSchools.firstOrNull()?.schoolId.orEmpty()
        val defaultSchool = state.availableSchools.firstOrNull { it.schoolId == defaultSchoolId }
        val defaultSchoolName = defaultSchool?.name ?: defaultSchoolId

        val eligibleAssignments = state.assignments.filter {
            it.schoolId == defaultSchoolId && VisitValidator.isAssignmentEligibleForVisit(it.status)
        }
        val defaultAssignment = assignment
            ?: eligibleAssignments.firstOrNull()

        _uiState.update {
            it.copy(
                isRecordVisitDialogVisible = true,
                recordVisitId = generatedVisitId,
                recordSchoolId = defaultSchoolId,
                recordSchoolName = defaultSchoolName,
                recordAssignmentId = defaultAssignment?.assignmentId.orEmpty(),
                recordPlanId = defaultAssignment?.planId.orEmpty(),
                recordTargetDateMillis = defaultAssignment?.targetDate ?: 0L,
                recordVisitDateMillis = System.currentTimeMillis(),
                recordNotes = "",
                recordIsExempted = false,
                recordFormError = null,
                isRecordSubmitting = false,
                gpsStatus = GpsAcquisitionStatus.IDLE,
                latitude = null,
                longitude = null,
                accuracyMeters = null,
                googleMapsUrl = null,
                gpsErrorMessage = null
            )
        }
    }

    fun closeRecordVisitDialog() {
        _uiState.update {
            it.copy(
                isRecordVisitDialogVisible = false,
                recordFormError = null,
                isRecordSubmitting = false
            )
        }
    }

    fun onSchoolSelected(schoolId: String) {
        val state = _uiState.value
        val school = state.availableSchools.firstOrNull { it.schoolId == schoolId }
        val schoolName = school?.name ?: schoolId

        val openAssignments = state.assignments.filter {
            it.schoolId == schoolId && VisitValidator.isAssignmentEligibleForVisit(it.status)
        }
        val matchedAssignment = openAssignments.firstOrNull()

        _uiState.update {
            it.copy(
                recordSchoolId = schoolId,
                recordSchoolName = schoolName,
                recordAssignmentId = matchedAssignment?.assignmentId.orEmpty(),
                recordPlanId = matchedAssignment?.planId.orEmpty(),
                recordTargetDateMillis = matchedAssignment?.targetDate ?: 0L,
                recordFormError = if (matchedAssignment == null) {
                    "لا يوجد تكليف زيارة مفتوح مسجل لهذه المدرسة حاليًا."
                } else null
            )
        }
    }

    fun onAssignmentSelected(assignmentId: String) {
        val state = _uiState.value
        val asg = state.assignments.firstOrNull { it.assignmentId == assignmentId } ?: return
        _uiState.update {
            it.copy(
                recordAssignmentId = asg.assignmentId,
                recordPlanId = asg.planId,
                recordTargetDateMillis = asg.targetDate,
                recordFormError = null
            )
        }
    }

    fun onNotesChange(notes: String) {
        if (notes.length <= 2000) {
            _uiState.update { it.copy(recordNotes = notes) }
        }
    }

    fun onVisitDateChange(millis: Long) {
        if (millis > 0L) {
            _uiState.update { it.copy(recordVisitDateMillis = millis) }
        }
    }

    fun onIsExemptedChange(exempted: Boolean) {
        _uiState.update { it.copy(recordIsExempted = exempted) }
    }

    fun acquireGpsLocation() {
        if (!locationService.hasLocationPermission()) {
            _uiState.update {
                it.copy(
                    gpsStatus = GpsAcquisitionStatus.PERMISSION_DENIED,
                    gpsErrorMessage = "صلاحية الموقع الجغرافي (GPS) غير ممنوحة. يرجى السماح للتطبيق بالوصول للموقع.",
                    latitude = null,
                    longitude = null,
                    accuracyMeters = null,
                    googleMapsUrl = null
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                gpsStatus = GpsAcquisitionStatus.ACQUIRING,
                gpsErrorMessage = null
            )
        }

        viewModelScope.launch {
            val result = locationService.getCurrentLocation()
            _uiState.update { current ->
                when (result) {
                    is LocationResult.Success -> {
                        val mapsUrl = VisitValidator.buildGoogleMapsUrl(
                            latitude = result.latitude,
                            longitude = result.longitude
                        )
                        current.copy(
                            gpsStatus = GpsAcquisitionStatus.SUCCESS,
                            latitude = result.latitude,
                            longitude = result.longitude,
                            accuracyMeters = result.accuracyMeters,
                            googleMapsUrl = mapsUrl,
                            gpsErrorMessage = null,
                            recordFormError = null
                        )
                    }
                    is LocationResult.Error -> {
                        val status = when (result.reason) {
                            LocationErrorReason.PERMISSION_DENIED -> GpsAcquisitionStatus.PERMISSION_DENIED
                            LocationErrorReason.GPS_DISABLED -> GpsAcquisitionStatus.GPS_DISABLED
                            LocationErrorReason.TIMEOUT, LocationErrorReason.LOCATION_UNAVAILABLE -> GpsAcquisitionStatus.FAILED
                        }
                        current.copy(
                            gpsStatus = status,
                            gpsErrorMessage = result.message,
                            latitude = null,
                            longitude = null,
                            accuracyMeters = null,
                            googleMapsUrl = null
                        )
                    }
                }
            }
        }
    }

    fun onPermissionDenied() {
        _uiState.update {
            it.copy(
                gpsStatus = GpsAcquisitionStatus.PERMISSION_DENIED,
                gpsErrorMessage = "تم رفض إذن الوصول إلى الموقع الجغرافي. يرجى تفعيل الصلاحية للمتابعة.",
                latitude = null,
                longitude = null,
                accuracyMeters = null,
                googleMapsUrl = null
            )
        }
    }

    fun submitVisit() {
        val state = _uiState.value
        val visitId = state.recordVisitId.trim()
        val schoolId = state.recordSchoolId.trim()
        val schoolName = state.recordSchoolName.trim()
        val assignmentId = state.recordAssignmentId.trim()
        val planId = state.recordPlanId.trim()
        val visitDate = state.recordVisitDateMillis
        val lat = state.latitude
        val lng = state.longitude
        val acc = state.accuracyMeters

        if (!VisitValidator.isValidVisitId(visitId)) {
            _uiState.update { it.copy(recordFormError = "معرّف الزيارة غير صالح.") }
            return
        }
        if (schoolId.isBlank()) {
            _uiState.update { it.copy(recordFormError = "يرجى اختيار المدرسة أو المعهد المزار.") }
            return
        }
        if (assignmentId.isBlank() || planId.isBlank()) {
            _uiState.update { it.copy(recordFormError = "يرجى اختيار التكليف المرتبط بالزيارة.") }
            return
        }
        if (lat == null || lng == null || acc == null) {
            _uiState.update { it.copy(recordFormError = "يجب تحديد الموقع الفعلي عبر GPS بنجاح قبل حفظ الزيارة.") }
            return
        }
        if (visitDate <= 0L) {
            _uiState.update { it.copy(recordFormError = "تاريخ الزيارة غير صالح.") }
            return
        }

        val assignment = state.assignments.firstOrNull { it.assignmentId == assignmentId }
        val assignmentStatus = assignment?.status

        val mapsUrl = state.googleMapsUrl ?: VisitValidator.buildGoogleMapsUrl(lat, lng)

        val visitToSave = Visit.createNew(
            visitId = visitId,
            uid = currentUser.uid,
            employeeId = currentUser.employeeId,
            supervisorName = currentUser.fullName,
            administrationId = currentUser.administrationId,
            schoolId = schoolId,
            schoolName = schoolName,
            planId = planId,
            assignmentId = assignmentId,
            visitDate = visitDate,
            latitude = lat,
            longitude = lng,
            gpsAccuracyMeters = acc,
            googleMapsUrl = mapsUrl,
            notes = state.recordNotes.trim(),
            isExempted = state.recordIsExempted,
            createdAt = System.currentTimeMillis(),
            syncStatus = VisitSyncStatus.LOCAL_ONLY
        )

        viewModelScope.launch {
            if (!actionMutex.tryLock()) return@launch
            try {
                _uiState.update { it.copy(isRecordSubmitting = true, recordFormError = null) }
                val result = saveVisitUseCase(visitToSave, assignmentStatus)
                when (result) {
                    is SaveVisitResult.Success -> {
                        _uiState.update {
                            it.copy(
                                isRecordVisitDialogVisible = false,
                                isRecordSubmitting = false,
                                successMessage = "تم حفظ الزيارة الميدانية بنجاح محليًا.",
                                recordFormError = null
                            )
                        }
                    }
                    is SaveVisitResult.Rejected -> {
                        _uiState.update {
                            it.copy(
                                isRecordSubmitting = false,
                                recordFormError = result.message
                            )
                        }
                    }
                }
            } finally {
                actionMutex.unlock()
            }
        }
    }

    fun selectVisitForDetails(visit: Visit?) {
        _uiState.update { it.copy(selectedVisitForDetails = visit) }
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, successMessage = null) }
    }
}
