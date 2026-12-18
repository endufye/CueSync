package org.cuesync.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.cuesync.app.R
import org.cuesync.app.core.AppLogger
import org.cuesync.app.ui.theme.CueColors
import org.cuesync.app.ui.theme.NeonCard

@Composable
fun LogsScreen() {
    val context = LocalContext.current
    val logs by AppLogger.logs.collectAsState()
    val crashes by AppLogger.crashes.collectAsState()
    val lastCrashTime by AppLogger.lastCrashTime.collectAsState()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    val copiedToast = stringResource(R.string.logs_copied_toast)
    val clearedToast = stringResource(R.string.logs_cleared_toast)
    val testEntry = stringResource(R.string.logs_test_entry)

    val displayedLines = if (selectedTab == 0) logs else crashes

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CueColors.BgObsidian)
            .padding(16.dp)
    ) {
        Text(
            text = stringResource(R.string.logs_title),
            color = CueColors.TextPrimary,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.logs_subtitle),
            color = CueColors.TextSecondary,
            fontSize = 13.sp
        )

        if (lastCrashTime != null) {
            Spacer(modifier = Modifier.height(10.dp))
            NeonCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = CueColors.NeonRed.copy(alpha = 0.7f),
                containerColor = CueColors.NeonRed.copy(alpha = 0.12f),
                contentPadding = 12.dp
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = CueColors.NeonRed,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.logs_crash_banner, lastCrashTime!!),
                        color = CueColors.NeonRed,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Filter chips
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                label = { Text("${stringResource(R.string.logs_tab_all)} (${logs.size})") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = CueColors.NeonCyan.copy(alpha = 0.18f),
                    selectedLabelColor = CueColors.NeonCyan,
                    labelColor = CueColors.TextSecondary
                )
            )
            FilterChip(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                label = { Text("${stringResource(R.string.logs_tab_crashes)} (${crashes.size})") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = CueColors.NeonRed.copy(alpha = 0.18f),
                    selectedLabelColor = CueColors.NeonRed,
                    labelColor = CueColors.TextSecondary
                )
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Action buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.setPrimaryClip(
                        ClipData.newPlainText("CueSync Logs", AppLogger.exportAllText())
                    )
                    Toast.makeText(context, copiedToast, Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CueColors.NeonCyan,
                    contentColor = CueColors.BgObsidian
                )
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.action_copy),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            OutlinedButton(
                onClick = { AppLogger.i("SelfCheck", testEntry) },
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                border = BorderStroke(1.dp, CueColors.BorderSubtle),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.TextPrimary)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(text = stringResource(R.string.logs_test_log), fontSize = 12.sp)
            }

            OutlinedButton(
                onClick = {
                    AppLogger.clearAll()
                    Toast.makeText(context, clearedToast, Toast.LENGTH_SHORT).show()
                },
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                border = BorderStroke(1.dp, CueColors.NeonRed.copy(alpha = 0.5f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonRed)
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = stringResource(R.string.action_clear),
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Terminal log output container
        NeonCard(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            borderColor = CueColors.BorderSubtle,
            containerColor = CueColors.SurfaceDark,
            contentPadding = 12.dp
        ) {
            if (displayedLines.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.logs_empty),
                        color = CueColors.TextSecondary,
                        fontSize = 14.sp
                    )
                }
            } else {
                val hScroll = rememberScrollState()
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .horizontalScroll(hScroll),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    items(displayedLines) { line ->
                        val color = when {
                            line.contains("[CRASH/") || line.contains("[E/") || line.startsWith("=== CRASH") -> CueColors.NeonRed
                            line.contains("[W/") -> CueColors.NeonAmber
                            else -> CueColors.TextPrimary
                        }
                        Text(
                            text = line,
                            color = color,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 15.sp
                        )
                    }
                }
            }
        }
    }
}
