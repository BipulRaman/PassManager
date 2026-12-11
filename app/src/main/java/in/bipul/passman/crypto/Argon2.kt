package `in`.bipul.passman.crypto

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Argon2id, version 0x13 (RFC 9106): turns the master password into the key that opens the vault,
 * using a lot of memory on purpose so that guessing passwords on GPUs stays slow.
 *
 * A straight implementation of the RFC (checked in the tests against its test vector and against
 * Bouncy Castle's independent implementation). The lanes of each slice are filled on threads of
 * their own, as the algorithm allows.
 */
object Argon2 {
    private const val VERSION = 0x13
    private const val TYPE_ID = 2
    private const val SYNC_POINTS = 4
    private const val BLOCK_LONGS = 128
    private const val BLOCK_BYTES = 1024
    private const val LOW_32 = 0xFFFFFFFFL

    /**
     * The [length]-byte Argon2id tag of [password] and [salt], with [memoryKiB] KiB of memory,
     * [iterations] passes and [parallelism] lanes. [secret] and [associated] are Argon2's optional
     * K and X inputs.
     */
    fun argon2id(
        password: ByteArray,
        salt: ByteArray,
        memoryKiB: Int,
        iterations: Int,
        parallelism: Int,
        length: Int,
        secret: ByteArray = ByteArray(0),
        associated: ByteArray = ByteArray(0),
    ): ByteArray {
        require(parallelism in 1..0xFFFFFF) { "parallelism" }
        require(iterations >= 1) { "iterations" }
        require(length >= 4) { "length" }
        require(salt.size >= 8) { "salt" }
        require(memoryKiB >= 8 * parallelism && memoryKiB <= MAX_MEMORY_KIB) { "memory" }

        val segmentLength = memoryKiB / (SYNC_POINTS * parallelism)
        val laneLength = segmentLength * SYNC_POINTS
        val blocks = laneLength * parallelism
        val instance = Instance(LongArray(blocks * BLOCK_LONGS), parallelism, laneLength, segmentLength, iterations, blocks)
        val h0 = Blake2b(64)
            .update(parallelism).update(length).update(memoryKiB).update(iterations).update(VERSION).update(TYPE_ID)
            .update(password.size).update(password)
            .update(salt.size).update(salt)
            .update(secret.size).update(secret)
            .update(associated.size).update(associated)
            .digest()
        val seed = ByteArray(72)
        val block = ByteArray(BLOCK_BYTES)
        val threads = minOf(parallelism, Runtime.getRuntime().availableProcessors())
        val pool: ExecutorService? = if (threads > 1) Executors.newFixedThreadPool(threads) else null
        try {
            System.arraycopy(h0, 0, seed, 0, 64)
            for (lane in 0 until parallelism) {
                for (column in 0..1) {
                    System.arraycopy(Bytes.intLE(column), 0, seed, 64, 4)
                    System.arraycopy(Bytes.intLE(lane), 0, seed, 68, 4)
                    hashLong(seed, block)
                    instance.load(lane * laneLength + column, block)
                }
            }
            val scratch = Array(parallelism) { Scratch() }
            for (pass in 0 until iterations) {
                for (slice in 0 until SYNC_POINTS) {
                    if (pool == null) {
                        for (lane in 0 until parallelism) instance.fillSegment(pass, lane, slice, scratch[lane])
                    } else {
                        val tasks = (0 until parallelism).map { lane -> Callable { instance.fillSegment(pass, lane, slice, scratch[lane]) } }
                        for (future in pool.invokeAll(tasks)) {
                            try {
                                future.get()
                            } catch (e: ExecutionException) {
                                throw e.cause ?: e
                            }
                        }
                    }
                }
            }
            val last = LongArray(BLOCK_LONGS)
            for (lane in 0 until parallelism) {
                val offset = (lane * laneLength + laneLength - 1) * BLOCK_LONGS
                for (i in 0 until BLOCK_LONGS) last[i] = last[i] xor instance.memory[offset + i]
            }
            for (i in 0 until BLOCK_LONGS) Bytes.putLongLE(last[i], block, i * 8)
            last.fill(0)
            val tag = ByteArray(length)
            hashLong(block, tag)
            return tag
        } finally {
            pool?.shutdownNow()
            instance.memory.fill(0)
            Bytes.wipe(h0, seed, block)
        }
    }

    /** At most 4 GiB, so block offsets stay within an Int. */
    private const val MAX_MEMORY_KIB = 4 * 1024 * 1024

    /** H' from the RFC: a hash of any length, from 64-byte BLAKE2b hashes chained together. */
    private fun hashLong(input: ByteArray, out: ByteArray) {
        val length = out.size
        if (length <= 64) {
            Blake2b(length).update(length).update(input).digest().copyInto(out)
            return
        }
        var v = Blake2b(64).update(length).update(input).digest()
        System.arraycopy(v, 0, out, 0, 32)
        var position = 32
        val r = (length + 31) / 32 - 2
        for (i in 2..r) {
            val next = Blake2b(64).update(v).digest()
            v.fill(0)
            v = next
            System.arraycopy(v, 0, out, position, 32)
            position += 32
        }
        val final = Blake2b(length - 32 * r).update(v).digest()
        System.arraycopy(final, 0, out, position, final.size)
        Bytes.wipe(v, final)
    }

    /** Per-thread working blocks. */
    private class Scratch {
        val r = LongArray(BLOCK_LONGS)
        val tmp = LongArray(BLOCK_LONGS)
        val zero = LongArray(BLOCK_LONGS)
        val input = LongArray(BLOCK_LONGS)
        val address = LongArray(BLOCK_LONGS)
    }

    private class Instance(
        val memory: LongArray,
        val lanes: Int,
        val laneLength: Int,
        val segmentLength: Int,
        val passes: Int,
        val blocks: Int,
    ) {
        fun load(index: Int, bytes: ByteArray) {
            val offset = index * BLOCK_LONGS
            for (i in 0 until BLOCK_LONGS) memory[offset + i] = Bytes.longLE(bytes, i * 8)
        }

        fun fillSegment(pass: Int, lane: Int, slice: Int, s: Scratch) {
            // Argon2id: data-independent addressing (as Argon2i) for the first half of the first pass,
            // data-dependent (as Argon2d) after that.
            val independent = pass == 0 && slice < SYNC_POINTS / 2
            if (independent) {
                s.input.fill(0)
                s.input[0] = pass.toLong()
                s.input[1] = lane.toLong()
                s.input[2] = slice.toLong()
                s.input[3] = blocks.toLong()
                s.input[4] = passes.toLong()
                s.input[5] = TYPE_ID.toLong()
            }
            var start = 0
            if (pass == 0 && slice == 0) {
                // The first two blocks of each lane are already there.
                start = 2
                if (independent) nextAddresses(s)
            }
            var current = lane * laneLength + slice * segmentLength + start
            var previous = if (current % laneLength == 0) current + laneLength - 1 else current - 1
            for (index in start until segmentLength) {
                if (current % laneLength == 1) previous = current - 1
                val pseudoRandom = if (independent) {
                    if (index % BLOCK_LONGS == 0) nextAddresses(s)
                    s.address[index % BLOCK_LONGS]
                } else {
                    memory[previous * BLOCK_LONGS]
                }
                val refLane = if (pass == 0 && slice == 0) lane else ((pseudoRandom ushr 32) % lanes).toInt()
                val refIndex = referenceIndex(pass, slice, index, pseudoRandom and LOW_32, refLane == lane)
                fillBlock(previous, refLane * laneLength + refIndex, current, withXor = pass != 0, s)
                current++
                previous++
            }
        }

        private fun referenceIndex(pass: Int, slice: Int, index: Int, pseudoRandom: Long, sameLane: Boolean): Int {
            val areaSize: Long = when {
                pass == 0 && slice == 0 -> (index - 1).toLong()
                pass == 0 && sameLane -> (slice * segmentLength + index - 1).toLong()
                pass == 0 -> (slice * segmentLength + if (index == 0) -1 else 0).toLong()
                sameLane -> (laneLength - segmentLength + index - 1).toLong()
                else -> (laneLength - segmentLength + if (index == 0) -1 else 0).toLong()
            }
            var relative = (pseudoRandom * pseudoRandom) ushr 32
            relative = areaSize - 1 - ((areaSize * relative) ushr 32)
            val startPosition = if (pass != 0 && slice != SYNC_POINTS - 1) ((slice + 1) * segmentLength).toLong() else 0L
            return ((startPosition + relative) % laneLength).toInt()
        }

        /** next = G(previous, reference), XORed into the old next block after the first pass. */
        private fun fillBlock(previous: Int, reference: Int, next: Int, withXor: Boolean, s: Scratch) {
            val p = previous * BLOCK_LONGS
            val q = reference * BLOCK_LONGS
            val n = next * BLOCK_LONGS
            for (i in 0 until BLOCK_LONGS) {
                val x = memory[q + i] xor memory[p + i]
                s.r[i] = x
                s.tmp[i] = if (withXor) x xor memory[n + i] else x
            }
            permute(s.r)
            for (i in 0 until BLOCK_LONGS) memory[n + i] = s.tmp[i] xor s.r[i]
        }

        /** The next 128 pseudo-random values for data-independent addressing: G(0, G(0, input)). */
        private fun nextAddresses(s: Scratch) {
            s.input[6]++
            compress(s.zero, s.input, s.address, s)
            compress(s.zero, s.address, s.address, s)
        }

        private fun compress(x: LongArray, y: LongArray, out: LongArray, s: Scratch) {
            for (i in 0 until BLOCK_LONGS) {
                val v = x[i] xor y[i]
                s.r[i] = v
                s.tmp[i] = v
            }
            permute(s.r)
            for (i in 0 until BLOCK_LONGS) out[i] = s.tmp[i] xor s.r[i]
        }
    }

    /** The BLAKE2b-based permutation P, on the block's 8 rows and then its 8 columns. */
    private fun permute(v: LongArray) {
        for (round in ROUNDS) {
            mix(v, round[0], round[4], round[8], round[12])
            mix(v, round[1], round[5], round[9], round[13])
            mix(v, round[2], round[6], round[10], round[14])
            mix(v, round[3], round[7], round[11], round[15])
            mix(v, round[0], round[5], round[10], round[15])
            mix(v, round[1], round[6], round[11], round[12])
            mix(v, round[2], round[7], round[8], round[13])
            mix(v, round[3], round[4], round[9], round[14])
        }
    }

    /** BLAKE2b's G with Argon2's multiplications (fBlaMka). */
    private fun mix(v: LongArray, a: Int, b: Int, c: Int, d: Int) {
        var va = v[a]
        var vb = v[b]
        var vc = v[c]
        var vd = v[d]
        va += vb + 2 * (va and LOW_32) * (vb and LOW_32)
        vd = java.lang.Long.rotateRight(vd xor va, 32)
        vc += vd + 2 * (vc and LOW_32) * (vd and LOW_32)
        vb = java.lang.Long.rotateRight(vb xor vc, 24)
        va += vb + 2 * (va and LOW_32) * (vb and LOW_32)
        vd = java.lang.Long.rotateRight(vd xor va, 16)
        vc += vd + 2 * (vc and LOW_32) * (vd and LOW_32)
        vb = java.lang.Long.rotateRight(vb xor vc, 63)
        v[a] = va
        v[b] = vb
        v[c] = vc
        v[d] = vd
    }

    /** The 16 word indexes each of P's 16 rounds works on: 8 rows of 16 words, then 8 columns. */
    private val ROUNDS: Array<IntArray> = Array(16) { r ->
        if (r < 8) {
            IntArray(16) { 16 * r + it }
        } else {
            val c = r - 8
            IntArray(16) { 2 * c + 16 * (it / 2) + it % 2 }
        }
    }
}
