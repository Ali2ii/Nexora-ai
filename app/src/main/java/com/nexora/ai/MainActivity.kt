package com.nexora.ai

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nexora.ai.NexoraApplication
import com.nexora.ai.ui.NexoraApp
import com.nexora.ai.ui.NexoraViewModel
import com.nexora.ai.ui.theme.NexoraTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as NexoraApplication
        setContent {
            val vm: NexoraViewModel = viewModel(
                factory = NexoraViewModel.Factory(applicationContext, app.container)
            )
            val prefs by vm.preferences.collectAsStateWithLifecycle()
            NexoraTheme(darkTheme = prefs.darkTheme) {
                NexoraApp(viewModel = vm)
            }
        }
    }
}
