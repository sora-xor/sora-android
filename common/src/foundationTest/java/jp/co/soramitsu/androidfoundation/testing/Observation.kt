package jp.co.soramitsu.androidfoundation.testing

import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeoutOrNull

private class Emission<T>(val value: T)

fun <T> LiveData<T>.getOrAwaitValue(
    time: Long = 2,
    timeUnit: TimeUnit = TimeUnit.SECONDS,
    afterObserve: () -> Unit = {},
): T {
    val ready = CountDownLatch(1)
    // A null value is a valid emission, distinct from never receiving a value.
    val first = AtomicReference<Emission<T>?>(null)
    val observer = Observer<T> { value ->
        if (first.compareAndSet(null, Emission(value))) ready.countDown()
    }
    observeForever(observer)
    try {
        afterObserve()
        if (!ready.await(time, timeUnit)) throw TimeoutException("LiveData emitted no value")
        return checkNotNull(first.get()).value
    } finally {
        removeObserver(observer)
    }
}

class TestFlowCollector<T> internal constructor(flow: Flow<T>, scope: TestScope) {
    private val history = MutableStateFlow<List<T>>(emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    private val subscription = scope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
        flow.collect { value -> history.update { it + value } }
    }

    suspend fun finishAssertion() = subscription.cancelAndJoin()

    suspend fun awaitValue(at: Int): T {
        require(at >= 0)
        val values = withTimeoutOrNull(1_000) { history.first { it.size > at } }
            ?: throw AssertionError("Timed out waiting for emission at index $at")
        return values[at]
    }
}

suspend fun <T> Flow<T>.test(scope: TestScope, assertionBlock: suspend TestFlowCollector<T>.() -> Unit) {
    val probe = TestFlowCollector(this, scope)
    try {
        probe.assertionBlock()
    } finally {
        probe.finishAssertion()
    }
}
