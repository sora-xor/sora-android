package jp.co.soramitsu.common.util

import android.content.Context
import android.content.pm.ApplicationInfo
import android.system.ErrnoException
import android.system.Os
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.File
import java.security.KeyStoreException
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A wallet file that moves while the start-up inspection runs is never read as a new install,
 * which is the one state in which a new encryption key may be made.
 */
class KeyInspectionRaceTest {
    @get:Rule val folder = TemporaryFolder()

    private val context = mockk<Context>()
    private lateinit var inspection: EncryptionUtil

    /** What each look at a path finds, in order; the last answer repeats. Unlisted paths are absent. */
    private val looks = mutableMapOf<String, ArrayDeque<Boolean>>()

    @Before
    fun setUp() {
        val data = folder.newFolder("data")
        every { context.applicationInfo } returns ApplicationInfo().apply { dataDir = data.path }
        every { context.filesDir } returns File(data, "files")
        every { context.noBackupFilesDir } returns File(data, "no_backup").apply { mkdirs() }
        every { context.getDatabasePath(any()) } returns File(data, "databases/app.db")
        mockkStatic(Os::class)
        // With the stub library ENOENT is 0, the errno every stub exception carries.
        every { Os.lstat(any()) } answers {
            val answers = looks[File(firstArg<String>()).name]
            val present = if (answers == null) false else if (answers.size > 1) answers.removeFirst() else answers.first()
            if (present) mockk() else throw ErrnoException("lstat", 0)
        }
        every { Os.open(any(), any(), any()) } throws ErrnoException("open", 0)
        inspection = EncryptionUtil(
            context = context,
            keyStoreFactory = { throw KeyStoreException("not reached") },
            sleeper = {},
            readOnlyInspection = true,
        )
        looks.clear()
    }

    @After
    fun tearDown() = unmockkStatic(Os::class)

    private fun found(name: String, vararg present: Boolean) {
        looks[name] = ArrayDeque(present.toList())
    }

    @Test
    fun `a new install has nothing to inspect`() = inspection.requireKeyMaterialReadable()

    @Test
    fun `preferences that vanish between the look and the read are not an empty install`() {
        found("sora_prefs_datastore.preferences_pb", true, false)
        val error = assertThrows(KeyMaterialUnavailableException::class.java) { inspection.requireKeyMaterialReadable() }
        assertTrue(error.transient)
    }

    @Test
    fun `preferences that a migration publishes during the look are found`() {
        found("sora_prefs_datastore.preferences_pb", false, true)
        val error = assertThrows(KeyMaterialUnavailableException::class.java) { inspection.requireKeyMaterialReadable() }
        assertTrue(error.transient)
    }

    @Test
    fun `a wrapped key that is being rewritten during the look is found`() {
        found("key_alias.xml.bak", false, true)
        val error = assertThrows(KeyMaterialUnavailableException::class.java) { inspection.requireKeyMaterialReadable() }
        assertTrue(error.transient)
    }

    @Test
    fun `a wrapped key is found when one whole save runs between the looks`() {
        found("key_alias.xml.bak", false)
        found("key_alias.xml", false, true)
        val error = assertThrows(KeyMaterialUnavailableException::class.java) { inspection.requireKeyMaterialReadable() }
        assertTrue(error.transient)
    }
}
