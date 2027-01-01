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

package jp.co.soramitsu.feature_blockexplorer_impl.presentation.txdetails

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import java.math.BigDecimal
import java.util.Date
import jp.co.soramitsu.androidfoundation.fragment.trigger
import jp.co.soramitsu.androidfoundation.phone.BasicClipboardManager
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.date.DateTimeFormatter
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.domain.DEFAULT_ICON_URI
import jp.co.soramitsu.common.domain.TransactionChainFailure
import jp.co.soramitsu.common.domain.TransactionNodeRefusal
import jp.co.soramitsu.common.domain.iconUri
import jp.co.soramitsu.common.domain.printFiat
import jp.co.soramitsu.common.presentation.transaction.TransactionOutcomeTexts
import jp.co.soramitsu.common.presentation.viewmodel.BaseViewModel
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_blockexplorer_api.data.SoraConfigManager
import jp.co.soramitsu.feature_blockexplorer_api.domain.TransactionHistoryHandler
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txdetails.BasicTxDetailsItem
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txdetails.BasicTxDetailsState
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txdetails.TxDetailsScreenState
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txdetails.TxType
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txdetails.emptyTxDetailsState
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.DemeterType
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.Transaction
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionLiquidityType
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionStatus
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionStatusDetail
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionTransferType
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.genericTitle
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.WalletInteractor
import jp.co.soramitsu.ui_core.component.toolbar.BasicToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarType
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class TxDetailsViewModel @AssistedInject constructor(
    private val assetsInteractor: AssetsInteractor,
    private val walletInteractor: WalletInteractor,
    private val transactionHistoryHandler: TransactionHistoryHandler,
    private val clipboardManager: BasicClipboardManager,
    private val resourceManager: ResourceManager,
    private val dateTimeFormatter: DateTimeFormatter,
    private val numbersFormatter: NumbersFormatter,
    private val soraConfigManager: SoraConfigManager,
    @Assisted private val txHash: String,
) : BaseViewModel() {

    @AssistedFactory
    interface TxDetailsViewModelFactory {
        fun create(txHash: String): TxDetailsViewModel
    }

    private val _txDetailsScreenState = MutableStateFlow(emptyTxDetailsState.copy(loading = true))
    val txDetailsScreenState = _txDetailsScreenState.asStateFlow()

    private var receiptRead: Job? = null
    private var receiptWalletId: String? = null
    private var waitingStatusJob: Job? = null

    /** The page shows a transaction of this device that has no final status yet. */
    private var showsWaitingTransaction = false

    /** The page was left (Home, another screen, the PIN lock) and is redrawn on return. */
    private var refreshOnReturn = false

    init {
        _toolbarState.value = SoramitsuToolbarState(
            type = SoramitsuToolbarType.Small(),
            basic = BasicToolbarState(
                title = "",
                visibility = false,
                navIcon = null,
            ),
        )
        refreshReceipt()
        assetsInteractor.flowCurSoraAccount()
            .distinctUntilChangedBy { it.substrateAddress }
            .catch { onError(it) }
            .onEach { account ->
                if (receiptWalletId != null && account.substrateAddress != receiptWalletId) {
                    clearReceipt(loading = true)
                    refreshReceipt()
                }
            }
            .launchIn(viewModelScope)
        // Every tick redraws the page. The first one must not be skipped: after a restart
        // nothing is replayed, so the first tick is the journal write that makes a waiting
        // transaction final, and skipping it left the page on "Pending".
        transactionHistoryHandler.flowLocalTransactions()
            .catch { onError(it) }
            .onEach { refreshReceipt() }
            .launchIn(viewModelScope)
    }

    // Resume, journal writes and manual retries must not race to publish different statuses.
    fun refreshReceipt() {
        receiptRead?.cancel()
        if (_txDetailsScreenState.value.txType == null) {
            _txDetailsScreenState.value = emptyTxDetailsState.copy(loading = true)
        }
        receiptRead = viewModelScope.launch {
            guarded { calcState() }
            if (!isActive) return@launch
            if (_txDetailsScreenState.value.loading) _txDetailsScreenState.value = emptyTxDetailsState
            // On a transient read failure the last receipt is still visible. Resume its checks.
            followWhileWaiting()
        }
    }

    private fun clearReceipt(loading: Boolean = false) {
        stopFollowing()
        showsWaitingTransaction = false
        _txDetailsScreenState.value = emptyTxDetailsState.copy(loading = loading)
    }

    /**
     * The page is in front. After a return it is redrawn once, because what it shows may have
     * been decided while it was away, and the status is followed again if it is still open.
     */
    override fun onScreenResumed() {
        super.onScreenResumed()
        if (refreshOnReturn) {
            refreshOnReturn = false
            refreshReceipt()
        } else {
            followWhileWaiting()
        }
    }

    /**
     * The page is no longer in front: the app went to the background, or another screen (the
     * PIN lock) is on top. Nobody reads the status then, so the network is not asked for it
     * every few seconds; the background status check goes on resolving the transaction.
     */
    override fun onScreenPaused() {
        super.onScreenPaused()
        refreshOnReturn = true
        stopFollowing()
    }

    private fun statusNote(detail: TransactionStatusDetail): String = when (detail.kind) {
        TransactionStatusDetail.Kind.WAITING_FOR_CONFIRMATION ->
            TransactionOutcomeTexts.waitingNote(resourceManager, acceptedByNode = true)
        TransactionStatusDetail.Kind.SUBMISSION_UNCERTAIN ->
            TransactionOutcomeTexts.waitingNote(resourceManager, acceptedByNode = false)
        TransactionStatusDetail.Kind.FAILED_ON_CHAIN ->
            TransactionOutcomeTexts.failedOnChainNote(
                resourceManager,
                TransactionChainFailure.EXECUTION_FAILED,
                detail.text,
            )
        TransactionStatusDetail.Kind.NOT_INCLUDED ->
            TransactionOutcomeTexts.failedOnChainNote(
                resourceManager,
                TransactionChainFailure.NOT_INCLUDED,
                null,
            )
        TransactionStatusDetail.Kind.REFUSED_CANNOT_PAY_FEE ->
            TransactionOutcomeTexts.refusedNote(
                resourceManager,
                TransactionNodeRefusal.CANNOT_PAY_FEE,
                detail.text,
            )
        TransactionStatusDetail.Kind.REFUSED_NETWORK_BUSY ->
            TransactionOutcomeTexts.refusedNote(
                resourceManager,
                TransactionNodeRefusal.NETWORK_BUSY,
                detail.text,
            )
        TransactionStatusDetail.Kind.REFUSED_NOT_VALID ->
            TransactionOutcomeTexts.refusedNote(
                resourceManager,
                TransactionNodeRefusal.NOT_VALID,
                detail.text,
            )
        TransactionStatusDetail.Kind.NOT_REACHED ->
            TransactionOutcomeTexts.refusedNote(
                resourceManager,
                TransactionNodeRefusal.NOT_REACHED,
                null,
            )
    }

    private suspend fun calcState() {
        val currentAddress = assetsInteractor.getCurSoraAccount().substrateAddress
        currentCoroutineContext().ensureActive()
        if (receiptWalletId != null && receiptWalletId != currentAddress) clearReceipt(loading = true)
        receiptWalletId = currentAddress
        val feeToken = walletInteractor.getFeeToken()
        val transaction = transactionHistoryHandler.getTransaction(txHash)
        val explorerUrl = transaction?.base?.txHash?.let {
            soraConfigManager.getTransactionExplorerUrl(it)
        }
        val screenState = when (transaction) {
            is Transaction.Sora2Submission -> {
                TxDetailsScreenState(
                    basicTxDetailsState = BasicTxDetailsState(
                        txHash = transaction.base.txHash,
                        blockHash = transaction.base.blockHash,
                        sender = currentAddress,
                        infos = emptyList(),
                        txStatus = transaction.base.status,
                        time = dateTimeFormatter.formatDate(
                            Date(transaction.base.timestamp),
                            DateTimeFormatter.DD_MMM_YYYY_HH_MM,
                        ),
                        networkFee = null,
                        networkFeeFiat = null,
                        txTypeIcon = R.drawable.ic_refresh_24,
                        txTypeTitle = resourceManager.getString(transaction.genericTitle()),
                        txTypeSubTitle = transaction.networkId.uppercase(),
                    ),
                    amount1 = "",
                    amountFiat = "",
                    icon1 = DEFAULT_ICON_URI,
                    txType = TxType.REFERRAL_TRANSFER,
                )
            }

            is Transaction.EthTransfer -> {
                TxDetailsScreenState(
                    basicTxDetailsState = BasicTxDetailsState(
                        txHash = transaction.base.txHash,
                        blockHash = transaction.base.blockHash,
                        sender = currentAddress,
                        infos = listOf(
                            BasicTxDetailsItem(
                                title = resourceManager.getString(R.string.eth_tx_address),
                                info = transaction.sidechainAddress,
                            ),
                            BasicTxDetailsItem(
                                title = resourceManager.getString(R.string.eth_tx_hash),
                                info = transaction.requestHash,
                            ),
                        ),
                        txStatus = transaction.base.status,
                        time = dateTimeFormatter.formatDate(
                            Date(transaction.base.timestamp),
                            DateTimeFormatter.DD_MMM_YYYY_HH_MM
                        ),
                        networkFee = feeToken.printBalance(
                            transaction.base.fee,
                            numbersFormatter,
                            AssetHolder.ROUNDING
                        ),
                        networkFeeFiat = feeToken.printFiat(transaction.base.fee, numbersFormatter),
                        txTypeIcon = R.drawable.ic_refresh_24,
                        txTypeTitle = resourceManager.getString(R.string.common_bridged),
                        txTypeSubTitle = "%s -> %s".format(
                            resourceManager.getString(R.string.asset_sora_fullname),
                            resourceManager.getString(R.string.asset_ether_fullname),
                        )
                    ),
                    amount1 = transaction.token.printBalance(
                        transaction.amount,
                        numbersFormatter,
                        AssetHolder.ROUNDING,
                    ),
                    amount2 = null,
                    amountFiat = "",
                    icon1 = transaction.token.iconUri(),
                    icon2 = null,
                    isAmountGreen = false,
                    txType = TxType.REFERRAL_TRANSFER,
                )
            }

            is Transaction.DemeterFarming -> {
                if (transaction.type == DemeterType.REWARD)
                    TxDetailsScreenState(
                        basicTxDetailsState = BasicTxDetailsState(
                            txHash = transaction.base.txHash,
                            blockHash = transaction.base.blockHash,
                            sender = currentAddress,
                            infos = emptyList(),
                            txStatus = transaction.base.status,
                            time = dateTimeFormatter.formatDate(
                                Date(transaction.base.timestamp),
                                DateTimeFormatter.DD_MMM_YYYY_HH_MM
                            ),
                            networkFee = feeToken.printBalance(
                                transaction.base.fee,
                                numbersFormatter,
                                AssetHolder.ROUNDING
                            ),
                            networkFeeFiat = feeToken.printFiat(transaction.base.fee, numbersFormatter),
                            txTypeIcon = R.drawable.ic_star,
                            txTypeTitle = resourceManager.getString(R.string.demeter_claimed_reward),
                        ),
                        amount1 = transaction.rewardToken.printBalance(
                            transaction.amount,
                            numbersFormatter,
                            AssetHolder.ROUNDING
                        ),
                        amount2 = null,
                        amountFiat = "",
                        icon1 = transaction.rewardToken.iconUri(),
                        icon2 = null,
                        isAmountGreen = true,
                        txType = TxType.REFERRAL_TRANSFER,
                    )
                else TxDetailsScreenState(
                    basicTxDetailsState = BasicTxDetailsState(
                        txHash = transaction.base.txHash,
                        blockHash = transaction.base.blockHash,
                        sender = currentAddress,
                        infos = emptyList(),
                        txStatus = transaction.base.status,
                        time = dateTimeFormatter.formatDate(
                            Date(transaction.base.timestamp),
                            DateTimeFormatter.DD_MMM_YYYY_HH_MM
                        ),
                        networkFee = feeToken.printBalance(
                            transaction.base.fee,
                            numbersFormatter,
                            AssetHolder.ROUNDING
                        ),
                        networkFeeFiat = feeToken.printFiat(transaction.base.fee, numbersFormatter),
                        txTypeIcon = if (transaction.type == DemeterType.STAKE) R.drawable.ic_new_arrow_up_24 else R.drawable.ic_new_arrow_down_24,
                        txTypeTitle = resourceManager.getString(if (transaction.type == DemeterType.STAKE) R.string.demeter_staked_liquidity else R.string.demeter_unstaked_liquidity),
                    ),
                    amount1 = numbersFormatter.formatBigDecimal(transaction.amount, AssetHolder.ROUNDING),
                    amount2 = "%s-%s".format(transaction.baseToken.symbol, transaction.targetToken.symbol),
                    amountFiat = "",
                    icon1 = transaction.baseToken.iconUri(),
                    icon2 = transaction.targetToken.iconUri(),
                    icon3 = transaction.rewardToken.iconUri(),
                    isAmountGreen = transaction.type == DemeterType.UNSTAKE,
                    txType = TxType.DEMETER,
                )
            }

            is Transaction.Transfer -> {
                var sender = transaction.peer
                var recipient = currentAddress
                var typeIcon = R.drawable.ic_new_arrow_down_24
                var typeTitle = R.string.common_received
                var amountPrefix = "+"

                if (transaction.transferType == TransactionTransferType.OUTGOING) {
                    sender = currentAddress
                    recipient = transaction.peer
                    typeIcon = R.drawable.ic_new_arrow_up_24
                    typeTitle = R.string.common_sent
                    amountPrefix = ""
                }
                TxDetailsScreenState(
                    basicTxDetailsState = BasicTxDetailsState(
                        transaction.base.txHash,
                        transaction.base.blockHash,
                        sender,
                        listOf(
                            BasicTxDetailsItem(
                                resourceManager.getString(R.string.common_recipient),
                                recipient,
                            )
                        ),
                        transaction.base.status,
                        dateTimeFormatter.formatDate(
                            Date(transaction.base.timestamp),
                            DateTimeFormatter.DD_MMM_YYYY_HH_MM
                        ),
                        if (transaction.transferType == TransactionTransferType.OUTGOING) feeToken.printBalance(
                            transaction.base.fee,
                            numbersFormatter,
                            AssetHolder.ROUNDING
                        ) else null,
                        if (transaction.transferType == TransactionTransferType.OUTGOING) feeToken.printFiat(
                            transaction.base.fee,
                            numbersFormatter
                        ) else null,
                        typeIcon,
                        resourceManager.getString(typeTitle),
                    ),
                    amount1 = "$amountPrefix${
                        transaction.token.printBalance(
                            transaction.amount,
                            numbersFormatter,
                            AssetHolder.ROUNDING
                        )
                    }",
                    amountFiat = "$amountPrefix${
                        transaction.token.printFiat(
                            transaction.amount,
                            numbersFormatter
                        )
                    }",
                    icon1 = transaction.token.iconUri(),
                    icon2 = null,
                    isAmountGreen = transaction.transferType == TransactionTransferType.INCOMING,
                    txType = TxType.REFERRAL_TRANSFER
                )
            }

            is Transaction.Swap -> {
                TxDetailsScreenState(
                    basicTxDetailsState = BasicTxDetailsState(
                        transaction.base.txHash,
                        transaction.base.blockHash,
                        currentAddress,
                        emptyList(),
                        transaction.base.status,
                        dateTimeFormatter.formatDate(
                            Date(transaction.base.timestamp),
                            DateTimeFormatter.DD_MMM_YYYY_HH_MM
                        ),
                        feeToken.printBalance(transaction.base.fee, numbersFormatter, AssetHolder.ROUNDING),
                        feeToken.printFiat(transaction.base.fee, numbersFormatter),
                        R.drawable.ic_polkaswap_40,
                        resourceManager.getString(R.string.polkaswap_swapped),
                    ),
                    amount1 = transaction.tokenFrom.printBalance(
                        transaction.amountFrom,
                        numbersFormatter,
                        AssetHolder.ROUNDING
                    ),
                    amount2 = transaction.tokenTo.printBalance(
                        transaction.amountTo,
                        numbersFormatter,
                        AssetHolder.ROUNDING
                    ),
                    amountFiat = "=${
                        transaction.tokenFrom.printFiat(
                            transaction.amountFrom,
                            numbersFormatter
                        )
                    }",
                    icon1 = transaction.tokenFrom.iconUri(),
                    icon2 = transaction.tokenTo.iconUri(),
                    isAmountGreen = false,
                    txType = TxType.SWAP
                )
            }

            is Transaction.Liquidity -> {
                var amountSign = ""
                var typeIcon = R.drawable.ic_new_arrow_up_24
                var typeTitle = resourceManager.getString(R.string.details_sent_to_pool)

                if (transaction.type == TransactionLiquidityType.WITHDRAW) {
                    typeIcon = R.drawable.ic_new_arrow_down_24
                    typeTitle = resourceManager.getString(R.string.details_receive_from_pool)
                    amountSign = "+"
                }

                TxDetailsScreenState(
                    basicTxDetailsState = BasicTxDetailsState(
                        transaction.base.txHash,
                        transaction.base.blockHash,
                        currentAddress,
                        emptyList(),
                        transaction.base.status,
                        dateTimeFormatter.formatDate(
                            Date(transaction.base.timestamp),
                            DateTimeFormatter.DD_MMM_YYYY_HH_MM
                        ),
                        feeToken.printBalance(transaction.base.fee, numbersFormatter, AssetHolder.ROUNDING),
                        feeToken.printFiat(transaction.base.fee, numbersFormatter),
                        typeIcon,
                        typeTitle,
                    ),
                    amount1 = "$amountSign${
                        transaction.token1.printBalance(
                            transaction.amount1,
                            numbersFormatter,
                            AssetHolder.ROUNDING
                        )
                    }",
                    amount2 = "$amountSign${
                        transaction.token2.printBalance(
                            transaction.amount2,
                            numbersFormatter,
                            AssetHolder.ROUNDING
                        )
                    }",
                    amountFiat = "$amountSign${
                        transaction.token1.printFiat(
                            transaction.amount1,
                            numbersFormatter
                        )
                    }",
                    icon1 = transaction.token1.iconUri(),
                    icon2 = transaction.token2.iconUri(),
                    isAmountGreen = transaction.type == TransactionLiquidityType.WITHDRAW,
                    txType = TxType.LIQUIDITY
                )
            }

            is Transaction.ReferralBond -> {
                TxDetailsScreenState(
                    basicTxDetailsState = BasicTxDetailsState(
                        transaction.base.txHash,
                        transaction.base.blockHash,
                        currentAddress,
                        emptyList(),
                        transaction.base.status,
                        dateTimeFormatter.formatDate(
                            Date(transaction.base.timestamp),
                            DateTimeFormatter.DD_MMM_YYYY_HH_MM
                        ),
                        feeToken.printBalance(transaction.base.fee, numbersFormatter, AssetHolder.ROUNDING),
                        feeToken.printFiat(transaction.base.fee, numbersFormatter),
                        R.drawable.ic_new_arrow_up_24,
                        resourceManager.getString(R.string.wallet_bonded),
                    ),
                    amount1 = transaction.token.printBalance(
                        transaction.amount,
                        numbersFormatter,
                        AssetHolder.ROUNDING
                    ),
                    amountFiat = transaction.token.printFiat(
                        transaction.amount,
                        numbersFormatter
                    ),
                    icon1 = transaction.token.iconUri(),
                    icon2 = null,
                    txType = TxType.REFERRAL_TRANSFER
                )
            }

            is Transaction.ReferralUnbond -> {
                TxDetailsScreenState(
                    basicTxDetailsState = BasicTxDetailsState(
                        transaction.base.txHash,
                        transaction.base.blockHash,
                        currentAddress,
                        emptyList(),
                        transaction.base.status,
                        dateTimeFormatter.formatDate(
                            Date(transaction.base.timestamp),
                            DateTimeFormatter.DD_MMM_YYYY_HH_MM
                        ),
                        feeToken.printBalance(transaction.base.fee, numbersFormatter, AssetHolder.ROUNDING),
                        feeToken.printFiat(transaction.base.fee, numbersFormatter),
                        R.drawable.ic_new_arrow_down_24,
                        resourceManager.getString(R.string.wallet_unbonded),
                    ),
                    amount1 = transaction.token.printBalance(
                        transaction.amount,
                        numbersFormatter,
                        AssetHolder.ROUNDING
                    ),
                    amountFiat = "+${
                        transaction.token.printFiat(
                            transaction.amount,
                            numbersFormatter
                        )
                    }",
                    isAmountGreen = true,
                    icon1 = transaction.token.iconUri(),
                    icon2 = null,
                    txType = TxType.REFERRAL_TRANSFER
                )
            }

            is Transaction.ReferralSetReferrer -> {
                var title = R.string.referrer_set
                var detailsItemTitle = R.string.history_referrer
                var networkFee: String? = null
                var networkFeeFiat: String? = null

                if (!transaction.myReferrer) {
                    title = R.string.activity_referral_title
                    detailsItemTitle = R.string.history_referral
                    networkFee = feeToken.printBalance(transaction.base.fee, numbersFormatter, AssetHolder.ROUNDING)
                    networkFeeFiat = feeToken.printFiat(transaction.base.fee, numbersFormatter)
                }

                TxDetailsScreenState(
                    basicTxDetailsState = BasicTxDetailsState(
                        transaction.base.txHash,
                        transaction.base.blockHash,
                        currentAddress,
                        listOf(
                            BasicTxDetailsItem(
                                resourceManager.getString(detailsItemTitle),
                                transaction.who,
                            )
                        ),
                        transaction.base.status,
                        dateTimeFormatter.formatDate(
                            Date(transaction.base.timestamp),
                            DateTimeFormatter.DD_MMM_YYYY_HH_MM
                        ),
                        networkFee,
                        networkFeeFiat,
                        R.drawable.ic_new_arrow_up_24,
                        resourceManager.getString(title),
                    ),
                    amount1 = if (transaction.myReferrer) "--" else "-1 ${
                        resourceManager.getQuantityString(
                            R.plurals.referral_invitations,
                            1
                        )
                    }",
                    amountFiat = transaction.token.printFiat(
                        BigDecimal.ZERO,
                        numbersFormatter
                    ),
                    icon1 = transaction.token.iconUri(),
                    icon2 = null,
                    txType = TxType.REFERRAL_TRANSFER
                )
            }

            is Transaction.AdarIncome -> {
                TxDetailsScreenState(
                    basicTxDetailsState = BasicTxDetailsState(
                        txHash = transaction.base.txHash,
                        blockHash = transaction.base.blockHash,
                        sender = transaction.peer,
                        infos = listOf(
                            BasicTxDetailsItem(
                                title = resourceManager.getString(R.string.common_recipient),
                                info = currentAddress,
                            ),
                        ),
                        txStatus = transaction.base.status,
                        time = dateTimeFormatter.formatDate(
                            Date(transaction.base.timestamp),
                            DateTimeFormatter.DD_MMM_YYYY_HH_MM
                        ),
                        networkFee = feeToken.printBalance(
                            transaction.base.fee,
                            numbersFormatter,
                            AssetHolder.ROUNDING
                        ),
                        networkFeeFiat = feeToken.printFiat(transaction.base.fee, numbersFormatter),
                        txTypeIcon = R.drawable.ic_new_arrow_down_24,
                        txTypeTitle = resourceManager.getString(R.string.received_from_adar),
                        txTypeSubTitle = null,
                    ),
                    amount1 = "+%s".format(
                        transaction.token.printBalance(
                            transaction.amount,
                            numbersFormatter,
                            AssetHolder.ROUNDING,
                        )
                    ),
                    amount2 = null,
                    amountFiat = "",
                    icon1 = transaction.token.iconUri(),
                    icon2 = null,
                    isAmountGreen = true,
                    txType = TxType.REFERRAL_TRANSFER,
                )
            }

            null -> emptyTxDetailsState
        }
        val statusDetail = transaction?.base?.statusDetail
        val neverOnChain = statusDetail?.neverOnChain == true
        val basic = screenState.basicTxDetailsState
        val selectedAddress = assetsInteractor.getCurSoraAccount().substrateAddress
        currentCoroutineContext().ensureActive()
        if (selectedAddress != currentAddress) {
            clearReceipt()
            return
        }
        _txDetailsScreenState.value = if (transaction == null) {
            screenState
        } else {
            screenState.copy(
                basicTxDetailsState = basic.copy(
                    // A transaction that never reached a block has no explorer page, and no
                    // fee was charged for it: the note says so, and the fee that was only
                    // expected is not listed as if it had been paid.
                    explorerUrl = explorerUrl.takeUnless { neverOnChain },
                    networkFee = basic.networkFee.takeUnless { neverOnChain },
                    networkFeeFiat = basic.networkFeeFiat.takeUnless { neverOnChain },
                    statusNote = statusDetail?.let(::statusNote),
                )
            )
        }
        showsWaitingTransaction = transaction?.base?.status == TransactionStatus.PENDING &&
            transaction.base.statusDetail?.kind.let { kind ->
                kind == TransactionStatusDetail.Kind.WAITING_FOR_CONFIRMATION ||
                    kind == TransactionStatusDetail.Kind.SUBMISSION_UNCERTAIN
            }
    }

    /**
     * The page says "the status here updates by itself", so while it shows a transaction of
     * this device that is still waiting it asks for the status at short intervals. Without this
     * the page changes only when the background status check next runs, which can be minutes
     * away after a few attempts that found nothing yet. The check is read-only, a failed one
     * changes nothing, and it stops as soon as the status is final, the page is closed or no
     * longer in front, or the transaction can no longer be included.
     */
    private fun followWhileWaiting() {
        if (!showsWaitingTransaction || !screenInFront) {
            stopFollowing()
            return
        }
        if (waitingStatusJob?.isActive == true) return
        waitingStatusJob = viewModelScope.launch {
            repeat(WAITING_STATUS_CHECKS) {
                delay(WAITING_STATUS_CHECK_INTERVAL_MILLIS)
                // A change of the journal ticks flowLocalTransactions, which redraws the page.
                // Only this page's transaction is asked about, so no other waiting transaction
                // can hold its status back.
                guarded { transactionHistoryHandler.checkWaitingTransaction(txHash) }
            }
        }
    }

    private fun stopFollowing() {
        waitingStatusJob?.cancel()
        waitingStatusJob = null
    }

    fun onCopyClicked(text: String) {
        clipboardManager.addToClipboard(text)
        copiedToast.trigger()
    }

    private companion object {
        /**
         * Six seconds is one block. Eighty checks cover eight minutes: a transaction can be
         * included for 64 blocks (about six and a half minutes) after it was signed.
         */
        const val WAITING_STATUS_CHECK_INTERVAL_MILLIS = 6_000L
        const val WAITING_STATUS_CHECKS = 80
    }
}
