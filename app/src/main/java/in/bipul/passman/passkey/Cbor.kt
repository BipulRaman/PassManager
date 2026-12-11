package `in`.bipul.passman.passkey

import java.io.ByteArrayOutputStream

/** Minimal deterministic CTAP2 / RFC 8949 canonical CBOR encoder for WebAuthn COSE keys and attestation objects. */
sealed interface CborValue {
    data class UInt(val value: Long) : CborValue {
        init {
            require(value >= 0) { "CBOR unsigned integer must be >= 0" }
        }
    }

    data class NInt(val value: Long) : CborValue {
        init {
            require(value < 0) { "CBOR negative integer must be < 0" }
        }
    }

    data class Bytes(val value: ByteArray) : CborValue

    data class Text(val value: String) : CborValue

    data class Map(val entries: List<Pair<CborValue, CborValue>>) : CborValue
}

object Cbor {
    fun encode(value: CborValue): ByteArray {
        val out = ByteArrayOutputStream()
        write(out, value)
        return out.toByteArray()
    }

    fun int(value: Long): CborValue = if (value >= 0) CborValue.UInt(value) else CborValue.NInt(value)

    fun mapOf(vararg pairs: Pair<CborValue, CborValue>): CborValue.Map = CborValue.Map(pairs.toList())

    private fun write(out: ByteArrayOutputStream, value: CborValue) {
        when (value) {
            is CborValue.UInt -> writeHeader(out, 0, value.value)
            is CborValue.NInt -> writeHeader(out, 1, -1L - value.value)
            is CborValue.Bytes -> {
                writeHeader(out, 2, value.value.size.toLong())
                out.write(value.value)
            }
            is CborValue.Text -> {
                val utf8 = value.value.toByteArray(Charsets.UTF_8)
                writeHeader(out, 3, utf8.size.toLong())
                out.write(utf8)
            }
            is CborValue.Map -> {
                // CTAP2 canonical CBOR (§6) / RFC 8949 §4.2.1: sort map keys by encoded byte length,
                // then lexicographically as unsigned bytes.
                val encoded = value.entries
                    .map { (k, v) -> encode(k) to v }
                    .sortedWith(KEY_ORDER)
                writeHeader(out, 5, encoded.size.toLong())
                for ((kBytes, v) in encoded) {
                    out.write(kBytes)
                    write(out, v)
                }
            }
        }
    }

    private fun writeHeader(out: ByteArrayOutputStream, majorType: Int, argument: Long) {
        val major = majorType shl 5
        when {
            argument < 24 -> out.write(major or argument.toInt())
            argument <= 0xFFL -> {
                out.write(major or 24)
                out.write(argument.toInt())
            }
            argument <= 0xFFFFL -> {
                out.write(major or 25)
                out.write(((argument ushr 8) and 0xFFL).toInt())
                out.write((argument and 0xFFL).toInt())
            }
            argument <= 0xFFFFFFFFL -> {
                out.write(major or 26)
                out.write(((argument ushr 24) and 0xFFL).toInt())
                out.write(((argument ushr 16) and 0xFFL).toInt())
                out.write(((argument ushr 8) and 0xFFL).toInt())
                out.write((argument and 0xFFL).toInt())
            }
            else -> {
                out.write(major or 27)
                for (shift in 56 downTo 0 step 8) {
                    out.write(((argument ushr shift) and 0xFFL).toInt())
                }
            }
        }
    }

    private val KEY_ORDER = Comparator<Pair<ByteArray, CborValue>> { a, b ->
        val ka = a.first
        val kb = b.first
        if (ka.size != kb.size) return@Comparator ka.size.compareTo(kb.size)
        for (i in ka.indices) {
            val diff = (ka[i].toInt() and 0xFF) - (kb[i].toInt() and 0xFF)
            if (diff != 0) return@Comparator diff
        }
        0
    }
}
