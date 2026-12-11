package `in`.bipul.passman.crypto

/**
 * BLAKE2b (RFC 7693), unkeyed, with any digest length from 1 to 64 bytes: the hash inside Argon2.
 * One instance hashes one message.
 */
internal class Blake2b(private val digestLength: Int) {
    private val h = IV.copyOf()
    private val m = LongArray(16)
    private val v = LongArray(16)
    private val buffer = ByteArray(BLOCK_BYTES)
    private var buffered = 0
    private var counterLow = 0L
    private var counterHigh = 0L

    init {
        require(digestLength in 1..64) { "BLAKE2b digests are 1 to 64 bytes" }
        h[0] = h[0] xor (0x01010000L or digestLength.toLong())
    }

    fun update(input: ByteArray, offset: Int = 0, length: Int = input.size): Blake2b {
        var from = offset
        var left = length
        while (left > 0) {
            // The last block is compressed differently, so a full buffer waits until more input comes.
            if (buffered == BLOCK_BYTES) {
                count(BLOCK_BYTES)
                compress(last = false)
                buffered = 0
            }
            val n = minOf(BLOCK_BYTES - buffered, left)
            System.arraycopy(input, from, buffer, buffered, n)
            buffered += n
            from += n
            left -= n
        }
        return this
    }

    /** Appends [value] as 4 little-endian bytes, the way Argon2 frames lengths and parameters. */
    fun update(value: Int): Blake2b = update(Bytes.intLE(value))

    fun digest(): ByteArray {
        count(buffered)
        buffer.fill(0, buffered, BLOCK_BYTES)
        compress(last = true)
        val out = ByteArray(digestLength)
        for (i in out.indices) out[i] = (h[i / 8] ushr (8 * (i % 8))).toByte()
        buffer.fill(0)
        m.fill(0)
        v.fill(0)
        h.fill(0)
        return out
    }

    private fun count(bytes: Int) {
        counterLow += bytes
        if (java.lang.Long.compareUnsigned(counterLow, bytes.toLong()) < 0) counterHigh++
    }

    private fun compress(last: Boolean) {
        for (i in 0 until 16) m[i] = Bytes.longLE(buffer, i * 8)
        for (i in 0 until 8) {
            v[i] = h[i]
            v[i + 8] = IV[i]
        }
        v[12] = v[12] xor counterLow
        v[13] = v[13] xor counterHigh
        if (last) v[14] = v[14].inv()
        for (round in 0 until 12) {
            val s = SIGMA[round % 10]
            mix(0, 4, 8, 12, m[s[0]], m[s[1]])
            mix(1, 5, 9, 13, m[s[2]], m[s[3]])
            mix(2, 6, 10, 14, m[s[4]], m[s[5]])
            mix(3, 7, 11, 15, m[s[6]], m[s[7]])
            mix(0, 5, 10, 15, m[s[8]], m[s[9]])
            mix(1, 6, 11, 12, m[s[10]], m[s[11]])
            mix(2, 7, 8, 13, m[s[12]], m[s[13]])
            mix(3, 4, 9, 14, m[s[14]], m[s[15]])
        }
        for (i in 0 until 8) h[i] = h[i] xor v[i] xor v[i + 8]
    }

    private fun mix(a: Int, b: Int, c: Int, d: Int, x: Long, y: Long) {
        v[a] = v[a] + v[b] + x
        v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 32)
        v[c] = v[c] + v[d]
        v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 24)
        v[a] = v[a] + v[b] + y
        v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 16)
        v[c] = v[c] + v[d]
        v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 63)
    }

    companion object {
        private const val BLOCK_BYTES = 128

        private val IV = longArrayOf(
            0x6a09e667f3bcc908L, 0xbb67ae8584caa73bUL.toLong(), 0x3c6ef372fe94f82bL, 0xa54ff53a5f1d36f1UL.toLong(),
            0x510e527fade682d1L, 0x9b05688c2b3e6c1fUL.toLong(), 0x1f83d9abfb41bd6bL, 0x5be0cd19137e2179L,
        )

        private val SIGMA = arrayOf(
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15),
            intArrayOf(14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3),
            intArrayOf(11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4),
            intArrayOf(7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8),
            intArrayOf(9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13),
            intArrayOf(2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9),
            intArrayOf(12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11),
            intArrayOf(13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10),
            intArrayOf(6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5),
            intArrayOf(10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0),
        )
    }
}
