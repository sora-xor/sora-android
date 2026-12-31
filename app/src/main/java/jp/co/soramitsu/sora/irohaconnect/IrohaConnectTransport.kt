package jp.co.soramitsu.sora.irohaconnect

import com.neovisionaries.ws.client.WebSocket
import com.neovisionaries.ws.client.WebSocketAdapter
import com.neovisionaries.ws.client.WebSocketException
import com.neovisionaries.ws.client.WebSocketFactory
import com.neovisionaries.ws.client.WebSocketFrame
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import jp.co.soramitsu.common.irohaconnect.IrohaConnectLaunch
import jp.co.soramitsu.common.irohaconnect.IrohaConnectWire
import jp.co.soramitsu.common.nexus.TairaTls
import kotlinx.coroutines.Job

interface IrohaConnectTransport : AutoCloseable {
    fun send(bytes: ByteArray)
}

interface IrohaConnectTransportListener {
    fun onConnected()
    /** The listener owns the buffer until the returned job completes. */
    fun onBinaryMessage(bytes: ByteArray): Job
    fun onClosed(reason: String)
    fun onFailure()
}

class IrohaConnectTransportFactory @Inject constructor() {
    fun connect(
        launch: IrohaConnectLaunch,
        listener: IrohaConnectTransportListener,
    ): IrohaConnectTransport = NvIrohaConnectTransport(launch, listener).also { it.connect() }
}

private class NvIrohaConnectTransport(
    private val launch: IrohaConnectLaunch,
    private val listener: IrohaConnectTransportListener,
) : IrohaConnectTransport {
    private val closed = AtomicBoolean(false)
    private val inboundWindow = Semaphore(INBOUND_WINDOW_UNITS)
    private val socket: WebSocket = WebSocketFactory()
        .setConnectionTimeout(CONNECTION_TIMEOUT_MILLIS)
        .apply { TairaTls.socketFactoryFor(launch.webSocketUri.host)?.let(::setSSLSocketFactory) }
        .createSocket(launch.webSocketUri)
        .addProtocol(launch.tokenProtocol)
        .setMaxPayloadSize(IrohaConnectWire.MAX_FRAME_BYTES)
        .setFrameQueueSize(MAX_OUTGOING_FRAMES)
        .setMissingCloseFrameAllowed(false)
        .addListener(object : WebSocketAdapter() {
            override fun onConnected(
                websocket: WebSocket,
                headers: Map<String, List<String>>,
            ) {
                if (closed.get()) return
                if (websocket.agreedProtocol != launch.tokenProtocol) {
                    fail(websocket)
                    return
                }
                listener.onConnected()
            }

            override fun onBinaryMessage(websocket: WebSocket, binary: ByteArray) {
                if (closed.get()) return
                if (binary.isEmpty() || binary.size > IrohaConnectWire.MAX_FRAME_BYTES) {
                    fail(websocket)
                    return
                }
                // Only the WebSocket reader waits. The UI can finish or cancel jobs and close the session.
                val units = 1 + (binary.size - 1) / INBOUND_UNIT_BYTES
                try {
                    inboundWindow.acquire(units)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    fail(websocket)
                    return
                }
                if (closed.get()) {
                    inboundWindow.release(units)
                    return
                }
                var owned: ByteArray? = null
                try {
                    owned = binary.copyOf()
                    listener.onBinaryMessage(owned).invokeOnCompletion { inboundWindow.release(units) }
                } catch (error: Throwable) {
                    owned?.fill(0)
                    inboundWindow.release(units)
                    fail(websocket)
                    if (error !is Exception) throw error
                }
            }

            override fun onTextMessage(websocket: WebSocket, text: String) {
                fail(websocket)
            }

            override fun onConnectError(websocket: WebSocket, exception: WebSocketException) {
                fail(websocket)
            }

            override fun onError(websocket: WebSocket, cause: WebSocketException) {
                fail(websocket)
            }

            override fun onMessageError(
                websocket: WebSocket,
                cause: WebSocketException,
                frames: List<WebSocketFrame>,
            ) {
                fail(websocket)
            }

            override fun onDisconnected(
                websocket: WebSocket,
                serverCloseFrame: WebSocketFrame?,
                clientCloseFrame: WebSocketFrame?,
                closedByServer: Boolean,
            ) {
                if (stopReceiving()) {
                    listener.onClosed(
                        serverCloseFrame?.closeReason
                            ?.take(MAX_CLOSE_REASON_CHARACTERS)
                            .orEmpty(),
                    )
                }
            }
        })

    fun connect() {
        try {
            socket.connectAsynchronously()
        } catch (_: Exception) {
            fail(socket)
        }
    }

    override fun send(bytes: ByteArray) {
        if (closed.get() || !socket.isOpen) {
            throw IllegalStateException("IrohaConnect transport is not connected")
        }
        require(bytes.isNotEmpty() && bytes.size <= IrohaConnectWire.MAX_FRAME_BYTES)
        socket.sendBinary(bytes.copyOf())
    }

    override fun close() {
        if (stopReceiving()) {
            runCatching { socket.sendClose(NORMAL_CLOSE_CODE, "Wallet closed the session") }
            runCatching { socket.disconnect(NORMAL_CLOSE_CODE, "Wallet closed the session") }
            socket.clearListeners()
        }
    }

    private fun fail(websocket: WebSocket) {
        if (stopReceiving()) {
            runCatching { websocket.disconnect(PROTOCOL_ERROR_CLOSE_CODE, "IrohaConnect protocol error") }
            websocket.clearListeners()
            listener.onFailure()
        }
    }

    private fun stopReceiving(): Boolean {
        if (!closed.compareAndSet(false, true)) return false
        inboundWindow.release(INBOUND_WINDOW_UNITS)
        return true
    }

    private companion object {
        // Charge by rounded-up size to bound both pending bytes (2 MiB) and pending jobs (32).
        const val INBOUND_UNIT_BYTES = 64 * 1024
        const val INBOUND_WINDOW_UNITS = 32
        const val CONNECTION_TIMEOUT_MILLIS = 15_000
        const val MAX_OUTGOING_FRAMES = 16
        const val MAX_CLOSE_REASON_CHARACTERS = 160
        const val NORMAL_CLOSE_CODE = 1000
        const val PROTOCOL_ERROR_CLOSE_CODE = 1002
    }
}
