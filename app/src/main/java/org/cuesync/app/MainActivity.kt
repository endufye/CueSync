package org.cuesync.app

import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import org.cuesync.app.core.AppConfig
import org.cuesync.app.core.AppPrefs
import org.cuesync.app.core.PermissionHelper
import org.cuesync.app.core.PermissionSnapshot
import org.cuesync.app.engine.ActionExecutor
import org.cuesync.app.ui.screens.BluetoothRemoteScreen
import org.cuesync.app.ui.screens.HubScreen
import org.cuesync.app.ui.screens.LanguageSelectionScreen
import org.cuesync.app.ui.screens.LocalScenariosScreen
import org.cuesync.app.ui.screens.LogsScreen
import org.cuesync.app.ui.screens.PermissionWizardScreen
import org.cuesync.app.ui.screens.SettingsScreen
import org.cuesync.app.ui.theme.CueColors
import org.cuesync.app.ui.theme.CueSyncTheme

class MainActivity : ComponentActivity() {

    private lateinit var permissionsState: MutableStateFlow<PermissionSnapshot>

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppPrefs.wrapContextWithLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )

        AppPrefs.init(this)
        permissionsState = MutableStateFlow(PermissionHelper.snapshot(this))

        setContent {
            CueSyncTheme {
                val config by AppPrefs.config.collectAsState()
                val permissions by permissionsState.collectAsState()

                if (!config.languageSelected) {
                    LanguageSelectionScreen(
                        currentLanguage = config.languageCode,
                        onPreviewLanguage = { lang ->
                            if (lang != config.languageCode) {
                                AppPrefs.setLanguage(this, lang, markSelected = false)
                                recreate()
                            }
                        },
                        onConfirmLanguage = { lang ->
                            val changed = lang != config.languageCode
                            AppPrefs.setLanguage(this, lang, markSelected = true)
                            if (changed) recreate()
                        }
                    )
                } else {
                    CueSyncShell(
                        config = config,
                        permissions = permissions,
                        onRefreshPermissions = ::refreshPermissions,
                        onSelectLanguage = { lang ->
                            if (lang != config.languageCode) {
                                AppPrefs.setLanguage(this, lang, markSelected = true)
                                recreate()
                            }
                        },
                        onSaveRelayUrl = { url ->
                            AppPrefs.setRelayUrl(this, url)
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    private fun refreshPermissions() {
        if (::permissionsState.isInitialized) {
            permissionsState.value = PermissionHelper.snapshot(this)
        }
    }
}

private data class NavTab(
    val label: String,
    val icon: ImageVector
)

@Composable
private fun CueSyncShell(
    config: AppConfig,
    permissions: PermissionSnapshot,
    onRefreshPermissions: () -> Unit,
    onSelectLanguage: (String) -> Unit,
    onSaveRelayUrl: (String) -> Boolean
) {
    val context = LocalContext.current
    val isRu = config.languageCode == AppPrefs.LANG_RU
    val activeRuns by ActionExecutor.activeRuns.collectAsState()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    val tabs = listOf(
        NavTab(stringResource(R.string.nav_hub), Icons.Rounded.Dashboard),
        NavTab(if (isRu) "Сценар." else "Local", Icons.Rounded.Bolt),
        NavTab("BT", Icons.Rounded.Bluetooth),
        NavTab(stringResource(R.string.nav_permissions), Icons.Rounded.Shield),
        NavTab(stringResource(R.string.nav_logs), Icons.Rounded.Terminal),
        NavTab(if (isRu) "Настр." else "Settings", Icons.Rounded.Settings)
    )

    Scaffold(
        containerColor = CueColors.BgObsidian,
        topBar = {
            if (activeRuns.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CueColors.NeonRed.copy(alpha = 0.2f))
                        .statusBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isRu) {
                            "Активно задач: ${activeRuns.size}"
                        } else {
                            "Running tasks: ${activeRuns.size}"
                        },
                        color = CueColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Button(
                        onClick = { ActionExecutor.stopAll(context, cancelAlarms = true) },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CueColors.NeonRed,
                            contentColor = CueColors.TextPrimary
                        )
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (isRu) "СТОП ВСЁ" else "STOP ALL",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = CueColors.SurfaceDark,
                tonalElevation = 0.dp
            ) {
                tabs.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = {
                            selectedTab = index
                            if (index == 0 || index == 3) {
                                onRefreshPermissions()
                            }
                        },
                        icon = {
                            Icon(imageVector = tab.icon, contentDescription = tab.label)
                        },
                        label = {
                            Text(
                                text = tab.label,
                                fontSize = 9.5.sp,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = CueColors.NeonCyan,
                            selectedTextColor = CueColors.NeonCyan,
                            indicatorColor = CueColors.NeonCyan.copy(alpha = 0.14f),
                            unselectedIconColor = CueColors.TextSecondary,
                            unselectedTextColor = CueColors.TextSecondary
                        )
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                0 -> HubScreen(
                    config = config,
                    permissions = permissions,
                    onOpenPermissions = {
                        onRefreshPermissions()
                        selectedTab = 3
                    },
                    onOpenSettings = { selectedTab = 5 }
                )

                1 -> LocalScenariosScreen(languageCode = config.languageCode)

                2 -> BluetoothRemoteScreen(languageCode = config.languageCode)

                3 -> PermissionWizardScreen(
                    permissions = permissions,
                    onRefresh = onRefreshPermissions
                )

                4 -> LogsScreen()

                5 -> SettingsScreen(
                    config = config,
                    onSelectLanguage = onSelectLanguage,
                    onSaveRelayUrl = onSaveRelayUrl
                )
            }
        }
    }
}
