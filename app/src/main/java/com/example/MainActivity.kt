package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import com.example.modules.chat.ChatViewModel
import com.example.modules.core.WorkstationViewModel
import com.example.modules.navigation.DevOSAppRoot

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val appContainer = (application as DevOSApplication).container
        val chatViewModel: ChatViewModel by viewModels { ChatViewModel.Factory(appContainer) }
        val workstationViewModel: WorkstationViewModel by viewModels { WorkstationViewModel.Factory(appContainer) }

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            DevOSAppRoot(
                chatViewModel = chatViewModel,
                workstationViewModel = workstationViewModel,
                widthSizeClass = windowSizeClass.widthSizeClass
            )
        }
    }
}
