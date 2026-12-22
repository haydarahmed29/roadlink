package app.roadlink.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import android.os.Process
import app.roadlink.core.audio.AdaptiveBitrate
import app.roadlink.core.audio.HighPassFilter
import app.roadlink.core.audio.JitterBuffer
import app.roadlink.core.audio.Level
import app.roadlink.core.audio.SoftGain
import app.roadlink.core.audio.VoiceActivityDetector
import app.roadlink.core.audio.VoiceFormat
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.locks.LockSupport
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class VoiceSettings(
    val noiseSuppression: Boolean = true,
    val echoCancellation: Boolean = true,
    val automaticGain: Boolean = true,
    val voiceFilter: Boolean = true,
    val micGainDb: Int = 0,
    val playbackGainDb: Int = 0,
    val maxBitrate: Int = 24_000,
    val cueTones: Boolean = true,
    val vadSensitivity: Int = 50,
    val vadTimeoutMs: Int = 800,
    val vadGateDbfs: Int = -50,
)

/** What the hardware really offers and uses, for the diagnostics screen. */
data class EffectStatus(val echoCanceler: Boolean, val noiseSuppressor: Boolean, val gainControl: Boolean)

enum class Cue { GO, BUSY, END }

/**
 * Captures, encodes, decodes and plays voice. The microphone is only opened between
 * [startTransmit] and [stopTransmit], or while hands-free listening is switched on.
 */
class VoiceEngine(context: Context, private val listener: Listener) {
    interface Listener {
        /** Capture thread. Called when hands-free detects speech; return true to start sending. */
        fun onSpeechDetected(): Boolean
        fun onEncodedFrame(payload: ByteArray, last: Boolean)
        fun onCaptureFailed()
        /** A phone call or another app took the audio system away. */
        fun onInterrupted()
        fun onInterruptionEnded()
    }

    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    val bitrate = AdaptiveBitrate()

    @Volatile var settings = VoiceSettings()
        set(value) {
            field = value
            micGain.setDecibels(value.micGainDb.toFloat())
            playbackGain.setDecibels(value.playbackGainDb.toFloat())
            bitrate.ceiling = value.maxBitrate
            vad.sensitivity = value.vadSensitivity
            vad.silenceTimeoutMs = value.vadTimeoutMs
            vad.gateDbfs = value.vadGateDbfs
        }

    private val micGain = SoftGain()
    private val playbackGain = SoftGain()
    private val vad = VoiceActivityDetector()

    private val _inputLevel = MutableStateFlow(0f)
    val inputLevel: StateFlow<Float> = _inputLevel.asStateFlow()
    private val _outputLevel = MutableStateFlow(0f)
    val outputLevel: StateFlow<Float> = _outputLevel.asStateFlow()
    private val _microphoneOpen = MutableStateFlow(false)
    val microphoneOpen: StateFlow<Boolean> = _microphoneOpen.asStateFlow()
    private val _effects = MutableStateFlow<EffectStatus?>(null)
    /** Null until the microphone has been opened once. */
    val effects: StateFlow<EffectStatus?> = _effects.asStateFlow()

    // region Capture

    @Volatile private var capture: Capture? = null
    @Volatile private var transmit = false
    @Volatile private var handsFree = false
    /** Hands-free must not react to the voice coming out of our own speaker. */
    @Volatile var remoteTalking = false
    @Volatile private var inputDevice: () -> android.media.AudioDeviceInfo? = { null }

    fun setInputProvider(provider: () -> android.media.AudioDeviceInfo?) { inputDevice = provider }

    fun startTransmit() {
        transmit = true
        ensureCapture()
    }

    fun stopTransmit() { transmit = false }

    fun setHandsFree(on: Boolean) {
        handsFree = on
        if (on) ensureCapture()
    }

    @Synchronized
    private fun ensureCapture() {
        if (capture?.running == true) return
        capture = Capture().also { it.start() }
    }

    /** Reopens the microphone on the current route. */
    fun restartCapture() {
        if (!transmit && !handsFree) return
        capture?.running = false
        capture?.join(400)
        ensureCapture()
    }

    private inner class Capture : Thread("roadlink-capture") {
        @Volatile var running = true
        private val effectsInUse = ArrayList<AudioEffect>()

        @SuppressLint("MissingPermission")
        private fun open(): AudioRecord? {
            val min = AudioRecord.getMinBufferSize(VoiceFormat.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) return null
            val record = try {
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                    .setAudioFormat(format(AudioFormat.CHANNEL_IN_MONO))
                    .setBufferSizeInBytes(maxOf(min, VoiceFormat.FRAME_SAMPLES * 2 * 4))
                    .build()
            } catch (_: UnsupportedOperationException) {
                return null
            } catch (_: SecurityException) {
                return null
            }
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                return null
            }
            inputDevice()?.let { record.preferredDevice = it }
            val s = settings
            val id = record.audioSessionId
            fun enable(available: Boolean, wanted: Boolean, create: () -> AudioEffect?): Boolean {
                if (!available) return false
                val effect = runCatching(create).getOrNull() ?: return false
                effectsInUse += effect
                runCatching { effect.enabled = wanted }
                return effect.enabled
            }
            _effects.value = EffectStatus(
                enable(AcousticEchoCanceler.isAvailable(), s.echoCancellation) { AcousticEchoCanceler.create(id) },
                enable(NoiseSuppressor.isAvailable(), s.noiseSuppression) { NoiseSuppressor.create(id) },
                enable(AutomaticGainControl.isAvailable(), s.automaticGain) { AutomaticGainControl.create(id) },
            )
            try {
                record.startRecording()
            } catch (_: IllegalStateException) {
                // Handled by the state check below.
            }
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                releaseEffects()
                record.release()
                return null
            }
            return record
        }

        private fun releaseEffects() {
            effectsInUse.forEach { runCatching { it.release() } }
            effectsInUse.clear()
        }

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val record = open()
            if (record == null) {
                running = false
                transmit = false
                listener.onCaptureFailed()
                return
            }
            _microphoneOpen.value = true
            val encoder = OpusEncoder()
            try {
                loop(record, encoder)
            } finally {
                running = false
                releaseEffects()
                runCatching { record.stop() }
                record.release()
                encoder.close()
                _microphoneOpen.value = false
                _inputLevel.value = 0f
            }
            // A press that arrived while this thread was finishing still needs a microphone.
            if (transmit || handsFree) ensureCapture()
        }

        private fun loop(record: AudioRecord, encoder: OpusEncoder) {
            val filter = HighPassFilter(140.0)
            val pcm = ShortArray(VoiceFormat.FRAME_SAMPLES)
            val preRoll = ArrayDeque<ShortArray>()
            var sending = false
            var voiceKeyed = false
            vad.reset()
            while (running) {
                var filled = 0
                while (filled < pcm.size) {
                    val n = record.read(pcm, filled, pcm.size - filled)
                    if (n <= 0) {
                        if (sending) listener.onEncodedFrame(ByteArray(0), true)
                        transmit = false
                        running = false
                        listener.onCaptureFailed()
                        return
                    }
                    filled += n
                }
                if (settings.voiceFilter) filter.process(pcm)
                micGain.process(pcm)
                val level = Level.dbfs(pcm)

                if (handsFree && !transmit) {
                    val speech = !remoteTalking && vad.process(level)
                    if (speech && !voiceKeyed) voiceKeyed = listener.onSpeechDetected()
                    if (!speech) voiceKeyed = false
                } else voiceKeyed = false

                val shouldSend = transmit || voiceKeyed
                _inputLevel.value = if (shouldSend) Level.meter(level) else 0f
                when {
                    shouldSend -> {
                        if (!sending) {
                            encoder.reset()
                            bitrate.current.let { encoder.configure(it.bitrate, it.expectedLossPercent) }
                            preRoll.forEach { listener.onEncodedFrame(encoder.encode(it), false) }
                            preRoll.clear()
                            sending = true
                        }
                        val frame = encoder.encode(pcm)
                        if (frame.isNotEmpty()) listener.onEncodedFrame(frame, false)
                        if (++sinceConfigured >= 50) {
                            sinceConfigured = 0
                            bitrate.current.let { encoder.configure(it.bitrate, it.expectedLossPercent) }
                        }
                    }
                    sending -> {
                        listener.onEncodedFrame(encoder.encode(pcm), true)
                        sending = false
                        if (!handsFree) return
                    }
                    !handsFree -> return
                    else -> {
                        // Speech is recognised a little late, so keep the moments before it.
                        preRoll.addLast(pcm.copyOf())
                        if (preRoll.size > PRE_ROLL_FRAMES) preRoll.removeFirst()
                    }
                }
            }
            if (sending) listener.onEncodedFrame(ByteArray(0), true)
        }

        private var sinceConfigured = 0
    }

    // endregion

    // region Playback

    private val jitter = JitterBuffer()
    val bufferDepth: Int get() = jitter.targetDepth
    private val cues = ConcurrentLinkedQueue<ShortArray>()
    @Volatile private var player: Player? = null
    @Volatile private var interrupted = false

    /** Mesh thread. */
    fun play(turn: Int, seq: Long, last: Boolean, payload: ByteArray) {
        if (interrupted) return
        jitter.push(turn, seq, last, payload, System.nanoTime() / 1_000_000)
        wakePlayer()
    }

    fun cue(cue: Cue) {
        if (!settings.cueTones || interrupted) return
        when (cue) {
            Cue.GO -> tone(880.0, 70)
            Cue.END -> tone(620.0, 60)
            Cue.BUSY -> tone(300.0, 90) + ShortArray(640) + tone(300.0, 90)
        }.toList().chunked(VoiceFormat.FRAME_SAMPLES).forEach { chunk ->
            cues.add(ShortArray(VoiceFormat.FRAME_SAMPLES).also { chunk.forEachIndexed { i, s -> it[i] = s } })
        }
        wakePlayer()
    }

    private fun tone(hz: Double, ms: Int): ShortArray {
        val n = VoiceFormat.SAMPLE_RATE * ms / 1000
        val fade = VoiceFormat.SAMPLE_RATE / 200
        return ShortArray(n) { i ->
            val envelope = minOf(1.0, i / fade.toDouble(), (n - i) / fade.toDouble())
            (sin(2 * PI * hz * i / VoiceFormat.SAMPLE_RATE) * envelope * 6_000).toInt().toShort()
        }
    }

    private fun wakePlayer() {
        val p = player
        if (p != null && p.running) LockSupport.unpark(p)
        else synchronized(this) { if (player?.running != true) player = Player().also { it.start() } }
    }

    private inner class Player : Thread("roadlink-playback") {
        @Volatile var running = true

        private fun open(): AudioTrack {
            val min = AudioTrack.getMinBufferSize(VoiceFormat.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            return AudioTrack.Builder()
                .setAudioAttributes(ATTRIBUTES)
                .setAudioFormat(format(AudioFormat.CHANNEL_OUT_MONO))
                .setBufferSizeInBytes(maxOf(min, VoiceFormat.FRAME_SAMPLES * 2 * 2))
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val track = try {
                open()
            } catch (_: UnsupportedOperationException) {
                running = false
                return
            }
            val decoder = OpusDecoder()
            val pcm = ShortArray(VoiceFormat.FRAME_SAMPLES)
            var idleFrames = 0
            try {
                while (running) {
                    var voice = true
                    when (val next = jitter.pull(System.nanoTime() / 1_000_000)) {
                        is JitterBuffer.Pull.Frame -> decoder.decode(next.payload, pcm)
                        is JitterBuffer.Pull.Fec -> decoder.recover(next.next, pcm)
                        JitterBuffer.Pull.Conceal -> decoder.conceal(pcm)
                        JitterBuffer.Pull.EndOfTurn, JitterBuffer.Pull.Silence -> {
                            pcm.fill(0)
                            voice = false
                        }
                    }
                    if (voice) playbackGain.process(pcm)
                    val cue = cues.poll()
                    cue?.forEachIndexed { i, s -> pcm[i] = (pcm[i] + s).coerceIn(-32768, 32767).toShort() }
                    _outputLevel.value = if (voice) Level.meter(Level.dbfs(pcm)) else 0f

                    if (voice || cue != null) {
                        idleFrames = 0
                        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
                    } else if (++idleFrames > IDLE_FRAMES || track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        // Let the audio hardware sleep between transmissions.
                        if (track.playState == AudioTrack.PLAYSTATE_PLAYING) { track.pause(); track.flush() }
                        if (jitter.depth > 0) sleep(5) else LockSupport.parkNanos(this, 2_000_000_000)
                        continue
                    }
                    // The blocking write paces this loop at 20 ms per frame.
                    if (track.write(pcm, 0, pcm.size) < 0) break
                }
            } catch (_: IllegalStateException) {
                // The audio service restarted. The next packet starts a new player.
            } finally {
                running = false
                _outputLevel.value = 0f
                decoder.close()
                track.release()
            }
        }
    }

    // endregion

    // region Focus

    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(ATTRIBUTES)
        .setOnAudioFocusChangeListener({ change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    hasFocus = false
                    interrupted = true
                    transmit = false
                    jitter.reset()
                    listener.onInterrupted()
                    // Focus lost for good is never handed back, so look again once things are quiet.
                    if (change == AudioManager.AUDIOFOCUS_LOSS) main.postDelayed(::endInterruption, 3_000)
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    hasFocus = true
                    endInterruption()
                }
            }
        }, main)
        .build()

    @Volatile private var hasFocus = false

    /** Lowers music while somebody talks. False during a phone call. */
    fun acquireFocus(): Boolean {
        if (hasFocus) return true
        hasFocus = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (hasFocus) endInterruption()
        return hasFocus
    }

    private fun endInterruption() {
        if (!interrupted) return
        if (audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_RINGTONE) {
            main.postDelayed(::endInterruption, 3_000)
            return
        }
        interrupted = false
        listener.onInterruptionEnded()
    }

    fun releaseFocus() {
        if (!hasFocus) return
        hasFocus = false
        audio.abandonAudioFocusRequest(focus)
    }

    // endregion

    fun release() {
        transmit = false
        handsFree = false
        capture?.let { it.running = false }
        player?.let { it.running = false; LockSupport.unpark(it) }
        cues.clear()
        jitter.reset()
        releaseFocus()
    }

    private companion object {
        const val PRE_ROLL_FRAMES = 12
        const val IDLE_FRAMES = 50
        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        fun format(channel: Int): AudioFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(VoiceFormat.SAMPLE_RATE)
            .setChannelMask(channel)
            .build()
    }
}
