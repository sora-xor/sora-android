package jp.co.soramitsu.common.nexus

import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Runs a blocking [exchange] on a network thread for a caller that may lose interest in it: one
 * that is cancelled goes on at once, and the connection the exchange has opened is closed under it.
 * Never for a request whose answer must be waited for whatever happens.
 */
internal suspend fun <T> abandonableRequest(exchange: (opened: (HttpURLConnection) -> Unit) -> T): T =
    suspendCancellableCoroutine { continuation ->
        val connection = AtomicReference<HttpURLConnection?>()
        fun onNetworkThread(block: () -> Unit) = Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable { block() })
        continuation.invokeOnCancellation {
            connection.get()?.let { abandoned -> onNetworkThread { abandoned.disconnect() } }
        }
        onNetworkThread {
            val answer = runCatching {
                exchange { opened ->
                    connection.set(opened)
                    // Cancelled before there was anything to close.
                    check(continuation.isActive) { "NEXUS_REQUEST_ABANDONED" }
                }
            }
            continuation.resumeWith(answer)
        }
    }
