package app.roadlink

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.SemanticsActions
import app.roadlink.audio.AudioDevice
import app.roadlink.audio.AudioDeviceKind
import app.roadlink.audio.AudioRoutes
import app.roadlink.connectivity.NearbyDevice
import app.roadlink.core.channel.RoomCode
import app.roadlink.core.mesh.LinkKind
import app.roadlink.core.mesh.MeshSnapshot
import app.roadlink.core.mesh.PeerInfo
import app.roadlink.core.mesh.PeerState
import app.roadlink.core.session.Problem
import app.roadlink.core.session.SessionState
import app.roadlink.core.wire.PeerId
import app.roadlink.data.AppSettings
import app.roadlink.data.Channel
import app.roadlink.data.ChannelList
import app.roadlink.data.TalkMode
import app.roadlink.radio.RadioState
import app.roadlink.ui.screens.AudioDiagnostics
import app.roadlink.ui.screens.BuildDetails
import app.roadlink.ui.screens.ChannelDialog
import app.roadlink.ui.screens.ChannelDialogs
import app.roadlink.ui.screens.ChannelsActions
import app.roadlink.ui.screens.ChannelsScreen
import app.roadlink.ui.screens.DevicesActions
import app.roadlink.ui.screens.DevicesScreen
import app.roadlink.ui.screens.DiagnosticsScreen
import app.roadlink.ui.screens.OnboardingScreen
import app.roadlink.ui.screens.PermissionStatus
import app.roadlink.ui.screens.RadioActions
import app.roadlink.ui.screens.RadioScreen
import app.roadlink.ui.screens.SettingsActions
import app.roadlink.ui.screens.SettingsScreen
import app.roadlink.ui.theme.RoadLinkTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders every screen with fixed sample states. Pictures land in build/screenshots for review.
 * The sample phones exist only here; the app itself never shows invented devices or values.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, qualifiers = PORTRAIT)
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val channel = Channel(RoomCode.parse(RoomCode.generate().raw)!!, "Touring Bromo", "x")
    private val rudi = PeerInfo(PeerId(1), "Rudi", PeerState.CONNECTED, LinkKind.WIFI_DIRECT, null, 14, 3, 0)
    private val sari = PeerInfo(PeerId(2), "Sari", PeerState.WEAK, LinkKind.WIFI_DIRECT, PeerId(1), 88, 12, 6)
    private val speaker = AudioDevice("speaker", AudioDeviceKind.SPEAKER, "")
    private val helmet = AudioDevice("bt", AudioDeviceKind.BLUETOOTH, "Helmet BT 5")
    private val mic = AudioDevice("mic", AudioDeviceKind.BUILT_IN_MIC, "")
    private val routes = AudioRoutes(listOf(mic, helmet), listOf(speaker, helmet), mic, helmet)
    private val on = RadioState(
        SessionState.Connected(2, LinkKind.WIFI_DIRECT), channel, MeshSnapshot(listOf(rudi, sari), null, 6),
        localAddress = "192.168.49.1", sessionId = "7f3a91c2", directHost = true,
        nearby = listOf(NearbyDevice("a", "Phone of Dewi", LinkKind.LAN, false, 0), NearbyDevice("b", "Agus", LinkKind.WIFI_DIRECT, true, 0, "02:00:00:00:00:01")),
    )

    private fun show(dark: Boolean = true, fontScale: Float = 1f, content: @Composable () -> Unit) = rule.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
            RoadLinkTheme(dark) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } }
        }
    }

    private fun shot(name: String, dialog: Boolean = false) {
        rule.waitForIdle()
        val node = if (dialog) rule.onNode(isDialog()) else rule.onAllNodes(isRoot())[0]
        val file = File("build/screenshots/$name.png").apply { parentFile?.mkdirs() }
        val view = (node.fetchSemanticsNode().root as ViewRootForTest).view.rootView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Composable private fun Radio(state: RadioState, mode: TalkMode = TalkMode.HOLD, level: Float = 0f, actions: RadioActions = RadioActions()) =
        RadioScreen(state, channel, mode, helmet, state.transmitting, { level }, actions)

    @Test fun radioIdle() { show { Radio(on) }; shot("radio-idle-en") }
    @Test fun radioOff() { show { Radio(RadioState()) }; shot("radio-off-en") }
    @Test fun radioTransmitting() { show { Radio(on.copy(transmitting = true), level = 0.8f) }; shot("radio-tx-en") }
    @Test fun radioReceiving() { show { Radio(on.copy(mesh = on.mesh.copy(talker = PeerId(1))), level = 0.6f) }; shot("radio-rx-en") }
    @Test fun radioLight() { show(dark = false) { Radio(on.copy(transmitting = true), level = 0.8f) }; shot("radio-tx-light") }
    @Test @Config(qualifiers = "in-$PORTRAIT") fun radioIndonesian() { show { Radio(on, TalkMode.VOICE) }; shot("radio-voice-id") }
    @Test @Config(qualifiers = "in-$PORTRAIT") fun radioProblem() {
        show { Radio(RadioState(SessionState.Reconnecting, channel, problem = Problem.WIFI_OFF)) }
        shot("radio-problem-id")
    }
    @Test @Config(qualifiers = "w820dp-h380dp-land-xhdpi") fun radioLandscape() { show { Radio(on) }; shot("radio-landscape") }
    @Test @Config(qualifiers = "in-w360dp-h640dp-xhdpi") fun radioLargeText() { show(fontScale = 1.8f) { Radio(on) }; shot("radio-large-text-id") }
    @Test fun noChannel() { show { RadioScreen(RadioState(), null, TalkMode.HOLD, null, false, { 0f }, RadioActions()) }; shot("radio-empty") }

    @Test fun devices() { show { DevicesScreen(on, DevicesActions()) }; shot("devices-en") }
    @Test @Config(qualifiers = "in-$PORTRAIT") fun devicesOff() { show { DevicesScreen(RadioState(), DevicesActions()) }; shot("devices-off-id") }
    @Test fun channels() { show { ChannelsScreen(ChannelList(listOf(channel), channel.code.raw), on, ChannelsActions()) }; shot("channels-en") }
    @Test @Config(qualifiers = "in-$PORTRAIT") fun channelsEmpty() { show { ChannelsScreen(ChannelList(), RadioState(), ChannelsActions()) }; shot("channels-empty-id") }
    @Test fun invite() { show { ChannelDialogs(ChannelDialog.Invite(channel), {}, {}, {}, {}) }; shot("invite-en", dialog = true) }

    @Composable private fun Settings() = SettingsScreen(
        AppSettings(true, "Haris", talkMode = TalkMode.VOICE), null, routes, PermissionStatus(true, true, false, true), BuildDetails("1.0.0", "1", true, "libopus 1.4"), null, SettingsActions(),
    )
    @Test @Config(qualifiers = TALL) fun settings() { show { Settings() }; shot("settings-en") }
    @Test @Config(qualifiers = "in-$TALL") fun settingsIndonesian() { show(dark = false) { Settings() }; shot("settings-id-light") }
    @Test @Config(qualifiers = "in-w411dp-h1500dp-xhdpi") fun diagnostics() {
        show { DiagnosticsScreen(on, routes, AudioDiagnostics("libopus 1.4", 24_000, 60, null)) {} }
        shot("diagnostics-id")
    }
    @Test @Config(qualifiers = "in-$PORTRAIT") fun onboarding() { show { OnboardingScreen("", false, true, true) {} }; shot("onboarding-id") }

    // Behaviour

    @Test fun `holding transmits only while the finger is down`() {
        val log = ArrayList<String>()
        show { Radio(on, actions = RadioActions(press = { log += "press" }, release = { log += "release" }, toggleTalk = { log += "toggle" })) }
        val button = rule.onNodeWithContentDescription(rule.activity.getString(R.string.a11y_ptt))
        button.performTouchInput { down(center) }
        rule.runOnIdle { assertEquals(listOf("press"), log) }
        button.performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(900f, 0f)) }
        rule.runOnIdle { assertEquals("drifting off keeps talking", listOf("press"), log) }
        button.performTouchInput { up() }
        rule.runOnIdle { assertEquals(listOf("press", "release"), log) }
        // TalkBack and switch access use the click action.
        button.performSemanticsAction(SemanticsActions.OnClick)
        rule.runOnIdle { assertEquals(listOf("press", "release", "toggle"), log) }
    }

    @Test fun `tap mode toggles once per tap`() {
        var toggles = 0
        show { Radio(on, TalkMode.TAP, actions = RadioActions(press = { error("press") }, toggleTalk = { toggles++ })) }
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.a11y_ptt)).performTouchInput { down(center); up() }
        rule.runOnIdle { assertEquals(1, toggles) }
    }

    @Test fun `the button is dead while nobody is connected`() {
        show { Radio(RadioState(SessionState.Searching, channel), actions = RadioActions(press = { error("must not transmit") })) }
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.a11y_ptt)).performTouchInput { down(center); up() }
        rule.onNodeWithText(rule.activity.getString(R.string.ptt_waiting)).assertIsDisplayed()
    }
}
