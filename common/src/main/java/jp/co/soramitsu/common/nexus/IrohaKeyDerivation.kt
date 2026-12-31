package jp.co.soramitsu.common.nexus

import java.security.MessageDigest
import java.text.Normalizer
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import jp.co.soramitsu.common.account.RecoveryPhrase
import jp.co.soramitsu.common.ethereum.Secp256k1
import jp.co.soramitsu.xcrypto.nexus.NexusSigning
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters

/**
 * BIP-39 + hardened SLIP-0010 child derivation for SORA Nexus accounts.
 *
 * Existing SORA2 key derivation is intentionally not routed through this class.
 */
object IrohaKeyDerivation {
    private const val HARDENED_OFFSET = 0x80000000L
    private const val BIP39_ROUNDS = 2048
    private const val BIP39_SEED_BITS = 512
    private val masterKey = "ed25519 seed".toByteArray(Charsets.UTF_8)

    data class DerivedAccount(
        val network: WalletNetworkId,
        val derivationPath: String,
        val privateKeySeed: ByteArray,
        val chainCode: ByteArray,
        val publicKey: ByteArray,
        val address: String,
        val algorithm: NexusKeyAlgorithm = NexusKeyAlgorithm.ED25519,
    ) {
        init {
            require(privateKeySeed.size == 32)
            require(chainCode.size == 32)
            require(publicKey.size == algorithm.publicKeyBytes)
        }

        fun destroy() {
            privateKeySeed.fill(0)
            chainCode.fill(0)
        }
    }

    /**
     * The text of the recovery phrase that is fed to PBKDF2 as the BIP-39 password. A Nexus
     * identity is derived from this text, so two texts with the same words but different
     * separators are two different identities.
     */
    enum class PhraseText {
        /**
         * The parsed words joined by single spaces (library parser: NFKD, separators `[\s,]+`).
         * Every NEW derivation uses this, so the same words always derive the same identity
         * however the phrase was typed or stored.
         */
        CANONICAL,

        /**
         * The stored text as builds before this rule fed it: split on whitespace only and
         * joined by single spaces, so a comma typed after a word stays part of the password.
         * Used only to re-derive a Nexus account that already exists and was derived this way
         * ([deriveExisting]); it is never used for a new account.
         */
        AS_FIRST_DERIVED,
    }

    /** Derives a NEW Nexus account from the canonical phrase text. */
    fun derive(
        mnemonic: String,
        network: NexusNetwork,
        passphrase: String = "",
        algorithm: NexusKeyAlgorithm = NexusKeyAlgorithm.ED25519,
    ): DerivedAccount = derive(mnemonic, network.derivationProfile, passphrase, algorithm = algorithm)

    fun derive(
        mnemonic: String,
        profile: NexusDerivationProfile,
        passphrase: String = "",
        phraseText: PhraseText = PhraseText.CANONICAL,
        algorithm: NexusKeyAlgorithm = NexusKeyAlgorithm.ED25519,
    ): DerivedAccount {
        // Parsed once with the library parser, the same reading the SORA2 derivation uses.
        val phrase = requireNotNull(RecoveryPhrase.parseOrNull(mnemonic)) {
            "Nexus master phrase has an invalid BIP-39 checksum"
        }
        require(phrase.wordCount == 12 || phrase.wordCount == 24) {
            "Nexus master phrase must contain 12 or 24 words"
        }
        val text = when (phraseText) {
            PhraseText.CANONICAL -> phrase.text
            PhraseText.AS_FIRST_DERIVED -> {
                val words = mnemonic.trim().split(Regex("\\s+")).filter(String::isNotBlank)
                require(words.size == 12 || words.size == 24) {
                    "Nexus master phrase must contain 12 or 24 words"
                }
                words.joinToString(" ")
            }
        }

        val normalizedMnemonic = Normalizer.normalize(text, Normalizer.Form.NFKD)
        val normalizedPassphrase = Normalizer.normalize(passphrase, Normalizer.Form.NFKD)
        val password = normalizedMnemonic.toCharArray()
        val salt = "mnemonic$normalizedPassphrase".toByteArray(Charsets.UTF_8)
        val seed = try {
            val spec = PBEKeySpec(password, salt, BIP39_ROUNDS, BIP39_SEED_BITS)
            try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        } finally {
            password.fill('\u0000')
            salt.fill(0)
        }
        val path = algorithm.path(profile)
        val derived = try {
            derivePrivateKey(seed, path)
        } finally {
            seed.fill(0)
        }
        return try {
            val publicKey = when (algorithm) {
                NexusKeyAlgorithm.ED25519 -> Ed25519PrivateKeyParameters(derived.first, 0).generatePublicKey().encoded
                NexusKeyAlgorithm.SECP256K1 -> Secp256k1.publicKeyCompressed(derived.first)
                NexusKeyAlgorithm.ML_DSA_65, NexusKeyAlgorithm.ML_DSA_87 ->
                    algorithm.withMlDsaKey(derived.first) { it.publicKey }
                else -> checkNotNull(NexusSigning.publicKey(algorithm.wireTag.toInt(), derived.first)) { "NEXUS_KEY_INVALID" }
            }
            DerivedAccount(
                network = profile.id,
                derivationPath = path,
                algorithm = algorithm,
                privateKeySeed = derived.first,
                chainCode = derived.second,
                publicKey = publicKey,
                address = IrohaAddressCodec.encode(publicKey, profile.chainDiscriminant, algorithm),
            )
        } catch (error: Throwable) {
            // A successfully constructed DerivedAccount takes ownership of both arrays.
            derived.first.fill(0)
            derived.second.fill(0)
            throw error
        }
    }

    /**
     * Re-derives a Nexus account that already exists, for signing. An existing account keeps
     * the identity it was first derived with: the canonical text is tried first and, when it
     * does not derive the stored account, the text form of earlier builds. Returns the account
     * whose address and public key are exactly the stored ones, or null when the phrase derives
     * neither (the caller must then refuse to sign; nothing is re-derived or replaced).
     */
    fun deriveExisting(
        mnemonic: String,
        profile: NexusDerivationProfile,
        existingAddress: String,
        existingPublicKey: ByteArray,
        passphrase: String = "",
    ): DerivedAccount? {
        // The address names the algorithm; the length of the key does not.
        val algorithm = try {
            IrohaAddressCodec.parse(existingAddress, profile.chainDiscriminant).algorithm
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        PhraseText.entries.forEach { phraseText ->
            if (phraseText == PhraseText.AS_FIRST_DERIVED && algorithm != NexusKeyAlgorithm.ED25519) return null
            val derived = try {
                derive(mnemonic, profile, passphrase, phraseText, algorithm)
            } catch (_: IllegalArgumentException) {
                return@forEach
            }
            if (
                derived.address == existingAddress &&
                MessageDigest.isEqual(derived.publicKey, existingPublicKey)
            ) {
                return derived
            }
            derived.destroy()
        }
        return null
    }

    internal fun derivePrivateKey(seed: ByteArray, path: String): Pair<ByteArray, ByteArray> {
        require(seed.isNotEmpty())
        val indices = parsePath(path)
        val mac = Mac.getInstance("HmacSHA512")
        val state = ByteArray(64)
        val child = ByteArray(37)
        try {
            mac.init(SecretKeySpec(masterKey, "HmacSHA512"))
            mac.update(seed)
            mac.doFinal(state, 0)
            for (index in indices) {
                // SLIP-0010 hardened input is 0x00 || parent key || big-endian child index.
                state.copyInto(child, 1, 0, 32)
                val hardened = (index + HARDENED_OFFSET).toInt()
                for (i in 0 until 4) child[33 + i] = (hardened ushr (24 - 8 * i)).toByte()
                mac.init(SecretKeySpec(state, 32, 32, "HmacSHA512"))
                mac.update(child)
                mac.doFinal(state, 0)
            }
            return state.copyOfRange(0, 32) to state.copyOfRange(32, 64)
        } finally {
            state.fill(0)
            child.fill(0)
        }
    }

    private fun parsePath(path: String): List<Long> {
        require(path.startsWith("m/"))
        return path.removePrefix("m/").split('/').map { component ->
            require(component.endsWith("'")) { "Ed25519 derivation requires hardened components" }
            component.dropLast(1).toLong().also {
                require(it in 0..0x7fffffff)
            }
        }
    }

}
