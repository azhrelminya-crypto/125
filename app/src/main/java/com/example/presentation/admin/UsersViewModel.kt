package com.example.presentation.admin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.remote.UserDirectoryNetworkException
import com.example.data.remote.UserDirectoryPermissionException
import com.example.domain.model.Administration
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshUsersUseCase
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
    val isOfflineCachedNotice: Boolean = false,
    val currentUser: User? = null
)

class UsersViewModel(
    private val getUsersUseCase: GetUsersUseCase,
    private val refreshUsersUseCase: RefreshUsersUseCase,
    private val getAdministrationsUseCase: GetAdministrationsUseCase,
    private val refreshAdministrationsUseCase: RefreshAdministrationsUseCase,
    private val currentUser: User,
    private val initialAdministrationFilter: String? = null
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
}
