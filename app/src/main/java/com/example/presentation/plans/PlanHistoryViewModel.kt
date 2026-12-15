package com.example.presentation.plans

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.remote.PlanRemoteNetworkException
import com.example.data.remote.PlanRemotePermissionException
import com.example.domain.model.PlanHistory
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.usecase.ObservePlanHistoryUseCase
import com.example.domain.usecase.RefreshPlanHistoryUseCase
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PlanHistoryUiState(
    val currentUser: User,
    val planId: String,
    val planAdministrationId: String,
    val historyEntries: List<PlanHistory> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isAccessDenied: Boolean = false,
    val errorMessage: String? = null,
    val searchQuery: String = ""
)

class PlanHistoryViewModel(
    private val observePlanHistoryUseCase: ObservePlanHistoryUseCase,
    private val refreshPlanHistoryUseCase: RefreshPlanHistoryUseCase,
    private val currentUser: User,
    val planId: String,
    val planAdministrationId: String
) : ViewModel() {

    private val isDenied: Boolean = when (currentUser.role) {
        UserRole.SUPERVISOR -> true
        UserRole.ADMINISTRATION_MANAGER -> planAdministrationId != currentUser.administrationId
        UserRole.GENERAL_ADMIN -> false
    }

    private val _uiState = MutableStateFlow(
        PlanHistoryUiState(
            currentUser = currentUser,
            planId = planId,
            planAdministrationId = planAdministrationId,
            isAccessDenied = isDenied,
            errorMessage = if (isDenied) {
                if (currentUser.role == UserRole.SUPERVISOR) {
                    "الموجه لا يملك صلاحية الاطلاع على سجل تغييرات الخطط الشهرية."
                } else {
                    "مدير الإدارة لا يملك صلاحية عرض سجل تغييرات خطة تتبع إدارة تعليمية أخرى."
                }
            } else null
        )
    )
    val uiState: StateFlow<PlanHistoryUiState> = _uiState.asStateFlow()

    private var observeJob: Job? = null
    private var refreshJob: Job? = null

    init {
        if (!isDenied) {
            observeHistory()
            refresh()
        }
    }

    private fun observeHistory() {
        if (isDenied) return
        observeJob?.cancel()
        observeJob = viewModelScope.launch {
            observePlanHistoryUseCase(planId = planId, administrationId = planAdministrationId).collect { list ->
                _uiState.update { current ->
                    current.copy(
                        historyEntries = if (current.isAccessDenied) emptyList() else list
                    )
                }
            }
        }
    }

    fun refresh() {
        if (isDenied) return
        refreshJob?.cancel()
        val activeJob = viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, errorMessage = null) }
            val result = refreshPlanHistoryUseCase(planId = planId, administrationId = planAdministrationId)

            if (coroutineContext[Job]?.isActive == true) {
                if (result.isFailure) {
                    val ex = result.exceptionOrNull()
                    val msg = when (ex) {
                        is PlanRemoteNetworkException -> "تعذر الاتصال بالخادم؛ يتم عرض السجلات المحفوظة محليًا."
                        is PlanRemotePermissionException -> ex.message ?: "ليس لديك صلاحية لعرض هذا السجل."
                        else -> ex?.message ?: "حدث خطأ أثناء تحديث سجل التغييرات من الخادم."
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

    fun clearError() {
        if (!isDenied) {
            _uiState.update { it.copy(errorMessage = null) }
        }
    }
}
