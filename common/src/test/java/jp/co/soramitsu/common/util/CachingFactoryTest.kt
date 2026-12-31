package jp.co.soramitsu.common.util

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CachingFactoryTest {
    private data class Key(val id: String = "config") : CachingFactory.Args()

    @Test
    fun `overlapping misses share a single load and a later request can recover`() = runTest {
        var calls = 0
        var available = false
        val recovered = Any()
        val cache = CachingFactory<Key, Any?> {
            calls++
            delay(25)
            if (available) recovered else null
        }
        val reads = List(64) { async { cache.nullableValue(Key()) } }
        reads.awaitAll().forEach { assertNull(it) }
        assertEquals(1, calls)
        assertEquals(25L, testScheduler.currentTime)

        available = true
        val retry = List(8) { async { cache.value(Key()) } }
        retry.awaitAll().forEach { assertSame(recovered, it) }
        assertSame(recovered, cache.nullableValue(Key()))
        assertEquals(2, calls)
    }

    @Test
    fun `a required value still rejects a missing result without poisoning the cache`() = runTest {
        var calls = 0
        val cache = CachingFactory<Key, String?> { if (++calls == 1) null else "loaded" }
        assertTrue(runCatching { cache.value(Key()) }.exceptionOrNull() is IllegalStateException)
        assertEquals("loaded", cache.value(Key()))
    }

    @Test
    fun `concurrent callers see the same failure without retaining it`() = runTest {
        var calls = 0
        var offline = true
        val cache = CachingFactory<Key, String> {
            calls++
            delay(10)
            if (offline) throw IOException("unavailable")
            "ok"
        }
        val errors = List(8) { async { runCatching { cache.value(Key()) }.exceptionOrNull() } }
        errors.awaitAll().forEach { assertTrue(it is IOException) }
        assertEquals(1, calls)
        offline = false
        assertEquals("ok", cache.value(Key()))
        assertEquals(2, calls)
    }

    @Test
    fun `a timeout inside the factory does not start another timeout per waiter`() = runTest {
        var calls = 0
        var available = false
        val cache = CachingFactory<Key, String> {
            calls++
            if (!available) withTimeout(10) { awaitCancellation() }
            "recovered"
        }
        val errors = List(8) { async { runCatching { cache.value(Key()) }.exceptionOrNull() } }
        errors.awaitAll().forEach { assertTrue(it is TimeoutCancellationException) }
        assertEquals(1, calls)
        available = true
        assertEquals("recovered", cache.value(Key()))
        assertEquals(2, calls)
    }

    @Test
    fun `a suspended load does not block a different key`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val cache = CachingFactory<Key, String> {
            if (id == "slow") gate.await()
            id
        }
        val slow = async(start = CoroutineStart.UNDISPATCHED) { cache.value(Key("slow")) }
        val fast = async(start = CoroutineStart.UNDISPATCHED) { cache.value(Key("fast")) }
        try {
            assertTrue(fast.isCompleted)
            assertEquals("fast", fast.await())
        } finally {
            gate.complete(Unit)
        }
        assertEquals("slow", slow.await())
    }

    @Test
    fun `cancelling one waiter leaves the loader and remaining waiters alone`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val cache = CachingFactory<Key, String> {
            calls++
            gate.await()
            "ready"
        }
        val loader = async(start = CoroutineStart.UNDISPATCHED) { cache.value(Key()) }
        val leaving = launch(start = CoroutineStart.UNDISPATCHED) { cache.value(Key()) }
        val staying = async(start = CoroutineStart.UNDISPATCHED) { cache.value(Key()) }
        leaving.cancelAndJoin()
        gate.complete(Unit)
        assertEquals("ready", loader.await())
        assertEquals("ready", staying.await())
        assertEquals(1, calls)
    }

    @Test
    fun `active waiters elect one replacement for a cancelled loader`() = runTest {
        var calls = 0
        val cache = CachingFactory<Key, String> {
            if (++calls == 1) awaitCancellation()
            delay(10)
            "replacement"
        }
        val loader = launch(start = CoroutineStart.UNDISPATCHED) { cache.value(Key()) }
        val waiters = List(8) {
            async(start = CoroutineStart.UNDISPATCHED) { cache.value(Key()) }
        }
        loader.cancelAndJoin()
        waiters.awaitAll().forEach { assertEquals("replacement", it) }
        assertEquals(2, calls)
    }

    @Test
    fun `a factory returning after its caller is cancelled cannot publish a stale result`() = runTest {
        var calls = 0
        val cache = CachingFactory<Key, String> {
            if (++calls == 1) {
                currentCoroutineContext().cancel()
                "abandoned"
            } else "fresh"
        }
        val loader = launch { cache.value(Key()) }
        loader.join()
        assertTrue(loader.isCancelled)
        assertEquals("fresh", cache.value(Key()))
        assertEquals(2, calls)
    }
}
