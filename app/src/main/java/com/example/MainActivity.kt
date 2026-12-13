package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.di.AppContainer
import com.example.presentation.navigation.SupervisorNavGraph
import com.example.ui.theme.SupervisorTrackingTheme

class MainActivity : ComponentActivity() {
    private val appContainerLazy = lazy {
        AppContainer(applicationContext)
    }
    private val appContainer: AppContainer by appContainerLazy

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            SupervisorTrackingTheme {
                SupervisorNavGraph(appContainer = appContainer)
            }
        }
    }

    override fun onDestroy() {
        if (appContainerLazy.isInitialized()) {
            appContainer.dispose()
        }
        super.onDestroy()
    }
}
