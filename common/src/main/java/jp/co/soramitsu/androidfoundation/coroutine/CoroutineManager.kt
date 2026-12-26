package jp.co.soramitsu.androidfoundation.coroutine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first

class CoroutineManager {
    val io = Dispatchers.IO
    val main = Dispatchers.Main
    val default = Dispatchers.Default
    val unconfined = Dispatchers.Unconfined
    val applicationScope = CoroutineScope(SupervisorJob() + default)

    fun createSupervisorScope() = CoroutineScope(SupervisorJob() + io)
}

/** A result that can be awaited before it is set and explicitly invalidated between operations. */
class SuspendableProperty<T>(r: Int) {
    private val updates = MutableSharedFlow<T>(
        replay = r,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val stream = updates.asSharedFlow()

    fun observe(): Flow<T> = stream

    suspend fun get(): T = stream.first()

    fun set(new: T) {
        check(updates.tryEmit(new))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun invalidate() = updates.resetReplayCache()
}
