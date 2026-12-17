package com.example.presentation.supervisor

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.domain.model.PlanAssignment
import com.example.domain.model.School
import com.example.domain.model.Visit
import com.example.domain.model.VisitSyncStatus
import com.example.presentation.plans.formatAssignmentStatusArabic
import com.example.presentation.plans.getAssignmentStatusColors
import com.example.security.VisitValidator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SupervisorVisitsTabContent(
    viewModel: SupervisorVisitsViewModel
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val dateFormat = remember { SimpleDateFormat("yyyy/MM/dd", Locale("ar")) }

    val openAssignments = remember(uiState.assignments) {
        uiState.assignments.filter { VisitValidator.isAssignmentEligibleForVisit(it.status) }
    }

    // Permission launcher for Location
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val fineGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarseGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (fineGranted || coarseGranted) {
            viewModel.acquireGpsLocation()
        } else {
            viewModel.onPermissionDenied()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("supervisor_visits_screen")
    ) {
        // Summary & Actions Card
        Card(
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "تسجيل ومتابعة الزيارات الميدانية",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "الإدارة التعليمية: ${uiState.currentUser.administrationId} | وضع العمل: دون اتصال (Offline-first)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = viewModel::refresh,
                        enabled = !uiState.isRefreshing,
                        modifier = Modifier.testTag("visits_refresh_button")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "تحديث البيانات")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatisticPill(
                        label = "المدارس التابعة",
                        count = "${uiState.availableSchools.size}",
                        modifier = Modifier.weight(1f)
                    )
                    StatisticPill(
                        label = "التكليفات المعلقة",
                        count = "${openAssignments.size}",
                        modifier = Modifier.weight(1f)
                    )
                    StatisticPill(
                        label = "الزيارات المسجلة",
                        count = "${uiState.visits.size}",
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { viewModel.openRecordVisitDialog() },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("start_record_visit_btn")
                    ) {
                        Icon(Icons.Default.AddLocationAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("تسجيل زيارة")
                    }
                    OutlinedButton(
                        onClick = viewModel::syncVisits,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("sync_visits_action_btn")
                    ) {
                        Icon(Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("مزامنة المعلق")
                    }
                }
            }
        }

        if (uiState.isRefreshing) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (uiState.errorMessage != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .testTag("visits_error_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = uiState.errorMessage ?: "",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    OutlinedButton(
                        onClick = viewModel::refresh,
                        modifier = Modifier.testTag("visits_retry_button")
                    ) {
                        Text("إعادة المحاولة")
                    }
                    IconButton(onClick = viewModel::clearMessages) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }
            }
        }

        if (uiState.successMessage != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .testTag("visits_success_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = uiState.successMessage ?: "",
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = viewModel::clearMessages) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }
            }
        }

        // Sub Tabs: Assignments awaiting visit vs Recorded visits
        TabRow(
            selectedTabIndex = uiState.selectedSubTab,
            modifier = Modifier.padding(bottom = 8.dp)
        ) {
            Tab(
                selected = uiState.selectedSubTab == 0,
                onClick = { viewModel.onSubTabSelected(0) },
                text = { Text("التكليفات بانتظار الزيارة (${openAssignments.size})") },
                modifier = Modifier.testTag("subtab_open_assignments")
            )
            Tab(
                selected = uiState.selectedSubTab == 1,
                onClick = { viewModel.onSubTabSelected(1) },
                text = { Text("الزيارات المسجلة محليًا (${uiState.visits.size})") },
                modifier = Modifier.testTag("subtab_recorded_visits")
            )
        }

        // Tab Content
        when (uiState.selectedSubTab) {
            0 -> OpenAssignmentsList(
                assignments = openAssignments,
                schools = uiState.availableSchools,
                dateFormat = dateFormat,
                onRecordVisitForAssignment = { asg ->
                    viewModel.openRecordVisitDialog(assignment = asg)
                }
            )
            1 -> RecordedVisitsList(
                visits = uiState.visits,
                dateFormat = dateFormat,
                onVisitClick = viewModel::selectVisitForDetails,
                onRetryVisit = viewModel::retryVisit
            )
        }
    }

    // Dialogs
    if (uiState.isRecordVisitDialogVisible) {
        RecordVisitDialog(
            uiState = uiState,
            dateFormat = dateFormat,
            onDismiss = viewModel::closeRecordVisitDialog,
            onSchoolSelected = viewModel::onSchoolSelected,
            onAssignmentSelected = viewModel::onAssignmentSelected,
            onNotesChange = viewModel::onNotesChange,
            onVisitDateChange = viewModel::onVisitDateChange,
            onIsExemptedChange = viewModel::onIsExemptedChange,
            onRequestGps = {
                val hasFine = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                val hasCoarse = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED

                if (hasFine || hasCoarse) {
                    viewModel.acquireGpsLocation()
                } else {
                    locationPermissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    )
                }
            },
            onSubmit = viewModel::submitVisit
        )
    }

    if (uiState.selectedVisitForDetails != null) {
        RecordedVisitDetailsDialog(
            visit = uiState.selectedVisitForDetails!!,
            dateFormat = dateFormat,
            onDismiss = { viewModel.selectVisitForDetails(null) }
        )
    }
}

@Composable
private fun StatisticPill(
    label: String,
    count: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = count,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun OpenAssignmentsList(
    assignments: List<PlanAssignment>,
    schools: List<School>,
    dateFormat: SimpleDateFormat,
    onRecordVisitForAssignment: (PlanAssignment) -> Unit
) {
    if (assignments.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp)
                .testTag("empty_assignments_view"),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Default.AssignmentLate,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp),
                    tint = MaterialTheme.colorScheme.outline
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "لا توجد تكليفات زيارات معلقة مسندة إليك حاليًا.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "يمكنك تسجيل زيارة مباشرة باختيار المدرسة من زر «تسجيل زيارة ميدانية جديدة».",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag("open_assignments_list"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(assignments, key = { it.assignmentId }) { asg ->
                val school = schools.firstOrNull { it.schoolId == asg.schoolId }
                val statusColors = getAssignmentStatusColors(asg.status)

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("open_assignment_card_${asg.assignmentId}"),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = school?.name ?: "المدرسة: ${asg.schoolId}",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "تكليف: ${asg.assignmentId} | الخطة: ${asg.planId}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = statusColors.first
                            ) {
                                Text(
                                    text = formatAssignmentStatusArabic(asg.status),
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
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "التاريخ المستهدف: ${dateFormat.format(Date(asg.targetDate))}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Button(
                                onClick = { onRecordVisitForAssignment(asg) },
                                modifier = Modifier.testTag("record_visit_for_assignment_btn_${asg.assignmentId}"),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.Default.EditLocationAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("تسجيل الزيارة", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecordedVisitsList(
    visits: List<Visit>,
    dateFormat: SimpleDateFormat,
    onVisitClick: (Visit) -> Unit,
    onRetryVisit: (String) -> Unit
) {
    if (visits.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp)
                .testTag("empty_visits_view"),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Default.LocationOff,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp),
                    tint = MaterialTheme.colorScheme.outline
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "لم يتم تسجيل أي زيارات ميدانية محليًا حتى الآن.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "استخدم زر تسجيل الزيارة لتوثيق الزيارات الميدانية مع التقاط موقع GPS وحفظها بأمان.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag("recorded_visits_list"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(visits, key = { it.visitId }) { visit ->
                Card(
                    onClick = { onVisitClick(visit) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("visit_card_${visit.visitId}"),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = visit.schoolName,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "معرّف الزيارة: ${visit.visitId}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                            val syncLabel = formatVisitSyncStatusArabic(visit.syncStatus)
                            val isSynced = visit.syncStatus == VisitSyncStatus.SYNCED
                            val isFailed = visit.syncStatus == VisitSyncStatus.FAILED
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = when {
                                    isSynced -> Color(0xFFE8F5E9)
                                    isFailed -> Color(0xFFFFEBEE)
                                    else -> Color(0xFFFFF3E0)
                                }
                            ) {
                                Text(
                                    text = syncLabel,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = when {
                                        isSynced -> Color(0xFF2E7D32)
                                        isFailed -> Color(0xFFC62828)
                                        else -> Color(0xFFE65100)
                                    }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "تاريخ الزيارة: ${dateFormat.format(Date(visit.visitDate))}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Place, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(modifier = Modifier.width(2.dp))
                                Text(
                                    text = "${String.format(Locale.US, "%.4f", visit.latitude)}, ${String.format(Locale.US, "%.4f", visit.longitude)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        if (visit.notes.isNotBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "الملاحظات: ${visit.notes}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2
                            )
                        }

                        if (visit.syncStatus != VisitSyncStatus.SYNCED) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                OutlinedButton(
                                    onClick = { onRetryVisit(visit.visitId) },
                                    modifier = Modifier.testTag("retry_sync_btn_${visit.visitId}"),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Sync,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "إعادة محاولة المزامنة",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordVisitDialog(
    uiState: SupervisorVisitsUiState,
    dateFormat: SimpleDateFormat,
    onDismiss: () -> Unit,
    onSchoolSelected: (String) -> Unit,
    onAssignmentSelected: (String) -> Unit,
    onNotesChange: (String) -> Unit,
    onVisitDateChange: (Long) -> Unit,
    onIsExemptedChange: (Boolean) -> Unit,
    onRequestGps: () -> Unit,
    onSubmit: () -> Unit
) {
    var schoolDropdownExpanded by remember { mutableStateOf(false) }
    var assignmentDropdownExpanded by remember { mutableStateOf(false) }

    val schoolAssignments = remember(uiState.recordSchoolId, uiState.assignments) {
        uiState.assignments.filter {
            it.schoolId == uiState.recordSchoolId && VisitValidator.isAssignmentEligibleForVisit(it.status)
        }
    }

    var visitDateString by remember(uiState.recordVisitDateMillis) {
        mutableStateOf(SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(uiState.recordVisitDateMillis)))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("record_visit_dialog"),
        title = {
            Text(
                text = "تسجيل زيارة ميدانية جديدة",
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("record_visit_dialog_title")
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // School Dropdown
                if (uiState.availableSchools.isEmpty()) {
                    Text(
                        text = "لا توجد مدارس نشطة مسجلة تابعة لإدارتك التعليمية (${uiState.currentUser.administrationId}).",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    ExposedDropdownMenuBox(
                        expanded = schoolDropdownExpanded,
                        onExpandedChange = { schoolDropdownExpanded = !schoolDropdownExpanded }
                    ) {
                        OutlinedTextField(
                            value = uiState.recordSchoolName.ifBlank { "اختر المدرسة أو المعهد" },
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("المدرسة أو المعهد المزار *") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = schoolDropdownExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                                .testTag("visit_school_dropdown")
                        )
                        ExposedDropdownMenu(
                            expanded = schoolDropdownExpanded,
                            onDismissRequest = { schoolDropdownExpanded = false }
                        ) {
                            uiState.availableSchools.forEach { s ->
                                DropdownMenuItem(
                                    text = { Text("${s.name} (${s.schoolId})") },
                                    onClick = {
                                        onSchoolSelected(s.schoolId)
                                        schoolDropdownExpanded = false
                                    },
                                    modifier = Modifier.testTag("visit_school_option_${s.schoolId}")
                                )
                            }
                        }
                    }
                }

                // Assignment Dropdown
                if (schoolAssignments.isNotEmpty()) {
                    ExposedDropdownMenuBox(
                        expanded = assignmentDropdownExpanded,
                        onExpandedChange = { assignmentDropdownExpanded = !assignmentDropdownExpanded }
                    ) {
                        val selectedLabel = schoolAssignments.firstOrNull { it.assignmentId == uiState.recordAssignmentId }?.let {
                            "تكليف: ${it.assignmentId} (${dateFormat.format(Date(it.targetDate))})"
                        } ?: "اختر التكليف المرتبط بالزيارة"

                        OutlinedTextField(
                            value = selectedLabel,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("التكليف المرتبط بالزيارة *") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = assignmentDropdownExpanded) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                                .testTag("visit_assignment_dropdown")
                        )
                        ExposedDropdownMenu(
                            expanded = assignmentDropdownExpanded,
                            onDismissRequest = { assignmentDropdownExpanded = false }
                        ) {
                            schoolAssignments.forEach { asg ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text("تكليف: ${asg.assignmentId} (الخطة: ${asg.planId})")
                                            Text(
                                                "التاريخ المستهدف: ${dateFormat.format(Date(asg.targetDate))} - ${formatAssignmentStatusArabic(asg.status)}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    },
                                    onClick = {
                                        onAssignmentSelected(asg.assignmentId)
                                        assignmentDropdownExpanded = false
                                    },
                                    modifier = Modifier.testTag("visit_assignment_option_${asg.assignmentId}")
                                )
                            }
                        }
                    }
                } else if (uiState.recordSchoolId.isNotBlank()) {
                    Text(
                        text = "تنبيه: لا يوجد تكليف زيارة مفتوح مسجل لهذه المدرسة للموجه الحالي.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("visit_no_assignment_warning")
                    )
                }

                // Actual Visit Date
                OutlinedTextField(
                    value = visitDateString,
                    onValueChange = { str ->
                        visitDateString = str
                        try {
                            val parsed = SimpleDateFormat("yyyy/MM/dd", Locale.US).parse(str)
                            if (parsed != null) onVisitDateChange(parsed.time)
                        } catch (_: Exception) {}
                    },
                    label = { Text("تاريخ الزيارة الفعلي (yyyy/MM/dd) *") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("visit_date_input"),
                    singleLine = true
                )

                // GPS Section
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "موقع الزيارة الجغرافي (GPS) *",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Button(
                                onClick = onRequestGps,
                                enabled = uiState.gpsStatus != GpsAcquisitionStatus.ACQUIRING && !uiState.isRecordSubmitting,
                                modifier = Modifier.testTag("gps_capture_button"),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                if (uiState.gpsStatus == GpsAcquisitionStatus.ACQUIRING) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("جاري التحديد...")
                                } else {
                                    Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(if (uiState.latitude != null) "تحديث الموقع" else "التقاط موقع GPS")
                                }
                            }
                        }

                        // GPS Status Info
                        when (uiState.gpsStatus) {
                            GpsAcquisitionStatus.SUCCESS -> {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = Color(0xFFE8F5E9),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("gps_status_success")
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF2E7D32), modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = "تم التقاط إحداثيات الموقع الحقيقية بنجاح:",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = Color(0xFF2E7D32)
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "خط العرض: ${uiState.latitude} | خط الطول: ${uiState.longitude}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color(0xFF1B5E20),
                                            modifier = Modifier.testTag("gps_coordinates_display")
                                        )
                                        Text(
                                            text = "دقة التحديد: ±${uiState.accuracyMeters?.let { String.format(Locale.US, "%.1f", it) }} متر",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFF2E7D32)
                                        )
                                    }
                                }
                            }
                            GpsAcquisitionStatus.PERMISSION_DENIED -> {
                                Text(
                                    text = uiState.gpsErrorMessage ?: "صلاحية الموقع الجغرافي (GPS) غير ممنوحة. يرجى تفعيل إذن الموقع للمتابعة.",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.testTag("gps_status_permission_denied")
                                )
                            }
                            GpsAcquisitionStatus.GPS_DISABLED -> {
                                Text(
                                    text = uiState.gpsErrorMessage ?: "خدمة الموقع (GPS) معطلة على الجهاز. يرجى تفعيل الموقع من الإعدادات.",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.testTag("gps_status_disabled")
                                )
                            }
                            GpsAcquisitionStatus.FAILED -> {
                                Text(
                                    text = uiState.gpsErrorMessage ?: "تعذر تحديد الموقع الجغرافي. تأكد من تشغيل GPS والتواجد في مكان مفتوح.",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.testTag("gps_status_failed")
                                )
                            }
                            GpsAcquisitionStatus.ACQUIRING -> {
                                Text(
                                    text = "جاري الاتصال بأقمار GPS لتحديد الإحداثيات الحقيقية بدقة...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            GpsAcquisitionStatus.IDLE -> {
                                Text(
                                    text = "لم يتم التقاط الموقع بعد. يجب التقاط إحداثيات GPS الحقيقية قبل حفظ الزيارة.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("gps_status_idle")
                                )
                            }
                        }
                    }
                }

                // Notes Input
                OutlinedTextField(
                    value = uiState.recordNotes,
                    onValueChange = onNotesChange,
                    label = { Text("الملاحظات والتوصيات الميدانية") },
                    supportingText = {
                        Text(
                            text = "${uiState.recordNotes.length} / 2000",
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = androidx.compose.ui.text.style.TextAlign.End
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("visit_notes_input"),
                    minLines = 3,
                    maxLines = 5
                )

                // Exemption Checkbox
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = uiState.recordIsExempted,
                        onCheckedChange = onIsExemptedChange,
                        modifier = Modifier.testTag("visit_exempted_checkbox")
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "توثيق تعذر الزيارة لسبب طارئ / إعفاء",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                if (uiState.recordFormError != null) {
                    Text(
                        text = uiState.recordFormError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("visit_form_error")
                    )
                }

                if (uiState.isRecordSubmitting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSubmit,
                enabled = !uiState.isRecordSubmitting &&
                    uiState.recordSchoolId.isNotBlank() &&
                    uiState.recordAssignmentId.isNotBlank() &&
                    uiState.latitude != null &&
                    uiState.longitude != null,
                modifier = Modifier.testTag("submit_visit_button")
            ) {
                Text("حفظ الزيارة محليًا")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !uiState.isRecordSubmitting,
                modifier = Modifier.testTag("cancel_visit_button")
            ) {
                Text("إلغاء")
            }
        }
    )
}

@Composable
fun RecordedVisitDetailsDialog(
    visit: Visit,
    dateFormat: SimpleDateFormat,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("تفاصيل الزيارة الميدانية", fontWeight = FontWeight.Bold)
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VisitDetailRow("معرّف الزيارة:", visit.visitId)
                VisitDetailRow("المدرسة / المعهد:", visit.schoolName)
                VisitDetailRow("معرّف المدرسة:", visit.schoolId)
                VisitDetailRow("الموجه المسؤول:", visit.supervisorName)
                VisitDetailRow("الإدارة التعليمية:", visit.administrationId)
                VisitDetailRow("معرّف الخطة:", visit.planId)
                VisitDetailRow("معرّف التكليف:", visit.assignmentId ?: "غير محدد")
                VisitDetailRow("تاريخ الزيارة:", dateFormat.format(Date(visit.visitDate)))
                VisitDetailRow("حالة الزيارة:", visit.status ?: "SUBMITTED")
                VisitDetailRow("حالة المزامنة:", formatVisitSyncStatusArabic(visit.syncStatus))
                VisitDetailRow("إحداثيات GPS:", "${visit.latitude}, ${visit.longitude}")
                VisitDetailRow("دقة GPS:", "±${visit.gpsAccuracyMeters} م")
                VisitDetailRow("رابط الخرائط:", visit.googleMapsUrl)
                if (visit.isExempted == true) {
                    VisitDetailRow("حالة الإعفاء:", "معفى / تعذر تنفيذ الزيارة")
                }
                if (visit.notes.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("الملاحظات:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    Text(visit.notes, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("visit_details_close_btn")
            ) {
                Text("إغلاق")
            }
        }
    )
}

@Composable
private fun VisitDetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}

private fun formatVisitSyncStatusArabic(syncStatus: String): String = when (syncStatus) {
    VisitSyncStatus.SYNCED -> "تمت المزامنة"
    VisitSyncStatus.PENDING -> "بانتظار المزامنة (محليًا)"
    VisitSyncStatus.RETRY_PENDING -> "بانتظار إعادة المحاولة (محليًا)"
    VisitSyncStatus.SYNCING -> "جاري المزامنة (محليًا)"
    VisitSyncStatus.FAILED -> "فشلت المزامنة (محفوظ محليًا)"
    VisitSyncStatus.LOCAL_ONLY -> "محفوظ محليًا"
    else -> "محفوظ محليًا ($syncStatus)"
}
