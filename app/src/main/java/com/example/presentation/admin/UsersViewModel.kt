package com.example.presentation.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.remote.SupervisorCreationDuplicateException
import com.example.data.remote.UserDirectoryNetworkException
import com.example.data.remote.UserDirectoryPermissionException
import com.example.domain.model.Administration
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.usecase.CreateSupervisorUseCase
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshUsersUseCase
import com.example.security.CreateSupervisorRequest
import com.example.security.EmployeeIdAuthMapper
import com.example.security.UserCreationFieldError
import com.example.security.UserCreationValidationResult
import com.example.security.UserCreationValidator
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class UserStatusFilter(val label: String) {
    ALL("جميع الحالات"),
    ACTIVE("نشط"),
    INACTIVE("معطل"),
    APPROVED("معتمد"),
    PENDING_APPROVAL("بانتظار الاعتماد")
}

data class UsersUiState(
    val users: List<User> = emptyList(),
    val administrations: List<Administration> = emptyList(),
    val availableSpecializations: List<String> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isAccessDenied: Boolean = false,
    val searchQuery: String = "",
    val selectedRoleFilter: UserRole? = null,
    val selectedAdministrationFilter: String? = null,
    val selectedSpecializationFilter: String? = null,
    val selectedStatusFilter: UserStatusFilter = UserStatusFilter.ALL,
    val selectedUserForDetail: User? = null,
    val errorMessage: String? = null,
    val successMessage: String? = null,
    val isOfflineCachedNotice: Boolean = false,
    val currentUser: User? = null,
    val isAddDialogVisible: Boolean = false,
    val isCreatingSupervisor: Boolean = false,
    val formEmployeeId: String = "",
    val formFullName: String = "",
    val formAdministrationId: String = "",
    val formSpecialization: String = "",
    val formPhone: String = "",
    val formInitialPassword: String = "",
    val isFormPasswordVisible: Boolean = false,
    val formEmployeeIdError: String? = null,
    val formFullNameError: String? = null,
    val formAdministrationIdError: String? = null,
    val formSpecializationError: String? = null,
    val formPhoneError: String? = null,
    val formPasswordError: String? = null,
    val formSubmissionError: String? = null
) {
    override fun toString(): String =
        "UsersUiState(users=${users.size}, administrations=${administrations.size}, isLoading=$isLoading, isRefreshing=$isRefreshing, isAccessDenied=$isAccessDenied, isAddDialogVisible=$isAddDialogVisible, isCreatingSupervisor=$isCreatingSupervisor, formInitialPassword=[REDACTED])"
}

class UsersViewModel(
    private val getUsersUseCase: GetUsersUseCase,
    private val refreshUsersUseCase: RefreshUsersUseCase,
    private val getAdministrationsUseCase: GetAdministrationsUseCase,
    private val refreshAdministrationsUseCase: RefreshAdministrationsUseCase,
    private val currentUser: User,
    private val initialAdministrationFilter: String? = null,
    private val createSupervisorUseCase: CreateSupervisorUseCase? = null
) : ViewModel() {

    private val lockedAdminFilter: String? =
        if (currentUser.role == UserRole.ADMINISTRATION_MANAGER) {
            currentUser.administrationId
        } else {
            initialAdministrationFilter
        }

    private val lockedRoleFilter: UserRole? =
        if (currentUser.role == UserRole.ADMINISTRATION_MANAGER) {
            UserRole.SUPERVISOR
        } else {
            null
        }

    private val _uiState = MutableStateFlow(
        UsersUiState(
            currentUser = currentUser,
            selectedRoleFilter = lockedRoleFilter,
            selectedAdministrationFilter = lockedAdminFilter,
            isAccessDenied = !isCallerEligible(currentUser),
            errorMessage = if (!isCallerEligible(currentUser)) {
                "ليس لديك صلاحية للوصول إلى دليل المستخدمين."
            } else {
                null
            }
        )
    )
    val uiState: StateFlow<UsersUiState> = _uiState.asStateFlow()

    private var observeUsersJob: Job? = null
    private var observeAdministrationsJob: Job? = null
    private var refreshJob: Job? = null

    init {
        if (isCallerEligible(currentUser)) {
            observeAdministrations()
            observeUsers()
            refresh()
        }
    }

    private fun isCallerEligible(user: User): Boolean {
        return user.isActive &&
            user.isApproved &&
            user.role != UserRole.SUPERVISOR
    }

    private fun canCreateSupervisor(): Boolean {
        return currentUser.role == UserRole.GENERAL_ADMIN &&
            isCallerEligible(currentUser) &&
            !_uiState.value.isAccessDenied
    }

    private fun observeAdministrations() {
        observeAdministrationsJob?.cancel()
        observeAdministrationsJob = viewModelScope.launch {
            getAdministrationsUseCase().collect { list ->
                _uiState.update { it.copy(administrations = list) }
            }
        }
    }

    private fun observeUsers() {
        if (!isCallerEligible(currentUser)) {
            _uiState.update {
                it.copy(
                    users = emptyList(),
                    availableSpecializations = emptyList(),
                    selectedSpecializationFilter = null,
                    selectedStatusFilter = UserStatusFilter.ALL,
                    isAccessDenied = true,
                    selectedUserForDetail = null
                )
            }
            return
        }

        observeUsersJob?.cancel()
        val state = _uiState.value
        val roleFilter = if (currentUser.role == UserRole.ADMINISTRATION_MANAGER) {
            UserRole.SUPERVISOR
        } else {
            state.selectedRoleFilter
        }
        val adminFilter = if (currentUser.role == UserRole.ADMINISTRATION_MANAGER) {
            currentUser.administrationId
        } else {
            state.selectedAdministrationFilter
        }

        observeUsersJob = viewModelScope.launch {
            getUsersUseCase(roleFilter, adminFilter).collect { list ->
                _uiState.update { current ->
                    val visibleUsers = if (current.isAccessDenied) emptyList() else list
                    val specializations = visibleUsers
                        .mapNotNull { it.specialization?.trim()?.takeIf { spec -> spec.isNotEmpty() } }
                        .distinct()
                        .sorted()
                    val activeSpecFilter = current.selectedSpecializationFilter
                        ?.takeIf { visibleUsers.isEmpty() || it in specializations }
                    current.copy(
                        users = visibleUsers,
                        availableSpecializations = specializations,
                        selectedSpecializationFilter = activeSpecFilter
                    )
                }
            }
        }
    }

    fun setRoleFilter(role: UserRole?) {
        if (currentUser.role != UserRole.GENERAL_ADMIN || _uiState.value.isAccessDenied) return
        _uiState.update { it.copy(selectedRoleFilter = role) }
        observeUsers()
    }

    fun setAdministrationFilter(adminId: String?) {
        if (currentUser.role != UserRole.GENERAL_ADMIN || _uiState.value.isAccessDenied) return
        _uiState.update { it.copy(selectedAdministrationFilter = adminId) }
        observeUsers()
    }

    fun setSpecializationFilter(specialization: String?) {
        if (_uiState.value.isAccessDenied) return
        val normalized = specialization?.trim()?.takeIf { it.isNotEmpty() }
        _uiState.update { it.copy(selectedSpecializationFilter = normalized) }
    }

    fun setStatusFilter(status: UserStatusFilter) {
        if (_uiState.value.isAccessDenied) return
        _uiState.update { it.copy(selectedStatusFilter = status) }
    }

    fun onSearchQueryChange(query: String) {
        if (_uiState.value.isAccessDenied) return
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun selectUserForDetail(user: User?) {
        if (_uiState.value.isAccessDenied && user != null) return
        if (user != null && currentUser.role == UserRole.ADMINISTRATION_MANAGER) {
            if (user.role != UserRole.SUPERVISOR || user.administrationId != currentUser.administrationId) {
                return
            }
        }
        _uiState.update { it.copy(selectedUserForDetail = user) }
    }

    fun openAddSupervisorDialog() {
        if (!canCreateSupervisor()) return
        val defaultAdminId = _uiState.value.administrations
            .firstOrNull { it.isActive }
            ?.administrationId
            .orEmpty()
        _uiState.update {
            it.copy(
                isAddDialogVisible = true,
                isCreatingSupervisor = false,
                formEmployeeId = "",
                formFullName = "",
                formAdministrationId = defaultAdminId,
                formSpecialization = "",
                formPhone = "",
                formInitialPassword = "",
                isFormPasswordVisible = false,
                formEmployeeIdError = null,
                formFullNameError = null,
                formAdministrationIdError = null,
                formSpecializationError = null,
                formPhoneError = null,
                formPasswordError = null,
                formSubmissionError = null,
                successMessage = null
            )
        }
    }

    fun closeAddSupervisorDialog() {
        if (_uiState.value.isCreatingSupervisor) return
        _uiState.update {
            it.copy(
                isAddDialogVisible = false,
                formInitialPassword = "",
                isFormPasswordVisible = false,
                formEmployeeIdError = null,
                formFullNameError = null,
                formAdministrationIdError = null,
                formSpecializationError = null,
                formPhoneError = null,
                formPasswordError = null,
                formSubmissionError = null
            )
        }
    }

    fun onFormEmployeeIdChange(value: String) {
        _uiState.update {
            it.copy(
                formEmployeeId = value,
                formEmployeeIdError = null,
                formSubmissionError = null
            )
        }
    }

    fun onFormFullNameChange(value: String) {
        _uiState.update {
            it.copy(
                formFullName = value,
                formFullNameError = null,
                formSubmissionError = null
            )
        }
    }

    fun onFormAdministrationChange(administrationId: String) {
        _uiState.update {
            it.copy(
                formAdministrationId = administrationId,
                formAdministrationIdError = null,
                formSubmissionError = null
            )
        }
    }

    fun onFormSpecializationChange(value: String) {
        _uiState.update {
            it.copy(
                formSpecialization = value,
                formSpecializationError = null,
                formSubmissionError = null
            )
        }
    }

    fun onFormPhoneChange(value: String) {
        _uiState.update {
            it.copy(
                formPhone = value,
                formPhoneError = null,
                formSubmissionError = null
            )
        }
    }

    fun onFormPasswordChange(value: String) {
        _uiState.update {
            it.copy(
                formInitialPassword = value,
                formPasswordError = null,
                formSubmissionError = null
            )
        }
    }

    fun onToggleFormPasswordVisibility() {
        _uiState.update { it.copy(isFormPasswordVisible = !it.isFormPasswordVisible) }
    }

    fun submitCreateSupervisor() {
        if (!canCreateSupervisor()) {
            _uiState.update {
                it.copy(formSubmissionError = "فقط المدير العام يملك صلاحية إضافة موجه جديد.")
            }
            return
        }

        val current = _uiState.value
        if (current.isCreatingSupervisor) return

        val useCase = createSupervisorUseCase
        if (useCase == null) {
            _uiState.update {
                it.copy(formSubmissionError = "خدمة إنشاء الموجهين غير متاحة حاليًا.")
            }
            return
        }

        val request = CreateSupervisorRequest(
            employeeId = current.formEmployeeId,
            fullName = current.formFullName,
            administrationId = current.formAdministrationId,
            specialization = current.formSpecialization,
            phone = current.formPhone,
            initialPassword = current.formInitialPassword
        )

        val activeAdminIds = current.administrations
            .filter { it.isActive }
            .map { it.administrationId }
            .toSet()

        val validation = UserCreationValidator.validate(
            request = request,
            validActiveAdministrationIds = if (current.administrations.isNotEmpty()) activeAdminIds else null
        )

        if (validation is UserCreationValidationResult.Invalid) {
            _uiState.update {
                it.copy(
                    formEmployeeIdError = validation.fieldErrors[UserCreationFieldError.INVALID_EMPLOYEE_ID],
                    formFullNameError = validation.fieldErrors[UserCreationFieldError.INVALID_FULL_NAME],
                    formAdministrationIdError = validation.fieldErrors[UserCreationFieldError.INVALID_ADMINISTRATION_ID],
                    formSpecializationError = validation.fieldErrors[UserCreationFieldError.INVALID_SPECIALIZATION],
                    formPhoneError = validation.fieldErrors[UserCreationFieldError.INVALID_PHONE],
                    formPasswordError = validation.fieldErrors[UserCreationFieldError.INVALID_PASSWORD],
                    formSubmissionError = validation.message
                )
            }
            return
        }

        val validated = (validation as UserCreationValidationResult.Valid).input
        val duplicateInLoadedUsers = current.users.any {
            EmployeeIdAuthMapper.normalize(it.employeeId) == validated.employeeId
        }
        if (duplicateInLoadedUsers) {
            val dupMsg = "الرقم الوظيفي مسجل مسبقًا في النظام؛ لا يمكن تكراره."
            _uiState.update {
                it.copy(
                    formEmployeeIdError = dupMsg,
                    formSubmissionError = dupMsg
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                isCreatingSupervisor = true,
                formEmployeeIdError = null,
                formFullNameError = null,
                formAdministrationIdError = null,
                formSpecializationError = null,
                formPhoneError = null,
                formPasswordError = null,
                formSubmissionError = null,
                successMessage = null
            )
        }

        viewModelScope.launch {
            val result = useCase(request)
            if (result.isSuccess) {
                val created = result.getOrThrow()
                _uiState.update {
                    it.copy(
                        isCreatingSupervisor = false,
                        isAddDialogVisible = false,
                        formEmployeeId = "",
                        formFullName = "",
                        formAdministrationId = "",
                        formSpecialization = "",
                        formPhone = "",
                        formInitialPassword = "",
                        isFormPasswordVisible = false,
                        formSubmissionError = null,
                        errorMessage = null,
                        successMessage = "تم إنشاء حساب الموجه (${created.fullName}) بنجاح وهو بانتظار الاعتماد الإداري."
                    )
                }
                refresh()
            } else {
                val error = result.exceptionOrNull()
                val msg = error?.message ?: "تعذر إنشاء حساب الموجه حاليًا."
                _uiState.update {
                    it.copy(
                        isCreatingSupervisor = false,
                        formEmployeeIdError = if (error is SupervisorCreationDuplicateException) msg else null,
                        formSubmissionError = msg
                    )
                }
            }
        }
    }

    fun refresh() {
        if (!isCallerEligible(currentUser)) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isRefreshing = false,
                    isAccessDenied = true,
                    users = emptyList(),
                    selectedUserForDetail = null,
                    isOfflineCachedNotice = false,
                    errorMessage = "ليس لديك صلاحية للوصول إلى دليل المستخدمين."
                )
            }
            return
        }

        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRefreshing = true,
                    isLoading = it.users.isEmpty(),
                    errorMessage = null,
                    isOfflineCachedNotice = false
                )
            }

            val usersResult = refreshUsersUseCase()
            if (usersResult.isSuccess) {
                refreshAdministrationsUseCase()
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        isAccessDenied = false,
                        isOfflineCachedNotice = false,
                        errorMessage = null
                    )
                }
            } else {
                val error = usersResult.exceptionOrNull()
                when (error) {
                    is UserDirectoryPermissionException, is SecurityException -> {
                        observeUsersJob?.cancel()
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                isAccessDenied = true,
                                users = emptyList(),
                                availableSpecializations = emptyList(),
                                selectedSpecializationFilter = null,
                                selectedStatusFilter = UserStatusFilter.ALL,
                                selectedUserForDetail = null,
                                isAddDialogVisible = false,
                                formInitialPassword = "",
                                isOfflineCachedNotice = false,
                                errorMessage = error.message ?: "ليس لديك صلاحية للوصول إلى دليل المستخدمين."
                            )
                        }
                    }
                    is UserDirectoryNetworkException -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                isAccessDenied = false,
                                isOfflineCachedNotice = true,
                                errorMessage = error.message
                            )
                        }
                    }
                    else -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                isAccessDenied = false,
                                isOfflineCachedNotice = false,
                                errorMessage = error?.message ?: "تعذر تحديث دليل المستخدمين من الخادم حاليًا."
                            )
                        }
                    }
                }
            }
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun clearSuccessMessage() {
        _uiState.update { it.copy(successMessage = null) }
    }
}
