package jp.co.soramitsu.androidfoundation

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import jp.co.soramitsu.androidfoundation.coroutine.SuspendableProperty
import jp.co.soramitsu.androidfoundation.fragment.CustomViewModelFactory
import jp.co.soramitsu.androidfoundation.fragment.SingleLiveEvent
import jp.co.soramitsu.androidfoundation.testing.getOrAwaitValue
import jp.co.soramitsu.androidfoundation.testing.test
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WalletEventsTest {
    @get:Rule
    val instantExecutor = InstantTaskExecutorRule()

    private class Screen : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this)
    }

    private class ScreenModel : ViewModel()

    @Test
    fun viewModelFactoryUsesTheSuppliedFactory() {
        val model = ScreenModel()
        val factory = CustomViewModelFactory { model }
        assertSame(model, factory.create(ScreenModel::class.java))
    }

    @Test
    fun navigationEventsAreConsumedOnceAcrossScreenRecreation() {
        val event = SingleLiveEvent<String>()
        val received = mutableListOf<String>()
        val first = Screen()
        event.observe(first) { received.add(it) }
        event.value = "next"
        assertEquals(emptyList<String>(), received)
        first.lifecycle.currentState = Lifecycle.State.STARTED
        assertEquals(listOf("next"), received)
        first.lifecycle.currentState = Lifecycle.State.DESTROYED

        val second = Screen()
        second.lifecycle.currentState = Lifecycle.State.STARTED
        event.observe(second) { received.add(it) }
        assertEquals(listOf("next"), received)
        event.value = "back"
        assertEquals(listOf("next", "back"), received)
    }

    @Test
    fun nullEmissionDoesNotTimeOutOrLeaveAnObserver() {
        val value = MutableLiveData<String?>()
        assertNull(value.getOrAwaitValue { value.value = null })
        assertFalse(value.hasObservers())
    }

    @Test
    fun invalidationRequiresANewResultBeforeTheNextRead() = runTest {
        val result = SuspendableProperty<Int>(1)
        result.set(1)
        result.set(2)
        assertEquals(2, result.get())
        result.invalidate()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { result.get() }
        assertFalse(waiting.isCompleted)
        result.set(3)
        assertEquals(3, waiting.await())
    }

    @Test
    fun flowAssertionsCollectInOrderAndReleaseTheSubscription() = runTest {
        val events = MutableSharedFlow<Int>()
        events.test(this) {
            events.emit(1)
            events.emit(2)
            assertEquals(1, awaitValue(0))
            assertEquals(2, awaitValue(1))
            finishAssertion()
        }
        assertEquals(0, events.subscriptionCount.value)
    }
}
