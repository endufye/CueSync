package org.cuesync.app.ui.screens

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.cuesync.app.R
import org.cuesync.app.core.AppLogger
import org.cuesync.app.core.OemBrand
import org.cuesync.app.core.PermissionHelper
import org.cuesync.app.core.PermissionSnapshot
import org.cuesync.app.ui.theme.CueColors
import org.cuesync.app.ui.theme.NeonCard
import org.cuesync.app.ui.theme.StatusPill

@Composable
fun PermissionWizardScreen(
    permissions: PermissionSnapshot,
    onRefresh: () -> Unit
) {
    val context = LocalContext.current
    val failedText = stringResource(R.string.perm_action_failed)

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        AppLogger.i("Perm", "POST_NOTIFICATIONS result: $granted")
        onRefresh()
    }

    val bluetoothLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        AppLogger.i("Perm", "Bluetooth permissions result: $results")
        onRefresh()
    }

    fun launchOrToast(opened: Boolean) {
        if (!opened) {
            Toast.makeText(context, failedText, Toast.LENGTH_LONG).show()
        }
    }

    val oemBrand = PermissionHelper.detectOemBrand()
    val oemTipText = when (oemBrand) {
        OemBrand.XIAOMI -> stringResource(R.string.perm_oem_xiaomi)
        OemBrand.SAMSUNG -> stringResource(R.string.perm_oem_samsung)
        OemBrand.HONOR_HUAWEI -> stringResource(R.string.perm_oem_honor_huawei)
        OemBrand.GENERIC -> stringResource(R.string.perm_oem_generic)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(CueColors.BgObsidian),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.perm_title),
                        color = CueColors.TextPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.perm_subtitle),
                        color = CueColors.TextSecondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.action_refresh),
                        tint = CueColors.NeonCyan
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            val ready = permissions.requiredGranted >= permissions.requiredTotal
            StatusPill(
                text = stringResource(
                    R.string.perm_summary_ready,
                    permissions.requiredGranted,
                    permissions.requiredTotal
                ),
                accentColor = if (ready) CueColors.NeonGreen else CueColors.NeonAmber
            )
        }

        // 1. Post Notifications (Android 13+)
        item {
            PermissionRowCard(
                icon = Icons.Rounded.Notifications,
                title = stringResource(R.string.perm_notifications_title),
                description = stringResource(R.string.perm_notifications_desc),
                granted = permissions.postNotifications,
                applicable = permissions.postNotificationsApplicable,
                required = true,
                actionLabel = stringResource(R.string.action_grant),
                onAction = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            )
        }

        // 2. Exact Alarms (Android 12+)
        item {
            PermissionRowCard(
                icon = Icons.Rounded.Alarm,
                title = stringResource(R.string.perm_exact_alarm_title),
                description = stringResource(R.string.perm_exact_alarm_desc),
                granted = permissions.exactAlarm,
                applicable = permissions.exactAlarmApplicable,
                required = true,
                actionLabel = stringResource(R.string.action_open_settings),
                onAction = { launchOrToast(PermissionHelper.openExactAlarmSettings(context)) }
            )
        }

        // 3. Display Over Other Apps
        item {
            PermissionRowCard(
                icon = Icons.Rounded.Layers,
                title = stringResource(R.string.perm_overlay_title),
                description = stringResource(R.string.perm_overlay_desc),
                granted = permissions.overlay,
                applicable = true,
                required = true,
                actionLabel = stringResource(R.string.action_open_settings),
                onAction = { launchOrToast(PermissionHelper.openOverlaySettings(context)) }
            )
        }

        // 4. Bluetooth Classic
        item {
            val btDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                stringResource(R.string.perm_bt_desc_12)
            } else {
                stringResource(R.string.perm_bt_desc_legacy)
            }
            PermissionRowCard(
                icon = Icons.Rounded.Bluetooth,
                title = stringResource(R.string.perm_bt_title),
                description = btDesc,
                granted = permissions.bluetooth,
                applicable = true,
                required = true,
                actionLabel = stringResource(R.string.action_grant),
                onAction = {
                    bluetoothLauncher.launch(PermissionHelper.bluetoothRuntimePermissions())
                }
            )
        }

        // 5. Battery optimization
        item {
            PermissionRowCard(
                icon = Icons.Rounded.BatteryChargingFull,
                title = stringResource(R.string.perm_battery_title),
                description = stringResource(R.string.perm_battery_desc),
                granted = permissions.batteryOptimization,
                applicable = true,
                required = true,
                actionLabel = stringResource(R.string.action_open_settings),
                onAction = { launchOrToast(PermissionHelper.openBatteryOptimizationSettings(context)) }
            )
        }

        // 6. Notification Listener (Optional)
        item {
            PermissionRowCard(
                icon = Icons.Rounded.NotificationsActive,
                title = stringResource(R.string.perm_notif_listener_title),
                description = stringResource(R.string.perm_notif_listener_desc),
                granted = permissions.notificationListener,
                applicable = true,
                required = false,
                actionLabel = stringResource(R.string.action_open_settings),
                onAction = { launchOrToast(PermissionHelper.openNotificationListenerSettings(context)) }
            )
        }

        // 7. Do Not Disturb Policy (Optional)
        item {
            PermissionRowCard(
                icon = Icons.Rounded.DoNotDisturbOn,
                title = stringResource(R.string.perm_dnd_title),
                description = stringResource(R.string.perm_dnd_desc),
                granted = permissions.dndPolicy,
                applicable = true,
                required = false,
                actionLabel = stringResource(R.string.action_open_settings),
                onAction = { launchOrToast(PermissionHelper.openDndSettings(context)) }
            )
        }

        // Restricted Settings guide (Android 13+ GitHub APK sideload)
        item {
            NeonCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = CueColors.NeonViolet.copy(alpha = 0.55f)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = null,
                        tint = CueColors.NeonViolet,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = stringResource(R.string.perm_restricted_title),
                        color = CueColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = stringResource(R.string.perm_restricted_desc),
                    color = CueColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedButton(
                    onClick = { launchOrToast(PermissionHelper.openAppInfo(context)) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CueColors.NeonViolet.copy(alpha = 0.65f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonViolet)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.perm_open_app_info),
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // OEM-specific background tips
        item {
            NeonCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = CueColors.NeonCyan.copy(alpha = 0.4f)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhoneAndroid,
                        contentDescription = null,
                        tint = CueColors.NeonCyan,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = stringResource(R.string.perm_oem_title, Build.MANUFACTURER),
                        color = CueColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = oemTipText,
                    color = CueColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            }
        }
    }
}

@Composable
private fun PermissionRowCard(
    icon: ImageVector,
    title: String,
    description: String,
    granted: Boolean,
    applicable: Boolean,
    required: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    val statusColor = when {
        !applicable -> CueColors.TextSecondary
        granted -> CueColors.NeonGreen
        required -> CueColors.NeonAmber
        else -> CueColors.TextSecondary
    }

    val statusText = when {
        !applicable -> stringResource(R.string.action_unsupported)
        granted -> stringResource(R.string.action_granted)
        else -> stringResource(R.string.action_missing)
    }

    NeonCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = if (granted && applicable) {
            CueColors.NeonGreen.copy(alpha = 0.4f)
        } else {
            CueColors.BorderSubtle
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = if (granted && applicable) Icons.Rounded.CheckCircle else icon,
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = title,
                    color = CueColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Spacer(modifier = Modifier.width(8.dp))
            StatusPill(text = statusText, accentColor = statusColor)
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill(
                text = if (required) {
                    stringResource(R.string.action_required)
                } else {
                    stringResource(R.string.action_optional)
                },
                accentColor = if (required) CueColors.NeonCyan else CueColors.TextSecondary
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = description,
            color = CueColors.TextSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp
        )

        if (applicable && !granted) {
            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = onAction,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CueColors.NeonCyan,
                    contentColor = CueColors.BgObsidian
                )
            ) {
                Text(text = actionLabel, fontWeight = FontWeight.Bold)
            }
        }
    }
}
