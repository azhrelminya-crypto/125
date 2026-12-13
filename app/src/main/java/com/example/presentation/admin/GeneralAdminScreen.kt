package com.example.presentation.admin

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.User

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GeneralAdminScreen(
    currentUser: User,
    onLogout: () -> Unit
) {
    var selectedTab by remember { mutableStateOf(0) }
    val tabs = listOf("الإدارات", "المدارس", "الموجهين", "التقارير")

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("لوحة المدير العام", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "${currentUser.fullName} (${currentUser.employeeId})",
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
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = MaterialTheme.colorScheme.onPrimary,
                    actionIconContentColor = MaterialTheme.colorScheme.onPrimary
                )
            )
        },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { index, title ->
                    NavigationBarItem(
                        icon = {
                            when (index) {
                                0 -> Icon(Icons.Default.Business, contentDescription = null)
                                1 -> Icon(Icons.Default.School, contentDescription = null)
                                2 -> Icon(Icons.Default.People, contentDescription = null)
                                else -> Icon(Icons.Default.BarChart, contentDescription = null)
                            }
                        },
                        label = { Text(title) },
                        selected = selectedTab == index,
                        onClick = { selectedTab = index }
                    )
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
                0 -> AdminTabContent("إدارة الإدارات التعليمية", "إضافة وتعديل ومتابعة الإدارات التعليمية على مستوى النظام.")
                1 -> AdminTabContent("إدارة المدارس والمعاهد", "ربط المدارس بالإدارات ومتابعة حالتها.")
                2 -> AdminTabContent("إدارة الموجهين والحسابات", "اعتماد الحسابات وتوزيع الصلاحيات.")
                3 -> AdminTabContent("التقارير والمؤشرات الإدارية", "استخراج التقارير اليومية والشهرية وتصديرها PDF / CSV.")
            }
        }
    }
}

@Composable
fun AdminTabContent(title: String, description: String) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(text = title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
