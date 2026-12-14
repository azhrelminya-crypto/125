package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.di.AppContainer
import com.example.presentation.navigation.SupervisorNavGraph
import com.example.ui.theme.SupervisorTrackingTheme

class MainActivity : ComponentActivity() {
    internal val appContainer: AppContainer
        get() = (application as SupervisorApplication).appContainer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            SupervisorTrackingTheme {
                SupervisorNavGraph(appContainer = appContainer)
            }
        }
    }
}
