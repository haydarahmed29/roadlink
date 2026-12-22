package app.roadlink

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.roadlink.audio.Opus
import app.roadlink.core.channel.ChannelInvite
import app.roadlink.core.channel.RoomCode
import app.roadlink.core.session.SessionState
import app.roadlink.data.Channel
import app.roadlink.data.ChannelList
import app.roadlink.data.KeystoreSecretBox
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Runs on a phone or emulator: `./gradlew connectedDebugAndroidTest`. One phone is enough. */
@RunWith(AndroidJUnit4::class)
class AppFlowTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as RoadLinkApp

    @Before fun prepare() {
        val permissions = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) { add(Manifest.permission.NEARBY_WIFI_DEVICES); add(Manifest.permission.POST_NOTIFICATIONS) }
            else { add(Manifest.permission.ACCESS_COARSE_LOCATION); add(Manifest.permission.ACCESS_FINE_LOCATION) }
            if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        permissions.forEach { instrumentation.uiAutomation.grantRuntimePermission(app.packageName, it) }
        runBlocking {
            app.container.channels.update { ChannelList() }
            app.container.settings.update { it.copy(onboarded = true, displayName = "Budi", startOnLaunch = false) }
        }
    }

    @After fun cleanUp() {
        app.container.radio.stop()
        instrumentation.runOnMainSync { AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList()) }
    }

    private fun await(text: String) = rule.waitUntil(WAIT) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun text(id: Int) = app.getString(id)
    private fun until(what: String, test: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + WAIT
        while (!test()) { check(SystemClock.elapsedRealtime() < end) { "$what: ${app.container.radio.state.value}" }; Thread.sleep(50) }
    }

    @Test fun createChannelAndSwitchLanguage() {
        ActivityScenario.launch(MainActivity::class.java).use {
            await(text(R.string.channels_create))
            rule.onNodeWithText(text(R.string.channels_create)).performClick()
            await(text(R.string.channels_name))
            rule.onNode(hasSetTextAction() and hasText(text(R.string.channels_name))).performTextInput("Touring")
            rule.onNodeWithText(text(R.string.action_save)).performClick()
            await("Touring")
            assertEquals("Touring", runBlocking { app.container.channels.channels.first().active?.name })

            rule.onNode(hasText(text(R.string.nav_settings)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
            await(text(R.string.set_language))
            rule.onNodeWithText(text(R.string.set_language)).performScrollTo().performClick()
            await(text(R.string.language_id))
            rule.onNodeWithText(text(R.string.language_id)).performClick()
            await("Setelan")
        }
    }

    @Test fun invitationLinkJoinsChannel() {
        val code = RoomCode.generate()
        val intent = Intent(app, MainActivity::class.java).setData(Uri.parse(ChannelInvite(code, "Rute Pantura", false).toUri()))
        ActivityScenario.launch<MainActivity>(intent).use {
            await(code.formatted)
            rule.onNodeWithText(text(R.string.action_save)).performClick()
            await("Rute Pantura")
            assertEquals(code, runBlocking { app.container.channels.channels.first().active?.code })
        }
    }

    /** The real foreground service, sockets and discovery. Without a partner the microphone must stay closed. */
    @Test fun radioTurnsOnAndOff() {
        val radio = app.container.radio
        runBlocking { app.container.channels.update { it.with(Channel(RoomCode.generate(), "Touring", "")) } }
        ActivityScenario.launch(MainActivity::class.java).use {
            await(text(R.string.radio_go_on_air))
            rule.onNodeWithText(text(R.string.radio_go_on_air)).performClick()
            until("searching") { radio.state.value.session == SessionState.Searching }
            radio.pressTalk()
            Thread.sleep(1_000)
            assertFalse(radio.state.value.transmitting)
            assertFalse(radio.voice.microphoneOpen.value)
            radio.releaseTalk()
            radio.stop()
            until("offline") { radio.state.value.session == SessionState.Offline }
        }
    }

    @Test fun deviceLoadsCodecAndKeystore() {
        assertTrue(Opus.version.contains("1.4"))
        val box = KeystoreSecretBox()
        val secret = "rahasia".toByteArray()
        assertArrayEquals(secret, box.open(box.seal(secret)))
    }

    private companion object { const val WAIT = 60_000L }
}
