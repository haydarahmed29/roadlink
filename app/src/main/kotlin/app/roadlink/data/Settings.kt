package app.roadlink.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.roadlink.audio.VoiceSettings
import app.roadlink.core.session.LinkMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

enum class ThemeMode { DARK, LIGHT, SYSTEM }
enum class TalkMode { HOLD, TAP, VOICE }
enum class DirectRole { AUTO, HOST, JOIN }

data class AppSettings(
    val onboarded: Boolean = false,
    val displayName: String = "",
    val theme: ThemeMode = ThemeMode.DARK,
    val haptics: Boolean = true,
    val startOnLaunch: Boolean = false,
    val keepScreenOn: Boolean = false,
    val talkMode: TalkMode = TalkMode.HOLD,
    val talkLimitSeconds: Int = 60,
    /** Null means automatic. */
    val inputKey: String? = null,
    val outputKey: String? = null,
    val voice: VoiceSettings = VoiceSettings(),
    val linkMode: LinkMode = LinkMode.AUTO,
    val directRole: DirectRole = DirectRole.AUTO,
    val localDiscovery: Boolean = true,
    val autoReconnect: Boolean = true,
)

internal val Context.store: DataStore<Preferences> by preferencesDataStore(
    name = "roadlink",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

class SettingsRepository(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.store)

    val settings: Flow<AppSettings> = store.data.map(::read).distinctUntilChanged()

    suspend fun update(change: (AppSettings) -> AppSettings) {
        store.edit { p -> write(p, change(read(p))) }
    }

    private fun read(p: Preferences): AppSettings {
        val d = AppSettings()
        val v = d.voice
        return AppSettings(
            onboarded = p[ONBOARDED] ?: d.onboarded,
            displayName = p[NAME] ?: d.displayName,
            theme = p[THEME].toEnum(d.theme),
            haptics = p[HAPTICS] ?: d.haptics,
            startOnLaunch = p[AUTOSTART] ?: d.startOnLaunch,
            keepScreenOn = p[KEEP_SCREEN] ?: d.keepScreenOn,
            talkMode = p[TALK_MODE].toEnum(d.talkMode),
            talkLimitSeconds = p[TALK_LIMIT] ?: d.talkLimitSeconds,
            inputKey = p[INPUT],
            outputKey = p[OUTPUT],
            voice = VoiceSettings(
                noiseSuppression = p[NOISE] ?: v.noiseSuppression,
                echoCancellation = p[ECHO] ?: v.echoCancellation,
                automaticGain = p[AGC] ?: v.automaticGain,
                voiceFilter = p[FILTER] ?: v.voiceFilter,
                micGainDb = p[MIC_GAIN] ?: v.micGainDb,
                playbackGainDb = p[PLAY_GAIN] ?: v.playbackGainDb,
                maxBitrate = p[BITRATE] ?: v.maxBitrate,
                cueTones = p[CUES] ?: v.cueTones,
                vadSensitivity = p[VAD_SENSITIVITY] ?: v.vadSensitivity,
                vadTimeoutMs = p[VAD_TIMEOUT] ?: v.vadTimeoutMs,
                vadGateDbfs = p[VAD_GATE] ?: v.vadGateDbfs,
            ),
            linkMode = p[LINK_MODE].toEnum(d.linkMode),
            directRole = p[ROLE].toEnum(d.directRole),
            localDiscovery = p[DISCOVERY] ?: d.localDiscovery,
            autoReconnect = p[RECONNECT] ?: d.autoReconnect,
        )
    }

    private fun write(p: androidx.datastore.preferences.core.MutablePreferences, s: AppSettings) {
        p[ONBOARDED] = s.onboarded
        p[NAME] = s.displayName
        p[THEME] = s.theme.name
        p[HAPTICS] = s.haptics
        p[AUTOSTART] = s.startOnLaunch
        p[KEEP_SCREEN] = s.keepScreenOn
        p[TALK_MODE] = s.talkMode.name
        p[TALK_LIMIT] = s.talkLimitSeconds
        if (s.inputKey == null) p.remove(INPUT) else p[INPUT] = s.inputKey
        if (s.outputKey == null) p.remove(OUTPUT) else p[OUTPUT] = s.outputKey
        p[NOISE] = s.voice.noiseSuppression
        p[ECHO] = s.voice.echoCancellation
        p[AGC] = s.voice.automaticGain
        p[FILTER] = s.voice.voiceFilter
        p[MIC_GAIN] = s.voice.micGainDb
        p[PLAY_GAIN] = s.voice.playbackGainDb
        p[BITRATE] = s.voice.maxBitrate
        p[CUES] = s.voice.cueTones
        p[VAD_SENSITIVITY] = s.voice.vadSensitivity
        p[VAD_TIMEOUT] = s.voice.vadTimeoutMs
        p[VAD_GATE] = s.voice.vadGateDbfs
        p[LINK_MODE] = s.linkMode.name
        p[ROLE] = s.directRole.name
        p[DISCOVERY] = s.localDiscovery
        p[RECONNECT] = s.autoReconnect
    }

    private inline fun <reified T : Enum<T>> String?.toEnum(default: T): T =
        this?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default

    private companion object {
        val ONBOARDED = booleanPreferencesKey("onboarded")
        val NAME = stringPreferencesKey("name")
        val THEME = stringPreferencesKey("theme")
        val HAPTICS = booleanPreferencesKey("haptics")
        val AUTOSTART = booleanPreferencesKey("autostart")
        val KEEP_SCREEN = booleanPreferencesKey("keep_screen")
        val TALK_MODE = stringPreferencesKey("talk_mode")
        val TALK_LIMIT = intPreferencesKey("talk_limit")
        val INPUT = stringPreferencesKey("input")
        val OUTPUT = stringPreferencesKey("output")
        val NOISE = booleanPreferencesKey("noise")
        val ECHO = booleanPreferencesKey("echo")
        val AGC = booleanPreferencesKey("agc")
        val FILTER = booleanPreferencesKey("filter")
        val MIC_GAIN = intPreferencesKey("mic_gain")
        val PLAY_GAIN = intPreferencesKey("play_gain")
        val BITRATE = intPreferencesKey("bitrate")
        val CUES = booleanPreferencesKey("cues")
        val VAD_SENSITIVITY = intPreferencesKey("vad_sensitivity")
        val VAD_TIMEOUT = intPreferencesKey("vad_timeout")
        val VAD_GATE = intPreferencesKey("vad_gate")
        val LINK_MODE = stringPreferencesKey("link_mode")
        val ROLE = stringPreferencesKey("p2p_role")
        val DISCOVERY = booleanPreferencesKey("discovery")
        val RECONNECT = booleanPreferencesKey("reconnect")
    }
}
