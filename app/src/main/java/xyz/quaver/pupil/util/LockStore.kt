package xyz.quaver.pupil.util

import java.io.File
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import xyz.quaver.pupil.util.downloader.publishTo

internal class LockStore(private val directory: File) {
    private val primary = File(directory, "lock.json")
    private val backup = File(directory, "lock.json.backup")
    private val temporary = File(directory, "lock.json.tmp")

    // Only a confirmed first run or an explicitly saved empty list means no lock.
    fun load(): List<Lock>? = synchronized(guard) {
        runCatching {
            val current = runCatching { readPrimary() }.getOrNull()
            if (current != null) {
                if (current.isNotEmpty() && !backup.exists()) runCatching { write(backup, current) }
                current
            } else {
                val recovered = backup.readLocks()
                require(recovered.isNotEmpty())
                runCatching { write(primary, recovered) }
                recovered
            }
        }.getOrNull()
    }

    private fun readPrimary(): List<Lock> {
        if (!primary.exists() && !backup.exists()) {
            check(directory.list()?.none { it == primary.name || it == backup.name } == true)
            return emptyList()
        }
        return primary.readLocks()
    }

    private fun File.readLocks(): List<Lock> {
        require(isFile && length() in 2..65_536L)
        val locks = Json.decodeFromString<List<Lock>>(readText())
        require(locks.distinctBy { it.type }.size == locks.size)
        require(locks.all { it.salt.isNotEmpty() && it.hash.matches(hashFormat) })
        return locks
    }

    fun save(expected: List<Lock>, replacement: List<Lock>): Boolean = synchronized(guard) {
        runCatching {
            check(readPrimary() == expected)
            write(primary, replacement, retireBackup = true)
            if (replacement.isNotEmpty()) runCatching { write(backup, replacement) }
        }.isSuccess
    }

    private fun write(file: File, locks: List<Lock>, retireBackup: Boolean = false) {
        try {
            temporary.outputStream().use {
                it.write(Json.encodeToString(locks).encodeToByteArray())
                it.fd.sync()
            }
            check(temporary.readLocks() == locks)
            // A retired PIN must never return through recovery. Drop the older copy
            // only once the replacement is complete and the primary is still intact.
            if (retireBackup && backup.exists()) check(backup.delete())
            temporary.publishTo(file)
        } finally {
            if (temporary.isFile) temporary.delete()
        }
    }

    private companion object {
        val guard = Any()
        val hashFormat = Regex("[a-f0-9]{64}")
    }
}
