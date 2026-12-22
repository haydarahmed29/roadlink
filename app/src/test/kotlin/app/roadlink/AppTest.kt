package app.roadlink

import android.Manifest
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.roadlink.core.channel.RoomCode
import app.roadlink.core.session.Problem
import app.roadlink.core.session.SessionState
import app.roadlink.data.Channel
import app.roadlink.radio.RadioService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Starts the real application and walks through it like a new user. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, qualifiers = PORTRAIT)
class AppTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()

    @After fun resetLanguage() = AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())

    private fun await(text: String) = rule.waitUntil(10_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun tab(text: String) = rule.onNode(hasText(text) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()

    @Test fun `first run, create a channel, change language`() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ActivityScenario.launch(MainActivity::class.java).use {
            await(app.getString(R.string.onb_continue))
            rule.onNode(hasSetTextAction()).performTextInput("Budi")
            rule.onNodeWithText(app.getString(R.string.onb_continue)).performScrollTo().performClick()
            await(app.getString(R.string.radio_no_channel_title))

            // Forms are dialogs with text fields, which never become idle on the JVM. AppFlowTest covers them on a device.
            runBlocking { app.container.channels.update { it.with(Channel(RoomCode.generate(), "Touring", "")) } }
            await(app.getString(R.string.radio_go_on_air))
            val list = runBlocking { app.container.channels.channels.first() }
            assertEquals(1, list.channels.size)
            assertEquals("Budi", runBlocking { app.container.settings.settings.first() }.displayName)

            for (t in listOf(R.string.nav_devices, R.string.nav_channels, R.string.nav_settings)) { tab(app.getString(t)); rule.waitForIdle() }
            rule.onNodeWithText(app.getString(R.string.set_language)).performScrollTo().performClick()
            rule.onNodeWithText(app.getString(R.string.language_id)).performClick()
            assertEquals("id", AppCompatDelegate.getApplicationLocales().toLanguageTags())
        }
    }

    @Test fun `without the microphone permission the radio stays off`() {
        val channel = Channel(RoomCode.generate(), "A", "")
        app.container.radio.start(channel)
        assertEquals(SessionState.Offline, app.container.radio.state.value.session)
        assertEquals(Problem.MIC_PERMISSION, app.container.radio.state.value.problem)
    }

    @Test fun `the service turns the radio on, shows a notification and turns off cleanly`() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val radio = app.container.radio
        radio.start(Channel(RoomCode.generate(), "Touring", ""))
        fun until(what: String, test: () -> Boolean) {
            val end = System.nanoTime() + 15_000_000_000
            while (!test()) {
                check(System.nanoTime() < end) { "$what: ${radio.state.value}" }
                shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
        }
        until("start requested") { shadowOf(app).peekNextStartedService() != null }
        val service = Robolectric.buildService(RadioService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1)
        until("searching") { radio.state.value.session == SessionState.Searching }
        assertEquals(false, radio.voice.microphoneOpen.value)
        val notification = shadowOf(service.get()).lastForegroundNotification
        assertEquals("Touring", notification.extras.getString("android.title"))
        radio.stop()
        until("offline") { radio.state.value.session == SessionState.Offline }
        until("service stopped") { shadowOf(service.get()).isStoppedBySelf }
        service.destroy()
    }
}
