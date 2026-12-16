// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import com.dhivalabs.aquascan.ui.AquaScanTheme
import com.dhivalabs.aquascan.ui.CameraScreen
import com.dhivalabs.aquascan.ui.CropScreen
import com.dhivalabs.aquascan.ui.LibraryScreen
import com.dhivalabs.aquascan.ui.ReviewScreen
import com.dhivalabs.aquascan.ui.TextScreen

class MainActivity : ComponentActivity() {
    private val vm: ScanViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Documents are private: keep them out of screenshots and the recents preview.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            AquaScanTheme {
                App(vm) { finish() }
            }
        }
    }
}

@Composable
private fun App(vm: ScanViewModel, close: () -> Unit) {
    BackHandler { if (!vm.back()) close() }
    when (val s = vm.screen) {
        Screen.Library -> LibraryScreen(vm)
        Screen.Camera -> CameraScreen(vm)
        Screen.Review -> ReviewScreen(vm)
        is Screen.Crop -> CropScreen(vm, s.pageId)
        Screen.Text -> TextScreen(vm)
    }
}
