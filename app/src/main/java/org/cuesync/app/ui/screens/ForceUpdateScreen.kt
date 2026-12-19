package org.cuesync.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.cuesync.app.BuildConfig
import org.cuesync.app.core.AppPrefs
import org.cuesync.app.ui.theme.CueColors
import org.cuesync.app.ui.theme.NeonCard
import org.cuesync.app.ui.theme.StatusPill
import org.cuesync.app.update.AppUpdateManager
import org.cuesync.app.update.UpdateUiState
import java.util.Locale

private fun formatMb(bytes: Long): String {
    if (bytes <= 0L) return "0.0 MB"
    return "%.2f MB".format(Locale.US, bytes.toDouble() / (1024.0 * 1024.0))
}

@Composable
fun ForceUpdateScreen(
    languageCode: String,
    state: UpdateUiState
) {
    // Block back button so mandatory update screen cannot be dismissed
    BackHandler(enabled = true) { }

    val context = LocalContext.current
    val isRu = languageCode == AppPrefs.LANG_RU
    val info = state.requiredUpdate ?: return
    val busy = state.isDownloading || state.isInstallingRoot

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CueColors.BgObsidian)
            .statusBarsPadding()
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        NeonCard(
            modifier = Modifier.fillMaxWidth(),
            borderColor = CueColors.NeonCyan,
            contentPadding = 20.dp
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Rounded.SystemUpdate,
                    contentDescription = null,
                    tint = CueColors.NeonCyan,
                    modifier = Modifier.size(48.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = if (isRu) "Доступно обязательное обновление" else "Mandatory Update Available",
                    color = CueColors.TextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (isRu) {
                        "Для продолжения работы с CueSync необходимо установить новую сборку."
                    } else {
                        "Install the latest CueSync build to continue."
                    },
                    color = CueColors.TextSecondary,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    lineHeight = 18.sp
                )

                Spacer(Modifier.height(14.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusPill(
                        text = "#${BuildConfig.VERSION_CODE}",
                        accentColor = CueColors.TextSecondary
                    )
                    Text("→", color = CueColors.NeonCyan, fontWeight = FontWeight.Bold)
                    StatusPill(
                        text = "#${info.versionCode} (${info.versionName})",
                        accentColor = CueColors.NeonGreen
                    )
                }

                if (info.apkSize > 0L) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (isRu) {
                            "Размер файла: ${formatMb(info.apkSize)}"
                        } else {
                            "File size: ${formatMb(info.apkSize)}"
                        },
                        color = CueColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }

                if (state.isDownloading) {
                    Spacer(Modifier.height(16.dp))
                    if (state.downloadProgress > 0f) {
                        LinearProgressIndicator(
                            progress = { state.downloadProgress },
                            modifier = Modifier.fillMaxWidth(),
                            color = CueColors.NeonCyan,
                            trackColor = CueColors.SurfaceElevated
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = CueColors.NeonCyan,
                            trackColor = CueColors.SurfaceElevated
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "${formatMb(state.downloadedBytes)} / ${formatMb(state.totalBytes)} (${(state.downloadProgress * 100).toInt()}%)",
                        color = CueColors.NeonCyan,
                        fontSize = 12.sp
                    )
                } else if (state.isInstallingRoot) {
                    Spacer(Modifier.height(16.dp))
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = CueColors.NeonGreen,
                        trackColor = CueColors.SurfaceElevated
                    )
                }

                if (state.statusMessage.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = state.statusMessage,
                        color = CueColors.NeonCyan,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                }

                if (state.awaitingUnknownSourcesPermission) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = if (isRu) {
                            "Разрешите установку из этого источника в открывшихся настройках и вернитесь в CueSync."
                        } else {
                            "Allow installing unknown apps in Settings, then return to CueSync."
                        },
                        color = CueColors.NeonAmber,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                }

                if (state.errorMessage.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = CueColors.NeonRed,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = state.errorMessage,
                            color = CueColors.NeonRed,
                            fontSize = 12.sp
                        )
                    }
                }

                Spacer(Modifier.height(18.dp))

                // Standard Android installer (works on all devices)
                Button(
                    onClick = {
                        AppUpdateManager.startUpdate(context, useRootSilentInstall = false, isRu = isRu)
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CueColors.NeonCyan,
                        contentColor = CueColors.BgObsidian
                    )
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (isRu) "Скачать и установить" else "Download & Install",
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(Modifier.height(8.dp))

                // Optional 1-tap silent Root self-update + auto-relaunch
                OutlinedButton(
                    onClick = {
                        AppUpdateManager.startUpdate(context, useRootSilentInstall = true, isRu = isRu)
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CueColors.NeonGreen.copy(alpha = 0.65f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonGreen)
                ) {
                    Icon(Icons.Rounded.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (isRu) "Обновить тихо (Root)" else "Silent Update (Root)",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
