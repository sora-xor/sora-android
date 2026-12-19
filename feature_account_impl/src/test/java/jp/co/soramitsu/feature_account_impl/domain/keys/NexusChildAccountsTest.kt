package jp.co.soramitsu.feature_account_impl.domain.keys

import jp.co.soramitsu.common.account.RecoveryPhrase
import jp.co.soramitsu.common.nexus.*
import jp.co.soramitsu.core_db.model.NetworkAccountLocal
import org.junit.Assert.*
import org.junit.Test

class NexusChildAccountsTest {
    private val words = "abandon ".repeat(11) + "about"
    private val phrase = checkNotNull(RecoveryPhrase.parseOrNull(words))
    private fun restored(rows: Map<String, NetworkAccountLocal>) =
        NexusChildAccounts.prepare("wallet", words, phrase, rows, 1).associateBy { it.networkId }

    @Test fun switchingIsScopedToOneNetworkAndSurvivesRefresh() {
        val original = restored(emptyMap())
        for (network in NexusNetworks.admitted) {
            val id = network.id.wireId
            val old = original.getValue(id)
            for (algorithm in NexusKeyAlgorithm.entries) {
                val chosen = NexusChildAccounts.replacement(old, phrase, network, algorithm)
                if (algorithm != NexusKeyAlgorithm.ED25519) assertNotEquals(old.address, chosen.address)
                assertEquals(algorithm.path(network.derivationProfile), chosen.derivationPath)
                val updated = original + (id to chosen)
                assertEquals(updated, restored(updated))
                assertEquals(old, NexusChildAccounts.replacement(chosen, phrase, network, NexusKeyAlgorithm.ED25519))
            }
        }
    }

    @Test fun noncanonicalOrMismatchedAccountsCannotBeSwitched() {
        val old = restored(emptyMap()).getValue("taira")
        val stored = words.replace(" ", ", ")
        val network = NexusNetworks.taira
        val legacy = IrohaKeyDerivation.derive(stored, network.derivationProfile, phraseText = IrohaKeyDerivation.PhraseText.AS_FIRST_DERIVED)
        try {
            val historical = old.copy(address = legacy.address, publicKey = legacy.publicKey.toHexString())
            assertEquals(historical, NexusChildAccounts.prepare("wallet", stored, phrase, mapOf("taira" to historical), 1)
                .single { it.networkId == "taira" })
            for (invalid in listOf(historical, old.copy(address = "invalid"), old.copy(derivationVersion = 2),
                old.copy(derivationPath = "m/99'"), old.copy(enabled = false))) {
                assertThrows(IllegalStateException::class.java) {
                    NexusChildAccounts.replacement(invalid, phrase, network, NexusKeyAlgorithm.SECP256K1)
                }
            }
        } finally {
            legacy.destroy()
        }
    }
}
