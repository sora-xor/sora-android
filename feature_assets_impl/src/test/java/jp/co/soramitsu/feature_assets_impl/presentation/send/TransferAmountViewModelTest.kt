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

package jp.co.soramitsu.feature_assets_impl.presentation.send

import android.graphics.drawable.PictureDrawable
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.junit4.MockKRule
import io.mockk.verify
import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.format.equalTo
import jp.co.soramitsu.androidfoundation.phone.BasicClipboardManager
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.account.AccountAvatarGenerator
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.DuplicateWaitingTransactionException
import jp.co.soramitsu.common.domain.NetworkFeeUnavailable
import jp.co.soramitsu.common.domain.ResponseCode
import jp.co.soramitsu.common.domain.SoraException
import jp.co.soramitsu.common.domain.TransactionChainFailure
import jp.co.soramitsu.common.domain.TransactionNodeRefusal
import jp.co.soramitsu.common.domain.TransactionOutcome
import jp.co.soramitsu.common.network.BoundedHttpTextException
import jp.co.soramitsu.common.presentation.SendSound
import jp.co.soramitsu.common.presentation.transaction.TransactionResultBadge
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendStatusStep
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.domain.QrCodeInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_assets_api.presentation.OtherNetworkSends
import jp.co.soramitsu.feature_assets_api.presentation.TransactionScreen
import jp.co.soramitsu.feature_assets_impl.presentation.screens.send.Sora2TransferFeePreviewRequest
import jp.co.soramitsu.feature_assets_impl.presentation.screens.send.TransferAmountViewModel
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.SendRecipientBook
import jp.co.soramitsu.feature_wallet_api.launcher.WalletRouter
import jp.co.soramitsu.test_data.PolkaswapTestData
import jp.co.soramitsu.test_data.TestAssets
import jp.co.soramitsu.test_data.TestTokens
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

@ExperimentalCoroutinesApi
class TransferAmountViewModelTest {

    @Rule
    @JvmField
    val rule: TestRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule()

    @get:Rule
    val mockkRule = MockKRule(this)

    @MockK(relaxed = true)
    private lateinit var sendSound: SendSound

    @MockK
    private lateinit var assetsInteractor: AssetsInteractor

    @MockK
    private lateinit var walletRouter: WalletRouter

    @MockK
    private lateinit var assetsRouter: AssetsRouter

    @MockK
    private lateinit var drawable: PictureDrawable

    @MockK
    private lateinit var resourceManager: ResourceManager

    @MockK
    private lateinit var avatarGenerator: AccountAvatarGenerator

    @MockK
    private lateinit var clipboardManager: BasicClipboardManager

    @MockK(relaxed = true)
    private lateinit var recipientBook: SendRecipientBook

    @MockK
    private lateinit var qrCodeInteractor: QrCodeInteractor

    @MockK
    private lateinit var otherNetworks: OtherNetworkSends

    private val recipientId =
        "recipientIdrecipientIdrecipientIdrecipientIdrecipientIdrecipientIdrecipientId"
    private val recipientFullName = "recipientFull Name"
    private val networkFee = 0.07.toBigDecimal()
    private lateinit var transferAmountViewModel: TransferAmountViewModel

    @Before
    fun setUp() = runTest {
        every { resourceManager.getString(R.string.error_transaction_fee_title) } returns "Not enough funds"
        every { resourceManager.getString(R.string.amount_error_no_funds) } returns "Not enough of it"
        every { resourceManager.getString(R.string.send_locked_balance_note) } returns
            "%1\$s is locked"
        every { avatarGenerator.createAvatar(any(), any()) } returns drawable
        coEvery {
            assetsInteractor.isNotEnoughXorLeftAfterTransaction(
                any(),
                any(),
            )
        } returns false
        coEvery {
            assetsInteractor.calcTransactionFee(
                recipientId,
                any(),
                any(),
                any(),
            )
        } returns networkFee
        every { assetsInteractor.flowCurSoraAccount() } returns flowOf(
            SoraAccount(WALLET_ID, "Primary")
        )
        coEvery { assetsInteractor.getCurSoraAccount() } returns
            SoraAccount(WALLET_ID, "Primary")
        every { otherNetworks.networks } returns flowOf(emptyList())
        every { otherNetworks.current } returns flowOf(null)
    }

    @Test
    fun `initialized correctly`() = runTest {
        initViewModel(BigDecimal.ZERO)
        advanceUntilIdle()
        val state = transferAmountViewModel.sendState
        assertEquals(
            "recipientIdrecipientIdrecipientIdrecipientIdrecipientIdrecipientIdrecipientId",
            state.value.address
        )
    }

    @Test
    fun `locked XOR is named next to the balance that can be sent`() = runTest {
        // 12 XOR can be sent; 3.5 XOR more is free on chain but locked by staking or voting.
        val staked = TestAssets.xorAsset().copy(
            balance = TestAssets.lockedBalance(
                transferable = BigDecimal("12"),
                locked = BigDecimal("3.5"),
            )
        )
        initViewModel(BigDecimal.ZERO, assets = flowOf(listOf(staked)))
        advanceUntilIdle()

        assertEquals("3.5 XOR is locked", transferAmountViewModel.sendState.value.lockedNote)
        assertTrue(transferAmountViewModel.sendState.value.input?.balance?.startsWith("12") == true)
    }

    @Test
    fun `a held token Polkaswap does not list can still be sent from its page`() = runTest {
        // ETH stands for a blacklisted token: the pickers leave it out, its own page sends it.
        val held = TestAssets.ethAsset(BigDecimal("5"))
        initViewModel(
            BigDecimal.ONE,
            firstTokenId = held.token.id,
            notListed = flowOf(listOf(held)),
        )
        advanceUntilIdle()

        assertEquals(held.token, transferAmountViewModel.sendState.value.input?.token)
        assertEquals("5", transferAmountViewModel.sendState.value.input?.balance)
    }

    @Test
    fun `a token without a fiat price shows its balance without empty parentheses`() = runTest {
        // The test tokens have no fiat price, as every token has while the price feed is down.
        initViewModel(BigDecimal("12"))
        advanceUntilIdle()

        assertEquals("12", transferAmountViewModel.sendState.value.input?.balance)
    }

    @Test
    fun sendFiatDistinguishesTinyValuesZeroAndAnUnavailablePrice() = runTest {
        val priced = TestAssets.xorAsset(BigDecimal.TEN).let {
            it.copy(token = it.token.copy(fiatPrice = 0.0001, fiatSymbol = "$"))
        }
        val assets = MutableStateFlow(listOf(priced))
        initViewModel(BigDecimal.TEN, initialSendAmount = "1.25", assets = assets)
        advanceUntilIdle()
        val state = transferAmountViewModel.sendState
        assertEquals("10 (<$0.01)", state.value.input?.balance)
        assertEquals("<$0.01", state.value.input?.amountFiat)
        assertEquals("<$0.01", state.value.feeFiat)
        assertEquals("0.07 XOR", state.value.fee)
        assertTrue(transferAmountViewModel.onReviewClick())

        assets.value = listOf(priced.copy(token = priced.token.copy(fiatPrice = null)))
        advanceUntilIdle()
        assertEquals("10", state.value.input?.balance)
        assertEquals("", state.value.input?.amountFiat)
        assertEquals("", state.value.feeFiat)
        assertEquals("1.25 XOR", state.value.amountText)

        assets.value = listOf(priced)
        transferAmountViewModel.amountChanged(BigDecimal.ZERO)
        advanceUntilIdle()
        assertEquals("$0", state.value.input?.amountFiat)
        assertEquals("<$0.01", state.value.feeFiat)
    }

    @Test
    fun `a token with a fiat price shows its balance and fiat value`() = runTest {
        val priced = TestAssets.xorAsset(BigDecimal("12")).let {
            it.copy(token = it.token.copy(fiatPrice = 2.0, fiatSymbol = "$"))
        }
        initViewModel(BigDecimal.ZERO, assets = flowOf(listOf(priced)))
        advanceUntilIdle()

        assertEquals("12 ($24)", transferAmountViewModel.sendState.value.input?.balance)
    }

    @Test
    fun `XOR that no fee can be paid from is all named as locked`() = runTest {
        // free 100 with 30 reserved and 110 frozen: a transfer alone could move 20, but no
        // fee can be paid, so nothing can be sent and the whole free balance is locked.
        val stuck = TestAssets.xorAsset().copy(
            balance = TestAssets.lockedBalance(
                transferable = BigDecimal.ZERO,
                locked = BigDecimal("100"),
                reserved = BigDecimal("30"),
            )
        )
        initViewModel(BigDecimal.ZERO, assets = flowOf(listOf(stuck)))
        advanceUntilIdle()

        assertEquals("100 XOR is locked", transferAmountViewModel.sendState.value.lockedNote)
    }

    @Test
    fun `a fee that would come out of frozen XOR is named before Review`() = runTest {
        every { resourceManager.getString(R.string.send_fee_locked_hint) } returns "fee locked"
        // 0.3 XOR can be transferred, but only 0.05 XOR is above the frozen amount, and the
        // fee is 0.07 XOR. Before the fix 0.1 XOR passed here and the node refused it.
        val reservedAndFrozen = TestAssets.xorAsset().copy(
            balance = TestAssets.lockedBalance(
                transferable = BigDecimal("0.3"),
                locked = BigDecimal("1.7"),
                reserved = BigDecimal("0.25"),
                feeLocked = BigDecimal("1.95"),
            )
        )
        initViewModel(BigDecimal.ZERO, assets = flowOf(listOf(reservedAndFrozen)))
        advanceUntilIdle()
        transferAmountViewModel.amountChanged(BigDecimal("0.1"))
        advanceUntilIdle()

        var state = transferAmountViewModel.sendState.value
        assertEquals(true, state.input?.error)
        assertEquals("fee locked", state.input?.errorHint)
        assertFalse(state.reviewEnabled)

        // With 0.08 XOR above the frozen amount the same transfer can be reviewed.
        val enoughForFee = reservedAndFrozen.copy(
            balance = TestAssets.lockedBalance(
                transferable = BigDecimal("0.3"),
                locked = BigDecimal("1.7"),
                reserved = BigDecimal("0.25"),
                feeLocked = BigDecimal("1.92"),
            )
        )
        initViewModel(BigDecimal.ZERO, assets = flowOf(listOf(enoughForFee)))
        advanceUntilIdle()
        transferAmountViewModel.amountChanged(BigDecimal("0.1"))
        advanceUntilIdle()

        state = transferAmountViewModel.sendState.value
        assertEquals(false, state.input?.error)
        assertTrue(state.reviewEnabled)
    }

    @Test
    fun `an account without a lock shows no locked note`() = runTest {
        // Reserved XOR is not free balance and is not what this note is about.
        val unlocked = TestAssets.xorAsset().copy(
            balance = TestAssets.lockedBalance(
                transferable = BigDecimal("12"),
                locked = BigDecimal.ZERO,
                reserved = BigDecimal("2"),
            )
        )
        initViewModel(BigDecimal.ZERO, assets = flowOf(listOf(unlocked)))
        advanceUntilIdle()

        assertNull(transferAmountViewModel.sendState.value.lockedNote)
    }

    @Test
    fun `fee preview failure stops loading and keeps amount editable`() = runTest {
        coEvery {
            assetsInteractor.calcTransactionFee(
                recipientId,
                any(),
                any(),
                any(),
            )
        } returns null

        initViewModel(BigDecimal.TEN)
        advanceUntilIdle()

        val state = transferAmountViewModel.sendState.value
        assertFalse(state.feeLoading)
        assertFalse(state.reviewEnabled)
        assertTrue(state.input?.enabled == true)
        assertEquals(
            R.string.common_error_general_title to R.string.common_error_fee_rate_not_available,
            transferAmountViewModel.errorFromResourceLiveData.value,
        )
        assertEquals(NetworkFeeUnavailable.OTHER, state.feeUnavailable)
    }

    @Test
    fun `fee preview exception shows the calm fee notice instead of an error dialog`() = runTest {
        coEvery {
            assetsInteractor.calcTransactionFee(
                recipientId,
                any(),
                any(),
                any(),
            )
        } throws IllegalStateException("fee RPC unavailable")

        initViewModel(BigDecimal.TEN)
        advanceUntilIdle()

        val state = transferAmountViewModel.sendState.value
        assertFalse(state.feeLoading)
        assertFalse(state.reviewEnabled)
        assertTrue(state.input?.enabled == true)
        assertEquals(NetworkFeeUnavailable.OTHER, state.feeUnavailable)
        assertNull(transferAmountViewModel.errorFromResourceLiveData.value)
    }

    @Test
    fun `unreachable SORA endpoint names the cause and Try again recovers`() = runTest {
        // 3.9.0 sends fee quotes to the reviewed endpoint only; the selected node does not help.
        coEvery {
            assetsInteractor.calcTransactionFee(recipientId, any(), any(), any())
        } throws IllegalStateException(
            "SORA2_RUNTIME_REFRESH_FAILED",
            BoundedHttpTextException("BOUNDED_HTTP_IO"),
        )

        initViewModel(BigDecimal.TEN)
        advanceUntilIdle()
        transferAmountViewModel.amountChanged(BigDecimal.ONE)
        advanceUntilIdle()

        var state = transferAmountViewModel.sendState.value
        assertEquals(NetworkFeeUnavailable.NETWORK_UNREACHABLE, state.feeUnavailable)
        assertFalse(state.reviewEnabled)
        assertFalse(state.feeLoading)
        assertNull(transferAmountViewModel.errorFromResourceLiveData.value)

        // The endpoint is back.
        coEvery {
            assetsInteractor.calcTransactionFee(recipientId, any(), any(), any())
        } returns networkFee
        transferAmountViewModel.onRetryFee()
        advanceUntilIdle()

        state = transferAmountViewModel.sendState.value
        assertNull(state.feeUnavailable)
        assertFalse(state.feeLoading)
        assertTrue(state.fee.isNotEmpty())
        assertTrue(state.reviewEnabled)
    }

    @Test
    fun `send preview and review keep the network fee and total at full precision`() = runTest {
        val fee = BigDecimal("0.012345678901234567")
        coEvery { assetsInteractor.calcTransactionFee(recipientId, any(), any(), any()) } returns fee
        initViewModel(BigDecimal.TEN)
        advanceUntilIdle()
        transferAmountViewModel.amountChanged(BigDecimal.ONE)
        advanceUntilIdle()

        val state = transferAmountViewModel.sendState.value
        assertEquals("0.012345678901234567 XOR", state.fee)
        assertEquals("1.012345678901234567 XOR", state.total)
        assertTrue(state.reviewEnabled)
    }

    @Test
    fun `entering the same amount again completes the fee preview`() = runTest {
        initViewModel(BigDecimal.TEN)
        advanceUntilIdle()

        repeat(2) {
            transferAmountViewModel.amountChanged(BigDecimal.ONE)
            advanceUntilIdle()

            assertFalse(transferAmountViewModel.sendState.value.feeLoading)
            assertTrue(transferAmountViewModel.sendState.value.reviewEnabled)
        }
    }

    @Test
    fun `selecting the same percentage again completes the fee preview`() = runTest {
        initViewModel(BigDecimal.TEN)
        advanceUntilIdle()

        repeat(2) {
            transferAmountViewModel.optionSelected(50)
            advanceUntilIdle()

            assertFalse(transferAmountViewModel.sendState.value.feeLoading)
            assertTrue(transferAmountViewModel.sendState.value.reviewEnabled)
        }
    }

    @Test
    fun `the same amount can retry a failed fee preview`() = runTest {
        initViewModel(BigDecimal.TEN)
        advanceUntilIdle()
        coEvery { assetsInteractor.calcTransactionFee(any(), any(), any(), any()) } returns null

        transferAmountViewModel.amountChanged(BigDecimal.ONE)
        advanceUntilIdle()
        assertFalse(transferAmountViewModel.sendState.value.reviewEnabled)

        coEvery { assetsInteractor.calcTransactionFee(any(), any(), any(), any()) } returns networkFee
        transferAmountViewModel.amountChanged(BigDecimal.ONE)
        advanceUntilIdle()

        assertFalse(transferAmountViewModel.sendState.value.feeLoading)
        assertTrue(transferAmountViewModel.sendState.value.reviewEnabled)
    }

    @Test
    fun `repeated confirmation submits only one transfer while it is pending`() = runTest {
        val result = CompletableDeferred<TransactionOutcome>()
        coEvery {
            assetsInteractor.observeTransfer(any(), any(), any(), any(), WALLET_ID, any())
        } coAnswers { result.await() }
        every { assetsRouter.showTxResult(any(), any()) } returns true
        initViewModel(BigDecimal.TEN, initialSendAmount = "1")
        advanceUntilIdle()
        // The send screen is in front, so the transaction page opens when the result arrives.
        transferAmountViewModel.onScreenResumed()

        transferAmountViewModel.onConfirmClick()
        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()

        coVerify(exactly = 1) {
            assetsInteractor.observeTransfer(any(), any(), any(), any(), WALLET_ID, any())
        }
        assertTrue(transferAmountViewModel.sendState.value.inProgress)
        assertEquals(SendStatusStep.PROCESSING, transferAmountViewModel.sendState.value.status?.step)
        transferAmountViewModel.closeSendStatus()
        verify(exactly = 0) { assetsRouter.popBackStackFragment() }
        verify(exactly = 0) { sendSound.play() }
        result.complete(TransactionOutcome.Confirmed("transaction-hash", "0xblock"))
        advanceUntilIdle()
        assertFalse(transferAmountViewModel.sendState.value.inProgress)
        assertEquals(SendStatusStep.SUCCEEDED, transferAmountViewModel.sendState.value.status?.step)
        transferAmountViewModel.openSendStatusDetails()
        verify(exactly = 1) { assetsRouter.showTxResult("transaction-hash", TransactionScreen.SEND) }
        verify(exactly = 1) { sendSound.play() }
    }

    @Test
    fun `finalized transfer failure stays on send screen and shows error`() = runTest {
        coEvery {
            assetsInteractor.observeTransfer(
                recipientId,
                any(),
                any(),
                any(),
                WALLET_ID,
            )
        } throws SoraException.businessError(ResponseCode.BROKEN_TRANSACTION)

        initViewModel(
            balance = BigDecimal.TEN,
            initialSendAmount = BigDecimal.ONE.toPlainString(),
        )
        advanceUntilIdle()
        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()

        assertEquals(
            R.string.common_error_general_title to R.string.common_error_general_message,
            transferAmountViewModel.errorFromResourceLiveData.value,
        )
        verify(exactly = 0) { assetsRouter.showTxResult(any(), any()) }
    }

    // --- audit A5: one truthful result for every outcome of Confirm -------------------------

    private val txHash = "0x" + "ab".repeat(32)

    private fun transferAnswers(
        confirmedDuplicate: Boolean,
        answer: () -> TransactionOutcome,
    ) {
        coEvery {
            assetsInteractor.observeTransfer(
                recipientId,
                any(),
                any(),
                any(),
                WALLET_ID,
                confirmedDuplicate,
            )
        } answers { answer() }
    }

    private fun kotlinx.coroutines.test.TestScope.readyToConfirm() {
        every { resourceManager.getString(any()) } answers { "text-${firstArg<Int>()}" }
        every { assetsRouter.showTxResult(any(), any()) } returns true
        initViewModel(
            balance = BigDecimal.TEN,
            initialSendAmount = BigDecimal.ONE.toPlainString(),
        )
        advanceUntilIdle()
        // The send screen is the screen in front, as it is when Confirm is tapped.
        transferAmountViewModel.onScreenResumed()
    }

    @Test
    fun `a confirmed transfer shows its receipt until Details or Done is pressed`() = runTest {
        every { assetsRouter.popBackStackFragment() } returns Unit
        readyToConfirm()
        transferAnswers(false) { TransactionOutcome.Confirmed(txHash, "0xblock") }

        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()

        val status = checkNotNull(transferAmountViewModel.sendState.value.status)
        assertEquals(SendStatusStep.SUCCEEDED, status.step)
        assertEquals(recipientId, status.recipient)
        assertNotNull(status.succeededAtMillis)
        verify(exactly = 0) { assetsRouter.showTxResult(any(), any()) }
        transferAmountViewModel.openSendStatusDetails()
        verify { assetsRouter.showTxResult(txHash, TransactionScreen.SEND) }
        transferAmountViewModel.closeSendStatus()
        verify(exactly = 1) { assetsRouter.popBackStackFragment() }
        assertFalse(transferAmountViewModel.sendState.value.inProgress)
    }

    @Test
    fun `a transfer that is still waiting says submitted and opens its transaction page`() =
        runTest {
            readyToConfirm()
            transferAnswers(false) { TransactionOutcome.Waiting(txHash, acceptedByNode = false) }

            transferAmountViewModel.onConfirmClick()
            advanceUntilIdle()

            assertEquals(
                TransactionResultBadge.SUBMITTED,
                transferAmountViewModel.transactionSuccessEvent.value,
            )
            assertEquals(SendStatusStep.UNKNOWN, transferAmountViewModel.sendState.value.status?.step)
            verify(exactly = 0) { sendSound.play() }
            verify { assetsRouter.showTxResult(txHash, TransactionScreen.SEND) }
            assertNull(transferAmountViewModel.alertDialogLiveData.value)
        }

    @Test
    fun `a transfer the node refused is shown as a failure and never as submitted`() = runTest {
        readyToConfirm()
        // The node's explicit JSON-RPC rejection, for example when locked XOR cannot pay the fee.
        transferAnswers(false) {
            TransactionOutcome.RefusedByNode(
                txHash = txHash,
                reason = TransactionNodeRefusal.CANNOT_PAY_FEE,
                nodeMessage = "Inability to pay some fees (e.g. account balance too low)",
            )
        }

        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()

        verify(exactly = 0) { sendSound.play() }
        // Before the fix: the green "Transaction submitted" toast and the transaction page.
        assertNull(transferAmountViewModel.transactionSuccessEvent.value)
        verify(exactly = 0) { assetsRouter.showTxResult(any(), any()) }
        assertEquals(
            "text-${R.string.tx_outcome_refused_title}" to
                "text-${R.string.tx_outcome_note_refused_fee}",
            transferAmountViewModel.alertDialogLiveData.value,
        )
        assertFalse(transferAmountViewModel.sendState.value.inProgress)
    }

    @Test
    fun `a transfer that failed on chain is explained with the network's reason`() = runTest {
        readyToConfirm()
        transferAnswers(false) {
            TransactionOutcome.FailedOnChain(
                txHash = txHash,
                blockHash = "0xblock",
                reason = TransactionChainFailure.EXECUTION_FAILED,
                detail = "Token.FundsUnavailable",
            )
        }

        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()

        assertNull(transferAmountViewModel.transactionSuccessEvent.value)
        verify(exactly = 0) { sendSound.play() }
        assertEquals(
            "text-${R.string.tx_outcome_failed_title}" to
                "text-${R.string.tx_outcome_note_failed_on_chain}\n\n" +
                "text-${R.string.tx_outcome_note_failed_on_chain_reason}",
            transferAmountViewModel.alertDialogLiveData.value,
        )
        verify(exactly = 0) { assetsRouter.showTxResult(any(), any()) }
    }

    @Test
    fun `a transfer that could not be prepared says nothing was sent`() = runTest {
        readyToConfirm()
        transferAnswers(false) {
            throw IllegalStateException(
                "EXTRINSIC_PRE_TRANSPORT_VALIDATION_FAILED",
                IllegalStateException("SORA2_TRANSFER_FEE_CHANGED"),
            )
        }

        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()

        assertNull(transferAmountViewModel.transactionSuccessEvent.value)
        assertEquals(
            "text-${R.string.tx_outcome_not_sent_title}" to
                "text-${R.string.tx_outcome_not_sent_fee_changed}",
            transferAmountViewModel.alertDialogLiveData.value,
        )
        verify(exactly = 0) { assetsRouter.showTxResult(any(), any()) }
    }

    private fun feeChanged() = IllegalStateException(
        "EXTRINSIC_PRE_TRANSPORT_VALIDATION_FAILED",
        IllegalStateException("SORA2_TRANSFER_FEE_CHANGED"),
    )

    @Test
    fun `after a changed fee the new fee is shown and the next confirm sends with it`() =
        runTest {
            readyToConfirm()
            val newFee = 0.09.toBigDecimal()
            val sentWithFee = mutableListOf<BigDecimal>()
            coEvery {
                assetsInteractor.observeTransfer(recipientId, any(), any(), any(), WALLET_ID, false)
            } answers {
                val reviewedFee = arg<BigDecimal>(3)
                sentWithFee += reviewedFee
                // The signer accepts only the fee the network asks for now.
                if (reviewedFee.compareTo(newFee) != 0) throw feeChanged()
                TransactionOutcome.Confirmed(txHash, "0xblock")
            }
            val feeBefore = transferAmountViewModel.sendState.value.fee
            // The network fee changed between review and confirm.
            coEvery {
                assetsInteractor.calcTransactionFee(recipientId, any(), any(), any())
            } returns newFee

            transferAmountViewModel.onConfirmClick()
            advanceUntilIdle()

            assertEquals(
                "text-${R.string.tx_outcome_not_sent_title}" to
                    "text-${R.string.tx_outcome_not_sent_fee_changed}",
                transferAmountViewModel.alertDialogLiveData.value,
            )
            // "Check the new fee and confirm again": the new fee is on screen and Confirm is
            // available. Before, the old fee stayed and Confirm sent it again, every time.
            val state = transferAmountViewModel.sendState.value
            assertTrue(state.fee.isNotEmpty())
            assertTrue(state.fee != feeBefore)
            assertFalse(state.feeLoading)
            assertTrue(state.reviewEnabled)

            transferAmountViewModel.onConfirmClick()
            advanceUntilIdle()

            assertEquals(2, sentWithFee.size)
            assertEquals(0, sentWithFee[0].compareTo(networkFee))
            assertEquals(0, sentWithFee[1].compareTo(newFee))
            transferAmountViewModel.openSendStatusDetails()
            verify { assetsRouter.showTxResult(txHash, TransactionScreen.SEND) }
        }

    @Test
    fun `after a changed fee nothing can be confirmed until a new fee is known`() = runTest {
        readyToConfirm()
        var attempts = 0
        coEvery {
            assetsInteractor.observeTransfer(recipientId, any(), any(), any(), WALLET_ID, false)
        } answers {
            attempts += 1
            throw feeChanged()
        }
        // The new fee cannot be read right now.
        coEvery {
            assetsInteractor.calcTransactionFee(recipientId, any(), any(), any())
        } throws BoundedHttpTextException("BOUNDED_HTTP_IO")

        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()

        val state = transferAmountViewModel.sendState.value
        // The fee that is no longer valid is not left on screen.
        assertEquals("", state.fee)
        assertFalse(state.reviewEnabled)
        assertFalse(state.feeLoading)
        assertEquals(NetworkFeeUnavailable.NETWORK_UNREACHABLE, state.feeUnavailable)

        // A further Confirm does not send the stale fee again.
        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()
        assertEquals(1, attempts)
    }

    @Test
    fun `the same transfer still waiting needs a deliberate second confirmation`() = runTest {
        readyToConfirm()
        transferAnswers(false) { throw DuplicateWaitingTransactionException(txHash, 1L) }
        transferAnswers(true) { TransactionOutcome.Waiting("0x" + "cd".repeat(32), true) }

        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()

        val question = checkNotNull(transferAmountViewModel.confirmDialogLiveData.value)
        assertEquals("text-${R.string.tx_outcome_duplicate_title}", question.title)
        assertNull(transferAmountViewModel.transactionSuccessEvent.value)
        verify(exactly = 0) { assetsRouter.showTxResult(any(), any()) }

        question.onConfirm()
        advanceUntilIdle()
        verify { assetsRouter.showTxResult("0x" + "cd".repeat(32), TransactionScreen.SEND) }
    }

    @Test
    fun `a second tap on Confirm while the transfer is followed does nothing`() = runTest {
        readyToConfirm()
        val result = CompletableDeferred<TransactionOutcome>()
        var started = 0
        coEvery {
            assetsInteractor.observeTransfer(recipientId, any(), any(), any(), WALLET_ID, false)
        } coAnswers {
            started += 1
            // What the duplicate guard answers a second request while the first is followed.
            if (started > 1) throw DuplicateWaitingTransactionException(txHash, 1L)
            result.await()
        }

        transferAmountViewModel.onConfirmClick()
        runCurrent()
        // The button is still clickable while its progress mark fades in.
        transferAmountViewModel.onConfirmClick()
        runCurrent()

        // Before: a second coroutine ran into the duplicate guard, cleared the progress mark
        // and asked "send again anyway?" about the transfer sent a moment ago.
        assertEquals(1, started)
        assertTrue(transferAmountViewModel.sendState.value.inProgress)
        assertNull(transferAmountViewModel.confirmDialogLiveData.value)

        result.complete(TransactionOutcome.Confirmed(txHash, "0xblock"))
        advanceUntilIdle()

        assertFalse(transferAmountViewModel.sendState.value.inProgress)
        transferAmountViewModel.openSendStatusDetails()
        verify(exactly = 1) { assetsRouter.showTxResult(txHash, TransactionScreen.SEND) }
        assertEquals(1, started)
    }

    @Test
    fun `Confirm works again after a transfer that did not reach the network`() = runTest {
        readyToConfirm()
        var attempts = 0
        transferAnswers(false) {
            attempts += 1
            if (attempts == 1) {
                TransactionOutcome.RefusedByNode(
                    txHash = txHash,
                    reason = TransactionNodeRefusal.NETWORK_BUSY,
                    nodeMessage = "Immediately Dropped",
                )
            } else {
                TransactionOutcome.Confirmed(txHash, "0xblock")
            }
        }

        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()
        verify(exactly = 0) { assetsRouter.showTxResult(any(), any()) }

        // "Please try again in a moment": the next Confirm is a new, deliberate request.
        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()

        assertEquals(2, attempts)
        transferAmountViewModel.openSendStatusDetails()
        verify(exactly = 1) { assetsRouter.showTxResult(txHash, TransactionScreen.SEND) }
    }

    @Test
    fun `a balance that is no longer enough is named and the balance is read again`() = runTest {
        every { resourceManager.getString(any()) } answers { "text-${firstArg<Int>()}" }
        every { assetsRouter.showTxResult(any(), any()) } returns true
        // The figures on the Send screen come from the local database.
        val balances = MutableStateFlow(
            listOf(TestAssets.xorAsset(BigDecimal.TEN), TestAssets.valAsset(BigDecimal.TEN))
        )
        initViewModel(
            balance = BigDecimal.TEN,
            initialSendAmount = BigDecimal.ONE.toPlainString(),
            assets = balances,
        )
        advanceUntilIdle()
        transferAmountViewModel.onScreenResumed()
        assertTrue(transferAmountViewModel.sendState.value.reviewEnabled)
        // The last check before transport reads the balance from the network: an earlier
        // transfer was included in the meantime and the funds are no longer there.
        transferAnswers(false) {
            throw IllegalStateException(
                "EXTRINSIC_PRE_TRANSPORT_VALIDATION_FAILED",
                IllegalStateException("SORA2_TRANSFER_XOR_BALANCE_INSUFFICIENT"),
            )
        }
        coEvery { assetsInteractor.updateBalanceVisibleAssets() } answers {
            balances.value = listOf(
                TestAssets.xorAsset(BigDecimal("0.5")),
                TestAssets.valAsset(BigDecimal.TEN),
            )
        }

        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()

        // Before: "This transaction couldn't be prepared ... Please try again", on every try.
        assertEquals(
            "text-${R.string.tx_outcome_not_sent_title}" to
                "text-${R.string.tx_outcome_not_sent_balance}",
            transferAmountViewModel.alertDialogLiveData.value,
        )
        coVerify(exactly = 1) { assetsInteractor.updateBalanceVisibleAssets() }
        // The balance on screen is the current one and the amount is checked against it.
        val state = transferAmountViewModel.sendState.value
        assertFalse(state.reviewEnabled)
        assertTrue(state.input?.error == true)
        assertEquals("text-${R.string.amount_error_no_funds}", state.input?.errorHint)
        assertFalse(state.inProgress)
        verify(exactly = 0) { assetsRouter.showTxResult(any(), any()) }
    }

    @Test
    fun `Confirm is not held back while the balance is read again`() = runTest {
        readyToConfirm()
        var attempts = 0
        transferAnswers(false) {
            attempts += 1
            throw IllegalStateException(
                "EXTRINSIC_PRE_TRANSPORT_VALIDATION_FAILED",
                IllegalStateException("SORA2_TRANSFER_XOR_BALANCE_INSUFFICIENT"),
            )
        }
        // The read of the balances takes as long as the network takes.
        val balancesRead = CompletableDeferred<Unit>()
        coEvery { assetsInteractor.updateBalanceVisibleAssets() } coAnswers {
            balancesRead.await()
        }

        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()
        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()

        // The second Confirm is answered (with the same notice) and not passed over in silence.
        assertEquals(2, attempts)
        balancesRead.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `a balance that cannot be read again after the notice does not end the app`() = runTest {
        readyToConfirm()
        transferAnswers(false) {
            throw IllegalStateException(
                "EXTRINSIC_PRE_TRANSPORT_VALIDATION_FAILED",
                IllegalStateException("SORA2_TRANSFER_ASSET_BALANCE_INSUFFICIENT"),
            )
        }
        coEvery { assetsInteractor.updateBalanceVisibleAssets() } throws
            BoundedHttpTextException("BOUNDED_HTTP_IO")

        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()

        assertEquals(
            "text-${R.string.tx_outcome_not_sent_title}" to
                "text-${R.string.tx_outcome_not_sent_balance}",
            transferAmountViewModel.alertDialogLiveData.value,
        )
        assertFalse(transferAmountViewModel.sendState.value.inProgress)
    }

    // --- the result arrives while the screen is not in front -------------------------------

    @Test
    fun `a confirmed receipt stays available on return and opens details only on request`() =
        runTest {
            readyToConfirm()
            transferAnswers(false) {
                // Home was pressed (or the phone locked) while the transfer was followed.
                transferAmountViewModel.onScreenPaused()
                TransactionOutcome.Confirmed(txHash, "0xblock")
            }

            transferAmountViewModel.onConfirmClick()
            advanceUntilIdle()

            // Before the fix the page was opened from the coroutine at this moment. With the
            // activity stopped that navigation is dropped, and with the PIN lock on top it
            // removes the PIN lock.
            verify(exactly = 0) { assetsRouter.showTxResult(any(), any()) }
            assertEquals(SendStatusStep.SUCCEEDED, transferAmountViewModel.sendState.value.status?.step)
            transferAmountViewModel.onScreenResumed()
            verify(exactly = 0) { assetsRouter.showTxResult(any(), any()) }
            transferAmountViewModel.openSendStatusDetails()

            verify(exactly = 1) { assetsRouter.showTxResult(txHash, TransactionScreen.SEND) }

            // Shown once: a later return to the front opens nothing more.
            transferAmountViewModel.onScreenPaused()
            transferAmountViewModel.onScreenResumed()
            verify(exactly = 1) { assetsRouter.showTxResult(any(), any()) }
        }

    @Test
    fun `a sent transfer cannot be confirmed a second time while its page has not opened`() =
        runTest {
            readyToConfirm()
            var sent = 0
            transferAnswers(false) {
                sent += 1
                transferAmountViewModel.onScreenPaused()
                TransactionOutcome.Confirmed(txHash, "0xblock")
            }

            transferAmountViewModel.onConfirmClick()
            advanceUntilIdle()

            // Before the fix Confirm was still on with the same fee. The first transfer is
            // final, so the duplicate question would not have been asked for the second one.
            val state = transferAmountViewModel.sendState.value
            assertFalse(state.reviewEnabled)
            assertFalse(state.inProgress)

            transferAmountViewModel.onConfirmClick()
            advanceUntilIdle()
            assertEquals(1, sent)

            // Editing the amount and getting a new fee does not bring Confirm back either.
            transferAmountViewModel.amountChanged(BigDecimal("2"))
            advanceUntilIdle()
            assertFalse(transferAmountViewModel.sendState.value.reviewEnabled)
            transferAmountViewModel.onConfirmClick()
            advanceUntilIdle()
            assertEquals(1, sent)
        }

    @Test
    fun `a result is kept while the PIN lock is on top and shown when the screen is back`() =
        runTest {
            readyToConfirm()
            // The router opens the page only when the send screen is the current destination.
            var pinLockOnTop = true
            every { assetsRouter.showTxResult(any(), any()) } answers { !pinLockOnTop }
            transferAnswers(false) {
                transferAmountViewModel.onScreenPaused()
                TransactionOutcome.Waiting(txHash, acceptedByNode = true)
            }

            transferAmountViewModel.onConfirmClick()
            advanceUntilIdle()

            // The app returns after more than five minutes: the activity resumes this screen
            // for a moment while the PIN lock is already the current destination.
            transferAmountViewModel.onScreenResumed()
            verify(exactly = 1) { assetsRouter.showTxResult(txHash, TransactionScreen.SEND) }
            assertFalse(transferAmountViewModel.sendState.value.reviewEnabled)
            transferAmountViewModel.onScreenPaused()

            // The PIN was entered and the PIN lock removed itself.
            pinLockOnTop = false
            transferAmountViewModel.onScreenResumed()
            verify(exactly = 2) { assetsRouter.showTxResult(txHash, TransactionScreen.SEND) }

            // Opened: nothing more is asked of the router.
            transferAmountViewModel.onScreenPaused()
            transferAmountViewModel.onScreenResumed()
            verify(exactly = 2) { assetsRouter.showTxResult(any(), any()) }
        }

    @Test
    fun `a failure that arrives in the background is explained and opens nothing`() = runTest {
        readyToConfirm()
        transferAnswers(false) {
            transferAmountViewModel.onScreenPaused()
            TransactionOutcome.RefusedByNode(
                txHash = txHash,
                reason = TransactionNodeRefusal.CANNOT_PAY_FEE,
                nodeMessage = "Inability to pay some fees (e.g. account balance too low)",
            )
        }

        transferAmountViewModel.onConfirmClick()
        advanceUntilIdle()
        transferAmountViewModel.onScreenResumed()

        // The dialog is held by the view model and delivered when the screen is shown again.
        assertEquals(
            "text-${R.string.tx_outcome_refused_title}" to
                "text-${R.string.tx_outcome_note_refused_fee}",
            transferAmountViewModel.alertDialogLiveData.value,
        )
        verify(exactly = 0) { assetsRouter.showTxResult(any(), any()) }
        // Nothing was sent, so Confirm is available again.
        assertNull(transferAmountViewModel.sendState.value.status)
        assertTrue(transferAmountViewModel.sendState.value.reviewEnabled)
    }

    @Test
    fun `select percent option with balance more than fee EXPECT amount value is set`() = runTest {
        initViewModel(BigDecimal.valueOf(4))
        advanceUntilIdle()
        transferAmountViewModel.optionSelected(75)
        advanceUntilIdle()
        val state = transferAmountViewModel.sendState
        assertTrue(state.value.input?.amount?.equalTo(BigDecimal.valueOf(3)) == true)
    }

    @Test
    fun `select percent option with balance less than fee EXPECT amount value is set`() = runTest {
        initViewModel(0.0001.toBigDecimal())
        advanceUntilIdle()
        transferAmountViewModel.optionSelected(75)
        advanceUntilIdle()
        val state = transferAmountViewModel.sendState
        assertTrue(state.value.input?.amount?.equalTo(BigDecimal.valueOf(0.000075)) == true)
    }

    @Test
    fun precisionRefreshExpiresTheReviewUntilAnExplicitNewQuote() = runTest {
        val xor = TestAssets.xorAsset(BigDecimal.TEN)
        val old = TestAssets.valAsset(BigDecimal.TEN).copy(token = TestTokens.valToken.copy(precision = 2))
        val fresh = old.copy(token = old.token.copy(precision = 3))
        val assets = MutableStateFlow(listOf(xor, old))
        initViewModel(BigDecimal.TEN, old.token.id, "1.250", assets)
        advanceUntilIdle()
        val vm = transferAmountViewModel
        assertTrue(vm.onReviewClick())
        assets.value = listOf(xor, fresh)
        advanceUntilIdle()
        assertFalse(vm.sendState.value.reviewEnabled)
        assertTrue(vm.sendState.value.fee.isEmpty())
        assertFalse(vm.sendState.value.feeLoading)
        assertFalse(vm.onReviewClick())
        vm.onConfirmClick()
        advanceUntilIdle()
        coVerify(exactly = 0) { assetsInteractor.observeTransfer(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { assetsInteractor.calcTransactionFee(recipientId, fresh.token, any(), WALLET_ID) }

        vm.onRetryFee()
        advanceUntilIdle()
        assertTrue(vm.onReviewClick())
        val shown = checkNotNull(vm.sendState.value.input?.amount)
        assertEquals(0, shown.compareTo(BigDecimal("1.25")))
        transferAnswers(false) { TransactionOutcome.Confirmed("txhash", "0xblock") }
        vm.onConfirmClick()
        advanceUntilIdle()
        coVerify(exactly = 1) { assetsInteractor.calcTransactionFee(recipientId, fresh.token, shown, WALLET_ID) }
        coVerify(exactly = 1) {
            assetsInteractor.observeTransfer(recipientId, fresh.token, shown, networkFee, WALLET_ID, false)
        }
    }

    @Test
    fun aLateQuoteCannotAuthorizeANewPrecision() = runTest {
        completeOldQuoteAfterPrecisionChange(restorePrecision = false)
    }

    @Test
    fun aLateQuoteCannotReviveWhenTheOriginalPrecisionReturns() = runTest {
        completeOldQuoteAfterPrecisionChange(restorePrecision = true)
    }

    private suspend fun kotlinx.coroutines.test.TestScope.completeOldQuoteAfterPrecisionChange(
        restorePrecision: Boolean,
    ) {
        val xor = TestAssets.xorAsset(BigDecimal.TEN)
        val old = TestAssets.valAsset(BigDecimal.TEN).copy(token = TestTokens.valToken.copy(precision = 2))
        val fresh = old.copy(token = old.token.copy(precision = 3))
        val assets = MutableStateFlow(listOf(xor, old))
        initViewModel(BigDecimal.TEN, old.token.id, "1", assets)
        advanceUntilIdle()
        val vm = transferAmountViewModel
        val amount = BigDecimal("1.25")
        val late = CompletableDeferred<BigDecimal>()
        // An edit starts a quote independently of the balance collector.
        coEvery { assetsInteractor.calcTransactionFee(recipientId, old.token, amount, WALLET_ID) } coAnswers {
            late.await()
        }
        vm.amountChanged(amount)
        advanceUntilIdle()
        coVerify(exactly = 1) { assetsInteractor.calcTransactionFee(recipientId, old.token, amount, WALLET_ID) }
        assertTrue(vm.sendState.value.feeLoading)

        assets.value = listOf(xor, fresh)
        advanceUntilIdle()
        assertEquals(3, vm.sendState.value.input?.token?.precision)
        if (restorePrecision) {
            assets.value = listOf(xor, old)
            advanceUntilIdle()
            assertEquals(2, vm.sendState.value.input?.token?.precision)
        }
        late.complete(BigDecimal("0.09"))
        advanceUntilIdle()
        assertEquals(amount, vm.sendState.value.input?.amount)
        assertEquals(NetworkFeeUnavailable.OTHER, vm.sendState.value.feeUnavailable)
        assertFalse(vm.sendState.value.feeLoading)
        assertTrue(vm.sendState.value.fee.isEmpty())
        assertFalse(vm.onReviewClick())
        vm.onConfirmClick()
        advanceUntilIdle()
        coVerify(exactly = 0) { assetsInteractor.observeTransfer(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun aDuplicatePromptCannotAuthorizeTheSameAmountAtANewPrecision() = runTest {
        every { resourceManager.getString(any()) } answers { "text-${firstArg<Int>()}" }
        val xor = TestAssets.xorAsset(BigDecimal.TEN)
        val old = TestAssets.valAsset(BigDecimal.TEN).copy(token = TestTokens.valToken.copy(precision = 2))
        val fresh = old.copy(token = old.token.copy(precision = 3))
        val assets = MutableStateFlow(listOf(xor, old))
        initViewModel(BigDecimal.TEN, old.token.id, "1.25", assets)
        advanceUntilIdle()
        val vm = transferAmountViewModel
        transferAnswers(false) { throw DuplicateWaitingTransactionException(txHash, 1L) }
        transferAnswers(true) { TransactionOutcome.Confirmed(txHash, "0xblock") }
        assertTrue(vm.onReviewClick())
        vm.onConfirmClick()
        advanceUntilIdle()
        val oldPrompt = checkNotNull(vm.confirmDialogLiveData.value)

        assets.value = listOf(xor, fresh)
        advanceUntilIdle()
        assertFalse(vm.onReviewClick())
        vm.onRetryFee()
        advanceUntilIdle()
        assertTrue(vm.onReviewClick())
        oldPrompt.onConfirm()
        advanceUntilIdle()
        coVerify(exactly = 0) { assetsInteractor.observeTransfer(any(), any(), any(), any(), any(), true) }

        vm.onConfirmClick()
        advanceUntilIdle()
        val freshPrompt = checkNotNull(vm.confirmDialogLiveData.value)
        assertTrue(freshPrompt !== oldPrompt)
        freshPrompt.onConfirm()
        advanceUntilIdle()
        coVerify(exactly = 1) {
            assetsInteractor.observeTransfer(recipientId, fresh.token, BigDecimal("1.25"), networkFee, WALLET_ID, true)
        }
    }

    @Test
    fun aMissingTokenCannotHideAPrecisionChangeWhenItReturns() = runTest {
        val xor = TestAssets.xorAsset(BigDecimal.TEN)
        val old = TestAssets.valAsset(BigDecimal.TEN).copy(token = TestTokens.valToken.copy(precision = 3))
        val assets = MutableStateFlow(listOf(xor, old))
        initViewModel(BigDecimal.TEN, old.token.id, "1.250", assets)
        advanceUntilIdle()
        val vm = transferAmountViewModel
        assertTrue(vm.onReviewClick())
        assets.value = listOf(xor)
        advanceUntilIdle()
        assertNull(vm.sendState.value.input)
        assets.value = listOf(xor, old.copy(token = old.token.copy(precision = 2)))
        advanceUntilIdle()
        assertFalse(vm.sendState.value.reviewEnabled)
        assertEquals(NetworkFeeUnavailable.OTHER, vm.sendState.value.feeUnavailable)
        assertEquals(BigDecimal("1.25"), vm.sendState.value.input?.amount)
        vm.amountChanged(BigDecimal("1.20"))
        advanceUntilIdle()
        assertTrue(vm.onReviewClick())
    }

    @Test
    fun balanceRefreshAfterPrecisionChangeKeepsThePendingEditedAmount() = runTest {
        val xor = TestAssets.xorAsset(BigDecimal.TEN)
        val old = TestAssets.valAsset(BigDecimal.TEN).copy(token = TestTokens.valToken.copy(precision = 2))
        val fresh = old.copy(token = old.token.copy(precision = 3))
        val assets = MutableStateFlow(listOf(xor, old))
        initViewModel(BigDecimal.TEN, old.token.id, "1.25", assets)
        advanceUntilIdle()
        val vm = transferAmountViewModel
        assets.value = listOf(xor, fresh)
        advanceUntilIdle()
        assertFalse(vm.onReviewClick())

        val edited = BigDecimal("1.251")
        vm.amountChanged(edited)
        runCurrent()
        // The balance changes before the debounced fee request starts.
        assets.value = listOf(xor, TestAssets.valAsset(BigDecimal("7")).copy(token = fresh.token))
        advanceUntilIdle()
        assertTrue(vm.onReviewClick())
        assertEquals(edited, vm.sendState.value.input?.amount)
        coVerify(exactly = 1) { assetsInteractor.calcTransactionFee(recipientId, fresh.token, edited, WALLET_ID) }
    }

    @Test
    fun aBalanceChangeAtTheSamePrecisionKeepsTheOriginalReview() = runTest {
        val xor = TestAssets.xorAsset(BigDecimal.TEN)
        val selected = TestAssets.valAsset(BigDecimal.TEN).copy(token = TestTokens.valToken.copy(precision = 2))
        val assets = MutableStateFlow(listOf(xor, selected))
        initViewModel(BigDecimal.TEN, selected.token.id, "1.25", assets)
        advanceUntilIdle()
        val vm = transferAmountViewModel
        assertTrue(vm.onReviewClick())
        assets.value = listOf(xor, TestAssets.valAsset(BigDecimal("7")).copy(token = selected.token))
        advanceUntilIdle()
        assertTrue(vm.onReviewClick())
        coVerify(exactly = 1) { assetsInteractor.calcTransactionFee(recipientId, selected.token, any(), WALLET_ID) }
    }

    @Test
    fun switchingTokensRejectsExcessPrecisionUntilCorrected() = runTest {
        every { resourceManager.getString(R.string.hashi_bridge_error_decimals) } returns "Use up to %d decimals"
        val selected = TestAssets.valAsset(BigDecimal.TEN).copy(token = TestTokens.valToken.copy(precision = 2))
        val assets = MutableStateFlow(listOf(TestAssets.xorAsset(BigDecimal.TEN), selected))
        initViewModel(BigDecimal.TEN, assets = assets)
        advanceUntilIdle()
        val vm = transferAmountViewModel
        val draft = BigDecimal("1.234567890123456789")
        vm.amountChanged(draft)
        // The previous token's debounced fee request has not started yet.
        vm.onTokenChange(selected.token.id)
        advanceUntilIdle()
        assets.value = listOf(TestAssets.xorAsset(BigDecimal.ONE), selected)
        advanceUntilIdle()
        val invalid = vm.sendState.value
        assertFalse(invalid.reviewEnabled)
        assertFalse(invalid.feeLoading)
        assertNull(invalid.input?.amount)
        assertEquals("Use up to 2 decimals", invalid.input?.errorHint)
        vm.onReviewClick()
        vm.onConfirmClick()
        advanceUntilIdle()
        coVerify(exactly = 0) { assetsInteractor.calcTransactionFee(recipientId, selected.token, draft, WALLET_ID) }
        coVerify(exactly = 0) { assetsInteractor.observeTransfer(any(), any(), any(), any(), any(), any()) }

        vm.amountChanged(BigDecimal("1.23"))
        advanceUntilIdle()
        assertTrue(vm.sendState.value.reviewEnabled)
        assertFalse(vm.sendState.value.input!!.error)
        assertEquals(BigDecimal("1.23"), vm.sendState.value.input?.amount)
    }

    @Test
    fun switchingTokensOnlyDropsTrailingZeroesAndSendsTheExactReviewedAmount() = runTest {
        val selected = TestAssets.valAsset(BigDecimal.TEN).copy(token = TestTokens.valToken.copy(precision = 2))
        initViewModel(
            BigDecimal.TEN,
            initialSendAmount = "1.230000000000000000",
            assets = flowOf(listOf(TestAssets.xorAsset(BigDecimal.TEN), selected)),
        )
        advanceUntilIdle()
        val vm = transferAmountViewModel
        vm.onTokenChange(selected.token.id)
        advanceUntilIdle()
        assertTrue(vm.sendState.value.reviewEnabled)
        vm.onReviewClick()
        assertEquals(BigDecimal("1.23"), vm.sendState.value.input?.amount)
        assertEquals("1.23 VAL", vm.sendState.value.amountText.replace(',', '.'))
        transferAnswers(false) { TransactionOutcome.Confirmed("txhash", "0xblock") }
        vm.onConfirmClick()
        advanceUntilIdle()
        coVerify(exactly = 1) {
            assetsInteractor.observeTransfer(recipientId, selected.token, BigDecimal("1.23"), networkFee, WALLET_ID, false)
        }
    }

    @Test
    fun prefilledAmountsCannotBypassTokenPrecision() = runTest {
        every { resourceManager.getString(R.string.hashi_bridge_error_decimals) } returns "Use up to %d decimals"
        initViewModel(BigDecimal.TEN, initialSendAmount = "1.0000000000000000001")
        advanceUntilIdle()
        val state = transferAmountViewModel.sendState.value
        assertFalse(state.reviewEnabled)
        assertEquals("Use up to 18 decimals", state.input?.errorHint)
        assertNull(state.input?.amount)
    }

    private fun initViewModel(
        balance: BigDecimal,
        firstTokenId: String? = null,
        initialSendAmount: String? = null,
        assets: Flow<List<Asset>> = flowOf(
            listOf(
                TestAssets.xorAsset(balance),
                TestAssets.valAsset(balance),
                TestAssets.pswapAsset(balance),
            )
        ),
        notListed: Flow<List<Asset>> = flowOf(emptyList()),
    ) {
        every { assetsInteractor.subscribeAssetsActiveOfCurAccount() } returns assets
        every { assetsInteractor.subscribeAssetsNotListedOfCurAccount() } returns notListed
        transferAmountViewModel = TransferAmountViewModel(
            interactor = assetsInteractor,
            walletRouter = walletRouter,
            assetsRouter = assetsRouter,
            numbersFormatter = NumbersFormatter(),
            clipboardManager = clipboardManager,
            resourceManager = resourceManager,
            avatarGenerator = avatarGenerator,
            recipientBook = recipientBook,
            qrCodeInteractor = qrCodeInteractor,
            otherNetworks = otherNetworks,
            sendSound = sendSound,
            initialRecipientId = recipientId,
            assetId = firstTokenId ?: TestTokens.xorToken.id,
            initialSendAmount = initialSendAmount,
            anyNetwork = false,
        )
    }

    @Test
    fun selectingTheCurrentTokenKeepsTheDraftAndFee() = runTest {
        initViewModel(BigDecimal("20"), firstTokenId = TestTokens.xorToken.id)
        advanceUntilIdle()
        transferAmountViewModel.amountChanged(BigDecimal.ONE)
        advanceUntilIdle()
        val draft = transferAmountViewModel.sendState.value
        assertTrue(draft.reviewEnabled)
        transferAmountViewModel.onTokenChange(TestTokens.xorToken.id)
        advanceUntilIdle()
        assertEquals(draft, transferAmountViewModel.sendState.value)
        coVerify(exactly = 1) { assetsInteractor.calcTransactionFee(recipientId, TestTokens.xorToken, BigDecimal.ONE, WALLET_ID) }
    }

    @Test
    fun switchingFromXorRechecksTheReminderForTheFeeAlone() = runTest {
        initViewModel(BigDecimal("20"), firstTokenId = TestTokens.xorToken.id)
        advanceUntilIdle()
        transferAmountViewModel.amountChanged(BigDecimal.ONE)
        advanceUntilIdle()
        assertTrue(transferAmountViewModel.sendState.value.reviewEnabled)
        coVerify { assetsInteractor.calcTransactionFee(recipientId, TestTokens.xorToken, BigDecimal.ONE, WALLET_ID) }
        coVerify(exactly = 1) { assetsInteractor.isNotEnoughXorLeftAfterTransaction(networkFee, BigDecimal.ONE) }

        transferAmountViewModel.onTokenChange(TestTokens.valToken.id)
        advanceUntilIdle()
        coVerify(exactly = 1) { assetsInteractor.isNotEnoughXorLeftAfterTransaction(networkFee, null) }
        transferAmountViewModel.amountChanged(BigDecimal.TEN)
        advanceUntilIdle()
        assertTrue(transferAmountViewModel.sendState.value.reviewEnabled)
        coVerify(exactly = 2) { assetsInteractor.isNotEnoughXorLeftAfterTransaction(networkFee, null) }
    }

    @Test
    fun switchingToXorRechecksTheReminderForTheAmountAndFee() = runTest {
        initViewModel(BigDecimal("20"), firstTokenId = TestAssets.pswapAsset().token.id)
        advanceUntilIdle()
        transferAmountViewModel.amountChanged(BigDecimal.ONE)
        advanceUntilIdle()
        assertTrue(transferAmountViewModel.sendState.value.reviewEnabled)
        coVerify(exactly = 1) { assetsInteractor.isNotEnoughXorLeftAfterTransaction(networkFee, null) }

        transferAmountViewModel.onTokenChange(TestTokens.xorToken.id)
        advanceUntilIdle()
        coVerify(exactly = 1) { assetsInteractor.isNotEnoughXorLeftAfterTransaction(networkFee, BigDecimal.ONE) }
        transferAmountViewModel.amountChanged(BigDecimal.TEN)
        advanceUntilIdle()
        assertTrue(transferAmountViewModel.sendState.value.reviewEnabled)
        coVerify(exactly = 1) { assetsInteractor.isNotEnoughXorLeftAfterTransaction(networkFee, BigDecimal.TEN) }
    }

    @Test
    fun anUnfundedTransferShowsTheBlockingErrorWithoutANextFeeReminder() = runTest {
        initViewModel(BigDecimal.ZERO)
        advanceUntilIdle()
        transferAmountViewModel.amountChanged(BigDecimal.ONE)
        advanceUntilIdle()
        for (token in listOf(TestTokens.xorToken, TestTokens.valToken)) {
            transferAmountViewModel.onTokenChange(token.id)
            advanceUntilIdle()
            val state = transferAmountViewModel.sendState.value
            assertTrue(state.input!!.error)
            assertFalse(state.reviewEnabled)
            assertFalse(state.shouldTransactionReminderInsufficientWarningBeShown)
        }
        coVerify(exactly = 0) { assetsInteractor.isNotEnoughXorLeftAfterTransaction(any(), any()) }
    }

    // --- audit A5: nothing on the Send screen may leave viewModelScope uncaught ---------------

    @Test
    fun `a failed local read while an amount is entered does not end the app`() = runTest {
        // The XOR reminder reads the account's XOR row; that read can fail.
        coEvery {
            assetsInteractor.isNotEnoughXorLeftAfterTransaction(any(), any())
        } throws NoSuchElementException("0x0200 not found")

        initViewModel(BigDecimal.TEN, firstTokenId = PolkaswapTestData.XOR_ASSET.token.id)
        advanceUntilIdle()
        transferAmountViewModel.amountChanged(BigDecimal.ONE)
        advanceUntilIdle()

        // runTest reports an exception that left viewModelScope; before, this test failed here.
        coVerify { assetsInteractor.isNotEnoughXorLeftAfterTransaction(any(), any()) }
        // The collector is still alive: the next amount is processed as well.
        transferAmountViewModel.amountChanged(BigDecimal("2"))
        advanceUntilIdle()
        coVerify {
            assetsInteractor.calcTransactionFee(
                recipientId,
                TestTokens.xorToken,
                BigDecimal("2"),
                WALLET_ID,
            )
        }
    }

    @Test
    fun `an account that cannot be read while the balances arrive does not end the app`() =
        runTest {
            // No selected account is known yet when the balances arrive, and reading it fails.
            every { assetsInteractor.flowCurSoraAccount() } returns kotlinx.coroutines.flow.emptyFlow()
            coEvery { assetsInteractor.getCurSoraAccount() } throws
                IllegalArgumentException("Required value was null.")

            initViewModel(BigDecimal.TEN)
            advanceUntilIdle()

            assertFalse(transferAmountViewModel.sendState.value.reviewEnabled)
        }

    @Test
    fun `fee preview request is bound to wallet recipient token precision amount and revision`() {
        val request = Sora2TransferFeePreviewRequest(
            revision = 7L,
            walletId = WALLET_ID,
            recipientId = recipientId,
            tokenId = TestTokens.xorToken.id,
            precision = 2,
            amount = BigDecimal("1.00"),
        )

        assertTrue(
            request.matches(
                currentRevision = 7L,
                currentWalletId = WALLET_ID,
                currentRecipientId = recipientId,
                currentTokenId = TestTokens.xorToken.id,
                currentPrecision = 2,
                currentAmount = BigDecimal.ONE,
            )
        )
        assertFalse(
            request.matches(
                currentRevision = 7L,
                currentWalletId = WALLET_ID,
                currentRecipientId = recipientId,
                currentTokenId = TestTokens.xorToken.id,
                currentPrecision = 3,
                currentAmount = BigDecimal.ONE,
            )
        )
        assertFalse(
            request.matches(
                currentRevision = 8L,
                currentWalletId = WALLET_ID,
                currentRecipientId = recipientId,
                currentTokenId = TestTokens.xorToken.id,
                currentPrecision = 2,
                currentAmount = BigDecimal.ONE,
            )
        )
        assertFalse(
            request.matches(
                currentRevision = 7L,
                currentWalletId = "another-wallet",
                currentRecipientId = recipientId,
                currentTokenId = TestTokens.xorToken.id,
                currentPrecision = 2,
                currentAmount = BigDecimal.ONE,
            )
        )
        assertFalse(
            request.matches(
                currentRevision = 7L,
                currentWalletId = WALLET_ID,
                currentRecipientId = "another-recipient",
                currentTokenId = TestTokens.xorToken.id,
                currentPrecision = 2,
                currentAmount = BigDecimal.ONE,
            )
        )
    }

    private companion object {
        const val WALLET_ID = "wallet-id"
    }
}
