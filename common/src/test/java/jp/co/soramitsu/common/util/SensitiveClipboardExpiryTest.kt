package jp.co.soramitsu.common.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.os.PersistableBundle
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.common.domain.AppStateProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/** The marker names the copy that was about to be made; the clip can still be the one before it. */
@OptIn(ExperimentalCoroutinesApi::class)
class SensitiveClipboardExpiryTest {
    private val clipboard = mockk<ClipboardManager>(relaxed = true)
    private val editor = mockk<SharedPreferences.Editor>(relaxed = true)
    private val empty = mockk<ClipData>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkStatic(ClipData::class)
        every { ClipData.newPlainText(any(), any()) } returns empty
        every { editor.clear() } returns editor
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkStatic(ClipData::class)
    }

    /** Starts a new process with an expired marker for the copy "second" and [owner] on the clip. */
    private fun startWith(owner: String?) {
        every { clipboard.primaryClipDescription } returns mockk {
            every { extras } returns owner?.let {
                mockk<PersistableBundle> { every { getString("sora.secret_copy_owner") } returns it }
            }
        }
        val pending = mockk<SharedPreferences> {
            every { contains("token") } returns true
            every { getString("token", null) } returns "second"
            every { getLong(any(), any()) } returns 0L
            every { edit() } returns editor
        }
        val context = mockk<Context> {
            every { getSharedPreferences(any(), any()) } returns pending
            every { getSystemService(ClipboardManager::class.java) } returns clipboard
        }
        val coroutines = mockk<CoroutineManager> {
            every { applicationScope } returns CoroutineScope(Job())
            every { main } returns Dispatchers.Main
        }
        val state = mockk<AppStateProvider> {
            every { isForeground } returns true
            every { observeState() } returns flowOf(AppStateProvider.AppEvent.ON_RESUME)
        }
        SensitiveClipboard(context, coroutines, state)
    }

    @Test
    fun `an earlier copy of ours is cleared too when the process ended before the new clip was set`() {
        startWith("first")
        verify(exactly = 1) { clipboard.setPrimaryClip(empty) }
        verify(exactly = 1) { editor.clear() }
    }

    @Test
    fun `the copy the marker names is cleared`() {
        startWith("second")
        verify(exactly = 1) { clipboard.setPrimaryClip(empty) }
    }

    @Test
    fun `a clip that is not ours is left alone`() {
        startWith(null)
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        verify(exactly = 1) { editor.clear() }
    }
}
