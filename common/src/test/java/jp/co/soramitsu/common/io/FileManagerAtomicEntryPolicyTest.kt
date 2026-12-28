package jp.co.soramitsu.common.io

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileManagerAtomicEntryPolicyTest {

    @Test
    fun `shared export cleanup rechecks external storage after using the internal fallback`() {
        val root = Files.createTempDirectory("shared-json").toFile()
        try {
            val internal = root.resolve("internal").apply { mkdir() }
            val external = root.resolve("external").apply { mkdir() }
            val context = mockk<Context>()
            every { context.cacheDir } returns internal
            every { context.externalCacheDir } returns null
            val manager = FileManagerImpl(context)
            val older = writeSharedText(external, "wallet.json", "older")
            assertFalse(manager.deleteExternalCacheFile("different.json"))
            val fallback = writeSharedText(internal, "wallet.json", "fallback")
            every { context.externalCacheDir } returns external
            assertTrue(manager.deleteExternalCacheFile("wallet.json"))
            assertFalse(fallback.exists())
            assertFalse(older.exists())
            assertFalse(manager.deleteExternalCacheFile("wallet.json"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `shared export cleanup tries both directories after a failed fallback delete`() {
        val attempts = mutableListOf<String>()
        val failure = IOException("unavailable")
        val result = runCatching {
            deleteSharedCopies("internal", { "external" }) { directory ->
                attempts += directory
                if (directory == "internal") throw failure
                true
            }
        }
        assertEquals(failure, result.exceptionOrNull())
        assertEquals(listOf("internal", "external"), attempts)
    }

    @Test
    fun `shared export cleanup visits each distinct directory even after success`() {
        for (current in listOf("internal", "external")) {
            for (found in listOf("internal", "external", "neither")) {
                val attempts = mutableListOf<String>()
                val deleted = deleteSharedCopies("internal", { current }) { directory ->
                    attempts += directory
                    directory == found
                }
                val expected = listOf("internal", current).distinct()
                assertEquals(expected, attempts)
                assertEquals(found in expected, deleted)
            }
        }
    }

    @Test
    fun `shared exports replace the whole file and repeated cleanup is harmless`() {
        val dir = Files.createTempDirectory("shared-json").toFile()
        try {
            writeSharedText(dir, "wallet.json", "first backup")
            val file = writeSharedText(dir, "wallet.json", "new")
            assertEquals("new", file.readText())
            assertTrue(deleteSharedText(dir, "wallet.json"))
            assertFalse(deleteSharedText(dir, "wallet.json"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `shared export writing and cleanup refuse a non-file or an indirect name`() {
        val dir = Files.createTempDirectory("shared-json").toFile()
        try {
            val kept = writeSharedText(dir, "kept.json", "keep")
            Files.createSymbolicLink(dir.resolve("other.json").toPath(), kept.toPath())
            assertTrue(dir.resolve("folder.json").mkdir())
            for (name in listOf("other.json", "folder.json")) {
                assertTrue(runCatching { writeSharedText(dir, name, "new") }.isFailure)
                assertFalse(deleteSharedText(dir, name))
            }
            assertTrue(runCatching { writeSharedText(dir, "./kept.json", "new") }.isFailure)
            assertTrue(runCatching { deleteSharedText(dir, "./kept.json") }.isFailure)
            assertEquals("keep", kept.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `atomic cache write accepts only absent or regular non symlink entries`() {
        assertTrue(
            isSafeAtomicCacheEntryForWrite(
                existsNoFollow = false,
                isRegularFileNoFollow = false,
                isSymbolicLinkNoFollow = false,
            )
        )
        assertTrue(
            isSafeAtomicCacheEntryForWrite(
                existsNoFollow = true,
                isRegularFileNoFollow = true,
                isSymbolicLinkNoFollow = false,
            )
        )
        assertFalse(
            isSafeAtomicCacheEntryForWrite(
                existsNoFollow = true,
                isRegularFileNoFollow = true,
                isSymbolicLinkNoFollow = true,
            )
        )
        assertFalse(
            isSafeAtomicCacheEntryForWrite(
                existsNoFollow = true,
                isRegularFileNoFollow = false,
                isSymbolicLinkNoFollow = false,
            )
        )
    }
}
