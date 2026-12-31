package jp.co.soramitsu.feature_wallet_impl.data.nexus

import jp.co.soramitsu.common.nexus.IrohaAddressCodec
import jp.co.soramitsu.common.nexus.NexusNetworks
import jp.co.soramitsu.common.nexus.TairaTestnetContract
import jp.co.soramitsu.common.nexus.WalletNetworkChainIdentity
import jp.co.soramitsu.core_db.dao.WalletIdentityDao
import jp.co.soramitsu.core_db.model.NetworkAccountLocal
import jp.co.soramitsu.core_db.model.PendingNetworkTransactionLocal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusPendingOverlayValidatorTest {

    private val network = NexusNetworks.minamoto
    private val recipient = IrohaAddressCodec.encode(
        ByteArray(32) { index -> (index + 1).toByte() },
        network.chainDiscriminant,
    )

    @Test
    fun `pending overlay is bound to exact wallet network and durable state`() {
        val pending = pending()

        NexusPendingOverlayValidator.requireValid(
            transaction = pending,
            expectedWalletId = pending.walletId,
            expectedNetworkId = pending.networkId,
            expectedChainId = network.chainId,
            discriminant = network.chainDiscriminant,
        )

        listOf(
            pending.copy(walletId = "another-wallet"),
            pending.copy(networkId = "taira"),
            pending.copy(submissionIsAmbiguous = true),
            pending.copy(updatedAt = pending.createdAt - 1),
            pending.copy(assetId = "xor#universal"),
            pending.copy(transactionHash = "0x" + "ab".repeat(32)),
            pending.copy(transactionHash = "0".repeat(64)),
            pending.copy(amount = "1.0"),
            pending.copy(amount = "0"),
            pending.copy(createdAt = 0, updatedAt = 0),
        ).forEach { invalid ->
            assertThrows(IllegalStateException::class.java) {
                NexusPendingOverlayValidator.requireValid(
                    transaction = invalid,
                    expectedWalletId = pending.walletId,
                    expectedNetworkId = pending.networkId,
                    expectedChainId = network.chainId,
                    discriminant = network.chainDiscriminant,
                )
            }
        }
    }

    @Test
    fun `ambiguous overlay is valid only in unknown state`() {
        val unknown = pending().copy(
            state = "UNKNOWN",
            submissionIsAmbiguous = true,
        )

        NexusPendingOverlayValidator.requireValid(
            transaction = unknown,
            expectedWalletId = unknown.walletId,
            expectedNetworkId = unknown.networkId,
            expectedChainId = network.chainId,
            discriminant = network.chainDiscriminant,
        )
        assertThrows(IllegalStateException::class.java) {
            NexusPendingOverlayValidator.requireValid(
                transaction = unknown.copy(submissionIsAmbiguous = false),
                expectedWalletId = unknown.walletId,
                expectedNetworkId = unknown.networkId,
                expectedChainId = network.chainId,
                discriminant = network.chainDiscriminant,
            )
        }
    }

    @Test
    fun `corrupt durable pending batch becomes recovery evidence without unsafe projection`() {
        val valid = pending()
        val projected = NexusPendingOverlayValidator.projectForPortfolio(
            transactions = listOf(valid),
            expectedWalletId = valid.walletId,
            expectedNetworkId = valid.networkId,
            expectedChainId = network.chainId,
            discriminant = network.chainDiscriminant,
        )
        assertTrue(projected is NexusPendingOverlayValidator.Projection.Valid)
        assertEquals(
            XOR_DEFINITION_ID,
            (projected as NexusPendingOverlayValidator.Projection.Valid)
                .transactions.single().assetDefinitionId,
        )

        val recovery = NexusPendingOverlayValidator.projectForPortfolio(
            transactions = listOf(valid, valid.copy(transactionHash = null)),
            expectedWalletId = valid.walletId,
            expectedNetworkId = valid.networkId,
            expectedChainId = network.chainId,
            discriminant = network.chainDiscriminant,
        )
        assertTrue(recovery is NexusPendingOverlayValidator.Projection.RecoveryRequired)
        val recoveryAccess =
            NexusPendingJournalPresentationContract.portfolioAccess(
                recoveryRequired = true
            )
        assertEquals(true, recoveryAccess.allowsQualifiedReads)
        assertEquals(false, recoveryAccess.projectsPending)
        assertEquals(false, recoveryAccess.allowsSends)
        val normalAccess =
            NexusPendingJournalPresentationContract.portfolioAccess(
                recoveryRequired = false
            )
        assertEquals(true, normalAccess.allowsQualifiedReads)
        assertEquals(true, normalAccess.projectsPending)
        assertEquals(true, normalAccess.allowsSends)
    }

    @Test
    fun `a batch shares equal recipient strings while validating every transfer and chain`() {
        val first = pending()
        val second = first.copy(localId = "second", recipient = String(first.recipient.toCharArray()))
        val other = first.copy(localId = "third", recipient = IrohaAddressCodec.encode(ByteArray(32) { 9 }, network.chainDiscriminant))
        fun project(rows: List<PendingNetworkTransactionLocal>, discriminant: Int = network.chainDiscriminant) =
            NexusPendingOverlayValidator.projectForPortfolio(rows, first.walletId, first.networkId, network.chainId, discriminant)

        val rows = (project(listOf(first, other, second)) as NexusPendingOverlayValidator.Projection.Valid).transactions
        assertEquals(listOf(first.recipient, other.recipient, second.recipient), rows.map { it.recipient })
        assertSame(rows.first().recipient, rows.last().recipient)
        for (invalid in listOf(
            second.copy(amount = "0.00"),
            second.copy(walletId = "elsewhere"),
            second.copy(state = "UNKNOWN", submissionIsAmbiguous = false),
            second.copy(recipient = second.recipient + "1"),
            second.copy(recipient = "a".repeat(IrohaAddressCodec.MAX_ADDRESS_CHARACTERS + 1)),
        )) {
            assertEquals(NexusPendingOverlayValidator.Projection.RecoveryRequired, project(listOf(first, invalid)))
        }
        assertEquals(NexusPendingOverlayValidator.Projection.RecoveryRequired, project(listOf(first, second), NexusNetworks.taira.chainDiscriminant))
    }

    @Test
    fun `unbound and retired chain rows project only as recovery evidence`() {
        listOf<String?>(null, "809574f5-fee7-5e69-bfcf-52451e42d50f").forEach { chainId ->
            val historical = pending().copy(chainId = chainId)
            assertTrue(
                NexusPendingOverlayValidator.projectForPortfolio(
                    transactions = listOf(historical),
                    expectedWalletId = historical.walletId,
                    expectedNetworkId = historical.networkId,
                    expectedChainId = network.chainId,
                    discriminant = network.chainDiscriminant,
                ) is NexusPendingOverlayValidator.Projection.RecoveryRequired
            )
            assertEquals(
                true,
                NexusPendingJournalPresentationContract.requiresRecovery(
                    transactions = listOf(historical),
                    networkAccounts = listOf(networkAccount()),
                    maximumTransactions = 500,
                ),
            )
        }
    }

    @Test
    fun `Taira current identity requires the fixed first release namespace`() {
        val current = pending().copy(
            localId = "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}journal",
            networkId = "taira",
            chainId = TairaTestnetContract.CHAIN_ID,
        )

        assertTrue(
            WalletIdentityDao.hasCurrentChainIdentity(current)
        )
        listOf(
            current.copy(localId = "un-namespaced"),
            current.copy(localId = "taira:${"a".repeat(64)}:other-contract"),
            current.copy(chainId = "809574f5-fee7-5e69-bfcf-52451e42d50f"),
        ).forEach { retained ->
            assertEquals(
                false,
                WalletIdentityDao.hasCurrentChainIdentity(retained),
            )
        }
    }

    @Test
    fun `shared pending journal never hides an invalid domain or overflow row`() {
        val nexus = pending()
        val polkamarkt = nexus.copy(
            localId = "polkamarkt-id",
            networkId = "sora2",
            chainId = WalletNetworkChainIdentity.SORA2,
            transactionHash = "0x" + "cd".repeat(32),
            assetId = "polkamarkt:7:BUY",
            recipient = "Yes",
        )
        assertEquals(
            false,
            NexusPendingJournalPresentationContract.requiresRecovery(
                listOf(nexus, polkamarkt),
                networkAccounts = listOf(networkAccount()),
                maximumTransactions = 500,
            ),
        )
        listOf(
            nexus.copy(networkId = "unknown"),
            polkamarkt.copy(assetId = "polkamarkt:7:buy"),
            polkamarkt.copy(transactionHash = "cd".repeat(32)),
        ).forEach { invalid ->
            assertEquals(
                true,
                NexusPendingJournalPresentationContract.requiresRecovery(
                    listOf(nexus, invalid),
                    networkAccounts = listOf(networkAccount()),
                    maximumTransactions = 500,
                ),
            )
        }
        assertEquals(
            true,
            NexusPendingJournalPresentationContract.requiresRecovery(
                List(501) { nexus },
                networkAccounts = listOf(networkAccount()),
                maximumTransactions = 500,
            ),
        )
        assertEquals(
            true,
            NexusPendingJournalPresentationContract.requiresRecovery(
                listOf(nexus),
                networkAccounts = emptyList(),
                maximumTransactions = 500,
            ),
        )
    }

    private fun networkAccount() = NetworkAccountLocal(
        walletId = "wallet-id",
        networkId = network.id.wireId,
        publicKey = checkNotNull(IrohaAddressCodec.parse(
            recipient,
            network.chainDiscriminant,
        ).publicKeyHex),
        address = recipient,
        derivationPath = "m/44'/617'/0'/0'",
        derivationVersion = 1,
        enabled = true,
    )

    private fun pending() = PendingNetworkTransactionLocal(
        localId = "local-id",
        walletId = "wallet-id",
        networkId = network.id.wireId,
        chainId = network.chainId,
        transactionHash = "ab".repeat(32),
        assetId = XOR_DEFINITION_ID,
        amount = "1.25",
        recipient = recipient,
        state = "SIGNED",
        submissionIsAmbiguous = false,
        createdAt = 1_000,
        updatedAt = 1_000,
    )

    private companion object {
        const val XOR_DEFINITION_ID = "6TEAJqbb8oEPmLncoNiMRbLEK6tw"
    }
}
