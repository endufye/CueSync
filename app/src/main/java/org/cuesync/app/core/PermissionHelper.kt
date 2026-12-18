package org.cuesync.app.core

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.util.Locale

enum class OemBrand {
    XIAOMI,
    SAMSUNG,
    HONOR_HUAWEI,
    GENERIC
}

data class PermissionSnapshot(
    val postNotifications: Boolean,
    val postNotificationsApplicable: Boolean,
    val exactAlarm: Boolean,
    val exactAlarmApplicable: Boolean,
    val overlay: Boolean,
    val notificationListener: Boolean,
    val dndPolicy: Boolean,
    val bluetooth: Boolean,
    val batteryOptimization: Boolean
) {
    val requiredTotal: Int
        get() = 3 + (if (postNotificationsApplicable) 1 else 0) + (if (exactAlarmApplicable) 1 else 0)

    val requiredGranted: Int
        get() {
            var count = 0
            if (postNotificationsApplicable && postNotifications) count++
            if (exactAlarmApplicable && exactAlarm) count++
            if (overlay) count++
            if (bluetooth) count++
            if (batteryOptimization) count++
            return count
        }
}

object PermissionHelper {

    fun snapshot(context: Context): PermissionSnapshot {
        val notifApplicable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val exactApplicable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

        return PermissionSnapshot(
            postNotifications = isPostNotificationsGranted(context),
            postNotificationsApplicable = notifApplicable,
            exactAlarm = isExactAlarmGranted(context),
            exactAlarmApplicable = exactApplicable,
            overlay = isOverlayGranted(context),
            notificationListener = isNotificationListenerEnabled(context),
            dndPolicy = isDndPolicyGranted(context),
            bluetooth = isBluetoothGranted(context),
            batteryOptimization = isIgnoringBatteryOptimizations(context)
        )
    }

    fun isPostNotificationsGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isExactAlarmGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        return alarmManager?.canScheduleExactAlarms() == true
    }

    fun isOverlayGranted(context: Context): Boolean {
        return Settings.canDrawOverlays(context)
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false

        val expected = ComponentName(
            context.packageName,
            "${context.packageName}.triggers.CueNotificationListenerService"
        )
        val flatFull = expected.flattenToString()
        val flatShort = expected.flattenToShortString()
        return enabled.split(':').any { entry ->
            entry.equals(flatFull, ignoreCase = true) ||
                entry.equals(flatShort, ignoreCase = true)
        }
    }

    fun isDndPolicyGranted(context: Context): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        return nm?.isNotificationPolicyAccessGranted == true
    }

    fun bluetoothRuntimePermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            )
        } else {
            // Android 8-11 uses install-time BLUETOOTH permissions for paired RFCOMM devices
            emptyArray()
        }
    }

    fun isBluetoothGranted(context: Context): Boolean {
        return bluetoothRuntimePermissions().all { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    }

    fun detectOemBrand(): OemBrand {
        val signature = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase(Locale.US)
        return when {
            "xiaomi" in signature || "redmi" in signature || "poco" in signature -> OemBrand.XIAOMI
            "samsung" in signature -> OemBrand.SAMSUNG
            "honor" in signature || "huawei" in signature -> OemBrand.HONOR_HUAWEI
            else -> OemBrand.GENERIC
        }
    }

    fun openExactAlarmSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val intent = Intent(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.parse("package:${context.packageName}")
            )
            if (launchSafely(context, intent)) return true
        }
        return openAppInfo(context)
    }

    fun openOverlaySettings(context: Context): Boolean {
        val direct = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
        if (launchSafely(context, direct)) return true
        val generic = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
        if (launchSafely(context, generic)) return true
        return openAppInfo(context)
    }

    fun openNotificationListenerSettings(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        return launchSafely(context, intent) || openAppInfo(context)
    }

    fun openDndSettings(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        return launchSafely(context, intent) || openAppInfo(context)
    }

    fun openBatteryOptimizationSettings(context: Context): Boolean {
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}")
        )
        if (launchSafely(context, direct)) return true
        val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        if (launchSafely(context, list)) return true
        return openAppInfo(context)
    }

    fun openAppInfo(context: Context): Boolean {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        )
        return launchSafely(context, intent)
    }

    private fun launchSafely(context: Context, intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            AppLogger.w("Perm", "Failed to launch intent ${intent.action}: ${t.message}")
            false
        }
    }
}
