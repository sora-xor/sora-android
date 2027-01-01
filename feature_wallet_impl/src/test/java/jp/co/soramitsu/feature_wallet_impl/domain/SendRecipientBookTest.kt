package jp.co.soramitsu.feature_wallet_impl.domain

import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.common.nexus.IrohaAddressCodec
import jp.co.soramitsu.common.nexus.NexusDerivationProfiles
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientRow
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.core_db.model.NetworkAccountLocal
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import jp.co.soramitsu.feature_blockexplorer_api.data.TransactionHistoryRepository
import jp.co.soramitsu.sora.substrate.runtime.RuntimeManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Whom Send offers: the phone's other wallets with their names, then whom this one has sent to. */
class SendRecipientBookTest {
    private val users = mockk<UserRepository>()
    private val database = mockk<AppDatabase>()
    private val history = mockk<TransactionHistoryRepository>()
    private val runtime = mockk<RuntimeManager>()
    private val book = SendRecipientBookImpl(users, database, history, runtime)

    private fun nexus(byte: Int, taira: Boolean = true) = IrohaAddressCodec.encode(
        ByteArray(32) { byte.toByte() },
        (if (taira) NexusDerivationProfiles.taira else NexusDerivationProfiles.minamoto).chainDiscriminant,
    )
    private fun row(wallet: String, address: String, network: WalletNetworkId = WalletNetworkId.TAIRA, enabled: Boolean = true) =
        NetworkAccountLocal(wallet, network.wireId, "00", address, "", 1, enabled)

    @Before fun setUp() {
        mockkObject(WalletDiagnostics)
        every { WalletDiagnostics.recordException(any()) } just Runs
        every { runtime.isAddressOk(any()) } answers { firstArg<String>().startsWith("cn") }
        coEvery { users.soraAccountsList() } returns
            listOf(SoraAccount("cnMain", "Main"), SoraAccount("cnSavings", "Savings"), SoraAccount("cnNameless", ""))
        coEvery { history.getContacts("cnMain", "") } returns linkedSetOf("cnFriend", "cnSavings", "cnMain", "0xEthereum", "cnShop")
        coEvery { database.walletIdentityDao().getAllNetworkAccounts() } returns listOf(
            row("cnMain", nexus(1)), row("cnSavings", nexus(2)), row("cnNameless", nexus(3), enabled = false),
            row("cnSavings", nexus(2, taira = false), WalletNetworkId.MINAMOTO),
        )
    }
    @After fun tearDown() = unmockkObject(WalletDiagnostics)

    @Test fun `on SORA2 the other wallets come first with their names, then the addresses sent to`() = runTest {
        assertEquals(
            listOf(SendRecipientRow("cnSavings", "Savings"), SendRecipientRow("cnNameless"), SendRecipientRow("cnFriend"), SendRecipientRow("cnShop")),
            book.suggestions(WalletNetworkId.SORA2, "cnMain"),
        )
    }

    @Test fun `the selected wallet is never offered, whatever the history says`() = runTest {
        assertTrue(book.suggestions(WalletNetworkId.SORA2, "cnMain").none { it.address == "cnMain" })
        coEvery { history.getContacts("cnSavings", "") } returns setOf("cnSavings")
        assertTrue(book.suggestions(WalletNetworkId.SORA2, "cnSavings").none { it.address == "cnSavings" })
    }

    @Test fun `on Taira it is the other wallets' own enabled Taira addresses, then whom this one sent to there`() = runTest {
        val friend = nexus(9)
        assertEquals(
            listOf(SendRecipientRow(nexus(2), "Savings"), SendRecipientRow(friend)),
            book.suggestions(WalletNetworkId.TAIRA, "cnMain", listOf(friend, nexus(2), nexus(7, taira = false), "not an address")),
        )
        // SORA2's history says nothing about Taira and is not read for it.
        coVerify(exactly = 0) { history.getContacts(any(), any()) }
    }

    @Test fun `the selected wallet's network address is excluded from recents as well as other wallets`() = runTest {
        val rows = book.suggestions(WalletNetworkId.TAIRA, "cnMain", listOf(nexus(1), nexus(9)))
        assertEquals(listOf(SendRecipientRow(nexus(2), "Savings"), SendRecipientRow(nexus(9))), rows)
    }

    @Test fun `a part that cannot be read leaves the other part`() = runTest {
        coEvery { history.getContacts(any(), any()) } throws IllegalStateException("indexer down")
        assertEquals(listOf("cnSavings", "cnNameless"), book.suggestions(WalletNetworkId.SORA2, "cnMain").map { it.address })
        coEvery { users.soraAccountsList() } throws IllegalStateException("accounts busy")
        assertTrue(book.suggestions(WalletNetworkId.SORA2, "cnMain").isEmpty())
        verify(atLeast = 1) { WalletDiagnostics.recordException(any()) }
    }

    @Test fun `a cancelled read stays cancelled`() = runTest {
        coEvery { history.getContacts(any(), any()) } throws CancellationException("form closed")
        assertTrue(runCatching { book.suggestions(WalletNetworkId.SORA2, "cnMain") }.exceptionOrNull() is CancellationException)
    }

    @Test fun `an address counts only on its own network`() {
        assertTrue(book.isAddress(WalletNetworkId.SORA2, "cnFriend"))
        assertFalse(book.isAddress(WalletNetworkId.SORA2, nexus(1)))
        assertTrue(book.isAddress(WalletNetworkId.TAIRA, nexus(1)))
        assertFalse(book.isAddress(WalletNetworkId.TAIRA, nexus(1, taira = false)))
        assertTrue(book.isAddress(WalletNetworkId.MINAMOTO, nexus(1, taira = false)))
        assertFalse(book.isAddress(WalletNetworkId.TAIRA, "cnFriend"))
        // The last letter is part of the checksum: nothing shorter or mistyped passes.
        assertFalse(book.isAddress(WalletNetworkId.TAIRA, nexus(1).dropLast(1)))
        // The network no longer takes the address layout from before 2026-12-11, which Minamoto keeps.
        assertFalse(book.isAddress(WalletNetworkId.TAIRA, "test" + nexus(1, taira = false).removePrefix("sora")))
        assertFalse(book.isAddress(WalletNetworkId.TAIRA, ""))
    }
}
