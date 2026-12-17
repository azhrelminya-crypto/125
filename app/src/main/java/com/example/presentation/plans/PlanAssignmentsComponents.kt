package com.example.presentation.plans

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.School
import com.example.domain.model.User
import com.example.domain.model.UserRole
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlanAssignmentsView(
    uiState: PlanAssignmentsUiState,
    onBackClick: () -> Unit,
    onRefresh: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onStatusFilterChange: (String?) -> Unit,
    onAssignmentClick: (PlanAssignment) -> Unit,
    onOpenCreateDialog: () -> Unit,
    onOpenEditDialog: (PlanAssignment) -> Unit,
    onDismissCreateDialog: () -> Unit,
    onCreateSchoolChange: (String) -> Unit,
    onCreateTargetDateChange: (Long) -> Unit,
    onCreateStatusChange: (String) -> Unit,
    onSubmitCreate: () -> Unit,
    onDismissEditDialog: () -> Unit,
    onEditSchoolChange: (String) -> Unit,
    onEditTargetDateChange: (Long) -> Unit,
    onEditStatusChange: (String) -> Unit,
    onSubmitEdit: () -> Unit,
    onClearMessages: () -> Unit,
    onRetryLoadSchools: () -> Unit = {},
    onDismissAssignmentDetail: () -> Unit = {}
) {
    BackHandler(onBack = onBackClick)

    val dateFormat = remember { SimpleDateFormat("yyyy/MM/dd", Locale("ar")) }

    val filteredAssignments = remember(uiState.assignments, uiState.searchQuery, uiState.selectedStatusFilter) {
        uiState.assignments.filter { asg ->
            val matchesSearch = uiState.searchQuery.isBlank() ||
                asg.assignmentId.contains(uiState.searchQuery, ignoreCase = true) ||
                asg.schoolId.contains(uiState.searchQuery, ignoreCase = true)
            val matchesStatus = uiState.selectedStatusFilter == null || asg.status == uiState.selectedStatusFilter
            matchesSearch && matchesStatus
        }
    }

    val canManage = uiState.currentUser.role != UserRole.SUPERVISOR
    val isPlanClosed = uiState.planStatus == MonthlyPlanStatus.COMPLETED || uiState.planStatus == MonthlyPlanStatus.CANCELLED

    Scaffold(
        floatingActionButton = {
            if (canManage && !isPlanClosed) {
                FloatingActionButton(
                    onClick = onOpenCreateDialog,
                    modifier = Modifier.testTag("add_assignment_fab"),
                    containerColor = MaterialTheme.colorScheme.primary
                ) {
                    Icon(Icons.Default.Add, contentDescription = "إضافة تكليف زيارة")
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Header with Back button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBackClick,
                    modifier = Modifier.testTag("assignments_back_btn")
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "العودة إلى الخطط")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "تكليفات الخطة (${uiState.planMonth}/${uiState.planYear})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "الخطة: ${uiState.planId} | الموجه: ${uiState.planSupervisorId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onRefresh, modifier = Modifier.testTag("assignments_refresh_btn")) {
                    Icon(Icons.Default.Refresh, contentDescription = "تحديث التكليفات")
                }
            }

            // Search Bar
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchQueryChange,
                label = { Text("بحث عن تكليف (بالمدرسة أو المعرّف)") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("assignment_search_input"),
                singleLine = true
            )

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
                        label = { Text("الكل") },
                        modifier = Modifier.testTag("filter_assignment_all")
                    )
                }
                items(listOf(
                    PlanAssignmentStatus.UPCOMING,
                    PlanAssignmentStatus.DUE_TODAY,
                    PlanAssignmentStatus.OVERDUE,
                    PlanAssignmentStatus.COMPLETED,
                    PlanAssignmentStatus.EXEMPTED
                )) { status ->
                    FilterChip(
                        selected = uiState.selectedStatusFilter == status,
                        onClick = { onStatusFilterChange(status) },
                        label = { Text(formatAssignmentStatusArabic(status)) },
                        modifier = Modifier.testTag("filter_assignment_$status")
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

            if (filteredAssignments.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (uiState.assignments.isEmpty()) "لا توجد تكليفات مسجلة لهذه الخطة حتى الآن." else "لا توجد تكليفات تطابق البحث.",
                        style = MaterialTheme.typography.bodyMedium,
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
                    items(filteredAssignments, key = { it.assignmentId }) { asg ->
                        PlanAssignmentCard(
                            assignment = asg,
                            school = uiState.availableSchools.firstOrNull { it.schoolId == asg.schoolId },
                            currentUser = uiState.currentUser,
                            dateFormat = dateFormat,
                            onEditClick = { onOpenEditDialog(asg) },
                            onCardClick = { onAssignmentClick(asg) }
                        )
                    }
                }
            }
        }
    }

    // Dialogs
    if (uiState.isCreateDialogVisible) {
        CreateAssignmentDialog(
            uiState = uiState,
            onDismiss = onDismissCreateDialog,
            onSchoolChange = onCreateSchoolChange,
            onTargetDateChange = onCreateTargetDateChange,
            onStatusChange = onCreateStatusChange,
            onSubmit = onSubmitCreate,
            onRetryLoadSchools = onRetryLoadSchools
        )
    }

    if (uiState.isEditDialogVisible && uiState.editingAssignment != null) {
        EditAssignmentDialog(
            uiState = uiState,
            onDismiss = onDismissEditDialog,
            onSchoolChange = onEditSchoolChange,
            onTargetDateChange = onEditTargetDateChange,
            onStatusChange = onEditStatusChange,
            onSubmit = onSubmitEdit,
            onRetryLoadSchools = onRetryLoadSchools
        )
    }

    if (uiState.selectedAssignmentForDetail != null) {
        AssignmentDetailsDialog(
            assignment = uiState.selectedAssignmentForDetail,
            school = uiState.availableSchools.firstOrNull { it.schoolId == uiState.selectedAssignmentForDetail.schoolId },
            dateFormat = dateFormat,
            onDismiss = onDismissAssignmentDetail
        )
    }
}

@Composable
fun PlanAssignmentCard(
    assignment: PlanAssignment,
    school: School?,
    currentUser: User,
    dateFormat: SimpleDateFormat,
    onEditClick: () -> Unit,
    onCardClick: () -> Unit
) {
    val statusColors = getAssignmentStatusColors(assignment.status)
    val isCompleted = assignment.status == PlanAssignmentStatus.COMPLETED
    val canEdit = currentUser.role != UserRole.SUPERVISOR

    Card(
        onClick = onCardClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("assignment_card_${assignment.assignmentId}"),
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = school?.name ?: "المدرسة: ${assignment.schoolId}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "معرّف التكليف: ${assignment.assignmentId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = statusColors.first
                ) {
                    Text(
                        text = formatAssignmentStatusArabic(assignment.status),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColors.second
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "التاريخ المستهدف: ${dateFormat.format(Date(assignment.targetDate))}",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "الإصدار: ${assignment.version ?: 1}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (!assignment.completedVisitId.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "معرّف الزيارة المعتمدة: ${assignment.completedVisitId}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            if (canEdit) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    if (isCompleted) {
                        Text(
                            text = "مكتمل (غير قابل للتعديل)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        OutlinedButton(
                            onClick = onEditClick,
                            modifier = Modifier.testTag("edit_assignment_btn_${assignment.assignmentId}"),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("تعديل التكليف", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AssignmentDetailsDialog(
    assignment: PlanAssignment,
    school: School?,
    dateFormat: SimpleDateFormat,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("تفاصيل تكليف الزيارة") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DetailRow("معرّف التكليف:", assignment.assignmentId)
                DetailRow("المدرسة / المعهد:", school?.name ?: assignment.schoolId)
                DetailRow("معرّف المدرسة:", assignment.schoolId)
                DetailRow("معرّف الخطة:", assignment.planId)
                DetailRow("الإدارة التعليمية:", assignment.administrationId.orEmpty())
                DetailRow("الموجه المسؤول:", assignment.supervisorId.orEmpty())
                DetailRow("التاريخ المستهدف:", dateFormat.format(Date(assignment.targetDate)))
                DetailRow("حالة التكليف:", formatAssignmentStatusArabic(assignment.status))
                DetailRow("الإصدار:", "${assignment.version ?: 1}")
                if (!assignment.completedVisitId.isNullOrBlank()) {
                    DetailRow("معرّف الزيارة المعتمدة:", assignment.completedVisitId)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("assignment_details_close_btn")
            ) {
                Text("إغلاق")
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateAssignmentDialog(
    uiState: PlanAssignmentsUiState,
    onDismiss: () -> Unit,
    onSchoolChange: (String) -> Unit,
    onTargetDateChange: (Long) -> Unit,
    onStatusChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onRetryLoadSchools: () -> Unit = {}
) {
    var schoolDropdownExpanded by remember { mutableStateOf(false) }
    var targetDateString by remember { mutableStateOf(SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(uiState.createTargetDateMillis))) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إضافة تكليف مدرسة إلى الخطة") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SchoolsDiagnosticSection(
                    uiState = uiState,
                    onRetryLoadSchools = onRetryLoadSchools,
                    showLoadingAndEmptyState = true
                )

                // School Selector
                if (uiState.availableSchools.isNotEmpty()) {
                    ExposedDropdownMenuBox(
                        expanded = schoolDropdownExpanded,
                        onExpandedChange = { schoolDropdownExpanded = !schoolDropdownExpanded }
                    ) {
                        val selectedSchool = uiState.availableSchools.firstOrNull { it.schoolId == uiState.createSchoolId }
                        OutlinedTextField(
                            value = selectedSchool?.name ?: uiState.createSchoolId,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("المدرسة أو المعهد") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = schoolDropdownExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                                .testTag("create_assignment_school_dropdown")
                        )
                        ExposedDropdownMenu(
                            expanded = schoolDropdownExpanded,
                            onDismissRequest = { schoolDropdownExpanded = false }
                        ) {
                            uiState.availableSchools.forEach { s ->
                                DropdownMenuItem(
                                    text = { Text("${s.name} (${s.schoolId})") },
                                    onClick = {
                                        onSchoolChange(s.schoolId)
                                        schoolDropdownExpanded = false
                                    },
                                    modifier = Modifier.testTag("create_assignment_school_option_${s.schoolId}")
                                )
                            }
                        }
                    }
                }

                // Target Date Input
                OutlinedTextField(
                    value = targetDateString,
                    onValueChange = { str ->
                        targetDateString = str
                        try {
                            val parsed = SimpleDateFormat("yyyy/MM/dd", Locale.US).parse(str)
                            if (parsed != null) onTargetDateChange(parsed.time)
                        } catch (_: Exception) {}
                    },
                    label = { Text("التاريخ المستهدف (yyyy/MM/dd)") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("create_assignment_date_input"),
                    singleLine = true
                )

                // Status Dropdown (excludes COMPLETED)
                var statusDropdownExpanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(
                    expanded = statusDropdownExpanded,
                    onExpandedChange = { statusDropdownExpanded = !statusDropdownExpanded }
                ) {
                    OutlinedTextField(
                        value = formatAssignmentStatusArabic(uiState.createStatus),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("حالة التكليف المبدئية") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = statusDropdownExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                            .testTag("create_assignment_status_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = statusDropdownExpanded,
                        onDismissRequest = { statusDropdownExpanded = false }
                    ) {
                        listOf(PlanAssignmentStatus.UPCOMING, PlanAssignmentStatus.DUE_TODAY, PlanAssignmentStatus.OVERDUE, PlanAssignmentStatus.EXEMPTED).forEach { st ->
                            DropdownMenuItem(
                                text = { Text(formatAssignmentStatusArabic(st)) },
                                onClick = {
                                    onStatusChange(st)
                                    statusDropdownExpanded = false
                                }
                            )
                        }
                    }
                }

                if (uiState.createFormError != null) {
                    Text(
                        text = uiState.createFormError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                if (uiState.isCreateSubmitting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSubmit,
                enabled = !uiState.isCreateSubmitting && uiState.createSchoolId.isNotBlank(),
                modifier = Modifier.testTag("create_assignment_submit_btn")
            ) {
                Text("إضافة التكليف")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !uiState.isCreateSubmitting) {
                Text("إلغاء")
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditAssignmentDialog(
    uiState: PlanAssignmentsUiState,
    onDismiss: () -> Unit,
    onSchoolChange: (String) -> Unit,
    onTargetDateChange: (Long) -> Unit,
    onStatusChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onRetryLoadSchools: () -> Unit = {}
) {
    val asg = uiState.editingAssignment ?: return
    var schoolDropdownExpanded by remember { mutableStateOf(false) }
    var targetDateString by remember { mutableStateOf(SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(uiState.editTargetDateMillis))) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("تعديل بيانات التكليف (${asg.assignmentId})") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SchoolsDiagnosticSection(
                    uiState = uiState,
                    onRetryLoadSchools = onRetryLoadSchools,
                    showLoadingAndEmptyState = uiState.availableSchools.isEmpty() || uiState.schoolsErrorMessage != null || uiState.isSchoolsLoading
                )

                ExposedDropdownMenuBox(
                    expanded = schoolDropdownExpanded,
                    onExpandedChange = { schoolDropdownExpanded = !schoolDropdownExpanded }
                ) {
                    val selectedSchool = uiState.availableSchools.firstOrNull { it.schoolId == uiState.editSchoolId }
                    OutlinedTextField(
                        value = selectedSchool?.name ?: uiState.editSchoolId,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("المدرسة أو المعهد") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = schoolDropdownExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                            .testTag("edit_assignment_school_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = schoolDropdownExpanded,
                        onDismissRequest = { schoolDropdownExpanded = false }
                    ) {
                        uiState.availableSchools.forEach { s ->
                            DropdownMenuItem(
                                text = { Text("${s.name} (${s.schoolId})") },
                                onClick = {
                                    onSchoolChange(s.schoolId)
                                    schoolDropdownExpanded = false
                                }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = targetDateString,
                    onValueChange = { str ->
                        targetDateString = str
                        try {
                            val parsed = SimpleDateFormat("yyyy/MM/dd", Locale.US).parse(str)
                            if (parsed != null) onTargetDateChange(parsed.time)
                        } catch (_: Exception) {}
                    },
                    label = { Text("التاريخ المستهدف (yyyy/MM/dd)") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_assignment_date_input"),
                    singleLine = true
                )

                var statusDropdownExpanded by remember { mutableStateOf(false) }
                ExposedDropdownMenuBox(
                    expanded = statusDropdownExpanded,
                    onExpandedChange = { statusDropdownExpanded = !statusDropdownExpanded }
                ) {
                    OutlinedTextField(
                        value = formatAssignmentStatusArabic(uiState.editStatus),
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("حالة التكليف") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = statusDropdownExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                            .testTag("edit_assignment_status_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = statusDropdownExpanded,
                        onDismissRequest = { statusDropdownExpanded = false }
                    ) {
                        listOf(PlanAssignmentStatus.UPCOMING, PlanAssignmentStatus.DUE_TODAY, PlanAssignmentStatus.OVERDUE, PlanAssignmentStatus.EXEMPTED).forEach { st ->
                            DropdownMenuItem(
                                text = { Text(formatAssignmentStatusArabic(st)) },
                                onClick = {
                                    onStatusChange(st)
                                    statusDropdownExpanded = false
                                }
                            )
                        }
                    }
                }

                if (uiState.editFormError != null) {
                    Text(
                        text = uiState.editFormError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                if (uiState.isEditSubmitting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSubmit,
                enabled = !uiState.isEditSubmitting,
                modifier = Modifier.testTag("edit_assignment_submit_btn")
            ) {
                Text("حفظ التعديلات")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !uiState.isEditSubmitting) {
                Text("إلغاء")
            }
        }
    )
}

fun formatAssignmentStatusArabic(status: String): String = when (status) {
    PlanAssignmentStatus.UPCOMING -> "قادم"
    PlanAssignmentStatus.DUE_TODAY -> "اليوم"
    PlanAssignmentStatus.OVERDUE -> "متأخر"
    PlanAssignmentStatus.COMPLETED -> "مكتمل"
    PlanAssignmentStatus.EXEMPTED -> "معفى"
    else -> status
}

fun getAssignmentStatusColors(status: String): Pair<Color, Color> = when (status) {
    PlanAssignmentStatus.UPCOMING -> Color(0xFFE3F2FD) to Color(0xFF1565C0)
    PlanAssignmentStatus.DUE_TODAY -> Color(0xFFFFF3E0) to Color(0xFFE65100)
    PlanAssignmentStatus.OVERDUE -> Color(0xFFFFEBEE) to Color(0xFFC62828)
    PlanAssignmentStatus.COMPLETED -> Color(0xFFE8F5E9) to Color(0xFF2E7D32)
    PlanAssignmentStatus.EXEMPTED -> Color(0xFFECEFF1) to Color(0xFF546E7A)
    else -> Color(0xFFEEEEEE) to Color(0xFF212121)
}

@Composable
private fun SchoolsDiagnosticSection(
    uiState: PlanAssignmentsUiState,
    onRetryLoadSchools: () -> Unit,
    showLoadingAndEmptyState: Boolean
) {
    if (!showLoadingAndEmptyState) return

    Text(
        text = "الإدارة: ${uiState.planAdministrationId} | مسترجع: ${uiState.schoolsRetrievedCount} | نشط متاح: ${uiState.schoolsFilteredCount}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("create_assignment_schools_diagnostic")
    )

    if (uiState.isSchoolsLoading) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("create_assignment_schools_loading"),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(
                text = "جاري تحميل مدارس الإدارة (${uiState.planAdministrationId}) من الخادم...",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }

    if (uiState.schoolsErrorMessage != null) {
        val statusLabel = when (uiState.schoolsLoadStatus) {
            SchoolsLoadDiagnosticStatus.NETWORK_OR_DNS_ERROR -> "خطأ اتصال / DNS"
            SchoolsLoadDiagnosticStatus.PERMISSION_DENIED_ERROR -> "خطأ صلاحيات (PERMISSION_DENIED)"
            else -> "خطأ تحميل"
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("create_assignment_schools_error")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "$statusLabel${uiState.schoolsErrorCode?.let { " ($it)" } ?: ""}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                Text(
                    text = uiState.schoolsErrorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                OutlinedButton(
                    onClick = onRetryLoadSchools,
                    enabled = !uiState.isSchoolsLoading,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("create_assignment_retry_schools_btn")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("إعادة تحميل المدارس")
                }
            }
        }
    } else if (uiState.schoolsOfflineNotice != null) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("create_assignment_schools_offline_notice")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = uiState.schoolsOfflineNotice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(
                    onClick = onRetryLoadSchools,
                    enabled = !uiState.isSchoolsLoading,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("create_assignment_retry_schools_btn")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("تحديث")
                }
            }
        }
    } else if (!uiState.isSchoolsLoading && uiState.availableSchools.isEmpty()) {
        val emptyMessage = when (uiState.schoolsLoadStatus) {
            SchoolsLoadDiagnosticStatus.FILTERED_OUT_IN_APP ->
                "تم استرجاع ${uiState.schoolsRetrievedCount} مدرسة للإدارة (${uiState.planAdministrationId})، ولكن لم يتبقَّ أي مدرسة بعد التصفية (تحقق من تفعيل isActive وتطابق administrationId)."
            SchoolsLoadDiagnosticStatus.EMPTY_FROM_SERVER ->
                "نجح الاستعلام من الخادم وأرجع 0 مدارس تابعة للإدارة (${uiState.planAdministrationId})."
            else ->
                "لا توجد مدارس أو معاهد نشطة مسجلة تابعة لهذه الإدارة (${uiState.planAdministrationId})."
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = emptyMessage,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("create_assignment_no_schools_warning")
            )
            OutlinedButton(
                onClick = onRetryLoadSchools,
                enabled = !uiState.isSchoolsLoading,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("create_assignment_retry_schools_btn")
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("إعادة تحميل المدارس")
            }
        }
    }
}

