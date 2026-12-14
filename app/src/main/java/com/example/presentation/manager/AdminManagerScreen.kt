package com.example.presentation.manager

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Assignment
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.MainActivity
import com.example.domain.model.User
import com.example.presentation.admin.SchoolsTabContent
import com.example.presentation.admin.SchoolsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminManagerScreen(
    currentUser: User,
    onLogout: () -> Unit
) {
    var selectedTab by remember { mutableStateOf(0) }
    val tabs = listOf("المدارس", "الموجهين", "الخطط والزيارات")

    val context = LocalContext.current
    val appContainer = (context as MainActivity).appContainer

    val schoolsViewModel: SchoolsViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                SchoolsViewModel(
                    getSchoolsUseCase = appContainer.getSchoolsUseCase,
                    refreshSchoolsUseCase = appContainer.refreshSchoolsUseCase,
                    saveSchoolUseCase = appContainer.saveSchoolUseCase,
                    getAdministrationsUseCase = appContainer.getAdministrationsUseCase,
                    refreshAdministrationsUseCase = appContainer.refreshAdministrationsUseCase,
                    initialAdministrationFilter = currentUser.administrationId
                )
            }
        }
    )

    val schoolsUiState by schoolsViewModel.uiState.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("لوحة مدير الإدارة التعليمية", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "${currentUser.fullName} | إدارة: ${currentUser.administrationId}",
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
                    containerColor = MaterialTheme.colorScheme.secondary,
                    titleContentColor = MaterialTheme.colorScheme.onSecondary,
                    actionIconContentColor = MaterialTheme.colorScheme.onSecondary
                )
            )
        },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { index, title ->
                    NavigationBarItem(
                        icon = {
                            when (index) {
                                0 -> Icon(Icons.Default.School, contentDescription = null)
                                1 -> Icon(Icons.Default.People, contentDescription = null)
                                else -> Icon(Icons.Default.Assignment, contentDescription = null)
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
            if (selectedTab == 0) {
                FloatingActionButton(
                    onClick = { schoolsViewModel.openAddDialog(currentUser.administrationId) },
                    modifier = Modifier.testTag("add_school_fab"),
                    containerColor = MaterialTheme.colorScheme.secondary
                ) {
                    Icon(Icons.Default.Add, contentDescription = "إضافة مدرسة جديدة")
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
                0 -> SchoolsTabContent(
                    uiState = schoolsUiState,
                    canSelectAdministration = false,
                    onSearchQueryChange = schoolsViewModel::onSearchQueryChange,
                    onAdministrationFilterChange = {},
                    onRefresh = schoolsViewModel::refresh,
                    onEditClick = schoolsViewModel::openEditDialog,
                    onDismissDialog = schoolsViewModel::closeDialog,
                    onSchoolIdChange = schoolsViewModel::onDialogSchoolIdChange,
                    onNameChange = schoolsViewModel::onDialogNameChange,
                    onTypeChange = schoolsViewModel::onDialogTypeChange,
                    onAdministrationIdChange = schoolsViewModel::onDialogAdministrationIdChange,
                    onAddressChange = schoolsViewModel::onDialogAddressChange,
                    onLatitudeChange = schoolsViewModel::onDialogLatitudeChange,
                    onLongitudeChange = schoolsViewModel::onDialogLongitudeChange,
                    onActiveChange = schoolsViewModel::onDialogActiveChange,
                    onSaveClick = schoolsViewModel::saveSchool,
                    onClearMessages = schoolsViewModel::clearMessages
                )
                1 -> ManagerPlaceholderTab("إدارة الموجهين", "عرض الموجهين التابعين لإدارة ${currentUser.administrationId} وتوزيع المهام.")
                2 -> ManagerPlaceholderTab("متابعة الخطط والزيارات", "متابعة خطط الموجهين الشهرية وتوثيق الزيارات الميدانية.")
            }
        }
    }
}

@Composable
fun ManagerPlaceholderTab(title: String, description: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(text = title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(12.dp))
        Text(text = description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
