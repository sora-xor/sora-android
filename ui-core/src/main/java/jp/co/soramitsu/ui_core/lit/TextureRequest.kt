package jp.co.soramitsu.ui_core.lit

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A draw node may reuse a ready texture immediately, but must never wait on the preloader's lock. */
internal class TextureRequest<T : Any> {
    private var pending: Job? = null

    fun load(scope: CoroutineScope, cached: T?, render: () -> T, ready: (T) -> Unit) {
        cancel()
        if (cached != null) {
            ready(cached)
            return
        }
        pending = scope.launch {
            // Returning to the node's dispatcher also discards results after cancellation.
            ready(withContext(Dispatchers.Default) { render() })
        }
    }

    fun cancel() {
        pending?.cancel()
        pending = null
    }
}
