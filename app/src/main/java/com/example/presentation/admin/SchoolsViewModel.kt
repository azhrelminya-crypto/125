package com.example.presentation.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.model.Administration
import com.example.domain.model.School
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.SaveSchoolUseCase
import com.example.security.SchoolValidationError
import com.example.security.SchoolValidationResult
import com.example.security.SchoolValidator
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SchoolsUiState(
    val schools: List<School> = emptyList(),
    val administrations: List<Administration> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val searchQuery: String = "",
    val selectedAdministrationFilter: String? = null,
    val errorMessage: String? = null,
    val successMessage: String? = null,
    val isDialogVisible: Boolean = false,
    val isEditing: Boolean = false,
    val dialogSchoolId: String = "",
    val dialogName: String = "",
    val dialogType: String = "SCHOOL", // SCHOOL or INSTITUTE
    val dialogAdministrationId: String = "",
    val dialogAddress: String = "",
    val dialogLatitude: String = "30.0444",
    val dialogLongitude: String = "31.2357",
    val dialogIsActive: Boolean = true,
    val schoolIdError: String? = null,
    val nameError: String? = null,
    val administrationIdError: String? = null
)

class SchoolsViewModel(
    private val getSchoolsUseCase: GetSchoolsUseCase,
    private val refreshSchoolsUseCase: RefreshSchoolsUseCase,
    private val saveSchoolUseCase: SaveSchoolUseCase,
    private val getAdministrationsUseCase: GetAdministrationsUseCase,
    private val refreshAdministrationsUseCase: RefreshAdministrationsUseCase,
    private val initialAdministrationFilter: String? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(SchoolsUiState(selectedAdministrationFilter = initialAdministrationFilter))
    val uiState: StateFlow<SchoolsUiState> = _uiState.asStateFlow()

    private var observeSchoolsJob: Job? = null

    init {
        observeAdministrations()
        observeSchools()
        refresh()
    }

    private fun observeAdministrations() {
        viewModelScope.launch {
            getAdministrationsUseCase().collect { list ->
                _uiState.update { it.copy(administrations = list) }
            }
        }
    }

    private fun observeSchools() {
        observeSchoolsJob?.cancel()
        val filter = _uiState.value.selectedAdministrationFilter
        observeSchoolsJob = viewModelScope.launch {
            getSchoolsUseCase(filter).collect { list ->
                _uiState.update { it.copy(schools = list) }
            }
        }
    }

    fun setAdministrationFilter(adminId: String?) {
        _uiState.update { it.copy(selectedAdministrationFilter = adminId) }
        observeSchools()
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, errorMessage = null) }
            val filter = _uiState.value.selectedAdministrationFilter
            val schoolsResult = refreshSchoolsUseCase(filter)
            val adminsResult = refreshAdministrationsUseCase()
            _uiState.update {
                it.copy(
                    isRefreshing = false,
                    errorMessage = schoolsResult.exceptionOrNull()?.message
                        ?: adminsResult.exceptionOrNull()?.message
                )
            }
        }
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun openAddDialog(defaultAdminId: String? = null) {
        val defaultAdmin = defaultAdminId
            ?: _uiState.value.administrations.firstOrNull { it.isActive }?.administrationId
            ?: _uiState.value.administrations.firstOrNull()?.administrationId
            ?: ""
        _uiState.update {
            it.copy(
                isDialogVisible = true,
                isEditing = false,
                dialogSchoolId = "",
                dialogName = "",
                dialogType = "SCHOOL",
                dialogAdministrationId = defaultAdmin,
                dialogAddress = "",
                dialogLatitude = "30.0444",
                dialogLongitude = "31.2357",
                dialogIsActive = true,
                schoolIdError = null,
                nameError = null,
                administrationIdError = null,
                errorMessage = null,
                successMessage = null
            )
        }
    }

    fun openEditDialog(school: School) {
        _uiState.update {
            it.copy(
                isDialogVisible = true,
                isEditing = true,
                dialogSchoolId = school.schoolId,
                dialogName = school.name,
                dialogType = school.type,
                dialogAdministrationId = school.administrationId,
                dialogAddress = school.address,
                dialogLatitude = school.latitude.toString(),
                dialogLongitude = school.longitude.toString(),
                dialogIsActive = school.isActive,
                schoolIdError = null,
                nameError = null,
                administrationIdError = null,
                errorMessage = null,
                successMessage = null
            )
        }
    }

    fun closeDialog() {
        _uiState.update { it.copy(isDialogVisible = false, errorMessage = null) }
    }

    fun onDialogSchoolIdChange(value: String) {
        _uiState.update { it.copy(dialogSchoolId = value, schoolIdError = null, errorMessage = null) }
    }

    fun onDialogNameChange(value: String) {
        _uiState.update { it.copy(dialogName = value, nameError = null, errorMessage = null) }
    }

    fun onDialogTypeChange(value: String) {
        _uiState.update { it.copy(dialogType = value, errorMessage = null) }
    }

    fun onDialogAdministrationIdChange(value: String) {
        _uiState.update { it.copy(dialogAdministrationId = value, administrationIdError = null, errorMessage = null) }
    }

    fun onDialogAddressChange(value: String) {
        _uiState.update { it.copy(dialogAddress = value, errorMessage = null) }
    }

    fun onDialogLatitudeChange(value: String) {
        _uiState.update { it.copy(dialogLatitude = value, errorMessage = null) }
    }

    fun onDialogLongitudeChange(value: String) {
        _uiState.update { it.copy(dialogLongitude = value, errorMessage = null) }
    }

    fun onDialogActiveChange(active: Boolean) {
        _uiState.update { it.copy(dialogIsActive = active, errorMessage = null) }
    }

    fun saveSchool() {
        val current = _uiState.value
        val lat = if (current.dialogLatitude.isBlank()) 0.0 else current.dialogLatitude.trim().toDoubleOrNull() ?: Double.NaN
        val lng = if (current.dialogLongitude.isBlank()) 0.0 else current.dialogLongitude.trim().toDoubleOrNull() ?: Double.NaN

        val validation = SchoolValidator.validate(
            schoolId = current.dialogSchoolId,
            name = current.dialogName,
            type = current.dialogType,
            administrationId = current.dialogAdministrationId,
            address = current.dialogAddress,
            latitude = lat,
            longitude = lng
        )

        if (validation is SchoolValidationResult.Invalid) {
            val idErr = if (validation.errors.contains(SchoolValidationError.INVALID_ID)) "معرّف غير صالح" else null
            val nameErr = if (validation.errors.contains(SchoolValidationError.INVALID_NAME)) "اسم غير صالح" else null
            val adminErr = if (validation.errors.contains(SchoolValidationError.INVALID_ADMINISTRATION_ID)) "إدارة غير صالحة" else null
            _uiState.update {
                it.copy(
                    schoolIdError = idErr,
                    nameError = nameErr,
                    administrationIdError = adminErr,
                    errorMessage = validation.message
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, successMessage = null) }
            val school = School(
                schoolId = current.dialogSchoolId.trim(),
                name = current.dialogName.trim(),
                type = current.dialogType,
                administrationId = current.dialogAdministrationId.trim(),
                address = current.dialogAddress.trim(),
                latitude = lat,
                longitude = lng,
                isActive = current.dialogIsActive
            )
            val result = saveSchoolUseCase(school, isNew = !current.isEditing)
            if (result.isSuccess) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isDialogVisible = false,
                        successMessage = if (current.isEditing) "تم تعديل المدرسة بنجاح." else "تمت إضافة المدرسة بنجاح."
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = result.exceptionOrNull()?.message ?: "حدث خطأ أثناء حفظ المدرسة."
                    )
                }
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, successMessage = null) }
    }
}
