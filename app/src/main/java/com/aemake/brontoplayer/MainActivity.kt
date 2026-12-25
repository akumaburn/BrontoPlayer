package com.aemake.brontoplayer

import android.Manifest
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.drawable.toDrawable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.aemake.brontoplayer.di.ServiceLocator
import com.aemake.brontoplayer.ui.BrontoApp
import com.aemake.brontoplayer.ui.theme.BrontoTheme
import com.aemake.brontoplayer.ui.theme.isDarkTheme
import com.aemake.brontoplayer.util.BackgroundPermissions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* status read on demand */ }

    /** Read by the system bar styles, which the platform re-evaluates on configuration changes. */
    private var isDark = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        styleSystemBars()
        val settingsRepository = ServiceLocator.settingsRepository
        // A small local read; starting from defaults instead would flash the wrong theme.
        val initialSettings = runBlocking { settingsRepository.settings.first() }
        setContent {
            val settings by settingsRepository.settings.collectAsStateWithLifecycle(initialValue = initialSettings)
            val dark = isDarkTheme(settings.themeMode)
            BrontoTheme(themeMode = settings.themeMode, dynamicColor = settings.dynamicColor) {
                val background = MaterialTheme.colorScheme.background
                LaunchedEffect(dark, background) { matchWindowToTheme(dark, background.toArgb()) }
                Surface(modifier = Modifier.fillMaxSize(), color = background) {
                    BrontoApp()
                }
            }
        }
        if (savedInstanceState == null) maybeRequestNotificationPermission()
    }

    override fun onStart() {
        super.onStart()
        ServiceLocator.playbackConnection.connect()
        ServiceLocator.billingManager.reconcileOutstanding()
    }

    override fun onStop() {
        super.onStop()
        ServiceLocator.playbackConnection.release()
    }

    /** Matches the system bar icons and window background to the app's theme, not the device's. */
    private fun matchWindowToTheme(dark: Boolean, background: Int) {
        isDark = dark
        styleSystemBars()
        window.setBackgroundDrawable(background.toDrawable())
    }

    private fun styleSystemBars() {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { isDark },
            navigationBarStyle = SystemBarStyle.auto(NAV_SCRIM_LIGHT, NAV_SCRIM_DARK) { isDark },
        )
    }

    private fun maybeRequestNotificationPermission() {
        if (!BackgroundPermissions.needsNotificationPermission() ||
            BackgroundPermissions.hasNotificationPermission(this)
        ) {
            return
        }
        lifecycleScope.launch {
            if (ServiceLocator.settingsRepository.claimNotificationRequest()) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private companion object {
        /** Scrims behind three-button navigation, matching the platform defaults. */
        val NAV_SCRIM_LIGHT = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        val NAV_SCRIM_DARK = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
    }
}
