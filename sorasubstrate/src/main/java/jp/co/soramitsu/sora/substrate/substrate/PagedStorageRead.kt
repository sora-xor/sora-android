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

package jp.co.soramitsu.sora.substrate.substrate

import jp.co.soramitsu.sora.substrate.request.StateQueryStorageAt
import jp.co.soramitsu.sora.substrate.response.StateQueryResponse
import jp.co.soramitsu.xsubstrate.wsrpc.SocketService
import jp.co.soramitsu.xsubstrate.wsrpc.executeAsyncMapped
import jp.co.soramitsu.xsubstrate.wsrpc.mappers.nonNull
import jp.co.soramitsu.xsubstrate.wsrpc.mappers.pojoList
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val MAX_PAGES_IN_FLIGHT = 4

internal data class PagedStorageRead(val block: String, val values: List<String?>)

/** Read a nonempty set of keys at one block, restoring input order and repetitions. */
internal suspend fun SocketService.readStoragePages(
    keys: List<String>,
    atBlock: String? = null,
): PagedStorageRead {
    require(keys.isNotEmpty())
    val unique = keys.distinct()
    val pages = unique.chunked(SubstrateCalls.DEFAULT_ASSETS_PAGE_SIZE)
    val values = ArrayList<String?>(unique.size)

    suspend fun query(page: List<String>, block: String?): StateQueryResponse {
        currentCoroutineContext().ensureActive()
        return executeAsyncMapped(
            request = StateQueryStorageAt(listOfNotNull(page, block)),
            mapper = pojoList<StateQueryResponse>().nonNull(),
        ).singleOrNull() ?: error(StateQueryResponse.STORAGE_ANSWER_INCOMPLETE)
    }

    // The first reply supplies the block for every subsequent page and dependent read.
    val block = atBlock ?: run {
        val first = pages.first()
        val reply = query(first, null)
        values.addAll(reply.valuesOf(first))
        reply.requireBlock()
    }
    val remaining = if (atBlock == null) pages.drop(1) else pages
    for (group in remaining.chunked(MAX_PAGES_IN_FLIGHT)) {
        if (group.size == 1) {
            val page = group.single()
            values.addAll(query(page, block).valuesOf(page, block))
        } else coroutineScope {
            group.map { page ->
                async { query(page, block).valuesOf(page, block) }
            }.awaitAll().forEach(values::addAll)
        }
    }

    if (unique.size == keys.size) return PagedStorageRead(block, values)
    val byKey = unique.zip(values).toMap()
    return PagedStorageRead(block, keys.map(byKey::getValue))
}
