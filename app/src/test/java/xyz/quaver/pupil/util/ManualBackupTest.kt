package xyz.quaver.pupil.util

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualBackupTest {
    private val data = ByteArray(2 * DEFAULT_BUFFER_SIZE + 7) { it.toByte() }

    @Test fun verifiesTheCommittedFileAfterClosingTheOutput() {
        var closed = false
        val output = object : ByteArrayOutputStream() {
            override fun close() { closed = true }
        }
        val result = writeManualBackup(data, output) {
            assertTrue(closed)
            output.toByteArray().inputStream()
        }
        assertEquals(BackupVerification.VERIFIED, result)
        assertArrayEquals(data, output.toByteArray())
    }

    @Test fun detectsShortLongAndSameSizeCorruptCopies() {
        for (saved in listOf(
            data.copyOf(data.size - 1),
            data + 1.toByte(),
            data.clone().apply { this[lastIndex] = 42 },
        )) {
            assertEquals(BackupVerification.MISMATCH, writeManualBackup(data, ByteArrayOutputStream()) {
                saved.inputStream()
            })
        }
    }

    @Test fun reportsWriteOnlyDocumentsSeparately() {
        val output = ByteArrayOutputStream()
        assertEquals(BackupVerification.UNVERIFIED, writeManualBackup(data, output) {
            throw SecurityException("write only")
        })
        assertArrayEquals(data, output.toByteArray())
        assertEquals(BackupVerification.UNVERIFIED, writeManualBackup(data, ByteArrayOutputStream()) {
            throw UnsupportedOperationException("cannot reopen")
        })
    }

    @Test fun failuresDuringWriteOrCloseDoNotStartVerification() {
        val denied = object : OutputStream() {
            override fun write(b: Int) = throw SecurityException("write denied")
        }
        val full = object : ByteArrayOutputStream() {
            override fun close() = throw IOException("full")
        }
        assertThrows(SecurityException::class.java) {
            writeManualBackup(data, denied) { error("unexpected read") }
        }
        assertThrows(IOException::class.java) {
            writeManualBackup(data, full) { error("unexpected read") }
        }
        assertThrows(IllegalStateException::class.java) {
            writeManualBackup(data, null) { error("unexpected read") }
        }
    }

    @Test fun unavailableFileAndReadFailureCannotReportSuccess() {
        assertThrows(IllegalStateException::class.java) {
            writeManualBackup(data, ByteArrayOutputStream()) { null }
        }
        assertThrows(IOException::class.java) {
            writeManualBackup(data, ByteArrayOutputStream()) {
                object : InputStream() {
                    override fun read(): Int = throw IOException("disconnected")
                }
            }
        }
    }
}
