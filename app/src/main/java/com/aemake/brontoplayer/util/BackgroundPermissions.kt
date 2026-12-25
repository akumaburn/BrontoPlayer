package com.aemake.brontoplayer.util

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri

/**
 * Helpers for the two runtime asks that keep audiobooks playing in the background:
 *  - POST_NOTIFICATIONS (Android 13+): required to show the media notification that backs the
 *    foreground service.
 *  - Battery-optimization exemption: asks the OS to stop killing the app in the background so
 *    long playback sessions are not cut off.
 */
object BackgroundPermissions {

    private const val TAG = "BackgroundPermissions"

    fun needsNotificationPermission(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun hasNotificationPermission(context: Context): Boolean {
        if (!needsNotificationPermission()) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Whether the system reports that a rationale should be shown for the notification permission.
     * It is false before the first refusal and again once the system no longer shows the dialog.
     */
    fun shouldShowNotificationRationale(activity: Activity): Boolean =
        needsNotificationPermission() &&
            ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    /**
     * Intent that opens the system dialog asking to ignore battery optimizations for this app.
     * Uses the app-specific request action so the user gets a one-tap allow dialog.
     */
    @SuppressLint("BatteryLife")
    fun requestIgnoreBatteryOptimizationsIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = "package:${context.packageName}".toUri()
        }

    /** Fallback intent to the full battery-optimization list (used if the direct request fails). */
    fun batteryOptimizationSettingsIntent(): Intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

    /** Opens this app's notification settings, or its general details page if there is no such screen. */
    fun openAppNotificationSettings(context: Context) {
        try {
            context.startActivity(appNotificationSettingsIntent(context))
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No notification settings screen; opening app details", e)
            context.startActivity(appDetailsSettingsIntent(context))
        }
    }

    fun appNotificationSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }

    private fun appDetailsSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = "package:${context.packageName}".toUri()
        }
}
