package jp.co.soramitsu.common.data

/**
 * Canonical, privacy-preserving fingerprints for wallet-bearing preferences.
 *
 * The digest is used only as a crash-recovery precondition. It lets the deletion journal prove
 * that preferences are exactly in the state previewed by the authenticated user, or exactly in
 * the state produced by the journaled edit, without persisting or logging any plaintext secret.
 */
object WalletPreferenceIntegrity {

    private val SHA256 = Regex("^[0-9a-f]{64}$")

    data class Hashes(
        val before: String,
        val after: String,
    )

    fun isSha256(value: String): Boolean = SHA256.matches(value)

    fun hash(
        strings: Map<String, String>,
        booleans: Map<String, Boolean>,
    ): String {
        check(booleans.keys.none(strings::containsKey)) {
            "WALLET_PREFERENCE_TYPE_COLLISION"
        }
        check(
            strings.keys.all(WalletPreferenceKeys::isWalletStateKey) &&
                booleans.keys.all(WalletPreferenceKeys::isWalletStateKey)
        ) {
            "NON_WALLET_PREFERENCE_IN_FINGERPRINT"
        }
        return WalletJournalDigest.hash {
            field("wallet-preference-snapshot-v1")
            field((strings.size + booleans.size).toString())
            strings.keys.sorted().forEach { key ->
                check(key.isNotBlank()) { "WALLET_PREFERENCE_KEY_INVALID" }
                entry(key, "string", strings.getValue(key))
            }
            booleans.keys.sorted().forEach { key ->
                check(key.isNotBlank()) { "WALLET_PREFERENCE_KEY_INVALID" }
                entry(key, "boolean", if (booleans.getValue(key)) "1" else "0")
            }
        }
    }

    private fun WalletJournalDigest.entry(key: String, type: String, value: String) {
        field("entry")
        field(key)
        field(type)
        field(value)
    }
}
