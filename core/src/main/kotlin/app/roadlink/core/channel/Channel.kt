package app.roadlink.core.channel

import app.roadlink.core.crypto.Hashing
import app.roadlink.core.crypto.toHex
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom

/**
 * A room code: 11 random Crockford base32 symbols (55 bits) plus one check symbol.
 * The code is the channel secret, so it is always generated, never chosen by hand.
 */
@JvmInline
value class RoomCode private constructor(val raw: String) {
    val formatted: String get() = raw.chunked(4).joinToString("-")

    companion object {
        const val LENGTH = 12
        private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

        fun generate(random: SecureRandom = SecureRandom()): RoomCode {
            val body = CharArray(LENGTH - 1) { ALPHABET[random.nextInt(32)] }.concatToString()
            return RoomCode(body + checkSymbol(body))
        }

        /** Accepts what people actually type: lower case, spaces, dashes, and O/I/L for 0/1. */
        fun normalize(input: String): String = buildString {
            for (c in input.uppercase()) when (c) {
                'O' -> append('0')
                'I', 'L' -> append('1')
                in ALPHABET -> append(c)
            }
        }

        fun parse(input: String): RoomCode? {
            val s = normalize(input)
            if (s.length != LENGTH || checkSymbol(s.dropLast(1)) != s.last()) return null
            return RoomCode(s)
        }

        // Weighted sum mod 31 (prime): catches every single-symbol typo except 0<->Z-class
        // residue collisions, and every swap of two neighbouring symbols that differ mod 31.
        private fun checkSymbol(body: String): Char {
            var sum = 0
            body.forEachIndexed { i, c -> sum += (i + 1) * ALPHABET.indexOf(c) }
            return ALPHABET[sum % 31]
        }
    }
}

/** What a QR code or share link carries. The password is never included. */
data class ChannelInvite(val code: RoomCode, val name: String, val needsPassword: Boolean) {
    fun toUri(): String =
        "$PREFIX?c=${code.raw}&n=${URLEncoder.encode(name, "UTF-8")}&p=${if (needsPassword) 1 else 0}"

    companion object {
        private const val PREFIX = "roadlink://join"
        const val MAX_NAME = 24

        fun parse(text: String): ChannelInvite? {
            val trimmed = text.trim()
            if (!trimmed.startsWith("$PREFIX?")) return RoomCode.parse(trimmed)?.let { ChannelInvite(it, "", false) }
            val query = trimmed.substringAfter('?').split('&').mapNotNull {
                val k = it.substringBefore('=', "")
                if (k.isEmpty()) null
                else k to runCatching { URLDecoder.decode(it.substringAfter('='), "UTF-8") }.getOrDefault("")
            }.toMap()
            val code = RoomCode.parse(query["c"].orEmpty()) ?: return null
            return ChannelInvite(code, query["n"].orEmpty().filter { !it.isISOControl() }.take(MAX_NAME), query["p"] == "1")
        }
    }
}

/**
 * Every key a channel needs, derived from its room code and optional password.
 * [tag] depends on the code alone, so a member with the wrong password still recognises
 * the channel and can be told that the password is the problem.
 */
class ChannelKeys private constructor(
    val tag: ByteArray,
    val discoveryKey: ByteArray,
    val handshakePsk: ByteArray,
    val relayKey: ByteArray,
    val wifiDirectName: String,
    val wifiDirectPassphrase: String,
) {
    companion object {
        const val ITERATIONS = 120_000

        /** Takes a few hundred milliseconds on a phone; call it off the main thread. */
        fun derive(code: RoomCode, password: String, iterations: Int = ITERATIONS): ChannelKeys {
            val codeRoot = Hashing.stretch(code.raw, "ROADLINK/1 channel".toByteArray(), iterations)
            val root = if (password.isEmpty()) codeRoot else Hashing.stretch(password, codeRoot, iterations)
            fun key(root: ByteArray, label: String, size: Int) =
                Hashing.hkdf(root, ByteArray(0), "ROADLINK/1 $label".toByteArray(), size)
            val tag = key(codeRoot, "tag", 8)
            return ChannelKeys(
                tag = tag,
                discoveryKey = key(root, "discovery", 32),
                handshakePsk = key(root, "handshake", 32),
                relayKey = key(root, "relay", 32),
                // Wi-Fi Direct requires "DIRECT-xy" followed by any suffix.
                wifiDirectName = "DIRECT-RL-" + key(codeRoot, "p2p-name", 5).toHex(),
                wifiDirectPassphrase = key(root, "p2p-pass", 16).toHex(),
            )
        }
    }
}
