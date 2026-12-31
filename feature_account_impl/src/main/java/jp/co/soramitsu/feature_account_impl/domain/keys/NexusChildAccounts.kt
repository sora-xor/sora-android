package jp.co.soramitsu.feature_account_impl.domain.keys

import jp.co.soramitsu.common.account.RecoveryPhrase
import jp.co.soramitsu.common.account.StoredSecretHex
import jp.co.soramitsu.common.nexus.IrohaAddressCodec
import jp.co.soramitsu.common.nexus.IrohaKeyDerivation
import jp.co.soramitsu.common.nexus.NexusNetwork
import jp.co.soramitsu.common.nexus.NexusKeyAlgorithm
import jp.co.soramitsu.common.nexus.NexusNetworks
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.core_db.model.NetworkAccountLocal

/**
 * The Nexus (SORA 3) network accounts recorded for a wallet whose 12- or 24-word recovery phrase
 * re-derives its SORA2 address.
 *
 * A Nexus identity is derived from the phrase *text*, so an identity that exists must never be
 * re-derived into another one:
 * - A network that has no account yet is derived from the canonical phrase text (the parsed
 *   words joined by single spaces), so the same words give the same identity however the phrase
 *   was typed or stored.
 * - An account that is already recorded and is a derivation of this phrase keeps its address,
 *   public key, derivation path and derivation version exactly. That covers an account an
 *   earlier build derived from the stored text with its punctuation
 *   ([IrohaKeyDerivation.PhraseText.AS_FIRST_DERIVED]): it is not moved to the canonical
 *   identity. Signing re-derives it the same way ([IrohaKeyDerivation.deriveExisting]).
 * - A Taira address recorded before 2026-12-11 holds the whole key, and the network no longer takes
 *   it. It becomes the current address of the same key; the key and the account stay the same.
 * - A recorded row that is not a derivation of this phrase at all (a damaged or altered row; these
 *   rows are not secret and not authenticated) is replaced by the canonical derivation, as before,
 *   so the address shown for the wallet is always one its own phrase controls.
 */
object NexusChildAccounts {

    /**
     * @param storedPhraseText the phrase text exactly as it is stored.
     * @param phrase [storedPhraseText] parsed, proven to re-derive the wallet's SORA2 address.
     * @param existing the network accounts already recorded for [walletId], by network id.
     */
    fun prepare(
        walletId: String,
        storedPhraseText: String,
        phrase: RecoveryPhrase,
        existing: Map<String, NetworkAccountLocal>,
        derivationVersion: Int,
    ): List<NetworkAccountLocal> {
        require(phrase.wordCount == 12 || phrase.wordCount == 24) {
            "NEXUS_PHRASE_WORD_COUNT_UNSUPPORTED"
        }
        return NexusNetworks.admitted.map { network ->
            val recorded = existing[network.id.wireId]?.withCurrentAddress()
            // The path records the user's local choice. Never trust the row's public key or
            // address on its own. Reproduce both from the verified phrase at every refresh.
            val algorithm = recorded?.let { NexusKeyAlgorithm.forPath(network.derivationProfile, it.derivationPath) }
                ?: NexusKeyAlgorithm.ED25519
            val canonical = canonicalAccount(walletId, phrase, network, derivationVersion, algorithm)
            if (
                recorded != null &&
                !recorded.sameIdentityAs(canonical) &&
                recorded.derivationPath == network.derivationPath &&
                recorded.derivationVersion == derivationVersion &&
                firstDerivedFromStoredText(storedPhraseText, network, recorded)
            ) {
                // The identity stays; only the non-identity default follows the build.
                recorded.copy(enabled = network.enabledByDefault)
            } else {
                canonical
            }
        }
    }

    /**
     * The [recorded] rows whose address the network no longer takes, with the current address of the
     * same key. For a start that could not look at the phrase: it needs nothing but the row.
     */
    fun withCurrentAddresses(recorded: List<NetworkAccountLocal>): List<NetworkAccountLocal> =
        recorded.mapNotNull { row -> row.withCurrentAddress().takeIf { it != row } }

    private fun NetworkAccountLocal.withCurrentAddress(): NetworkAccountLocal {
        if (networkId != WalletNetworkId.TAIRA.wireId) return this
        val current = IrohaAddressCodec.replacementForRetired(address) ?: return this
        // Only the address of the key recorded beside it. Anything else is judged as it is.
        val ofThisKey = IrohaAddressCodec.parse(current).belongsTo(publicKey.lowercase())
        return if (ofThisKey) copy(address = current) else this
    }

    /** Refuse to replace a pre-canonical identity. Switching back must reproduce it exactly. */
    internal fun replacement(
        recorded: NetworkAccountLocal,
        phrase: RecoveryPhrase,
        network: NexusNetwork,
        algorithm: NexusKeyAlgorithm,
    ): NetworkAccountLocal {
        check(recorded.networkId == network.id.wireId && recorded.enabled && recorded.derivationVersion == 1)
        val current = checkNotNull(NexusKeyAlgorithm.forPath(network.derivationProfile, recorded.derivationPath))
        val canonical = canonicalAccount(recorded.walletId, phrase, network, recorded.derivationVersion, current)
        check(recorded.sameIdentityAs(canonical)) { "NEXUS_KEY_RESTORE_MISMATCH" }
        return canonicalAccount(recorded.walletId, phrase, network, recorded.derivationVersion, algorithm)
    }

    private fun canonicalAccount(
        walletId: String,
        phrase: RecoveryPhrase,
        network: NexusNetwork,
        derivationVersion: Int,
        algorithm: NexusKeyAlgorithm,
    ): NetworkAccountLocal {
        val derived = IrohaKeyDerivation.derive(phrase.text, network, algorithm = algorithm)
        return try {
            NetworkAccountLocal(
                walletId = walletId,
                networkId = network.id.wireId,
                publicKey = StoredSecretHex.encode(derived.publicKey),
                address = derived.address,
                derivationPath = derived.derivationPath,
                derivationVersion = derivationVersion,
                enabled = network.enabledByDefault,
            )
        } finally {
            derived.destroy()
        }
    }

    /** [recorded] is what an earlier build derived from the stored text of this phrase. */
    private fun firstDerivedFromStoredText(
        storedPhraseText: String,
        network: NexusNetwork,
        recorded: NetworkAccountLocal,
    ): Boolean {
        val recordedPublicKey = StoredSecretHex.decodeOrNull(recorded.publicKey) ?: return false
        val derived = try {
            IrohaKeyDerivation.derive(
                mnemonic = storedPhraseText,
                profile = network.derivationProfile,
                phraseText = IrohaKeyDerivation.PhraseText.AS_FIRST_DERIVED,
            )
        } catch (_: IllegalArgumentException) {
            return false
        }
        return try {
            derived.address == recorded.address &&
                derived.publicKey.contentEquals(recordedPublicKey)
        } finally {
            derived.destroy()
        }
    }

    private fun NetworkAccountLocal.sameIdentityAs(other: NetworkAccountLocal): Boolean =
        address == other.address &&
            publicKey.equals(other.publicKey, ignoreCase = true) &&
            derivationPath == other.derivationPath &&
            derivationVersion == other.derivationVersion
}
