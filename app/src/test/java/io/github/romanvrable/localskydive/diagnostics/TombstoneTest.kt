package io.github.romanvrable.localskydive.diagnostics

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test

class TombstoneTest {
    private fun message(build: ByteArrayOutputStream.() -> Unit) = ByteArrayOutputStream().apply(build).toByteArray()

    private fun ByteArrayOutputStream.varint(value: Long) {
        var rest = value
        while (rest and 0x7f.toLong().inv() != 0L) {
            write(((rest and 0x7f) or 0x80).toInt())
            rest = rest ushr 7
        }
        write(rest.toInt())
    }

    private fun ByteArrayOutputStream.number(field: Int, value: Long) {
        varint((field shl 3).toLong())
        varint(value)
    }

    private fun ByteArrayOutputStream.bytes(field: Int, value: ByteArray) {
        varint((field shl 3 or 2).toLong())
        varint(value.size.toLong())
        write(value)
    }

    private fun ByteArrayOutputStream.text(field: Int, value: String) = bytes(field, value.encodeToByteArray())

    private fun thread(vararg frames: ByteArray) = message { frames.forEach { bytes(4, it) } }

    @Test
    fun readsTheSignalAbortAndCrashingStack() {
        val crashed = thread(
            message {
                text(6, "/data/app/x/lib/arm64/libggml-cpu.so")
                text(4, "ggml_compute_forward")
                number(5, 124)
            },
            message {
                number(1, 0x1f00)
                text(6, "/apex/libc.so")
            },
        )
        val other = thread(message { text(4, "idle"); text(6, "libidle.so") })
        val tombstone = message {
            number(6, 4321)
            bytes(10, message { number(1, 6); text(2, "SIGABRT"); text(4, "SI_TKILL") })
            text(14, "GGML_ASSERT(n_tokens <= n_batch) failed")
            bytes(16, message { number(1, 17); bytes(2, other) })
            bytes(16, message { number(1, 4321); bytes(2, crashed) })
        }

        assertEquals(
            """
            signal: SIGABRT SI_TKILL
            abort: GGML_ASSERT(n_tokens <= n_batch) failed
              #00 libggml-cpu.so ggml_compute_forward+124
              #01 libc.so pc 0x1f00
            """.trimIndent(),
            tombstoneSummary(tombstone),
        )
        // A truncated file yields what could be read, not a crash of its own.
        assertEquals("", tombstoneSummary(tombstone.copyOf(3)))
    }
}
