package jp.co.soramitsu.common.io

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.File
import java.io.IOException
import java.io.OutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileManagerBitmapShareTest {
    @get:Rule val cache = TemporaryFolder()
    private val context = mockk<Context>()
    private val manager = FileManagerImpl(context)
    private val published = mutableListOf<File>()

    @Before fun setUp() {
        every { context.externalCacheDir } returns cache.root
        every { context.cacheDir } returns cache.root
        mockkStatic(FileProvider::class)
        every { FileProvider.getUriForFile(context, any(), capture(published)) } answers { mockk<Uri>() }
    }

    @After fun tearDown() = unmockkStatic(FileProvider::class)

    private fun share(payload: String, success: Boolean = true) {
        val bitmap = mockk<Bitmap>()
        every { bitmap.compress(any(), any(), any()) } answers {
            thirdArg<OutputStream>().write(payload.toByteArray())
            success
        }
        manager.writeExternalCacheBitmap(bitmap, "qrcodefile.png", Bitmap.CompressFormat.PNG, 100)
    }

    @Test fun `a later share cannot replace the QR behind an earlier wallet's URI`() {
        share("wallet one")
        share("wallet two")
        assertEquals(2, published.size)
        assertEquals("wallet one", published.first().readText())
        assertEquals("wallet two", published.last().readText())
        assertNotEquals(published.first(), published.last())
        assertTrue(published.all { it.extension == "png" })
    }

    @Test fun `a failed encoding publishes nothing and removes the partial file`() {
        every { context.externalCacheDir } returns null
        assertThrows(IOException::class.java) { share("partial", success = false) }
        assertTrue(published.isEmpty())
        assertTrue(cache.root.walk().none { it.isFile })
    }
}
