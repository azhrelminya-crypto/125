package com.example.presentation.plans

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.di.AppContainer
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.UserRole

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MonthlyPlansTabContent(
    viewModel: MonthlyPlansViewModel,
    appContainer: AppContainer,
    canSelectAdministration: Boolean,
    canCreateAndEdit: Boolean
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    when (uiState.currentViewMode) {
        PlanViewMode.ASSIGNMENTS -> {
            val activePlan = uiState.activePlanForSubView
            if (activePlan != null) {
                val assignmentsViewModel: PlanAssignmentsViewModel = viewModel(
                    key = "asg_${activePlan.planId}_${uiState.currentUser.uid}",
                    factory = viewModelFactory {
                        initializer {
                            PlanAssignmentsViewModel(
                                observePlanAssignmentsUseCase = appContainer.observePlanAssignmentsUseCase,
                                fetchPlanAssignmentsForPlanUseCase = appContainer.fetchPlanAssignmentsForPlanUseCase,
                                createPlanAssignmentUseCase = appContainer.createPlanAssignmentUseCase,
                                updatePlanAssignmentUseCase = appContainer.updatePlanAssignmentUseCase,
                                getSchoolsUseCase = appContainer.getSchoolsUseCase,
                                currentUser = uiState.currentUser,
                                planId = activePlan.planId,
                                planAdministrationId = activePlan.administrationId,
                                planSupervisorId = activePlan.supervisorId,
                                planMonth = activePlan.month,
                                planYear = activePlan.year,
                                planStatus = activePlan.status,
                                refreshSchoolsUseCase = appContainer.refreshSchoolsUseCase
                            )
                        }
                    }
                )
                val asgUiState by assignmentsViewModel.uiState.collectAsStateWithLifecycle()

                PlanAssignmentsView(
                    uiState = asgUiState,
                    onBackClick = viewModel::navigateBackToPlansList,
                    onRefresh = assignmentsViewModel::refresh,
                    onRetryLoadSchools = assignmentsViewModel::refreshSchools,
                    onSearchQueryChange = assignmentsViewModel::onSearchQueryChange,
                    onStatusFilterChange = assignmentsViewModel::setStatusFilter,
                    onAssignmentClick = assignmentsViewModel::selectAssignmentForDetail,
                    onOpenCreateDialog = assignmentsViewModel::openCreateDialog,
                    onOpenEditDialog = assignmentsViewModel::openEditDialog,
                    onDismissCreateDialog = assignmentsViewModel::closeCreateDialog,
                    onCreateSchoolChange = assignmentsViewModel::onCreateSchoolIdChange,
                    onCreateTargetDateChange = assignmentsViewModel::onCreateTargetDateChange,
                    onCreateStatusChange = assignmentsViewModel::onCreateStatusChange,
                    onSubmitCreate = assignmentsViewModel::submitCreateAssignment,
                    onDismissEditDialog = assignmentsViewModel::closeEditDialog,
                    onEditSchoolChange = assignmentsViewModel::onEditSchoolIdChange,
                    onEditTargetDateChange = assignmentsViewModel::onEditTargetDateChange,
                    onEditStatusChange = assignmentsViewModel::onEditStatusChange,
                    onSubmitEdit = assignmentsViewModel::submitUpdateAssignment,
                    onClearMessages = assignmentsViewModel::clearMessages,
                    onDismissAssignmentDetail = { assignmentsViewModel.selectAssignmentForDetail(null) }
                )
            } else {
                viewModel.navigateBackToPlansList()
            }
        }

        PlanViewMode.HISTORY -> {
            val activePlan = uiState.activePlanForSubView
            if (activePlan != null && uiState.currentUser.role != UserRole.SUPERVISOR) {
                val historyViewModel: PlanHistoryViewModel = viewModel(
                    key = "hist_${activePlan.planId}_${uiState.currentUser.uid}",
                    factory = viewModelFactory {
                        initializer {
                            PlanHistoryViewModel(
                                observePlanHistoryUseCase = appContainer.observePlanHistoryUseCase,
                                refreshPlanHistoryUseCase = appContainer.refreshPlanHistoryUseCase,
                                currentUser = uiState.currentUser,
                                planId = activePlan.planId,
                                planAdministrationId = activePlan.administrationId
                            )
                        }
                    }
                )
                val histUiState by historyViewModel.uiState.collectAsStateWithLifecycle()

                PlanHistoryView(
                    uiState = histUiState,
                    onBackClick = viewModel::navigateBackToPlansList,
                    onRefresh = historyViewModel::refresh,
                    onSearchQueryChange = historyViewModel::onSearchQueryChange,
                    onClearError = historyViewModel::clearError
                )
            } else {
                viewModel.navigateBackToPlansList()
            }
        }

        PlanViewMode.PLANS_LIST -> {
            MonthlyPlansListView(
                uiState = uiState,
                canSelectAdministration = canSelectAdministration,
                canCreateAndEdit = canCreateAndEdit,
                onSearchQueryChange = viewModel::onSearchQueryChange,
                onMonthFilterChange = viewModel::setMonthFilter,
                onYearFilterChange = viewModel::setYearFilter,
                onAdministrationFilterChange = viewModel::setAdministrationFilter,
                onSupervisorFilterChange = viewModel::setSupervisorFilter,
                onStatusFilterChange = viewModel::setStatusFilter,
                onRefresh = viewModel::refresh,
                onPlanClick = viewModel::selectPlanForDetail,
                onDismissPlanDetail = { viewModel.selectPlanForDetail(null) },
                onViewAssignments = viewModel::navigateToAssignments,
                onViewHistory = viewModel::navigateToHistory,
                onOpenCreateDialog = viewModel::openCreateDialog,
                onOpenEditDialog = viewModel::openEditDialog,
                onOpenChangeStatusDialog = viewModel::openChangeStatusDialog,
                onDismissCreateDialog = viewModel::closeCreateDialog,
                onCreatePlanIdChange = viewModel::onCreatePlanIdChange,
                onCreateMonthChange = viewModel::onCreateMonthChange,
                onCreateYearChange = viewModel::onCreateYearChange,
                onCreateAdministrationChange = viewModel::onCreateAdministrationChange,
                onCreateSupervisorChange = viewModel::onCreateSupervisorChange,
                onCreateStatusChange = viewModel::onCreateStatusChange,
                onCreateAdminNotesChange = viewModel::onCreateAdminNotesChange,
                onSubmitCreate = viewModel::submitCreatePlan,
                onDismissEditDialog = viewModel::closeEditDialog,
                onEditMonthChange = viewModel::onEditMonthChange,
                onEditYearChange = viewModel::onEditYearChange,
                onEditSupervisorChange = viewModel::onEditSupervisorChange,
                onEditAdminNotesChange = viewModel::onEditAdminNotesChange,
                onSubmitEdit = viewModel::submitUpdatePlan,
                onDismissChangeStatusDialog = viewModel::closeChangeStatusDialog,
                onTargetStatusSelected = viewModel::onTargetStatusSelected,
                onStatusAdminNotesChange = viewModel::onStatusAdminNotesChange,
                onSubmitChangeStatus = viewModel::submitChangePlanStatus,
                onClearMessages = viewModel::clearMessages
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MonthlyPlansListView(
    uiState: MonthlyPlansUiState,
    canSelectAdministration: Boolean,
    canCreateAndEdit: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onMonthFilterChange: (Int?) -> Unit,
    onYearFilterChange: (Int?) -> Unit,
    onAdministrationFilterChange: (String?) -> Unit,
    onSupervisorFilterChange: (String?) -> Unit,
    onStatusFilterChange: (String?) -> Unit,
    onRefresh: () -> Unit,
    onPlanClick: (com.example.domain.model.MonthlyPlan) -> Unit,
    onViewAssignments: (com.example.domain.model.MonthlyPlan) -> Unit,
    onViewHistory: (com.example.domain.model.MonthlyPlan) -> Unit,
    onOpenCreateDialog: () -> Unit,
    onOpenEditDialog: (com.example.domain.model.MonthlyPlan) -> Unit,
    onOpenChangeStatusDialog: (com.example.domain.model.MonthlyPlan) -> Unit,
    onDismissCreateDialog: () -> Unit,
    onCreatePlanIdChange: (String) -> Unit,
    onCreateMonthChange: (Int) -> Unit,
    onCreateYearChange: (Int) -> Unit,
    onCreateAdministrationChange: (String) -> Unit,
    onCreateSupervisorChange: (String) -> Unit,
    onCreateStatusChange: (String) -> Unit,
    onCreateAdminNotesChange: (String) -> Unit,
    onSubmitCreate: () -> Unit,
    onDismissEditDialog: () -> Unit,
    onEditMonthChange: (Int) -> Unit,
    onEditYearChange: (Int) -> Unit,
    onEditSupervisorChange: (String) -> Unit,
    onEditAdminNotesChange: (String) -> Unit,
    onSubmitEdit: () -> Unit,
    onDismissChangeStatusDialog: () -> Unit,
    onTargetStatusSelected: (String) -> Unit,
    onStatusAdminNotesChange: (String) -> Unit,
    onSubmitChangeStatus: () -> Unit,
    onClearMessages: () -> Unit,
    onDismissPlanDetail: () -> Unit = {}
) {
    val filteredPlans = remember(
        uiState.plans,
        uiState.searchQuery,
        uiState.selectedMonthFilter,
        uiState.selectedYearFilter,
        uiState.selectedStatusFilter
    ) {
        uiState.plans.filter { plan ->
            val matchesSearch = uiState.searchQuery.isBlank() ||
                plan.planId.contains(uiState.searchQuery, ignoreCase = true) ||
                plan.supervisorId.contains(uiState.searchQuery, ignoreCase = true) ||
                plan.administrationId.contains(uiState.searchQuery, ignoreCase = true) ||
                (plan.adminNotes?.contains(uiState.searchQuery, ignoreCase = true) == true)
            val matchesMonth = uiState.selectedMonthFilter == null || plan.month == uiState.selectedMonthFilter
            val matchesYear = uiState.selectedYearFilter == null || plan.year == uiState.selectedYearFilter
            val matchesStatus = uiState.selectedStatusFilter == null || plan.status == uiState.selectedStatusFilter
            matchesSearch && matchesMonth && matchesYear && matchesStatus
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Search Input
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchQueryChange,
                label = { Text("بحث عن خطة (بالمعرّف أو الموجه أو الملاحظات)") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("plan_search_input"),
                singleLine = true
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Administration dropdown if general admin
            if (canSelectAdministration) {
                var adminFilterExpanded by remember { mutableStateOf(false) }
                val currentAdminLabel = if (uiState.selectedAdministrationFilter.isNullOrBlank() || uiState.selectedAdministrationFilter == "ALL") {
                    "جميع الإدارات التعليمية"
                } else {
                    uiState.administrations.find { it.administrationId == uiState.selectedAdministrationFilter }?.name
                        ?: uiState.selectedAdministrationFilter
                }

                ExposedDropdownMenuBox(
                    expanded = adminFilterExpanded,
                    onExpandedChange = { adminFilterExpanded = !adminFilterExpanded }
                ) {
                    OutlinedTextField(
                        value = currentAdminLabel ?: "",
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("تصفية حسب الإدارة التعليمية") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = adminFilterExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                            .testTag("plan_admin_filter_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = adminFilterExpanded,
                        onDismissRequest = { adminFilterExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("جميع الإدارات التعليمية") },
                            onClick = {
                                onAdministrationFilterChange(null)
                                adminFilterExpanded = false
                            }
                        )
                        uiState.administrations.forEach { admin ->
                            DropdownMenuItem(
                                text = { Text("${admin.name} (${admin.administrationId})") },
                                onClick = {
                                    onAdministrationFilterChange(admin.administrationId)
                                    adminFilterExpanded = false
                                }
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Month and Year Filters
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Month selector
                var monthExpanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(
                    expanded = monthExpanded,
                    onExpandedChange = { monthExpanded = !monthExpanded },
                    modifier = Modifier.weight(1f)
                ) {
                    OutlinedTextField(
                        value = uiState.selectedMonthFilter?.let { "شهر $it" } ?: "جميع الشهور",
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("الشهر") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = monthExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                            .testTag("plan_month_filter_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = monthExpanded,
                        onDismissRequest = { monthExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("جميع الشهور") },
                            onClick = {
                                onMonthFilterChange(null)
                                monthExpanded = false
                            }
                        )
                        (1..12).forEach { m ->
                            DropdownMenuItem(
                                text = { Text("شهر $m") },
                                onClick = {
                                    onMonthFilterChange(m)
                                    monthExpanded = false
                                }
                            )
                        }
                    }
                }

                // Year selector
                var yearExpanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(
                    expanded = yearExpanded,
                    onExpandedChange = { yearExpanded = !yearExpanded },
                    modifier = Modifier.weight(1f)
                ) {
                    OutlinedTextField(
                        value = uiState.selectedYearFilter?.toString() ?: "جميع السنوات",
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("السنة") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = yearExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                            .testTag("plan_year_filter_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = yearExpanded,
                        onDismissRequest = { yearExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("جميع السنوات") },
                            onClick = {
                                onYearFilterChange(null)
                                yearExpanded = false
                            }
                        )
                        listOf(2025, 2026, 2027).forEach { y ->
                            DropdownMenuItem(
                                text = { Text("$y") },
                                onClick = {
                                    onYearFilterChange(y)
                                    yearExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Status Filter Chips
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    FilterChip(
                        selected = uiState.selectedStatusFilter == null,
                        onClick = { onStatusFilterChange(null) },
                        label = { Text("كافة الحالات") },
                        modifier = Modifier.testTag("filter_status_all")
                    )
                }
                items(listOf(
                    MonthlyPlanStatus.DRAFT,
                    MonthlyPlanStatus.PENDING_APPROVAL,
                    MonthlyPlanStatus.APPROVED,
                    MonthlyPlanStatus.IN_PROGRESS,
                    MonthlyPlanStatus.COMPLETED,
                    MonthlyPlanStatus.OVERDUE,
                    MonthlyPlanStatus.CANCELLED
                )) { status ->
                    FilterChip(
                        selected = uiState.selectedStatusFilter == status,
                        onClick = { onStatusFilterChange(status) },
                        label = { Text(formatMonthlyPlanStatusArabic(status)) },
                        modifier = Modifier.testTag("filter_status_$status")
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (uiState.isRefreshing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (uiState.errorMessage != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = uiState.errorMessage,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = onClearMessages) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (uiState.successMessage != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = uiState.successMessage,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = onClearMessages) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Plans List
            if (filteredPlans.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (uiState.plans.isEmpty()) "لا توجد خطط شهرية مسجلة حاليًا." else "لا توجد خطط تطابق شروط التصفية.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredPlans, key = { it.planId }) { plan ->
                        MonthlyPlanCard(
                            plan = plan,
                            currentUser = uiState.currentUser,
                            onViewAssignments = { onViewAssignments(plan) },
                            onViewHistory = { onViewHistory(plan) },
                            onEditClick = { onOpenEditDialog(plan) },
                            onChangeStatusClick = { onOpenChangeStatusDialog(plan) },
                            onCardClick = { onPlanClick(plan) }
                        )
                    }
                }
            }
        }

        // FAB to add plan
        if (canCreateAndEdit) {
            FloatingActionButton(
                onClick = onOpenCreateDialog,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(bottom = 16.dp, end = 16.dp)
                    .testTag("add_monthly_plan_fab"),
                containerColor = MaterialTheme.colorScheme.primary
            ) {
                Icon(Icons.Default.Add, contentDescription = "إنشاء خطة شهرية جديدة")
            }
        }
    }

    // Dialogs
    if (uiState.isCreateDialogVisible) {
        CreateMonthlyPlanDialog(
            uiState = uiState,
            onDismiss = onDismissCreateDialog,
            onPlanIdChange = onCreatePlanIdChange,
            onMonthChange = onCreateMonthChange,
            onYearChange = onCreateYearChange,
            onAdministrationChange = onCreateAdministrationChange,
            onSupervisorChange = onCreateSupervisorChange,
            onStatusChange = onCreateStatusChange,
            onAdminNotesChange = onCreateAdminNotesChange,
            onSubmit = onSubmitCreate
        )
    }

    if (uiState.isEditDialogVisible && uiState.editingPlan != null) {
        EditMonthlyPlanDialog(
            uiState = uiState,
            onDismiss = onDismissEditDialog,
            onMonthChange = onEditMonthChange,
            onYearChange = onEditYearChange,
            onSupervisorChange = onEditSupervisorChange,
            onAdminNotesChange = onEditAdminNotesChange,
            onSubmit = onSubmitEdit
        )
    }

    if (uiState.isChangeStatusDialogVisible && uiState.statusTargetPlan != null) {
        ChangePlanStatusDialog(
            uiState = uiState,
            onDismiss = onDismissChangeStatusDialog,
            onTargetStatusSelected = onTargetStatusSelected,
            onAdminNotesChange = onStatusAdminNotesChange,
            onSubmit = onSubmitChangeStatus
        )
    }

    if (uiState.selectedPlanForDetail != null) {
        PlanDetailsDialog(
            plan = uiState.selectedPlanForDetail,
            currentUser = uiState.currentUser,
            onDismiss = onDismissPlanDetail,
            onViewAssignments = { onViewAssignments(uiState.selectedPlanForDetail) },
            onViewHistory = { onViewHistory(uiState.selectedPlanForDetail) }
        )
    }
}
