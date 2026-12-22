package app.roadlink

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.roadlink.audio.Opus
import app.roadlink.connectivity.WifiDirect
import app.roadlink.data.AppSettings
import app.roadlink.data.Channel
import app.roadlink.data.ThemeMode
import app.roadlink.radio.Haptic
import app.roadlink.ui.ProblemAction
import app.roadlink.ui.screens.AudioDiagnostics
import app.roadlink.ui.screens.BuildDetails
import app.roadlink.ui.screens.ChannelDialog
import app.roadlink.ui.screens.ChannelDialogs
import app.roadlink.ui.screens.ChannelsActions
import app.roadlink.ui.screens.ChannelsScreen
import app.roadlink.ui.screens.DevicesActions
import app.roadlink.ui.screens.DevicesScreen
import app.roadlink.ui.screens.DiagnosticsScreen
import app.roadlink.ui.screens.HotspotDialog
import app.roadlink.ui.screens.LicensesScreen
import app.roadlink.ui.screens.OnboardingScreen
import app.roadlink.ui.screens.PermissionStatus
import app.roadlink.ui.screens.QrScanScreen
import app.roadlink.ui.screens.RadioActions
import app.roadlink.ui.screens.RadioScreen
import app.roadlink.ui.screens.SettingsActions
import app.roadlink.ui.screens.SettingsScreen
import app.roadlink.ui.text
import app.roadlink.ui.theme.RoadLinkTheme
import kotlinx.coroutines.delay

class MainActivity : AppCompatActivity() {
    private val model: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            model.handleLink(intent?.dataString)
            model.autoStart()
        }
        setContent {
            val settings by model.settings.collectAsStateWithLifecycle()
            val s = settings ?: return@setContent
            val dark = when (s.theme) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(style, style)
            }
            RoadLinkTheme(dark) { Root(model, s, this) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        model.handleLink(intent.dataString)
    }
}

private enum class Tab(val route: String, val label: Int, val icon: Int, val selectedIcon: Int) {
    RADIO("radio", R.string.nav_radio, R.drawable.ic_radio, R.drawable.ic_radio),
    DEVICES("devices", R.string.nav_devices, R.drawable.ic_devices, R.drawable.ic_devices_fill),
    CHANNELS("channels", R.string.nav_channels, R.drawable.ic_groups, R.drawable.ic_groups_fill),
    SETTINGS("settings", R.string.nav_settings, R.drawable.ic_settings, R.drawable.ic_settings_fill),
}

private fun wantedPermissions(): List<String> = buildList {
    add(Manifest.permission.RECORD_AUDIO)
    add(WifiDirect.requiredPermission)
    // Android 12 only grants precise location together with the approximate one.
    if (WifiDirect.requiredPermission == Manifest.permission.ACCESS_FINE_LOCATION) add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}

@Composable
private fun Root(model: MainViewModel, settings: AppSettings, activity: MainActivity) {
    val radio = model.radio
    val state by radio.state.collectAsStateWithLifecycle()
    val channels by model.channels.collectAsStateWithLifecycle()
    val list = channels ?: return
    val routes by radio.router.routes.collectAsStateWithLifecycle()
    val micOpen by radio.voice.microphoneOpen.collectAsStateWithLifecycle()
    val dialog by model.dialog.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val nav = rememberNavController()
    val view = LocalView.current
    var permissionRound by remember { mutableIntStateOf(0) }
    var askedBefore by rememberSaveable { mutableStateOf(false) }
    var hotspotHelp by rememberSaveable { mutableStateOf(false) }

    fun open(action: String, uri: Uri? = null) = runCatching { activity.startActivity(Intent(action, uri)) }
    fun granted(p: String) = ContextCompat.checkSelfPermission(activity, p) == PackageManager.PERMISSION_GRANTED

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        permissionRound++
        radio.clearProblem()
        // Android stops showing the dialog after two refusals; only its settings page helps then.
        val blocked = result.any { (p, ok) -> !ok && !activity.shouldShowRequestPermissionRationale(p) }
        if (askedBefore && blocked) open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))
        askedBefore = true
    }
    fun requestPermissions() {
        val missing = wantedPermissions().filterNot(::granted)
        if (missing.isNotEmpty()) ask.launch(missing.toTypedArray()) else radio.clearProblem()
    }
    LifecycleResumeEffect(Unit) { permissionRound++; onPauseOrDispose { } }

    if (!settings.onboarded) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.safeDrawingPadding()) {
                OnboardingScreen(
                    settings.displayName, needsLocation = Build.VERSION.SDK_INT < 33,
                    needsBluetooth = Build.VERSION.SDK_INT >= 31, needsNotifications = Build.VERSION.SDK_INT >= 33,
                ) { name ->
                    model.update { it.copy(displayName = name, onboarded = true) }
                    requestPermissions()
                }
            }
        }
        return
    }

    LaunchedEffect(Unit) {
        radio.messages.collect {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(it.text(activity))
        }
    }
    LaunchedEffect(settings.haptics) {
        radio.haptics.collect { h ->
            if (settings.haptics) view.performHapticFeedback(
                when (h) {
                    Haptic.START -> HapticFeedbackConstants.LONG_PRESS
                    Haptic.STOP -> HapticFeedbackConstants.VIRTUAL_KEY
                    Haptic.REFUSED -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
                },
            )
        }
    }

    // The activity is recreated after a language change, so this runs again.
    LaunchedEffect(Unit) { radio.setLanguage(activity.resources.configuration.locales[0].toLanguageTag()) }

    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val tab = Tab.entries.firstOrNull { it.route == route }
    LaunchedEffect(route, settings.keepScreenOn, state.isOn) {
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (settings.keepScreenOn && route == Tab.RADIO.route && state.isOn) activity.window.addFlags(flag) else activity.window.clearFlags(flag)
    }
    fun go(t: Tab) = nav.navigate(t.route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
    fun solve() {
        when (state.problem?.text?.action) {
            ProblemAction.REQUEST_PERMISSIONS -> requestPermissions()
            ProblemAction.WIFI_SETTINGS -> open(if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS)
            ProblemAction.BLUETOOTH_SETTINGS -> open(Settings.ACTION_BLUETOOTH_SETTINGS)
            ProblemAction.AUDIO_SETTINGS -> go(Tab.SETTINGS)
            ProblemAction.CHANNELS -> go(Tab.CHANNELS)
            ProblemAction.RECONNECT -> radio.reconnect()
            ProblemAction.DISMISS, null -> Unit
        }
        radio.clearProblem()
    }

    BoxWithConstraints {
        val rail = maxWidth > maxHeight && maxHeight < 560.dp || maxWidth >= 840.dp
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (tab != null && !rail) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            t == tab, { go(t) }, icon = { Icon(painterResource(if (t == tab) t.selectedIcon else t.icon), null) },
                            label = { Text(stringResource(t.label), maxLines = 1) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.onSurface, selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                indicatorColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            ),
                        )
                    }
                }
            },
        ) { padding ->
            Row(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
                if (tab != null && rail) NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    Tab.entries.forEach { t ->
                        NavigationRailItem(
                            t == tab, { go(t) }, icon = { Icon(painterResource(if (t == tab) t.selectedIcon else t.icon), null) },
                            label = { Text(stringResource(t.label), maxLines = 1) },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.onSurface, selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                indicatorColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            ),
                        )
                    }
                }
                NavHost(nav, Tab.RADIO.route, Modifier.weight(1f)) {
                    composable(Tab.RADIO.route) {
                        val input = radio.voice.inputLevel.collectAsStateWithLifecycle()
                        val output = radio.voice.outputLevel.collectAsStateWithLifecycle()
                        RadioScreen(
                            state, list.active, settings.talkMode, routes.activeOutput, micOpen,
                            level = { if (state.transmitting) input.value else output.value },
                            actions = RadioActions(
                                togglePower = model::togglePower,
                                press = { radio.pressTalk() }, release = { radio.releaseTalk() }, toggleTalk = { radio.toggleTalk() },
                                reconnect = { radio.reconnect() },
                                setTalkMode = { m -> model.update { it.copy(talkMode = m) } },
                                problemAction = ::solve, dismissProblem = { radio.clearProblem() },
                                openChannels = { go(Tab.CHANNELS) }, openDevices = { go(Tab.DEVICES) }, openAudio = { go(Tab.SETTINGS) },
                                createChannel = { model.dialog.value = ChannelDialog.Create },
                                joinChannel = { model.dialog.value = ChannelDialog.Join(null) },
                            ),
                        )
                    }
                    composable(Tab.DEVICES.route) {
                        DevicesScreen(
                            state,
                            DevicesActions(
                                scan = { radio.scan() }, connect = { radio.connect(it) }, disconnectGroup = { radio.disconnectDirect() },
                                turnOn = model::turnOn, scanQr = { nav.navigate("qr") },
                                enterCode = { model.dialog.value = ChannelDialog.Join(null) }, openHotspotHelp = { hotspotHelp = true },
                            ),
                        )
                    }
                    composable(Tab.CHANNELS.route) {
                        ChannelsScreen(list, state, ChannelsActions({ model.dialog.value = it }, model::activate) { nav.navigate("qr") })
                    }
                    composable(Tab.SETTINGS.route) {
                        val permissions = remember(permissionRound) {
                            PermissionStatus(
                                granted(Manifest.permission.RECORD_AUDIO), granted(WifiDirect.requiredPermission),
                                if (Build.VERSION.SDK_INT >= 31) granted(Manifest.permission.BLUETOOTH_CONNECT) else null,
                                if (Build.VERSION.SDK_INT >= 33) granted(Manifest.permission.POST_NOTIFICATIONS) else null,
                            )
                        }
                        SettingsScreen(
                            settings, AppCompatDelegate.getApplicationLocales()[0]?.language?.let { if (it == "in") "id" else it }, routes, permissions,
                            BuildDetails(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toString(), BuildConfig.DEBUG, remember { Opus.version }), state.sessionId,
                            SettingsActions(
                                update = model::update,
                                setLanguage = { tag ->
                                    AppCompatDelegate.setApplicationLocales(if (tag == null) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(tag))
                                },
                                openDiagnostics = { nav.navigate("diagnostics") }, openLicenses = { nav.navigate("licenses") },
                                openSystemWifi = { open(Settings.ACTION_WIRELESS_SETTINGS) }, requestPermissions = ::requestPermissions,
                            ),
                        )
                    }
                    composable("diagnostics") {
                        val effects by radio.voice.effects.collectAsStateWithLifecycle()
                        var audio by remember { mutableStateOf(AudioDiagnostics(Opus.version, radio.voice.bitrate.current.bitrate, radio.voice.bufferDepth * 20, effects)) }
                        LaunchedEffect(effects) {
                            while (true) {
                                audio = AudioDiagnostics(Opus.version, radio.voice.bitrate.current.bitrate, radio.voice.bufferDepth * 20, effects)
                                delay(1_000)
                            }
                        }
                        DiagnosticsScreen(state, routes, audio) { nav.popBackStack() }
                    }
                    composable("licenses") {
                        val text = remember {
                            listOf(R.raw.opus_copying, R.raw.overpass_ofl).joinToString("\n\n") { id ->
                                activity.resources.openRawResource(id).bufferedReader().use { it.readText() }
                            }
                        }
                        LicensesScreen(text) { nav.popBackStack() }
                    }
                    composable("qr") {
                        QrScanScreen(
                            onFound = { nav.popBackStack(); model.openInvite(it) },
                            onEnterCode = { nav.popBackStack(); model.dialog.value = ChannelDialog.Join(null) },
                            onBack = { nav.popBackStack() },
                        )
                    }
                }
            }
        }
    }

    ChannelDialogs(dialog, { model.dialog.value = null }, model::save, model::leave) { c -> share(activity, c) }
    if (hotspotHelp) HotspotDialog({ hotspotHelp = false }) { open(Settings.ACTION_WIRELESS_SETTINGS) }
}

private fun share(activity: MainActivity, channel: Channel) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, activity.getString(R.string.channels_share_text, channel.name, channel.code.formatted) + "\n" + channel.invite.toUri())
    activity.startActivity(Intent.createChooser(send, null))
}
