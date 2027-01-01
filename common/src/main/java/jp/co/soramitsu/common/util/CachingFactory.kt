/*
This file is part of the SORA network and Polkaswap app.

Copyright (c) 2020, 2021, Polka Biome Ltd. All rights reserved.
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

package jp.co.soramitsu.common.util

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

class CachingFactory<Args : CachingFactory.Args, Value>(
    private val factory: suspend Args.() -> Value
) {

    abstract class Args

    private class LoaderCancelled : CancellationException()

    // Cache hits (notably the display currency on each token row) bypass coroutine coordination.
    private val cached = ConcurrentHashMap<Args, Value>()
    private val loading = ConcurrentHashMap<Args, CompletableDeferred<Value>>()

    suspend fun nullableValue(args: Args): Value? = cached[args] ?: loadOrAwait(args)

    suspend fun value(args: Args): Value = checkNotNull(nullableValue(args))

    private suspend fun loadOrAwait(args: Args): Value {
        currentCoroutineContext().ensureActive()
        while (true) {
            val entry = loading[args] ?: run {
                val pending = CompletableDeferred<Value>()
                loading.putIfAbsent(args, pending) ?: return load(args, pending)
            }
            try {
                return entry.await()
            } catch (_: LoaderCancelled) {
                // A cancelled loader releases the key. Only a still-active waiter may retry.
                currentCoroutineContext().ensureActive()
            }
        }
    }

    private suspend fun load(args: Args, entry: CompletableDeferred<Value>): Value {
        val result = try {
            // A previous loader might have finished between the first lookup and our insertion.
            val value = cached[args] ?: factory(args)
            currentCoroutineContext().ensureActive()
            if (value != null) cached[args] = value
            value
        } catch (failure: Throwable) {
            loading.remove(args, entry)
            // A timeout inside the factory belongs to the whole request. Only the departure
            // of the caller running it should hand the work to another waiting caller.
            if (failure is CancellationException && !currentCoroutineContext().isActive) {
                entry.cancel(LoaderCancelled())
            } else {
                entry.completeExceptionally(failure)
            }
            throw failure
        }
        // Share misses with current waiters, but allow the next request to try again.
        loading.remove(args, entry)
        entry.complete(result)
        return result
    }
}
