package jp.co.soramitsu.ui_core.lit

import androidx.compose.ui.graphics.Color
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class TextureRequestTest {
    @Test
    fun checkingColdButtonTexturesDoesNotCreateAndroidBitmaps() {
        val textures = listOf(
            LitBake.padShadow(18f, 9f, 2f, false),
            LitBake.padEdge(18f, 2f, false),
            LitBake.glassShadow(18f, 16f, 2f, true),
            LitBake.glassEdge(18f, 2f, true),
            LitBake.cutGlassBar(48f, 18f, Color.Red, Color.White, false, 2f, false),
        )
        textures.forEach { assertNull(it.peek()) }
    }

    @Test
    fun coldRenderRunsOffTheDrawingThreadAndReturnsToIt() = runBlocking {
        val drawingThread = Thread.currentThread()
        val result = CompletableDeferred<Thread>()
        TextureRequest<Thread>().load(this, null, { Thread.currentThread() }) { worker ->
            assertSame(drawingThread, Thread.currentThread())
            result.complete(worker)
        }
        assertNotSame(drawingThread, withTimeout(30_000) { result.await() })
    }

    @Test
    fun warmPaletteReplacesAnInFlightRenderImmediately() {
        val frames = mutableListOf<String>()
        runBlocking {
            val request = TextureRequest<String>()
            val started = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            try {
                request.load(this, null, {
                    started.complete(Unit)
                    check(release.await(30, TimeUnit.SECONDS))
                    "old"
                }) { frames.add(it) }
                withTimeout(30_000) { started.await() }
                request.load(this, "new", { error("cached page was rendered twice") }) { frames.add(it) }
                assertEquals(listOf("new"), frames)
            } finally {
                release.countDown()
            }
        }
        assertEquals(listOf("new"), frames)
    }

    @Test
    fun detachedNodeDiscardsTheQueuedFrame() = runBlocking {
        val request = TextureRequest<String>()
        request.load(this, null, { "paper" }) { error("delivered to detached node") }
        request.cancel()
    }
}
