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

package jp.co.soramitsu.feature_assets_impl.presentation.states

import jp.co.soramitsu.common.domain.AssetAmountInputState
import jp.co.soramitsu.common.domain.NetworkFeeUnavailable
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendButton
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendStatusModel
import jp.co.soramitsu.feature_assets_api.presentation.selectsearchtoken.SearchTokenFilter
import jp.co.soramitsu.feature_assets_api.presentation.selectsearchtoken.emptySearchTokenFilter

internal data class SendState(
    /** The recipient of this send; "" while nobody is chosen. */
    val address: String = "",
    val inProgress: Boolean = false,
    val reviewEnabled: Boolean = false,
    val status: SendStatusModel? = null,
    val input: AssetAmountInputState? = null,
    val fee: String = "",
    val feeFiat: String = "",
    val feeLoading: Boolean = true,
    /** Set when the fee preview failed; the screen shows why and offers Try again. */
    val feeUnavailable: NetworkFeeUnavailable? = null,
    val searchFilter: SearchTokenFilter = emptySearchTokenFilter,
    val shouldTransactionReminderInsufficientWarningBeShown: Boolean = false,
    /**
     * Set while part of the selected token's balance is locked on chain (XOR held by staking,
     * voting or vesting): says how much, so a balance smaller than the total is understood.
     */
    val lockedNote: String? = null,
    /** The balances have arrived: a token that is missing from them is missing, not late. */
    val loaded: Boolean = false,
    /** A terminated subscription can be retried. An empty snapshot remains live. */
    val balanceLoadFailed: Boolean = false,
    val feeBalanceKnown: Boolean = false,
    /** The symbol of the token there is too little of for what is entered, while that is so. */
    val shortOf: String? = null,
    /** The exact amount with its symbol, as the review says it and sends it. */
    val amountText: String = "",
    /** Amount and fee together, when the fee is paid in the token that is sent. */
    val total: String? = null,
) {
    /** What the form's one button says. */
    val button: SendButton
        get() = SendButton.of(
            checking = !loaded,
            hasRecipient = address.isNotEmpty(),
            // Without a balance there is no amount to enter: the button says that instead.
            hasAmount = input == null || (input.amount?.signum() ?: 0) > 0,
            shortOf = shortOf,
            balanceKnown = input != null && feeBalanceKnown,
            feeUnavailable = feeUnavailable != null,
            readingFee = feeLoading,
            ready = reviewEnabled,
        )
}
