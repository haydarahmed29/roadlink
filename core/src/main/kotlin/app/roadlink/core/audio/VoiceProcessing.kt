package app.roadlink.core.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object VoiceFormat {
    const val SAMPLE_RATE = 16_000
    const val FRAME_MS = 20
    const val FRAME_SAMPLES = SAMPLE_RATE / 1000 * FRAME_MS
}

/** Second-order high-pass. Removes wind and engine rumble that sits below speech. */
class HighPassFilter(cutoffHz: Double, sampleRate: Int = VoiceFormat.SAMPLE_RATE) {
    private val b0: Double
    private val b1: Double
    private val a1: Double
    private val a2: Double
    private var z1 = 0.0
    private var z2 = 0.0

    init {
        val w = 2 * PI * cutoffHz / sampleRate
        val alpha = sin(w) / sqrt(2.0)
        val a0 = 1 + alpha
        b0 = (1 + cos(w)) / 2 / a0
        b1 = -(1 + cos(w)) / a0
        a1 = -2 * cos(w) / a0
        a2 = (1 - alpha) / a0
    }

    fun process(pcm: ShortArray, length: Int = pcm.size) {
        for (i in 0 until length) {
            val x = pcm[i].toDouble()
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b0 * x - a2 * y
            pcm[i] = y.coerceIn(-32768.0, 32767.0).toInt().toShort()
        }
    }
}

/** Fixed gain with a soft knee, so boosted speech saturates gently instead of clipping. */
class SoftGain {
    @Volatile private var factor = 1f

    fun setDecibels(db: Float) { factor = 10f.pow(db / 20f) }

    fun process(pcm: ShortArray, length: Int = pcm.size) {
        val f = factor
        if (f == 1f) return
        for (i in 0 until length) {
            val x = pcm[i] / 32768f * f
            val mag = abs(x)
            val y = if (mag <= KNEE) mag else KNEE + (1 - KNEE) * (1 - 1 / (1 + (mag - KNEE) / (1 - KNEE)))
            pcm[i] = ((if (x < 0) -y else y) * 32767f).toInt().toShort()
        }
    }

    private companion object { const val KNEE = 0.7f }
}

object Level {
    /** RMS level in dBFS, floored at -96. */
    fun dbfs(pcm: ShortArray, length: Int = pcm.size): Double {
        if (length == 0) return -96.0
        var sum = 0.0
        for (i in 0 until length) sum += pcm[i].toDouble() * pcm[i]
        val rms = sqrt(sum / length) / 32768.0
        return if (rms <= 0) -96.0 else maxOf(-96.0, 20 * log10(rms))
    }

    /** Maps speech-range levels (-55..-10 dBFS) to 0..1 for meters. */
    fun meter(dbfs: Double): Float = ((dbfs + 55) / 45).toFloat().coerceIn(0f, 1f)
}

/**
 * Energy-based voice activity detection against a tracked noise floor. The floor falls quickly
 * and rises slowly, so steady wind or engine noise is absorbed while speech stands out.
 */
class VoiceActivityDetector(private val frameMs: Int = VoiceFormat.FRAME_MS) {
    /** 0 = needs a loud voice, 100 = reacts to a quiet one. */
    @Volatile var sensitivity: Int = 50
    @Volatile var silenceTimeoutMs: Int = 800
    /** Anything quieter than this never opens the microphone. */
    @Volatile var gateDbfs: Int = -50

    var noiseFloor = INITIAL_FLOOR
        private set
    var isActive = false
        private set
    private var loudFrames = 0
    private var quietMs = 0
    private var calibrated = 0

    fun process(dbfs: Double): Boolean {
        if (calibrated < CALIBRATION_FRAMES) {
            noiseFloor = if (calibrated == 0) dbfs else noiseFloor + (dbfs - noiseFloor) / (calibrated + 1)
            calibrated++
            return false
        }
        val margin = 18.0 - sensitivity.coerceIn(0, 100) * 0.12
        val loud = dbfs > maxOf(noiseFloor + margin, gateDbfs.toDouble())
        if (loud) {
            loudFrames++
            quietMs = 0
            // Two consecutive frames, so a single click or pothole does not key the radio.
            if (loudFrames >= 2) isActive = true
        } else {
            loudFrames = 0
            quietMs += frameMs
            if (quietMs >= silenceTimeoutMs) isActive = false
        }
        noiseFloor += (dbfs - noiseFloor) * when {
            dbfs < noiseFloor -> 0.2
            loud -> 0.002
            else -> 0.03
        }
        return isActive
    }

    fun reset() {
        isActive = false
        loudFrames = 0
        quietMs = 0
        calibrated = 0
    }

    private companion object {
        const val INITIAL_FLOOR = -60.0
        const val CALIBRATION_FRAMES = 10
    }
}

/** Picks the Opus bitrate and FEC strength from the worst loss any listener reports. */
class AdaptiveBitrate(@Volatile var ceiling: Int = 24_000) {
    data class Setting(val bitrate: Int, val expectedLossPercent: Int)

    private var step = 0
    private var goodReports = 0
    private var loss = 0

    val current: Setting
        @Synchronized get() = Setting(minOf(STEPS[step], ceiling), loss.coerceIn(5, 30))

    @Synchronized
    fun onReport(worstLossPercent: Int): Setting {
        loss = worstLossPercent
        when {
            worstLossPercent >= 8 -> {
                if (step < STEPS.lastIndex) step++
                goodReports = 0
            }
            worstLossPercent <= 2 -> if (++goodReports >= 5 && step > 0) {
                step--
                goodReports = 0
            }
            else -> goodReports = 0
        }
        return current
    }

    private companion object { val STEPS = intArrayOf(32_000, 24_000, 16_000, 12_000) }
}
