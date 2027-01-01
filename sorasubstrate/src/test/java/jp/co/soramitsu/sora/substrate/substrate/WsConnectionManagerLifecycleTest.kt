/*
This file is part of the SORA network and Polkaswap app.

Copyright (c) 2026 Polka Biome Ltd.
SPDX-License-Identifier: Apache-2.0

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

package jp.co.soramitsu.sora.substrate.substrate

import com.google.gson.Gson
import com.neovisionaries.ws.client.WebSocket
import com.neovisionaries.ws.client.WebSocketFactory
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.common.data.network.connection.NetworkStateListener
import jp.co.soramitsu.common.domain.AppStateProvider
import jp.co.soramitsu.xsubstrate.wsrpc.SocketService
import jp.co.soramitsu.xsubstrate.wsrpc.recovery.Reconnector
import jp.co.soramitsu.xsubstrate.wsrpc.request.RequestExecutor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test

class WsConnectionManagerLifecycleTest {

    @Test
    fun `resume starts a socket when manager missed process create`() {
        val socket = mockk<SocketService>()
        every { socket.started() } returns false
        every { socket.start(ADDRESS, false) } just Runs

        resumeOrStartSocket(socket, ADDRESS)

        verify(exactly = 1) { socket.start(ADDRESS, false) }
        verify(exactly = 0) { socket.resume() }
    }

    @Test
    fun `resume keeps existing socket instead of starting it twice`() {
        val socket = mockk<SocketService>()
        every { socket.started() } returns true
        every { socket.resume() } just Runs

        resumeOrStartSocket(socket, ADDRESS)

        verify(exactly = 1) { socket.resume() }
        verify(exactly = 0) { socket.start(any(), any()) }
    }

    @Test
    fun `resume does not start without an admitted address`() {
        val socket = mockk<SocketService>()
        every { socket.started() } returns false

        resumeOrStartSocket(socket, null)

        verify(exactly = 0) { socket.resume() }
        verify(exactly = 0) { socket.start(any(), any()) }
    }

    /**
     * A new install makes its database first, so the app is already in front when the node address
     * is known. The real socket has to connect then, without a trip to the background and back.
     */
    @Test
    fun `an app already in front connects as soon as it is observed`() {
        val events = MutableStateFlow(AppStateProvider.AppEvent.ON_RESUME)
        val transport = transport()

        observedManager(events, transport)

        verify(exactly = 1) { transport.connectAsynchronously() }
    }

    @Test
    fun `an app not in front yet waits and then connects once`() {
        val events = MutableStateFlow(AppStateProvider.AppEvent.ON_CREATE)
        val transport = transport()

        observedManager(events, transport)
        verify(exactly = 0) { transport.connectAsynchronously() }

        events.value = AppStateProvider.AppEvent.ON_RESUME
        verify(exactly = 1) { transport.connectAsynchronously() }
    }

    @Test
    fun `an app first observed in the background connects when it comes to the front`() {
        val events = MutableStateFlow(AppStateProvider.AppEvent.ON_PAUSE)
        val transport = transport()

        observedManager(events, transport)
        verify(exactly = 0) { transport.connectAsynchronously() }

        events.value = AppStateProvider.AppEvent.ON_RESUME
        verify(exactly = 1) { transport.connectAsynchronously() }
    }

    private fun transport(): WebSocket = mockk(relaxed = true)

    /** The manager over the real [SocketService]; only the web socket itself is a stand-in. */
    private fun observedManager(
        events: MutableStateFlow<AppStateProvider.AppEvent>,
        transport: WebSocket,
    ) {
        val factory = mockk<WebSocketFactory> {
            every { createSocket(any<String>()) } returns transport
        }
        val appState = mockk<AppStateProvider> { every { observeState() } returns events }
        val network = mockk<NetworkStateListener> {
            every { subscribe(any()) } returns
                MutableStateFlow(NetworkStateListener.State.CONNECTED)
        }
        val coroutines = mockk<CoroutineManager> {
            every { applicationScope } returns CoroutineScope(Dispatchers.Unconfined)
        }
        val socket = SocketService(
            Gson(),
            mockk(relaxed = true),
            factory,
            Reconnector(),
            RequestExecutor(),
        )
        WsConnectionManager(socket, appState, coroutines, network, mockk()).apply {
            setAddress(ADDRESS)
            observeAppState()
        }
    }

    private companion object {
        const val ADDRESS = "wss://example.invalid"
    }
}
