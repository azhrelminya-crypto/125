package com.example.presentation.admin

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.domain.model.Administration
import com.example.domain.model.User
import com.example.domain.model.UserRole
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsersTabContent(
    uiState: UsersUiState,
    onSearchQueryChange: (String) -> Unit,
    onRoleFilterChange: (UserRole?) -> Unit,
    onAdministrationFilterChange: (String?) -> Unit,
    onRefresh: () -> Unit,
    onUserClick: (User) -> Unit,
    onDismissDetail: () -> Unit,
    onClearError: () -> Unit,
    onSpecializationFilterChange: (String?) -> Unit = {},
    onStatusFilterChange: (UserStatusFilter) -> Unit = {},
    canCreateSupervisor: Boolean = false,
    onDismissAddDialog: () -> Unit = {},
    onFormEmployeeIdChange: (String) -> Unit = {},
    onFormFullNameChange: (String) -> Unit = {},
    onFormAdministrationChange: (String) -> Unit = {},
    onFormSpecializationChange: (String) -> Unit = {},
    onFormPhoneChange: (String) -> Unit = {},
    onFormPasswordChange: (String) -> Unit = {},
    onToggleFormPasswordVisibility: () -> Unit = {},
    onSubmitCreateSupervisor: () -> Unit = {},
    onClearSuccess: () -> Unit = {}
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        if (uiState.isAccessDenied) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("users_access_denied_state"),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "غير مصرح بالوصول",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(48.dp)
                    )
                    Text(
                        text = uiState.errorMessage ?: "ليس لديك صلاحية للوصول إلى دليل المستخدمين.",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center
                    )
                }
            }
            return@CompositionLocalProvider
        }

        val currentUser = uiState.currentUser
        val adminNamesMap = remember(uiState.administrations) {
            uiState.administrations.associateBy({ it.administrationId }, { it.name })
        }

        val availableSpecializations = remember(uiState.availableSpecializations, uiState.users, currentUser) {
            if (uiState.availableSpecializations.isNotEmpty()) {
                uiState.availableSpecializations
            } else {
                uiState.users
                    .filter { user ->
                        when (currentUser?.role) {
                            UserRole.ADMINISTRATION_MANAGER ->
                                user.role == UserRole.SUPERVISOR && user.administrationId == currentUser.administrationId
                            UserRole.GENERAL_ADMIN -> true
                            else -> false
                        }
                    }
                    .mapNotNull { it.specialization?.trim()?.takeIf { spec -> spec.isNotEmpty() } }
                    .distinct()
                    .sorted()
            }
        }

        val hasScopedUsersForManager = remember(uiState.users, currentUser) {
            currentUser?.role == UserRole.ADMINISTRATION_MANAGER &&
                uiState.users.any { it.role == UserRole.SUPERVISOR && it.administrationId == currentUser.administrationId }
        }

        val filteredUsers = remember(
            uiState.users,
            uiState.searchQuery,
            uiState.selectedRoleFilter,
            uiState.selectedAdministrationFilter,
            uiState.selectedSpecializationFilter,
            uiState.selectedStatusFilter,
            currentUser
        ) {
            uiState.users.filter { user ->
                val matchesScope = when (currentUser?.role) {
                    UserRole.ADMINISTRATION_MANAGER ->
                        user.role == UserRole.SUPERVISOR && user.administrationId == currentUser.administrationId
                    UserRole.SUPERVISOR -> false
                    UserRole.GENERAL_ADMIN -> true
                    null -> false
                }
                if (!matchesScope) return@filter false

                val query = uiState.searchQuery.trim()
                val matchesSearch = query.isBlank() ||
                    user.fullName.contains(query, ignoreCase = true) ||
                    user.employeeId.contains(query, ignoreCase = true)

                val matchesRole = if (currentUser?.role == UserRole.ADMINISTRATION_MANAGER) {
                    user.role == UserRole.SUPERVISOR
                } else {
                    uiState.selectedRoleFilter == null || user.role == uiState.selectedRoleFilter
                }

                val matchesAdmin = if (currentUser?.role == UserRole.ADMINISTRATION_MANAGER) {
                    user.administrationId == currentUser.administrationId
                } else {
                    uiState.selectedAdministrationFilter.isNullOrBlank() ||
                        uiState.selectedAdministrationFilter == "ALL" ||
                        user.administrationId == uiState.selectedAdministrationFilter
                }

                val matchesSpecialization = uiState.selectedSpecializationFilter.isNullOrBlank() ||
                    user.specialization?.trim() == uiState.selectedSpecializationFilter.trim()

                val matchesStatus = when (uiState.selectedStatusFilter) {
                    UserStatusFilter.ALL -> true
                    UserStatusFilter.ACTIVE -> user.isActive
                    UserStatusFilter.INACTIVE -> !user.isActive
                    UserStatusFilter.APPROVED -> user.isApproved
                    UserStatusFilter.PENDING_APPROVAL -> !user.isApproved
                }

                matchesSearch && matchesRole && matchesAdmin && matchesSpecialization && matchesStatus
            }
        }

        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = onSearchQueryChange,
                    label = { Text("بحث بالاسم أو الرقم الوظيفي") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (uiState.searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { onSearchQueryChange("") },
                                modifier = Modifier.testTag("clear_user_search_button")
                            ) {
                                Icon(Icons.Default.Clear, contentDescription = "مسح البحث")
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("user_search_input"),
                    singleLine = true
                )

                FilledTonalIconButton(
                    onClick = onRefresh,
                    enabled = !uiState.isRefreshing,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("refresh_users_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "تحديث دليل المستخدمين"
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (currentUser?.role == UserRole.GENERAL_ADMIN) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    var roleMenuExpanded by remember { mutableStateOf(false) }
                    ExposedDropdownMenuBox(
                        expanded = roleMenuExpanded,
                        onExpandedChange = { roleMenuExpanded = !roleMenuExpanded },
                        modifier = Modifier.weight(1f)
                    ) {
                        OutlinedTextField(
                            value = when (uiState.selectedRoleFilter) {
                                UserRole.GENERAL_ADMIN -> "مدير عام"
                                UserRole.ADMINISTRATION_MANAGER -> "مدير إدارة"
                                UserRole.SUPERVISOR -> "موجه"
                                null -> "جميع الأدوار"
                            },
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("الدور") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = roleMenuExpanded) },
                            modifier = Modifier
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                                .fillMaxWidth()
                                .testTag("role_filter_dropdown"),
                            textStyle = MaterialTheme.typography.bodySmall
                        )
                        ExposedDropdownMenu(
                            expanded = roleMenuExpanded,
                            onDismissRequest = { roleMenuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("جميع الأدوار") },
                                onClick = {
                                    onRoleFilterChange(null)
                                    roleMenuExpanded = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("موجه") },
                                onClick = {
                                    onRoleFilterChange(UserRole.SUPERVISOR)
                                    roleMenuExpanded = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("مدير إدارة") },
                                onClick = {
                                    onRoleFilterChange(UserRole.ADMINISTRATION_MANAGER)
                                    roleMenuExpanded = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("مدير عام") },
                                onClick = {
                                    onRoleFilterChange(UserRole.GENERAL_ADMIN)
                                    roleMenuExpanded = false
                                }
                            )
                        }
                    }

                    var adminMenuExpanded by remember { mutableStateOf(false) }
                    ExposedDropdownMenuBox(
                        expanded = adminMenuExpanded,
                        onExpandedChange = { adminMenuExpanded = !adminMenuExpanded },
                        modifier = Modifier.weight(1f)
                    ) {
                        val selectedAdminName = adminNamesMap[uiState.selectedAdministrationFilter]
                            ?: uiState.selectedAdministrationFilter
                            ?: "جميع الإدارات"
                        OutlinedTextField(
                            value = if (uiState.selectedAdministrationFilter.isNullOrBlank() || uiState.selectedAdministrationFilter == "ALL") {
                                "جميع الإدارات"
                            } else {
                                selectedAdminName
                            },
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("الإدارة") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = adminMenuExpanded) },
                            modifier = Modifier
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                                .fillMaxWidth()
                                .testTag("admin_filter_dropdown"),
                            textStyle = MaterialTheme.typography.bodySmall
                        )
                        ExposedDropdownMenu(
                            expanded = adminMenuExpanded,
                            onDismissRequest = { adminMenuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("جميع الإدارات") },
                                onClick = {
                                    onAdministrationFilterChange(null)
                                    adminMenuExpanded = false
                                }
                            )
                            uiState.administrations.forEach { admin ->
                                DropdownMenuItem(
                                    text = { Text(admin.name) },
                                    onClick = {
                                        onAdministrationFilterChange(admin.administrationId)
                                        adminMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            } else if (currentUser?.role == UserRole.ADMINISTRATION_MANAGER) {
                val managerAdminLabel = adminNamesMap[currentUser.administrationId] ?: currentUser.administrationId
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manager_scope_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VerifiedUser,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "نطاق العرض: موجهو إدارة $managerAdminLabel فقط (للعرض فقط)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                if (availableSpecializations.isNotEmpty() || hasScopedUsersForManager) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (availableSpecializations.isNotEmpty()) {
                            var specMenuExpanded by remember { mutableStateOf(false) }
                            ExposedDropdownMenuBox(
                                expanded = specMenuExpanded,
                                onExpandedChange = { specMenuExpanded = !specMenuExpanded },
                                modifier = Modifier.weight(1f)
                            ) {
                                OutlinedTextField(
                                    value = uiState.selectedSpecializationFilter ?: "جميع التخصصات",
                                    onValueChange = {},
                                    readOnly = true,
                                    label = { Text("التخصص") },
                                    trailingIcon = {
                                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = specMenuExpanded)
                                    },
                                    modifier = Modifier
                                        .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                                        .fillMaxWidth()
                                        .testTag("specialization_filter_dropdown"),
                                    textStyle = MaterialTheme.typography.bodySmall
                                )
                                ExposedDropdownMenu(
                                    expanded = specMenuExpanded,
                                    onDismissRequest = { specMenuExpanded = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("جميع التخصصات") },
                                        onClick = {
                                            onSpecializationFilterChange(null)
                                            specMenuExpanded = false
                                        },
                                        modifier = Modifier.testTag("specialization_option_all")
                                    )
                                    availableSpecializations.forEach { spec ->
                                        DropdownMenuItem(
                                            text = { Text(spec) },
                                            onClick = {
                                                onSpecializationFilterChange(spec)
                                                specMenuExpanded = false
                                            },
                                            modifier = Modifier.testTag("specialization_option_$spec")
                                        )
                                    }
                                }
                            }
                        }

                        if (hasScopedUsersForManager) {
                            var statusMenuExpanded by remember { mutableStateOf(false) }
                            ExposedDropdownMenuBox(
                                expanded = statusMenuExpanded,
                                onExpandedChange = { statusMenuExpanded = !statusMenuExpanded },
                                modifier = Modifier.weight(1f)
                            ) {
                                OutlinedTextField(
                                    value = uiState.selectedStatusFilter.label,
                                    onValueChange = {},
                                    readOnly = true,
                                    label = { Text("الحالة") },
                                    trailingIcon = {
                                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = statusMenuExpanded)
                                    },
                                    modifier = Modifier
                                        .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                                        .fillMaxWidth()
                                        .testTag("status_filter_dropdown"),
                                    textStyle = MaterialTheme.typography.bodySmall
                                )
                                ExposedDropdownMenu(
                                    expanded = statusMenuExpanded,
                                    onDismissRequest = { statusMenuExpanded = false }
                                ) {
                                    UserStatusFilter.entries.forEach { statusOption ->
                                        DropdownMenuItem(
                                            text = { Text(statusOption.label) },
                                            onClick = {
                                                onStatusFilterChange(statusOption)
                                                statusMenuExpanded = false
                                            },
                                            modifier = Modifier.testTag("status_option_${statusOption.name}")
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            if (uiState.isOfflineCachedNotice) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("offline_cache_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.CloudOff,
                            contentDescription = "وضع عدم الاتصال",
                            tint = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "تعذر التحقق من الخادم؛ يتم عرض البيانات المخزنة محليًا وقد تكون غير محدثة.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onRefresh,
                            modifier = Modifier.testTag("offline_retry_button")
                        ) {
                            Text("تحديث")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (uiState.successMessage != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("users_success_banner")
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
                        IconButton(onClick = onClearSuccess) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق التنبيه")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (uiState.errorMessage != null && !uiState.isOfflineCachedNotice) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("users_error_banner")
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
                        TextButton(onClick = onRefresh) {
                            Text("إعادة")
                        }
                        IconButton(onClick = onClearError) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق التنبيه")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (uiState.isRefreshing) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("users_refresh_indicator")
                )
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (uiState.isLoading && filteredUsers.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f)
                        .testTag("users_loading_indicator"),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "جاري تحميل دليل المستخدمين...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else if (filteredUsers.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f)
                        .testTag("users_empty_state"),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PeopleOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = "لا توجد ملفات مستخدمين مطابقة.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                Text(
                    text = "عدد السجلات المعروضة: ${filteredUsers.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f)
                        .testTag("users_list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredUsers, key = { it.employeeId }) { user ->
                        val adminLabel = adminNamesMap[user.administrationId] ?: user.administrationId
                        UserCard(
                            user = user,
                            administrationDisplay = adminLabel,
                            onClick = { onUserClick(user) }
                        )
                    }
                }
            }
        }

        if (uiState.selectedUserForDetail != null) {
            val detailUser = uiState.selectedUserForDetail
            val adminLabel = adminNamesMap[detailUser.administrationId] ?: detailUser.administrationId
            UserDetailDialog(
                user = detailUser,
                administrationDisplay = adminLabel,
                onDismiss = onDismissDetail
            )
        }

        if (canCreateSupervisor &&
            currentUser?.role == UserRole.GENERAL_ADMIN &&
            uiState.isAddDialogVisible
        ) {
            UserFormDialog(
                uiState = uiState,
                onDismiss = onDismissAddDialog,
                onEmployeeIdChange = onFormEmployeeIdChange,
                onFullNameChange = onFormFullNameChange,
                onAdministrationChange = onFormAdministrationChange,
                onSpecializationChange = onFormSpecializationChange,
                onPhoneChange = onFormPhoneChange,
                onPasswordChange = onFormPasswordChange,
                onTogglePasswordVisibility = onToggleFormPasswordVisibility,
                onSubmit = onSubmitCreateSupervisor
            )
        }
    }
}

@Composable
fun UserCard(
    user: User,
    administrationDisplay: String = user.administrationId,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("user_item_${user.employeeId}"),
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = user.fullName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = when (user.role) {
                        UserRole.GENERAL_ADMIN -> MaterialTheme.colorScheme.primaryContainer
                        UserRole.ADMINISTRATION_MANAGER -> MaterialTheme.colorScheme.secondaryContainer
                        UserRole.SUPERVISOR -> MaterialTheme.colorScheme.tertiaryContainer
                    }
                ) {
                    Text(
                        text = roleArabicLabel(user.role),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "الرقم الوظيفي: ${user.employeeId}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = "الإدارة التعليمية: $administrationDisplay",
                style = MaterialTheme.typography.bodyMedium
            )
            if (!user.specialization.isNullOrBlank()) {
                Text(
                    text = "التخصص: ${user.specialization}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = if (user.isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer
                ) {
                    Text(
                        text = if (user.isActive) "نشط" else "معطل",
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = if (user.isApproved) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = if (user.isApproved) "معتمد" else "بانتظار الاعتماد",
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }
    }
}

@Composable
fun UserDetailDialog(
    user: User,
    administrationDisplay: String = user.administrationId,
    onDismiss: () -> Unit
) {
    val dateFormat = remember { SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.forLanguageTag("ar")) }
    val createdDateStr = remember(user.createdAt) {
        if (user.createdAt <= 0L) {
            "غير متوفر"
        } else {
            try {
                dateFormat.format(Date(user.createdAt))
            } catch (_: Exception) {
                "غير متوفر"
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("user_detail_dialog"),
        title = { Text(text = "الملف الوظيفي للمستخدم") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DetailRow(label = "الاسم الكامل", value = user.fullName)
                DetailRow(label = "الرقم الوظيفي", value = user.employeeId)
                DetailRow(label = "الدور الوظيفي", value = roleArabicLabel(user.role))
                DetailRow(label = "الإدارة التعليمية", value = administrationDisplay)
                DetailRow(label = "التخصص", value = user.specialization ?: "غير متوفر")
                DetailRow(label = "رقم الهاتف", value = user.phone ?: "غير متوفر")
                DetailRow(label = "حالة الحساب", value = if (user.isActive) "نشط" else "معطل")
                DetailRow(label = "حالة الاعتماد", value = if (user.isApproved) "معتمد" else "بانتظار الاعتماد")
                DetailRow(label = "تاريخ الإنشاء", value = createdDateStr)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "ملاحظة: هذا الملف للعرض فقط؛ البيانات الأمنية ومعرفات الدخول محمية ولا تُعرض هنا.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                modifier = Modifier.testTag("close_user_detail_button")
            ) {
                Text("إغلاق")
            }
        }
    )
}

@Composable
fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End
        )
    }
}

private fun roleArabicLabel(role: UserRole): String {
    return when (role) {
        UserRole.GENERAL_ADMIN -> "مدير عام"
        UserRole.ADMINISTRATION_MANAGER -> "مدير إدارة"
        UserRole.SUPERVISOR -> "موجه"
    }
}
