package io.github.romanvrable.localskydive.diagnostics

/**
 * Reads what crashed out of an Android tombstone (debuggerd/proto/tombstone.proto): the signal,
 * the abort message and the crashing thread's stack.
 */
internal fun tombstoneSummary(bytes: ByteArray, maxFrames: Int = 32): String {
    var crashedThread = 0L
    var signal = ""
    var abort = ""
    val threads = mutableMapOf<Long, ByteArray>()
    ProtoFields(bytes).forEach { field, value ->
        when (field) {
            6 -> crashedThread = value.number
            10 -> {
                var name = ""
                var code = ""
                ProtoFields(value.bytes).forEach { inner, part ->
                    if (inner == 2) name = part.text
                    if (inner == 4) code = part.text
                }
                signal = "$name $code".trim()
            }
            14 -> abort = value.text
            16 -> {
                var key = 0L
                var thread = ByteArray(0)
                ProtoFields(value.bytes).forEach { inner, part ->
                    if (inner == 1) key = part.number
                    if (inner == 2) thread = part.bytes
                }
                threads[key] = thread
            }
        }
    }
    val frames = mutableListOf<String>()
    ProtoFields(threads[crashedThread] ?: ByteArray(0)).forEach { field, value ->
        if (field != 4 || frames.size >= maxFrames) return@forEach
        var address = 0L
        var function = ""
        var offset = 0L
        var file = ""
        ProtoFields(value.bytes).forEach { inner, part ->
            when (inner) {
                1 -> address = part.number
                4 -> function = part.text
                5 -> offset = part.number
                6 -> file = part.text.substringAfterLast('/')
            }
        }
        val where = if (function.isEmpty()) "pc 0x%x".format(address) else "$function+$offset"
        frames += "  #%02d %s %s".format(frames.size, file, where)
    }
    return buildList {
        if (signal.isNotEmpty()) add("signal: $signal")
        if (abort.isNotEmpty()) add("abort: ${abort.take(400)}")
        addAll(frames)
    }.joinToString("\n")
}

private class ProtoValue(val number: Long, val bytes: ByteArray) {
    val text get() = bytes.decodeToString()
}

/** The fields of one protocol buffer message; stops at the first malformed one. */
private class ProtoFields(private val data: ByteArray) {
    private var position = 0

    fun forEach(action: (field: Int, value: ProtoValue) -> Unit) {
        while (position < data.size) {
            val key = varint() ?: return
            val field = (key ushr 3).toInt()
            val value = when ((key and 7).toInt()) {
                0 -> ProtoValue(varint() ?: return, ByteArray(0))
                1 -> ProtoValue(0, take(8) ?: return)
                2 -> ProtoValue(0, take(varint()?.toInt() ?: return) ?: return)
                5 -> ProtoValue(0, take(4) ?: return)
                else -> return
            }
            action(field, value)
        }
    }

    private fun varint(): Long? {
        var result = 0L
        var shift = 0
        while (position < data.size && shift < 64) {
            val byte = data[position++].toInt()
            result = result or ((byte and 0x7f).toLong() shl shift)
            if (byte and 0x80 == 0) return result
            shift += 7
        }
        return null
    }

    private fun take(length: Int): ByteArray? {
        if (length < 0 || length > data.size - position) return null
        return data.copyOfRange(position, position + length).also { position += length }
    }
}
