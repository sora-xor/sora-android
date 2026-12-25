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

package jp.co.soramitsu.feature_blockexplorer_api.domain

import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.EventUiModel
import jp.co.soramitsu.feature_blockexplorer_api.stats.ActivityStats

sealed interface HistoryState {
    object Loading : HistoryState
    object Error : HistoryState
    object NoData : HistoryState
    data class History(
        val endReached: Boolean,
        val events: List<EventUiModel>,
        val hasErrorLoadingNew: Boolean = false,
        val pullToRefresh: Boolean = false,
        /** Counted from the rows loaded so far; null for one token's rows and when 30 days are empty. */
        val lastDays: ActivityStats? = null,
    ) : HistoryState
}
