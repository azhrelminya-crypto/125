package com.example.presentation.supervisor

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.MainActivity
import com.example.domain.model.User
import com.example.presentation.plans.MonthlyPlansTabContent
import com.example.presentation.plans.MonthlyPlansViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SupervisorScreen(
    currentUser: User,
    onLogout: () -> Unit
) {
    var selectedTab by remember { mutableStateOf(0) }
    val tabs = listOf("الخطط والتكليفات", "تسجيل الزيارات")

    val context = LocalContext.current
    val appContainer = (context as MainActivity).appContainer

    val monthlyPlansViewModel: MonthlyPlansViewModel = viewModel(
        key = "plans_${currentUser.uid}_${currentUser.role.name}_${currentUser.administrationId}",
        factory = viewModelFactory {
            initializer {
                MonthlyPlansViewModel(
                    observeMonthlyPlansUseCase = appContainer.observeMonthlyPlansUseCase,
                    observeMonthlyPlanByIdUseCase = appContainer.observeMonthlyPlanByIdUseCase,
                    refreshMonthlyPlansUseCase = appContainer.refreshMonthlyPlansUseCase,
                    createMonthlyPlanUseCase = appContainer.createMonthlyPlanUseCase,
                    updateMonthlyPlanUseCase = appContainer.updateMonthlyPlanUseCase,
                    changeMonthlyPlanStatusUseCase = appContainer.changeMonthlyPlanStatusUseCase,
                    getAdministrationsUseCase = appContainer.getAdministrationsUseCase,
                    getUsersUseCase = appContainer.getUsersUseCase,
                    currentUser = currentUser,
                    initialAdministrationFilter = currentUser.administrationId
                )
            }
        }
    )

    val visitsViewModel: SupervisorVisitsViewModel = viewModel(
        key = "visits_${currentUser.uid}_${currentUser.role.name}_${currentUser.administrationId}",
        factory = viewModelFactory {
            initializer {
                SupervisorVisitsViewModel(
                    getSchoolsUseCase = appContainer.getSchoolsUseCase,
                    refreshSchoolsUseCase = appContainer.refreshSchoolsUseCase,
                    observePlanAssignmentsUseCase = appContainer.observePlanAssignmentsUseCase,
                    refreshPlanAssignmentsUseCase = appContainer.refreshPlanAssignmentsUseCase,
                    getVisitsUseCase = appContainer.getVisitsUseCase,
                    saveVisitUseCase = appContainer.saveVisitUseCase,
                    syncVisitsUseCase = appContainer.syncVisitsUseCase,
                    retryVisitSyncUseCase = appContainer.retryVisitSyncUseCase,
                    locationService = appContainer.locationService,
                    currentUser = currentUser
                )
            }
        }
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("لوحة الموجه التربوي", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "${currentUser.fullName} (${currentUser.employeeId}) | إدارة: ${currentUser.administrationId}",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = onLogout,
                        modifier = Modifier.testTag("logout_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = "تسجيل الخروج")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.tertiary,
                    titleContentColor = MaterialTheme.colorScheme.onTertiary,
                    actionIconContentColor = MaterialTheme.colorScheme.onTertiary
                )
            )
        },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { index, title ->
                    NavigationBarItem(
                        icon = {
                            when (index) {
                                0 -> Icon(Icons.Default.DateRange, contentDescription = null)
                                else -> Icon(Icons.Default.LocationOn, contentDescription = null)
                            }
                        },
                        label = { Text(title) },
                        selected = selectedTab == index,
                        onClick = { selectedTab = index }
                    )
                }
            }
        },
        floatingActionButton = {
            if (selectedTab == 1) {
                FloatingActionButton(
                    onClick = { visitsViewModel.openRecordVisitDialog() },
                    containerColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("record_visit_fab")
                ) {
                    Icon(Icons.Default.LocationOn, contentDescription = "تسجيل زيارة جديدة")
                }
            }
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(16.dp)
        ) {
            when (selectedTab) {
                0 -> MonthlyPlansTabContent(
                    viewModel = monthlyPlansViewModel,
                    appContainer = appContainer,
                    canSelectAdministration = false,
                    canCreateAndEdit = false
                )
                1 -> SupervisorVisitsTabContent(
                    viewModel = visitsViewModel
                )
            }
        }
    }
}
