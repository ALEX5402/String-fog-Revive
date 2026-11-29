package local.stringfog.plugin

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.SecureRandom

/**
 * Pure-JVM ChaCha20 stream cipher, custom shuffled 6-bit codec, and key/payload builders.
 */
internal object ChaCha20Codec {
    private val CHACHA_CONSTANTS = intArrayOf(
        0x61707865,
        0x3320646e,
        0x79622d32,
        0x6b206574
    )

    private const val BASE_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    private const val CHUNK_SIZE = 48_000

    fun chacha20Xor(
        key: IntArray,
        counterStart: Int,
        n0: Int,
        n1: Int,
        n2: Int,
        input: ByteArray
    ): ByteArray {
        require(key.size == 8) { "ChaCha20 key must be 8 ints (256 bits)" }
        val output = ByteArray(input.size)
        val state = IntArray(16)
        val working = IntArray(16)
        state[0] = CHACHA_CONSTANTS[0]
        state[1] = CHACHA_CONSTANTS[1]
        state[2] = CHACHA_CONSTANTS[2]
        state[3] = CHACHA_CONSTANTS[3]
        System.arraycopy(key, 0, state, 4, 8)
        state[13] = n0
        state[14] = n1
        state[15] = n2

        var counter = counterStart
        var offset = 0
        while (offset < input.size) {
            state[12] = counter++
            System.arraycopy(state, 0, working, 0, 16)
            for (round in 0 until 10) {
                quarterRound(working, 0, 4, 8, 12)
                quarterRound(working, 1, 5, 9, 13)
                quarterRound(working, 2, 6, 10, 14)
                quarterRound(working, 3, 7, 11, 15)
                quarterRound(working, 0, 5, 10, 15)
                quarterRound(working, 1, 6, 11, 12)
                quarterRound(working, 2, 7, 8, 13)
                quarterRound(working, 3, 4, 9, 14)
            }
            for (i in 0 until 16) {
                working[i] += state[i]
            }
            val blockBytes = minOf(64, input.size - offset)
            for (j in 0 until blockBytes) {
                val word = working[j ushr 2]
                val keyByte = (word ushr ((j and 3) shl 3)) and 0xFF
                output[offset + j] = (input[offset + j].toInt() xor keyByte).toByte()
            }
            offset += blockBytes
        }
        return output
    }

    private fun quarterRound(w: IntArray, a: Int, b: Int, c: Int, d: Int) {
        w[a] += w[b]
        w[d] = Integer.rotateLeft(w[d] xor w[a], 16)
        w[c] += w[d]
        w[b] = Integer.rotateLeft(w[b] xor w[c], 12)
        w[a] += w[b]
        w[d] = Integer.rotateLeft(w[d] xor w[a], 8)
        w[c] += w[d]
        w[b] = Integer.rotateLeft(w[b] xor w[c], 7)
    }

    fun encode6Bit(data: ByteArray, alphabet: String): String {
        require(alphabet.length == 64) { "Alphabet must contain 64 characters" }
        val sb = StringBuilder((data.size * 8 + 5) / 6)
        var acc = 0
        var bits = 0
        for (b in data) {
            acc = (acc shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 6) {
                bits -= 6
                sb.append(alphabet[(acc ushr bits) and 0x3F])
            }
        }
        if (bits > 0) {
            sb.append(alphabet[(acc shl (6 - bits)) and 0x3F])
        }
        return sb.toString()
    }

    internal class IdCipher(random: SecureRandom = SecureRandom()) {
        val idSalt1: Int = random.nextInt()
        val idSalt2: Int = random.nextInt()
        val idMult: Int = random.nextInt() or 1
        val idMultInv: Int = BigInteger.valueOf(idMult.toLong() and 0xFFFF_FFFFL)
            .modInverse(BigInteger.ONE.shiftLeft(32))
            .toInt()

        fun encodeId(index: Int): Int = ((index xor idSalt1) * idMult) xor idSalt2
    }

    internal class VaultKeyMaterial(
        val key: IntArray,
        val keyA: IntArray,
        val keyB: IntArray,
        val keyRot: IntArray,
        val chachaMasked: IntArray,
        val chachaMask: IntArray,
        val nonce0: Int
    )

    internal class VaultSpec(
        val keyMaterial: VaultKeyMaterial,
        val nonce1: Int,
        val headerSalt: Int,
        val entrySalt: Int,
        val idSalt1: Int,
        val idSalt2: Int,
        val idMult: Int,
        val idMultInv: Int,
        val alphabet: String,
        val chunks: List<String>
    ) {
        fun encodeId(index: Int): Int = ((index xor idSalt1) * idMult) xor idSalt2
    }

    fun generateKeyMaterial(random: SecureRandom = SecureRandom()): VaultKeyMaterial {
        val key = IntArray(8) { random.nextInt() }
        val keyB = IntArray(8) { random.nextInt() }
        val keyRot = IntArray(8) { 1 + random.nextInt(31) }
        val keyA = IntArray(8) { i -> key[i] xor Integer.rotateLeft(keyB[i], keyRot[i]) }
        val chachaMask = IntArray(4) { random.nextInt() }
        val chachaMasked = IntArray(4) { i -> CHACHA_CONSTANTS[i] xor chachaMask[i] }
        return VaultKeyMaterial(
            key = key,
            keyA = keyA,
            keyB = keyB,
            keyRot = keyRot,
            chachaMasked = chachaMasked,
            chachaMask = chachaMask,
            nonce0 = random.nextInt()
        )
    }

    fun buildVaultSpec(
        strings: List<String>,
        random: SecureRandom = SecureRandom(),
        idCipher: IdCipher = IdCipher(random),
        keyMaterial: VaultKeyMaterial = generateKeyMaterial(random)
    ): VaultSpec {
        val nonce1 = random.nextInt()
        val headerSalt = random.nextInt()
        val entrySalt = random.nextInt()

        val chars = BASE_ALPHABET.toCharArray()
        for (i in chars.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
            val tmp = chars[i]
            chars[i] = chars[j]
            chars[j] = tmp
        }
        val alphabet = String(chars)

        val headerPlain = ByteArray(4 + strings.size * 4)
        writeIntBE(headerPlain, 0, strings.size)
        val utf8Entries = ArrayList<ByteArray>(strings.size)
        for (i in strings.indices) {
            val utf8 = strings[i].toByteArray(StandardCharsets.UTF_8)
            utf8Entries.add(utf8)
            writeIntBE(headerPlain, 4 + i * 4, utf8.size)
        }

        val blobOut = ByteArrayOutputStream(headerPlain.size + strings.size * 16)
        val encHeader = chacha20Xor(keyMaterial.key, 0, keyMaterial.nonce0, nonce1, headerSalt, headerPlain)
        blobOut.write(encHeader)
        for (i in utf8Entries.indices) {
            val encEntry = chacha20Xor(
                keyMaterial.key,
                0,
                keyMaterial.nonce0,
                nonce1,
                i xor entrySalt,
                utf8Entries[i]
            )
            blobOut.write(encEntry)
        }

        val encoded = encode6Bit(blobOut.toByteArray(), alphabet)
        val chunks = if (encoded.isEmpty()) {
            listOf("")
        } else {
            encoded.chunked(CHUNK_SIZE)
        }

        return VaultSpec(
            keyMaterial = keyMaterial,
            nonce1 = nonce1,
            headerSalt = headerSalt,
            entrySalt = entrySalt,
            idSalt1 = idCipher.idSalt1,
            idSalt2 = idCipher.idSalt2,
            idMult = idCipher.idMult,
            idMultInv = idCipher.idMultInv,
            alphabet = alphabet,
            chunks = chunks
        )
    }

    fun readIntBE(buf: ByteArray, offset: Int): Int {
        return ((buf[offset].toInt() and 0xFF) shl 24) or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)
    }

    private fun writeIntBE(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value ushr 24).toByte()
        buf[offset + 1] = (value ushr 16).toByte()
        buf[offset + 2] = (value ushr 8).toByte()
        buf[offset + 3] = value.toByte()
    }
}
