package jp.co.soramitsu.feature_wallet_impl.presentation.cardshub

import io.mockk.mockk
import jp.co.soramitsu.common.nexus.NexusTransferHistoryItem
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendButton
import jp.co.soramitsu.feature_assets_api.presentation.OtherNetworkSend
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPendingTransaction
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPortfolioBalance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a network's Send form says, from the state of its send alone. */
class NexusSendFormTest {
    private val row = NexusPortfolioBalance(
        walletId = "wallet", networkId = WalletNetworkId.TAIRA, networkName = "Taira Testnet", isTestnet = true,
        address = "test-own", xorQuantity = "5", assetDefinitionId = "xor", explorerBaseUrl = "https://example.invalid",
        sendAvailable = true, pendingTransactions = emptyList(), confirmedTransfers = emptyList(),
        historyErrorCode = null, errorCode = null,
    )
    private val ready = NexusSendUiState(visible = true, network = row, recipient = "test-friend", amount = "2")
    private fun on(change: NexusPortfolioBalance.() -> NexusPortfolioBalance) = ready.copy(network = row.change())

    @Test fun `the checks behind the form are running, passed, failed or final`() {
        assertEquals(NexusSendChecks.READY, ready.checks())
        assertEquals(NexusSendChecks.CHECKING, ready.copy(network = null).checks())
        assertEquals(NexusSendChecks.CHECKING, on { copy(sendAvailable = false, sendChecking = true) }.checks())
        assertEquals(NexusSendChecks.FAILED, on { copy(sendAvailable = false, xorQuantity = null, errorCode = "NEXUS_BALANCE_UNAVAILABLE") }.checks())
        assertEquals(NexusSendChecks.UNAVAILABLE, on { copy(sendAvailable = false) }.checks())
        // Retry is a check that is running, whatever the row still says.
        assertEquals(NexusSendChecks.CHECKING, on { copy(sendAvailable = false, errorCode = "X") }.copy(rechecking = true).checks())
    }

    @Test fun `the button checks first, then names what is missing, then reviews`() {
        assertEquals(SendButton.Checking, on { copy(sendAvailable = false, sendChecking = true) }.copy(recipient = "", amount = "").button())
        assertEquals(SendButton.Checking, ready.copy(preparing = true).button())
        val missing = on { copy(sendAvailable = false, xorQuantity = null, errorCode = "NEXUS_BALANCE_UNAVAILABLE") }
        assertEquals(SendButton.BalanceUnavailable, missing.copy(recipient = "", amount = "").button())
        assertEquals(SendButton.Checking, missing.copy(rechecking = true).button())
        assertEquals(SendButton.EnterRecipient, ready.copy(recipient = "", amount = "").button())
        assertEquals(SendButton.EnterAmount, ready.copy(amount = "").button())
        assertEquals(SendButton.EnterAmount, ready.copy(amount = "0").button())
        assertEquals(SendButton.NotEnough("XOR"), ready.copy(amount = "5.000000001").button())
        assertEquals(SendButton.BalanceUnavailable, on { copy(sendAvailable = false, xorQuantity = null, errorCode = "X") }.button())
        assertEquals(SendButton.Review(true), ready.button())
        assertEquals(SendButton.Review(true), ready.copy(amount = "5").button())
    }

    @Test fun `nothing can be reviewed while Send is not allowed or an earlier transfer is unresolved`() {
        assertEquals(SendButton.Review(false), on { copy(sendAvailable = false) }.button())
        assertEquals(SendButton.Review(false), on { copy(sendAvailable = false, errorCode = "NEXUS_PENDING_RECOVERY_REQUIRED") }.button())
        assertEquals(SendButton.Review(false), ready.copy(errorCode = "NEXUS_PENDING_RECOVERY_REQUIRED").button())
        assertEquals(SendButton.Review(false), ready.copy(submissionNeedsCheck = true).button())
    }

    @Test fun `a draft is open until it is reviewed, sent or has to be checked`() {
        assertTrue(ready.draftIsOpen())
        assertTrue("the exact fee is read for it", ready.copy(preparing = true).draftIsOpen())
        for (closed in listOf(ready.copy(visible = false), ready.copy(submitting = true), ready.copy(prepared = mockk()),
            ready.copy(result = mockk()), ready.copy(submissionNeedsCheck = true))) assertFalse(closed.draftIsOpen())
    }

    @Test fun `the Send screen is told its own send only, and at which step it is`() {
        assertNull(ready.forSendScreen())
        assertNull(ready.copy(onSendScreen = true, visible = false).forSendScreen())
        val shown = ready.copy(onSendScreen = true)
        assertEquals(OtherNetworkSend(WalletNetworkId.TAIRA, OtherNetworkSend.Step.FORM, "2".toBigDecimal(), false), shown.forSendScreen())
        assertNull(shown.copy(amount = "").forSendScreen()!!.amount)
        assertTrue(shown.copy(preparing = true).forSendScreen()!!.busy)
        assertEquals(OtherNetworkSend.Step.REVIEW, shown.copy(prepared = mockk()).forSendScreen()!!.step)
        assertTrue(shown.copy(prepared = mockk(), submitting = true).forSendScreen()!!.busy)
        assertEquals(OtherNetworkSend.Step.RESULT, shown.copy(result = mockk()).forSendScreen()!!.step)
    }

    @Test fun `recents are whom this wallet sent to, newest first, and never who sent to it`() {
        fun transfer(sender: String, receiver: String) = NexusTransferHistoryItem("ab".repeat(32), 1L, "1", sender, receiver)
        val history = row.copy(
            pendingTransactions = listOf(NexusPendingTransaction("local", null, "xor", "1", "test-newest", "SUBMITTED", false)),
            confirmedTransfers = listOf(
                transfer("test-own", "test-friend"),
                // A look-alike that only sent dust to this wallet.
                transfer("test-fr1end", "test-own"),
                transfer("test-own", "test-shop"),
                transfer("test-own", "test-friend"),
                transfer("test-own", "test-own"),
            ),
        )
        assertEquals(listOf("test-newest", "test-friend", "test-shop"), history.sentTo())
        assertTrue(row.sentTo().isEmpty())
    }
}
