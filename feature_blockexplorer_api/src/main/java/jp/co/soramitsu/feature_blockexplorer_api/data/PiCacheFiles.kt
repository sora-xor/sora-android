package jp.co.soramitsu.feature_blockexplorer_api.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes

/** The response and validated-history directories each have their own copy of these limits. */
internal object PiCacheFiles {
    const val MAXIMUM_FILE_BYTES = 8L * 1_024 * 1_024
    private const val MAXIMUM_TOTAL_BYTES = 32L * 1_024 * 1_024
    private const val MAXIMUM_ENTRY_COUNT = 64
    private const val KEY_LENGTH = 64

    fun validKey(key: String): Boolean =
        key.length == KEY_LENGTH && key.all { it in '0'..'9' || it in 'a'..'f' }

    private class Candidate(val file: File, val bytes: Long, val modified: Long)

    /** Called under the cache mutex. Only retained regular files may be read for account cleanup. */
    fun prune(directory: File, onRetained: ((File) -> Unit)? = null) {
        val files = directory.listFiles() ?: return
        val candidates = ArrayList<Candidate>(files.size)
        var totalBytes = 0L
        for (file in files) {
            val attributes = try {
                Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (_: IOException) {
                continue
            } catch (_: SecurityException) {
                continue
            }
            if (!attributes.isRegularFile) continue
            val bytes = attributes.size()
            if (bytes !in 1L..MAXIMUM_FILE_BYTES ||
                !file.name.endsWith(".json") || !validKey(file.name.removeSuffix(".json"))
            ) {
                deleteRegularFile(file)
                continue
            }
            candidates += Candidate(file, bytes, attributes.lastModifiedTime().toMillis())
            totalBytes += bytes
        }

        // Most reads are within budget. When eviction is needed, compare only the captured times.
        if (candidates.size > MAXIMUM_ENTRY_COUNT || totalBytes > MAXIMUM_TOTAL_BYTES) {
            candidates.sortByDescending { it.modified }
        }
        var retained = 0
        var remainingBytes = MAXIMUM_TOTAL_BYTES
        for (candidate in candidates) {
            if (retained < MAXIMUM_ENTRY_COUNT && candidate.bytes <= remainingBytes) {
                retained++
                remainingBytes -= candidate.bytes
                onRetained?.invoke(candidate.file)
            } else {
                deleteRegularFile(candidate.file)
            }
        }
    }

    fun deleteRegularFile(file: File) {
        val parent = file.parentFile ?: return
        if (Files.isDirectory(parent.toPath(), NOFOLLOW_LINKS) && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) {
            runCatching { file.delete() }
        }
    }
}
