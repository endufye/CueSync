package org.cuesync.app

import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Terminal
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import org.cuesync.app.core.AppConfig
import org.cuesync.app.core.AppPrefs
import org.cuesync.app.core.PermissionHelper
import org.cuesync.app.core.PermissionSnapshot
import org.cuesync.app.ui.screens.HubScreen
import org.cuesync.app.ui.screens.LanguageSelectionScreen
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
    val labelRes: Int,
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
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    val tabs = listOf(
        NavTab(R.string.nav_hub, Icons.Rounded.Dashboard),
        NavTab(R.string.nav_permissions, Icons.Rounded.Shield),
        NavTab(R.string.nav_logs, Icons.Rounded.Terminal),
        NavTab(R.string.nav_settings, Icons.Rounded.Settings)
    )

    Scaffold(
        containerColor = CueColors.BgObsidian,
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
                            if (index == 0 || index == 1) {
                                onRefreshPermissions()
                            }
                        },
                        icon = {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = stringResource(tab.labelRes)
                            )
                        },
                        label = {
                            Text(
                                text = stringResource(tab.labelRes),
                                fontSize = 11.sp,
                                maxLines = 1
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
                        selectedTab = 1
                    },
                    onOpenSettings = { selectedTab = 3 }
                )

                1 -> PermissionWizardScreen(
                    permissions = permissions,
                    onRefresh = onRefreshPermissions
                )

                2 -> LogsScreen()

                3 -> SettingsScreen(
                    config = config,
                    onSelectLanguage = onSelectLanguage,
                    onSaveRelayUrl = onSaveRelayUrl
                )
            }
        }
    }
}
