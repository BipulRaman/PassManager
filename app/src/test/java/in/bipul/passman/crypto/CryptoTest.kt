package `in`.bipul.passman.crypto

import org.bouncycastle.crypto.digests.Blake2bDigest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class CryptoTest {

    @Test
    fun `BLAKE2b matches RFC 7693 test vectors`() {
        val abc = Blake2b(64).update("abc".toByteArray(Charsets.US_ASCII)).digest()
        assertEquals(
            "ba80a53f981c4d0d6a2797b69f12f6e94c212f14685ac4b74b12bb6fdbffa2d1" +
                "7d87c5392aab792dc252d5de4533cc9518d38aa8dbf1925ab92386edd4009923",
            Bytes.hex(abc),
        )
        val empty = Blake2b(64).digest()
        assertEquals(
            "786a02f742015903c6c6fd852552d272912f4740e15847618a86e217f71f5419" +
                "d25e1031afee585313896444934eb04b903a685b1448b755d56f701afe9be2ce",
            Bytes.hex(empty),
        )
    }

    @Test
    fun `BLAKE2b matches Bouncy Castle across block boundaries and digest lengths`() {
        for (len in listOf(0, 1, 127, 128, 129, 256, 513)) {
            val data = ByteArray(len) { (it * 31 + 7).toByte() }
            for (digestLen in listOf(1, 16, 32, 48, 64)) {
                val actual = Blake2b(digestLen).update(data).digest()
                val bc = Blake2bDigest(digestLen * 8)
                bc.update(data, 0, data.size)
                val expected = ByteArray(digestLen)
                bc.doFinal(expected, 0)
                assertArrayEquals("len=$len digestLen=$digestLen", expected, actual)
            }
        }
    }

    @Test
    fun `Argon2id matches RFC 9106 section 5_3 test vector`() {
        val password = ByteArray(32) { 0x01 }
        val salt = ByteArray(16) { 0x02 }
        val secret = ByteArray(8) { 0x03 }
        val ad = ByteArray(12) { 0x04 }
        val tag = Argon2.argon2id(
            password = password,
            salt = salt,
            memoryKiB = 32,
            iterations = 3,
            parallelism = 4,
            length = 32,
            secret = secret,
            associated = ad,
        )
        assertEquals("0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659", Bytes.hex(tag))
    }

    @Test
    fun `Argon2id matches Bouncy Castle across parameter sets`() {
        val cases = listOf(
            // memoryKiB, iterations, parallelism, tagLength, password
            arrayOf(64, 1, 1, 32, "correct horse battery staple"),
            arrayOf(256, 2, 2, 32, ""),
            arrayOf(512, 3, 4, 32, "p@ssw0rd-\u00e9-\uD83D\uDD11"),
            arrayOf(128, 2, 3, 80, "long-tag-over-64-bytes"),
            arrayOf(1024, 3, 4, 32, "bigger-memory-multi-segment"),
        )
        val salt = ByteArray(16) { (it + 10).toByte() }
        for (c in cases) {
            val mem = c[0] as Int
            val iter = c[1] as Int
            val lanes = c[2] as Int
            val len = c[3] as Int
            val pass = (c[4] as String).toByteArray(Charsets.UTF_8)

            val actual = Argon2.argon2id(pass, salt, mem, iter, lanes, len)
            val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(mem)
                .withIterations(iter)
                .withParallelism(lanes)
                .withSalt(salt)
                .build()
            val gen = Argon2BytesGenerator()
            gen.init(params)
            val expected = ByteArray(len)
            gen.generateBytes(pass, expected)
            assertArrayEquals("mem=$mem iter=$iter lanes=$lanes len=$len", expected, actual)
        }
    }

    @Test
    fun `AES-GCM seals, opens, uses fresh nonces, and rejects tampering`() {
        val key = Bytes.random(Aead.KEY_BYTES)
        val otherKey = Bytes.random(Aead.KEY_BYTES)
        val aad = "PassManager data|vault-1".toByteArray(Charsets.UTF_8)
        val plain = "top secret vault json".toByteArray(Charsets.UTF_8)

        val sealed1 = Aead.seal(key, plain, aad)
        val sealed2 = Aead.seal(key, plain, aad)
        assertFalse("Fresh random nonce each time", sealed1.contentEquals(sealed2))
        assertArrayEquals(plain, Aead.open(key, sealed1, aad))
        assertArrayEquals(plain, Aead.open(key, sealed2, aad))

        // Wrong key
        assertThrows(BadKeyException::class.java) { Aead.open(otherKey, sealed1, aad) }
        // Wrong AAD
        assertThrows(BadKeyException::class.java) { Aead.open(key, sealed1, "PassManager data|vault-2".toByteArray()) }
        // Tampered ciphertext byte
        val flippedCipher = sealed1.copyOf().also { it[14] = (it[14].toInt() xor 1).toByte() }
        assertThrows(BadKeyException::class.java) { Aead.open(key, flippedCipher, aad) }
        // Tampered tag byte
        val flippedTag = sealed1.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() }
        assertThrows(BadKeyException::class.java) { Aead.open(key, flippedTag, aad) }
        // Tampered nonce byte
        val flippedNonce = sealed1.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(BadKeyException::class.java) { Aead.open(key, flippedNonce, aad) }
        // Truncated
        assertThrows(BadKeyException::class.java) { Aead.open(key, ByteArray(10), aad) }
    }

    @Test
    fun `MasterKey normalizes Unicode to NFC`() {
        val salt = ByteArray(MasterKey.SALT_BYTES) { it.toByte() }
        val params = KdfParams(memoryKiB = 64, iterations = 1, parallelism = 1)
        val composed = MasterKey.derive("caf\u00e9", salt, params)
        val decomposed = MasterKey.derive("cafe\u0301", salt, params)
        assertArrayEquals(composed, decomposed)
    }
}
