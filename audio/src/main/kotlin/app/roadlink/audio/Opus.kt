package app.roadlink.audio

import app.roadlink.core.audio.VoiceFormat

internal object OpusNative {
    init {
        // Host tests point this property at a library built for the development machine.
        val hostLibrary = System.getProperty("roadlink.opus.library")
        if (hostLibrary != null) System.load(hostLibrary) else System.loadLibrary("roadlinkopus")
    }

    external fun version(): String
    external fun encoderCreate(rate: Int, complexity: Int): Long
    external fun encoderConfigure(handle: Long, bitrate: Int, lossPercent: Int)
    external fun encoderReset(handle: Long)
    external fun encode(handle: Long, pcm: ShortArray, samples: Int, out: ByteArray): Int
    external fun encoderDestroy(handle: Long)
    external fun decoderCreate(rate: Int): Long
    external fun decoderReset(handle: Long)
    external fun decode(handle: Long, packet: ByteArray?, fec: Int, pcm: ShortArray, samples: Int): Int
    external fun decoderDestroy(handle: Long)
}

object Opus {
    val version: String get() = OpusNative.version()
}

/** 16 kHz mono voice encoder. Confined to the capture thread. */
class OpusEncoder(complexity: Int = 6) : AutoCloseable {
    private var handle = OpusNative.encoderCreate(VoiceFormat.SAMPLE_RATE, complexity).also { check(it != 0L) }
    private val scratch = ByteArray(400)

    fun configure(bitrate: Int, lossPercent: Int) = OpusNative.encoderConfigure(handle, bitrate, lossPercent)
    fun reset() = OpusNative.encoderReset(handle)

    fun encode(pcm: ShortArray): ByteArray {
        val n = OpusNative.encode(handle, pcm, VoiceFormat.FRAME_SAMPLES, scratch)
        return if (n > 0) scratch.copyOf(n) else ByteArray(0)
    }

    override fun close() {
        if (handle != 0L) OpusNative.encoderDestroy(handle)
        handle = 0
    }
}

/** Confined to the playback thread. Every call fills one 20 ms frame. */
class OpusDecoder : AutoCloseable {
    private var handle = OpusNative.decoderCreate(VoiceFormat.SAMPLE_RATE).also { check(it != 0L) }

    fun reset() = OpusNative.decoderReset(handle)
    fun decode(packet: ByteArray, out: ShortArray) = run(packet, 0, out)
    fun recover(nextPacket: ByteArray, out: ShortArray) = run(nextPacket, 1, out)
    fun conceal(out: ShortArray) = run(null, 0, out)

    private fun run(packet: ByteArray?, fec: Int, out: ShortArray): Boolean {
        val n = OpusNative.decode(handle, packet, fec, out, VoiceFormat.FRAME_SAMPLES)
        if (n <= 0) out.fill(0)
        return n > 0
    }

    override fun close() {
        if (handle != 0L) OpusNative.decoderDestroy(handle)
        handle = 0
    }
}
