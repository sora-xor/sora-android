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

    /** As a build before 2026-12-11 recorded it: then a Taira address had Minamoto's layout, which holds the key. */
    private fun NetworkAccountLocal.asRecordedBefore(algorithm: NexusKeyAlgorithm = NexusKeyAlgorithm.ED25519) =
        copy(address = "test" + IrohaAddressCodec.encode(publicKey.hexToByteArray(), 753, algorithm).removePrefix("sora"))

    @Test fun anAccountRecordedWithTheOldTairaAddressKeepsItsKeyAndGetsTheCurrentAddress() {
        val original = restored(emptyMap())
        for (algorithm in NexusKeyAlgorithm.entries) {
            val chosen = NexusChildAccounts.replacement(original.getValue("taira"), phrase, NexusNetworks.taira, algorithm)
            val before = original + ("taira" to chosen.asRecordedBefore(algorithm))
            assertNotEquals(chosen, before.getValue("taira"))
            assertEquals(original + ("taira" to chosen), restored(before))
            // Without the phrase, the row alone is enough.
            assertEquals(listOf(chosen), NexusChildAccounts.withCurrentAddresses(before.values.toList()))
        }
        assertTrue(NexusChildAccounts.withCurrentAddresses(original.values.toList()).isEmpty())
    }

    @Test fun anAccountFirstDerivedFromTheStoredTextKeepsThatKeyWithTheCurrentAddress() {
        val stored = words.replace(" ", ", ")
        val network = NexusNetworks.taira
        val first = IrohaKeyDerivation.derive(stored, network.derivationProfile, phraseText = IrohaKeyDerivation.PhraseText.AS_FIRST_DERIVED)
        try {
            val current = restored(emptyMap()).getValue("taira").copy(address = first.address, publicKey = first.publicKey.toHexString())
            assertEquals(current, NexusChildAccounts.prepare("wallet", stored, phrase, mapOf("taira" to current.asRecordedBefore()), 1)
                .single { it.networkId == "taira" })
        } finally {
            first.destroy()
        }
    }

    @Test fun anOldAddressBesideAnotherKeyIsNotRenewed() {
        val rows = restored(emptyMap())
        val taira = rows.getValue("taira")
        val another = taira.asRecordedBefore().copy(publicKey = "42".repeat(32))
        val minamoto = rows.getValue("minamoto")
        assertTrue(NexusChildAccounts.withCurrentAddresses(listOf(another, minamoto, minamoto.copy(address = "damaged"),
            taira.copy(address = "damaged"))).isEmpty())
        // The verified phrase still decides, as for every other damaged row.
        assertEquals(taira, restored(mapOf("taira" to another)).getValue("taira"))
    }
}
