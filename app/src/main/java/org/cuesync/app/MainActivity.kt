package org.cuesync.app

import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import org.cuesync.app.ui.screens.ForceUpdateScreen
import org.cuesync.app.ui.screens.HubScreen
import org.cuesync.app.ui.screens.InternetRoomsScreen
import org.cuesync.app.ui.screens.LanguageSelectionScreen
import org.cuesync.app.ui.screens.LocalScenariosScreen
import org.cuesync.app.ui.screens.LogsScreen
import org.cuesync.app.ui.screens.PendingRoomJoin
import org.cuesync.app.ui.screens.PermissionWizardScreen
import org.cuesync.app.ui.screens.SettingsScreen
import org.cuesync.app.ui.theme.CueColors
import org.cuesync.app.ui.theme.CueSyncTheme
import org.cuesync.app.update.AppUpdateManager
import java.util.Locale

class MainActivity : ComponentActivity() {

    private lateinit var permissionsState: MutableStateFlow<PermissionSnapshot>
    private val pendingRoomJoin = MutableStateFlow<PendingRoomJoin?>(null)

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
        handleJoinIntent(intent)

        if (savedInstanceState == null) {
            AppUpdateManager.checkOnLaunch(this)
        }

        setContent {
            CueSyncTheme {
                val config by AppPrefs.config.collectAsState()
                val permissions by permissionsState.collectAsState()
                val incomingJoin by pendingRoomJoin.collectAsState()
                val updateState by AppUpdateManager.uiState.collectAsState()

                when {
                    updateState.requiredUpdate != null -> {
                        ForceUpdateScreen(
                            languageCode = config.languageCode,
                            state = updateState
                        )
                    }

                    !config.languageSelected -> {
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
                    }

                    else -> {
                        CueSyncShell(
                            config = config,
                            permissions = permissions,
                            pendingRoomJoin = incomingJoin,
                            onConsumePendingRoomJoin = { pendingRoomJoin.value = null },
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
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleJoinIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
        AppUpdateManager.onResumeCheckPendingInstall(this)
    }

    override fun onDestroy() {
        if (isFinishing && !isChangingConfigurations) {
            AppUpdateManager.resetSessionCheck()
        }
        super.onDestroy()
    }

    private fun handleJoinIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (!uri.scheme.equals("cuesync", ignoreCase = true)) return
        if (!uri.host.equals("join", ignoreCase = true)) return

        val rawCode = uri.getQueryParameter("code")
            ?.trim()
            ?.uppercase(Locale.US)
            ?.filter { it.isLetterOrDigit() }
            ?.take(6)
            .orEmpty()
        val relay = uri.getQueryParameter("relay")?.trim()

        if (rawCode.isNotEmpty()) {
            pendingRoomJoin.value = PendingRoomJoin(code = rawCode, relayUrl = relay)
        }
    }

    private fun refreshPermissions() {
        if (::permissionsState.isInitialized) {
            permissionsState.value = PermissionHelper.snapshot(this)
        }
    }
}

private data class NavTab(
    val id: Int,
    val label: String,
    val icon: ImageVector
)

private const val TAB_HUB = 0
private const val TAB_LOCAL = 1
private const val TAB_BT = 2
private const val TAB_ROOMS = 3
private const val TAB_SETTINGS = 4
private const val TAB_PERMISSIONS = 5
private const val TAB_LOGS = 6

@Composable
private fun CueSyncShell(
    config: AppConfig,
    permissions: PermissionSnapshot,
    pendingRoomJoin: PendingRoomJoin?,
    onConsumePendingRoomJoin: () -> Unit,
    onRefreshPermissions: () -> Unit,
    onSelectLanguage: (String) -> Unit,
    onSaveRelayUrl: (String) -> Boolean
) {
    val context = LocalContext.current
    val isRu = config.languageCode == AppPrefs.LANG_RU
    val activeRuns by ActionExecutor.activeRuns.collectAsState()

    var selectedTab by rememberSaveable { mutableIntStateOf(TAB_HUB) }

    // Automatically jump to Internet Rooms when opened via cuesync://join QR link
    LaunchedEffect(pendingRoomJoin) {
        if (pendingRoomJoin != null) {
            selectedTab = TAB_ROOMS
        }
    }

    val bottomTabs = listOf(
        NavTab(TAB_HUB, stringResource(R.string.nav_hub), Icons.Rounded.Dashboard),
        NavTab(TAB_LOCAL, if (isRu) "Сценар." else "Local", Icons.Rounded.Bolt),
        NavTab(TAB_BT, "BT", Icons.Rounded.Bluetooth),
        NavTab(TAB_ROOMS, if (isRu) "Комнаты" else "Rooms", Icons.Rounded.Public),
        NavTab(TAB_SETTINGS, if (isRu) "Настр." else "Settings", Icons.Rounded.Settings)
    )

    val allRequiredGranted = permissions.requiredGranted >= permissions.requiredTotal

    Scaffold(
        containerColor = CueColors.BgObsidian,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CueColors.SurfaceDark)
                    .statusBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "CueSync",
                        color = CueColors.NeonCyan,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                onRefreshPermissions()
                                selectedTab = TAB_PERMISSIONS
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = stringResource(R.string.nav_permissions),
                                tint = when {
                                    selectedTab == TAB_PERMISSIONS -> CueColors.NeonCyan
                                    allRequiredGranted -> CueColors.NeonGreen
                                    else -> CueColors.NeonAmber
                                }
                            )
                        }
                        IconButton(onClick = { selectedTab = TAB_LOGS }) {
                            Icon(
                                imageVector = Icons.Rounded.Terminal,
                                contentDescription = stringResource(R.string.nav_logs),
                                tint = if (selectedTab == TAB_LOGS) CueColors.NeonCyan else CueColors.TextSecondary
                            )
                        }
                    }
                }

                if (activeRuns.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(CueColors.NeonRed.copy(alpha = 0.2f))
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
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = CueColors.SurfaceDark,
                tonalElevation = 0.dp
            ) {
                bottomTabs.forEach { tab ->
                    NavigationBarItem(
                        selected = selectedTab == tab.id,
                        onClick = {
                            selectedTab = tab.id
                            if (tab.id == TAB_HUB) {
                                onRefreshPermissions()
                            }
                        },
                        icon = {
                            Icon(imageVector = tab.icon, contentDescription = tab.label)
                        },
                        label = {
                            Text(
                                text = tab.label,
                                fontSize = 10.sp,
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
                TAB_HUB -> HubScreen(
                    config = config,
                    permissions = permissions,
                    onOpenPermissions = {
                        onRefreshPermissions()
                        selectedTab = TAB_PERMISSIONS
                    },
                    onOpenSettings = { selectedTab = TAB_SETTINGS }
                )

                TAB_LOCAL -> LocalScenariosScreen(languageCode = config.languageCode)

                TAB_BT -> BluetoothRemoteScreen(languageCode = config.languageCode)

                TAB_ROOMS -> InternetRoomsScreen(
                    languageCode = config.languageCode,
                    relayUrl = config.relayUrl,
                    pendingJoin = pendingRoomJoin,
                    onConsumePendingJoin = onConsumePendingRoomJoin,
                    onApplyRelayUrl = onSaveRelayUrl,
                    onOpenSettings = { selectedTab = TAB_SETTINGS }
                )

                TAB_SETTINGS -> SettingsScreen(
                    config = config,
                    onSelectLanguage = onSelectLanguage,
                    onSaveRelayUrl = onSaveRelayUrl
                )

                TAB_PERMISSIONS -> PermissionWizardScreen(
                    permissions = permissions,
                    onRefresh = onRefreshPermissions
                )

                TAB_LOGS -> LogsScreen()
            }
        }
    }
}
