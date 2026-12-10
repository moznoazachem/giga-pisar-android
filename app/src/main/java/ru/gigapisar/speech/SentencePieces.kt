package ru.gigapisar.speech

import java.io.File

/**
 * What GigaAM v4 needs to turn token ids into text: the word pieces of its tokenizer and
 * the order of its heads.
 *
 * The tokenizer file is a protobuf, but one field of it is enough, so it is parsed by hand:
 *   ModelProto    { repeated SentencePiece pieces = 1 }
 *   SentencePiece { optional string piece = 1 }
 */
object SentencePieces {
    fun read(file: File): List<String> = parse(file.readBytes())

    fun parse(data: ByteArray): List<String> {
        val pieces = ArrayList<String>(1100)
        val at = intArrayOf(0)
        while (at[0] < data.size) {
            val tag = varint(data, at, data.size) ?: break
            val wire = (tag and 7).toInt()
            if (tag shr 3 == 1L && wire == 2) {
                val length = varint(data, at, data.size) ?: break
                if (length < 0 || length > data.size - at[0]) break
                val end = at[0] + length.toInt()
                pieces.add(piece(data, at[0], end))
                at[0] = end
            } else if (!skip(data, at, data.size, wire)) {
                break
            }
        }
        require(pieces.isNotEmpty()) { "Could not parse the tokenizer" }
        return pieces
    }

    private fun piece(
        data: ByteArray,
        from: Int,
        to: Int,
    ): String {
        val at = intArrayOf(from)
        while (at[0] < to) {
            val tag = varint(data, at, to) ?: break
            val wire = (tag and 7).toInt()
            if (tag shr 3 == 1L && wire == 2) {
                val length = varint(data, at, to) ?: break
                if (length < 0 || length > to - at[0]) break
                return String(data, at[0], length.toInt(), Charsets.UTF_8)
            }
            if (!skip(data, at, to, wire)) break
        }
        return ""
    }

    private fun varint(
        data: ByteArray,
        at: IntArray,
        end: Int,
    ): Long? {
        var value = 0L
        var shift = 0
        while (at[0] < end) {
            val byte = data[at[0]++].toInt()
            value = value or ((byte and 0x7F).toLong() shl shift)
            if (byte and 0x80 == 0) return value
            shift += 7
            if (shift > 63) return null
        }
        return null
    }

    private fun skip(
        data: ByteArray,
        at: IntArray,
        end: Int,
        wire: Int,
    ): Boolean =
        when (wire) {
            0 -> varint(data, at, end) != null
            1 -> {
                at[0] += 8
                at[0] <= end
            }
            2 -> {
                val length = varint(data, at, end)
                if (length == null || length < 0 || length > end - at[0]) {
                    false
                } else {
                    at[0] += length.toInt()
                    true
                }
            }
            5 -> {
                at[0] += 4
                at[0] <= end
            }
            else -> false
        }

    /** The order of the heads in the exported encoder: "onnx_fc" in the model's yaml, block or flow form. */
    fun heads(config: File): List<String> = heads(config.readLines(Charsets.UTF_8))

    fun heads(lines: List<String>): List<String> {
        val heads = ArrayList<String>()
        var inside = false
        for (raw in lines) {
            val line = raw.trim()
            if (inside) {
                if (line.startsWith("- ")) {
                    heads.add(line.substring(2).trim())
                    continue
                }
                inside = false
            }
            if (line.startsWith("onnx_fc:")) {
                val rest = line.removePrefix("onnx_fc:").trim()
                if (rest.isEmpty()) {
                    inside = true
                } else {
                    heads.addAll(rest.trim('[', ']').split(',').map { it.trim() }.filter { it.isNotEmpty() })
                }
            }
        }
        return heads
    }
}
