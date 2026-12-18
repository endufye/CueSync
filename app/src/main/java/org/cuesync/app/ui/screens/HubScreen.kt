package org.cuesync.app.ui.screens

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.cuesync.app.R
import org.cuesync.app.core.AppConfig
import org.cuesync.app.core.PermissionSnapshot
import org.cuesync.app.ui.theme.CueColors
import org.cuesync.app.ui.theme.NeonCard
import org.cuesync.app.ui.theme.StatusPill
import java.util.Locale

@Composable
fun HubScreen(
    config: AppConfig,
    permissions: PermissionSnapshot,
    onOpenPermissions: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val comingSoonText = stringResource(R.string.hub_coming_soon_note)

    val requiredRatio = if (permissions.requiredTotal > 0) {
        permissions.requiredGranted.toFloat() / permissions.requiredTotal.toFloat()
    } else {
        1f
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(CueColors.BgObsidian),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.app_name),
                        color = CueColors.NeonCyan,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                    StatusPill(
                        text = stringResource(R.string.hub_status_stage),
                        accentColor = CueColors.NeonViolet
                    )
                }

                Text(
                    text = stringResource(R.string.hub_status_idle),
                    color = CueColors.NeonGreen,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusPill(
                        text = stringResource(R.string.hub_badge_no_root),
                        accentColor = CueColors.NeonCyan
                    )
                    StatusPill(
                        text = stringResource(R.string.hub_badge_no_gms),
                        accentColor = CueColors.NeonGreen
                    )
                }
            }
        }

        // Permissions readiness card
        item {
            val allRequiredReady = permissions.requiredGranted >= permissions.requiredTotal
            val progressAccent = if (allRequiredReady) CueColors.NeonGreen else CueColors.NeonAmber

            NeonCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = progressAccent.copy(alpha = 0.55f)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = progressAccent,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = stringResource(
                            R.string.hub_permissions_progress,
                            permissions.requiredGranted,
                            permissions.requiredTotal
                        ),
                        color = CueColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                LinearProgressIndicator(
                    progress = { requiredRatio.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = progressAccent,
                    trackColor = CueColors.SurfaceElevated
                )

                Spacer(modifier = Modifier.height(12.dp))

                Button(
                    onClick = onOpenPermissions,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CueColors.SurfaceElevated,
                        contentColor = CueColors.NeonCyan
                    )
                ) {
                    Text(
                        text = stringResource(R.string.hub_open_wizard),
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Mode A: Local Scenario Builder
        item {
            ModePreviewCard(
                icon = Icons.Rounded.Bolt,
                accent = CueColors.NeonCyan,
                title = stringResource(R.string.hub_mode_local_title),
                description = stringResource(R.string.hub_mode_local_desc),
                stageBadge = stringResource(R.string.hub_stage_badge, 2),
                onClick = {
                    Toast.makeText(context, comingSoonText, Toast.LENGTH_SHORT).show()
                }
            )
        }

        // Mode B: Bluetooth Remote
        item {
            ModePreviewCard(
                icon = Icons.Rounded.Bluetooth,
                accent = CueColors.NeonViolet,
                title = stringResource(R.string.hub_mode_bt_title),
                description = stringResource(R.string.hub_mode_bt_desc),
                stageBadge = stringResource(R.string.hub_stage_badge, 4),
                onClick = {
                    Toast.makeText(context, comingSoonText, Toast.LENGTH_SHORT).show()
                }
            )
        }

        // Mode C: Internet Rooms
        item {
            ModePreviewCard(
                icon = Icons.Rounded.Public,
                accent = CueColors.NeonGreen,
                title = stringResource(R.string.hub_mode_room_title),
                description = stringResource(R.string.hub_mode_room_desc),
                stageBadge = stringResource(R.string.hub_stage_badge, 6),
                onClick = {
                    Toast.makeText(context, comingSoonText, Toast.LENGTH_SHORT).show()
                }
            )
        }

        // Runtime snapshot & Relay status
        item {
            val relayLower = config.relayUrl.lowercase(Locale.US)
            val (relayStatusText, relayStatusColor) = when {
                relayLower.startsWith("wss://") -> stringResource(R.string.hub_relay_tls_ok) to CueColors.NeonGreen
                relayLower.startsWith("ws://") -> stringResource(R.string.hub_relay_tls_plain) to CueColors.NeonAmber
                else -> stringResource(R.string.hub_relay_unset) to CueColors.TextSecondary
            }

            NeonCard(
                modifier = Modifier.fillMaxWidth(),
                onClick = onOpenSettings
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Memory,
                            contentDescription = null,
                            tint = CueColors.NeonCyan,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = stringResource(R.string.hub_card_device_title),
                            color = CueColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = CueColors.TextSecondary
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = stringResource(
                        R.string.hub_device_format,
                        Build.MANUFACTURER,
                        Build.MODEL,
                        Build.VERSION.RELEASE,
                        Build.VERSION.SDK_INT
                    ),
                    color = CueColors.TextSecondary,
                    fontSize = 13.sp
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.hub_relay_label),
                        color = CueColors.TextSecondary,
                        fontSize = 13.sp
                    )
                    StatusPill(text = relayStatusText, accentColor = relayStatusColor)
                }

                if (config.relayUrl.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = config.relayUrl,
                        color = CueColors.TextPrimary,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun ModePreviewCard(
    icon: ImageVector,
    accent: Color,
    title: String,
    description: String,
    stageBadge: String,
    onClick: () -> Unit
) {
    NeonCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = accent.copy(alpha = 0.35f),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Text(
                    text = title,
                    color = CueColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            StatusPill(text = stageBadge, accentColor = accent)
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = description,
            color = CueColors.TextSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp
        )
    }
}
