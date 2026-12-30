package com.lunashot.camera

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.lunashot.camera.ui.screens.CameraScreen
import com.lunashot.camera.ui.theme.LunaShotTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LunaShotTheme {
                CameraScreen()
            }
        }
    }
}
