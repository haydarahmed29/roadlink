package app.roadlink.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.roadlink.core.channel.ChannelInvite
import app.roadlink.core.channel.RoomCode
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

data class Channel(val code: RoomCode, val name: String, val password: String) {
    val invite get() = ChannelInvite(code, name, password.isNotEmpty())
}

data class ChannelList(val channels: List<Channel> = emptyList(), val activeCode: String? = null) {
    val active: Channel? get() = channels.firstOrNull { it.code.raw == activeCode }

    fun with(channel: Channel) = ChannelList(channels.filter { it.code != channel.code } + channel, channel.code.raw)
    fun replace(channel: Channel) = copy(channels = channels.map { if (it.code == channel.code) channel else it })
    fun without(code: RoomCode): ChannelList {
        val rest = channels.filter { it.code != code }
        return ChannelList(rest, if (activeCode == code.raw) rest.lastOrNull()?.code?.raw else activeCode)
    }
}

/** Encrypts the channel list, whose codes and passwords are key material. */
interface SecretBox {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray?
}

class KeystoreSecretBox : SecretBox {
    private val key: SecretKey by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    override fun seal(plain: ByteArray): ByteArray = Cipher.getInstance(TRANSFORMATION).run {
        init(Cipher.ENCRYPT_MODE, key)
        iv + doFinal(plain)
    }

    override fun open(sealed: ByteArray): ByteArray? = runCatching {
        Cipher.getInstance(TRANSFORMATION).run {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, IV))
            doFinal(sealed, IV, sealed.size - IV)
        }
    }.getOrNull()

    private companion object {
        const val ALIAS = "roadlink.channels"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV = 12
    }
}

class ChannelRepository(private val store: DataStore<Preferences>, private val box: SecretBox) {
    val channels: Flow<ChannelList> = store.data.map { it[KEY] }.distinctUntilChanged().map(::decode).flowOn(Dispatchers.IO)

    suspend fun update(change: (ChannelList) -> ChannelList) {
        store.edit { p -> p[KEY] = encode(change(decode(p[KEY]))) }
    }

    private fun encode(list: ChannelList): String {
        val json = JSONObject().put("active", list.activeCode).put(
            "channels",
            JSONArray(list.channels.map { JSONObject().put("code", it.code.raw).put("name", it.name).put("password", it.password) }),
        )
        return Base64.encodeToString(box.seal(json.toString().toByteArray()), Base64.NO_WRAP)
    }

    private fun decode(text: String?): ChannelList {
        if (text == null) return ChannelList()
        val plain = box.open(Base64.decode(text, Base64.NO_WRAP)) ?: return ChannelList()
        val json = JSONObject(String(plain))
        val array = json.getJSONArray("channels")
        return ChannelList(
            (0 until array.length()).mapNotNull { i ->
                val o = array.getJSONObject(i)
                RoomCode.parse(o.getString("code"))?.let { Channel(it, o.getString("name"), o.getString("password")) }
            },
            json.optString("active").ifEmpty { null },
        )
    }

    private companion object { val KEY = stringPreferencesKey("channels") }
}
