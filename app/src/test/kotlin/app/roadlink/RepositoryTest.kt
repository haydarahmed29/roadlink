package app.roadlink

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.roadlink.audio.VoiceSettings
import app.roadlink.core.channel.RoomCode
import app.roadlink.core.session.LinkMode
import app.roadlink.data.AppSettings
import app.roadlink.data.Channel
import app.roadlink.data.ChannelRepository
import app.roadlink.data.DirectRole
import app.roadlink.data.SecretBox
import app.roadlink.data.SettingsRepository
import app.roadlink.data.TalkMode
import app.roadlink.data.ThemeMode
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** The JVM has no Android Keystore, so tests hold the key themselves. */
class TestSecretBox : SecretBox {
    private val key = SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES")
    override fun seal(plain: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.ENCRYPT_MODE, key); iv + doFinal(plain) }
    override fun open(sealed: ByteArray): ByteArray? = runCatching {
        Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, 12)); doFinal(sealed, 12, sealed.size - 12) }
    }.getOrNull()
}

@RunWith(AndroidJUnit4::class)
class RepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    /** Opens the file, runs [block], and closes it again like a process restart. */
    private fun <T> withStore(file: File, block: suspend (androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>) -> T): T = runBlocking {
        val job = Job()
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
        block(store).also { job.cancelAndJoin() }
    }

    @Test fun `every setting survives a restart`() {
        val file = File(folder.root, "s.preferences_pb")
        val changed = AppSettings(
            true, "Budi", ThemeMode.LIGHT, false, true, true, TalkMode.VOICE, 90, "usb:Mic", "bt:Helmet",
            VoiceSettings(false, false, false, false, 6, 3, 12_000, false, 70, 1_200, -40),
            LinkMode.BLUETOOTH, DirectRole.HOST, false, false,
        )
        withStore(file) { SettingsRepository(it).update { changed } }
        withStore(file) { assertEquals(changed, SettingsRepository(it).settings.first()) }
        withStore(file) { SettingsRepository(it).update { s -> s.copy(inputKey = null) } }
        withStore(file) { assertNull(SettingsRepository(it).settings.first().inputKey) }
    }

    @Test fun `channels survive a restart and are not readable on disk`() {
        val file = File(folder.root, "c.preferences_pb")
        val box = TestSecretBox()
        val a = Channel(RoomCode.generate(), "Touring", "rahasia-sekali")
        val b = Channel(RoomCode.generate(), "Bengkel", "")
        withStore(file) { ChannelRepository(it, box).run { update { l -> l.with(a) }; update { l -> l.with(b) } } }
        withStore(file) {
            val list = ChannelRepository(it, box).channels.first()
            assertEquals(listOf(a, b), list.channels)
            assertEquals(b, list.active)
            assertEquals(a, list.without(b.code).active)
        }
        val raw = file.readBytes().toString(Charsets.ISO_8859_1)
        for (secret in listOf("rahasia-sekali", a.code.raw, "Touring")) assertFalse(raw.contains(secret))
        // A lost device key loses the list, not the app.
        withStore(file) { assertEquals(0, ChannelRepository(it, TestSecretBox()).channels.first().channels.size) }
    }
}
