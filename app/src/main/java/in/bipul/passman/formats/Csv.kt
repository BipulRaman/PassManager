package `in`.bipul.passman.formats

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** CSV as password managers export it: RFC 4180 quoting, any line endings, comma, semicolon or tab separated. */
object Csv {

    /** The rows of [text]; blank lines are skipped. The separator is whichever the first line uses most. */
    fun parse(text: String): List<List<String>> {
        val s = text.removePrefix("\uFEFF")
        val separator = separatorOf(s)
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var wasQuoted = false
        var i = 0
        fun endField() {
            row.add(field.toString())
            field.setLength(0)
            wasQuoted = false
        }
        fun endRow() {
            endField()
            if (row.size > 1 || row[0].isNotEmpty()) rows.add(row)
            row = ArrayList()
        }
        while (i < s.length) {
            val c = s[i]
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < s.length && s[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        quoted = false
                    }
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> if (field.isEmpty() && !wasQuoted) {
                        quoted = true
                        wasQuoted = true
                    } else {
                        field.append(c)
                    }
                    separator -> endField()
                    '\r' -> {
                        if (i + 1 < s.length && s[i + 1] == '\n') i++
                        endRow()
                    }
                    '\n' -> endRow()
                    else -> field.append(c)
                }
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty() || wasQuoted) endRow()
        return rows
    }

    /** CSV text for [rows]: fields with separators, quotes or line breaks are quoted; lines end in CRLF. */
    fun write(rows: List<List<String>>): String = buildString {
        for (row in rows) {
            row.forEachIndexed { i, value ->
                if (i > 0) append(',')
                if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' } || value.startsWith(' ') || value.endsWith(' ')) {
                    append('"').append(value.replace("\"", "\"\"")).append('"')
                } else {
                    append(value)
                }
            }
            append("\r\n")
        }
    }

    private fun separatorOf(text: String): Char {
        val counts = mutableMapOf(',' to 0, ';' to 0, '\t' to 0)
        var quoted = false
        for (c in text) {
            if (c == '"') quoted = !quoted
            if (!quoted && (c == '\n' || c == '\r')) break
            if (!quoted && c in counts) counts[c] = counts.getValue(c) + 1
        }
        return counts.maxByOrNull { it.value }?.takeIf { it.value > 0 }?.key ?: ','
    }
}

/** Text from a file in whatever encoding it's in: UTF-8 (the usual), UTF-16 (with its byte order mark), else Windows-1252. */
object TextDecoding {
    fun decode(bytes: ByteArray): String {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xff
            val b1 = bytes[1].toInt() and 0xff
            if (b0 == 0xFF && b1 == 0xFE) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            if (b0 == 0xFE && b1 == 0xFF) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
                .removePrefix("\uFEFF")
        } catch (e: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1252"))
        }
    }
}
