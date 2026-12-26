package jp.co.soramitsu.feature_wallet_impl.presentation.cardshub

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.math.BigDecimal
import jp.co.soramitsu.common.nexus.WalletNetworkAction
import jp.co.soramitsu.common.nexus.WalletNetworkChoice
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientModel
import jp.co.soramitsu.feature_assets_api.presentation.OtherNetworkSend
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPortfolioBalance
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Send screen gets from the wallet home under it, and what it gets without one. */
@OptIn(ExperimentalCoroutinesApi::class)
class NexusSendsTest {
    private val row = NexusPortfolioBalance(
        walletId = "wallet", networkId = WalletNetworkId.TAIRA, networkName = "Taira Testnet", isTestnet = true,
        address = "test-own", xorQuantity = "5", assetDefinitionId = "xor", explorerBaseUrl = "https://example.invalid",
        sendAvailable = true, pendingTransactions = emptyList(), confirmedTransfers = emptyList(),
        historyErrorCode = null, errorCode = null,
    )
    private val choice = mockk<WalletNetworkChoice>()
    private val sending = MutableStateFlow(NexusSendUiState())
    private val recipient = mockk<SendRecipientModel>(relaxed = true)
    private val hub = mockk<CardsHubViewModel>(relaxed = true) {
        every { nexusSend } returns sending
        every { sendNetworks } returns MutableStateFlow(listOf(choice))
        every { networkChoices(WalletNetworkAction.SEND) } returns listOf(choice)
        every { nexusRecipient } returns recipient
        every { nexusRow(any()) } answers { row.takeIf { firstArg<WalletNetworkId>() == it.networkId } }
        every { openNexusSend(row, true) } answers { sending.value = NexusSendUiState(visible = true, network = row, onSendScreen = true) }
    }
    private val sends = NexusSends()

    @Test fun `without a home there is nothing to choose and nothing opens`() = runTest {
        val networks = mutableListOf<List<WalletNetworkChoice>>()
        val shown = mutableListOf<OtherNetworkSend?>()
        val jobs = listOf(
            launch(UnconfinedTestDispatcher(testScheduler)) { sends.networks.collect { networks += it } },
            launch(UnconfinedTestDispatcher(testScheduler)) { sends.current.collect { shown += it } },
        )
        assertTrue(sends.choices().isEmpty())
        assertFalse(sends.open(WalletNetworkId.TAIRA))
        assertFalse(sends.beginScan())
        sends.back(); sends.close(); sends.leave(); sends.finishScan("x", false)
        assertEquals(listOf(emptyList<WalletNetworkChoice>()), networks)
        assertEquals(listOf<OtherNetworkSend?>(null), shown)
        // The home arrives, lends what it has, and takes it back when it is gone.
        sends.attach(hub)
        assertEquals(listOf(choice), networks.last())
        assertEquals(listOf(choice), sends.choices())
        assertTrue(sends.open(WalletNetworkId.TAIRA))
        assertEquals(WalletNetworkId.TAIRA, shown.last()?.network)
        sends.detach(mockk())
        assertEquals("another home's end is not this one's", listOf(choice), sends.choices())
        sends.detach(hub)
        assertTrue(sends.choices().isEmpty())
        assertEquals(null, shown.last())
        jobs.forEach { it.cancel() }
    }

    @Test fun `a form opens with what was entered, the recipient read as if it had been pasted there`() {
        sends.attach(hub)
        assertTrue(sends.open(WalletNetworkId.TAIRA, recipient = "test-friend", amount = BigDecimal("2.500")))
        verify(exactly = 1) { hub.openNexusSend(row, true); hub.setNexusAmount("2.5"); recipient.paste("test-friend") }
        verify(exactly = 0) { hub.setNexusRecipient(any()) }
    }

    @Test fun `an amount that this network cannot hold exactly is not taken over`() {
        sends.attach(hub)
        for (amount in listOf("0", "-1", "0.0000000001")) assertTrue(sends.open(WalletNetworkId.TAIRA, amount = BigDecimal(amount)))
        verify(exactly = 0) { hub.setNexusAmount(any()) }
        assertTrue(sends.open(WalletNetworkId.TAIRA, amount = BigDecimal("0.123456789")))
        assertTrue(sends.open(WalletNetworkId.TAIRA, amount = BigDecimal("1E+3")))
        verify(exactly = 1) { hub.setNexusAmount("0.123456789"); hub.setNexusAmount("1000") }
    }

    @Test fun `a network the wallet does not have, or that the home refuses to open, is not opened`() {
        sends.attach(hub)
        assertFalse(sends.open(WalletNetworkId.MINAMOTO))
        // A transfer is on its way: the home opens nothing new.
        every { hub.openNexusSend(row, true) } returns Unit
        assertFalse(sends.open(WalletNetworkId.TAIRA, recipient = "test-friend", amount = BigDecimal.ONE))
        verify(exactly = 0) { hub.setNexusAmount(any()); recipient.paste(any()) }
    }

    @Test fun `back, close, leaving and the scanner are the home's own`() {
        every { hub.beginNexusRecipientScan() } returns true
        sends.attach(hub)
        sends.back(); sends.close(); sends.leave()
        assertTrue(sends.beginScan())
        sends.finishScan("scanned", true)
        verify(exactly = 1) {
            hub.nexusSendBack(); hub.closeNexusSend(); hub.leaveSendScreen(); hub.finishNexusRecipientScan("scanned", true)
        }
    }
}
