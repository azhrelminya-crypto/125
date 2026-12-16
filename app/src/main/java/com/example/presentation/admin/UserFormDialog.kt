package com.example.presentation.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.security.EmployeeIdAuthMapper

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserFormDialog(
    uiState: UsersUiState,
    onDismiss: () -> Unit,
    onEmployeeIdChange: (String) -> Unit,
    onFullNameChange: (String) -> Unit,
    onAdministrationChange: (String) -> Unit,
    onSpecializationChange: (String) -> Unit,
    onPhoneChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onSubmit: () -> Unit
) {
    val activeAdministrations = remember(uiState.administrations) {
        uiState.administrations.filter { it.isActive }
    }
    var adminMenuExpanded by remember { mutableStateOf(false) }

    val selectedAdminLabel = remember(uiState.formAdministrationId, activeAdministrations) {
        activeAdministrations.firstOrNull { it.administrationId == uiState.formAdministrationId }
            ?.let { "${it.name} (${it.administrationId})" }
            ?: uiState.formAdministrationId.takeIf { it.isNotBlank() }
            ?: "اختر الإدارة التعليمية"
    }

    val normalizedPreviewId = remember(uiState.formEmployeeId) {
        EmployeeIdAuthMapper.normalize(uiState.formEmployeeId)
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        AlertDialog(
            onDismissRequest = {
                if (!uiState.isCreatingSupervisor) {
                    onDismiss()
                }
            },
            modifier = Modifier.testTag("user_form_dialog"),
            title = {
                Text(
                    text = "إضافة موجه جديد",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Info,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "الدور: موجه • الحالة الأولية: نشط وبانتظار الاعتماد الإداري",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }

                        OutlinedTextField(
                            value = uiState.formEmployeeId,
                            onValueChange = onEmployeeIdChange,
                            label = { Text("الرقم الوظيفي *") },
                            supportingText = {
                                if (uiState.formEmployeeIdError != null) {
                                    Text(
                                        text = uiState.formEmployeeIdError,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                } else if (EmployeeIdAuthMapper.isValidNormalizedId(normalizedPreviewId)) {
                                    Text(
                                        text = "البريد الداخلي المشتق: ${EmployeeIdAuthMapper.deriveInternalEmail(normalizedPreviewId)}"
                                    )
                                } else {
                                    Text("أحرف إنجليزية وأرقام و(- أو _) من 3 إلى 40 حرفًا")
                                }
                            },
                            isError = uiState.formEmployeeIdError != null,
                            enabled = !uiState.isCreatingSupervisor,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Ascii,
                                imeAction = ImeAction.Next
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("user_form_employee_id_input")
                        )

                        OutlinedTextField(
                            value = uiState.formFullName,
                            onValueChange = onFullNameChange,
                            label = { Text("الاسم الكامل *") },
                            supportingText = uiState.formFullNameError?.let { err ->
                                { Text(text = err, color = MaterialTheme.colorScheme.error) }
                            },
                            isError = uiState.formFullNameError != null,
                            enabled = !uiState.isCreatingSupervisor,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("user_form_full_name_input")
                        )

                        ExposedDropdownMenuBox(
                            expanded = adminMenuExpanded,
                            onExpandedChange = {
                                if (!uiState.isCreatingSupervisor) {
                                    adminMenuExpanded = !adminMenuExpanded
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedTextField(
                                value = selectedAdminLabel,
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("الإدارة التابع لها *") },
                                trailingIcon = {
                                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = adminMenuExpanded)
                                },
                                supportingText = {
                                    if (uiState.formAdministrationIdError != null) {
                                        Text(
                                            text = uiState.formAdministrationIdError,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    } else if (activeAdministrations.isEmpty()) {
                                        Text(
                                            text = "لا توجد إدارات تعليمية نشطة متاحة حاليًا.",
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                },
                                isError = uiState.formAdministrationIdError != null,
                                enabled = !uiState.isCreatingSupervisor,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = !uiState.isCreatingSupervisor)
                                    .testTag("user_form_administration_dropdown")
                            )

                            ExposedDropdownMenu(
                                expanded = adminMenuExpanded,
                                onDismissRequest = { adminMenuExpanded = false }
                            ) {
                                activeAdministrations.forEach { admin ->
                                    DropdownMenuItem(
                                        text = { Text("${admin.name} (${admin.administrationId})") },
                                        onClick = {
                                            onAdministrationChange(admin.administrationId)
                                            adminMenuExpanded = false
                                        },
                                        modifier = Modifier.testTag("user_form_admin_option_${admin.administrationId}")
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = uiState.formSpecialization,
                            onValueChange = onSpecializationChange,
                            label = { Text("التخصص") },
                            supportingText = uiState.formSpecializationError?.let { err ->
                                { Text(text = err, color = MaterialTheme.colorScheme.error) }
                            },
                            isError = uiState.formSpecializationError != null,
                            enabled = !uiState.isCreatingSupervisor,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("user_form_specialization_input")
                        )

                        OutlinedTextField(
                            value = uiState.formPhone,
                            onValueChange = onPhoneChange,
                            label = { Text("رقم الهاتف") },
                            supportingText = uiState.formPhoneError?.let { err ->
                                { Text(text = err, color = MaterialTheme.colorScheme.error) }
                            },
                            isError = uiState.formPhoneError != null,
                            enabled = !uiState.isCreatingSupervisor,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Phone,
                                imeAction = ImeAction.Next
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("user_form_phone_input")
                        )

                        OutlinedTextField(
                            value = uiState.formInitialPassword,
                            onValueChange = onPasswordChange,
                            label = { Text("كلمة المرور الأولية *") },
                            supportingText = {
                                if (uiState.formPasswordError != null) {
                                    Text(
                                        text = uiState.formPasswordError,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                } else {
                                    Text("6 أحرف على الأقل")
                                }
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = onTogglePasswordVisibility,
                                    enabled = !uiState.isCreatingSupervisor,
                                    modifier = Modifier.testTag("user_form_toggle_password_button")
                                ) {
                                    Icon(
                                        imageVector = if (uiState.isFormPasswordVisible) {
                                            Icons.Default.VisibilityOff
                                        } else {
                                            Icons.Default.Visibility
                                        },
                                        contentDescription = if (uiState.isFormPasswordVisible) {
                                            "إخفاء كلمة المرور"
                                        } else {
                                            "إظهار كلمة المرور"
                                        }
                                    )
                                }
                            },
                            isError = uiState.formPasswordError != null,
                            enabled = !uiState.isCreatingSupervisor,
                            singleLine = true,
                            visualTransformation = if (uiState.isFormPasswordVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("user_form_password_input")
                        )
                    }

                    if (uiState.formSubmissionError != null) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = uiState.formSubmissionError,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier
                                    .padding(10.dp)
                                    .testTag("user_form_error_text")
                            )
                        }
                    }

                    if (uiState.isCreatingSupervisor) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                                .testTag("user_form_loading_indicator"),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp))
                                Text(
                                    text = "جاري إنشاء حساب الموجه وحفظ الملف...",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = onSubmit,
                    enabled = !uiState.isCreatingSupervisor,
                    modifier = Modifier.testTag("user_form_submit_button")
                ) {
                    Text("إنشاء الحساب")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismiss,
                    enabled = !uiState.isCreatingSupervisor,
                    modifier = Modifier.testTag("user_form_cancel_button")
                ) {
                    Text("إلغاء")
                }
            }
        )
    }
}
