package jp.co.soramitsu.common.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * "Remove all accounts" on the real preference store (a DataStore file): the key sets that stay
 * are marked, in the same edit, as needing their own recovery phrase. No key value of a kept set
 * is changed, moved or removed.
 */
class SoraPreferencesRemoveAllTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun preferences(): SoraPreferences = SoraPreferences(
        PreferenceDataStoreFactory.create(scope = scope) {
            File(folder.root, "sora_prefs_datastore.preferences_pb")
        }
    )

    private val credentialPrefixes = WalletPreferenceKeys.encryptedCredentialPrefixes

    private suspend fun SoraPreferences.storeKeySet(suffix: String, tag: String): Map<String, String> {
        val values = credentialPrefixes.associate { prefix -> prefix + suffix to "$tag-$prefix-ciphertext" }
        values.forEach { (key, value) -> putString(key, value) }
        return values
    }

    @Test
    fun `the PIN lock is saved in one edit, outside the wallet hash, and goes with the PIN`() = runBlocking {
        val preferences = preferences()
        preferences.storeKeySet("cnA", "a")
        val before = preferences.previewWalletDeletion(emptySet(), emptySet(), "cnA", clearAll = false).before
        preferences.putIntAndLongs("tries", 3, mapOf("start" to 5L, "elapsed" to 7L))
        assertEquals(
            before,
            preferences.previewWalletDeletion(emptySet(), emptySet(), "cnA", clearAll = false).before,
        )
        assertEquals(listOf(3L, 5L, 7L), listOf(preferences.getInt("tries", 0).toLong(),
            preferences.getLong("start", 0), preferences.getLong("elapsed", -1)))
        preferences.clear(listOf("start", "elapsed"))
        assertEquals(listOf(0L, -1L), listOf(preferences.getLong("start", 0), preferences.getLong("elapsed", -1)))
        preferences.putIntAndLongs("tries", 3, mapOf("start" to 5L, "elapsed" to 7L))
        preferences.removeAll("cnA")
        assertEquals(-1L, preferences.getLong("elapsed", -1))
    }

    private suspend fun SoraPreferences.removeAll(vararg accounts: String) {
        val stringFields = accounts.flatMap(WalletPreferenceKeys::scopedStringKeys).toSet()
        val booleanFields = accounts.flatMap(WalletPreferenceKeys::scopedBooleanKeys).toSet()
        val hashes =
            previewWalletDeletion(stringFields, booleanFields, selectedAddress = "", clearAll = true)
        commitWalletDeletion(stringFields, booleanFields, "", true, hashes.before, hashes.after)
        assertTrue(walletDeletionPreferencesMatch(stringFields, booleanFields, "", true, hashes.after))
        // The journal applies the same edit again after a crash: it changes nothing.
        commitWalletDeletion(stringFields, booleanFields, "", true, hashes.before, hashes.after)
        assertTrue(walletDeletionPreferencesMatch(stringFields, booleanFields, "", true, hashes.after))
    }

    @Test
    fun `a single deletion and its journal replay remove wallet addresses from the chart atomically`() = runBlocking {
        val prefs = preferences()
        val removed = "cnRemoved"
        val kept = "cnKept"
        prefs.storeKeySet(removed, "removed")
        prefs.putString(WalletPreferenceKeys.CURRENT_ACCOUNT_ADDRESS, removed)
        val old = mapOf(
            "all|tokens" to PortfolioChartStorage.tokenSeed,
            "all|wallets" to mapOf(removed to 1, kept to 2),
            "wallet:$removed|tokens" to mapOf("xor" to 3),
            "wallet:$kept|tokens" to mapOf("xor" to 4),
        )
        val strings = WalletPreferenceKeys.scopedStringKeys(removed).toSet()
        val flags = WalletPreferenceKeys.scopedBooleanKeys(removed).toSet()
        val hashes = prefs.previewWalletDeletion(strings, flags, kept, false)
        repeat(2) {
            prefs.putString(PortfolioChartStorage.KEY, PortfolioChartStorage.encode(old))
            prefs.commitWalletDeletion(strings, flags, kept, false, hashes.before, hashes.after, setOf(removed))
            val current = PortfolioChartStorage.decode(prefs.getString(PortfolioChartStorage.KEY))
            assertEquals(mapOf("all|wallets" to mapOf(kept to 2), "wallet:$kept|tokens" to mapOf("xor" to 4)), current)
        }
        prefs.removeAll(kept)
        assertEquals("", prefs.getString(PortfolioChartStorage.KEY))
    }

    @Test
    fun `key sets that stay after Remove all accounts are marked and keep every byte`() = runBlocking {
        val prefs = preferences()
        prefs.storeKeySet("cnAccount", "account")
        val leftover = prefs.storeKeySet("cnLeftover", "leftover")
        val releaseEra = prefs.storeKeySet("", "release-era")
        prefs.putString(WalletPreferenceKeys.LEGACY_ADDRESS, "cnForgottenIn38x")
        prefs.putString(WalletPreferenceKeys.CURRENT_ACCOUNT_ADDRESS, "cnAccount")
        prefs.putString(WalletPreferenceKeys.REGISTRATION_STATE, "REGISTRATION_FINISHED")
        prefs.putString(WalletPreferenceKeys.PIN_CODE, "pin-ciphertext")
        prefs.putString("some_setting", "value")
        assertEquals(emptySet<String>(), prefs.retainedKeySetsNeedingPhrase())

        prefs.removeAll("cnAccount")

        // The removed account, the PIN and the settings are gone.
        credentialPrefixes.forEach { assertEquals("", prefs.getString(it + "cnAccount")) }
        assertEquals("", prefs.getString(WalletPreferenceKeys.PIN_CODE))
        assertEquals("", prefs.getString(WalletPreferenceKeys.CURRENT_ACCOUNT_ADDRESS))
        assertEquals("", prefs.getString("some_setting"))
        // What no account used stays, byte for byte.
        (leftover + releaseEra).forEach { (key, value) -> assertEquals(value, prefs.getString(key)) }
        assertEquals("cnForgottenIn38x", prefs.getString(WalletPreferenceKeys.LEGACY_ADDRESS))
        // And from now on only its own recovery phrase brings it back.
        assertEquals(
            setOf("cnLeftover", WalletPreferenceKeys.RETAINED_UNSUFFIXED_ID),
            prefs.retainedKeySetsNeedingPhrase(),
        )
    }

    @Test
    fun `a later Remove all accounts keeps the earlier marks`() = runBlocking {
        val prefs = preferences()
        prefs.storeKeySet("cnFirst", "first")
        prefs.storeKeySet("cnLeftover", "leftover")
        prefs.removeAll("cnFirst")
        assertEquals(setOf("cnLeftover"), prefs.retainedKeySetsNeedingPhrase())

        // The next person sets the phone up; another key set is left behind by then.
        prefs.storeKeySet("cnSecond", "second")
        prefs.storeKeySet("cnLater", "later")
        prefs.removeAll("cnSecond")

        assertEquals(setOf("cnLeftover", "cnLater"), prefs.retainedKeySetsNeedingPhrase())
    }

    @Test
    fun `nothing is marked when nothing stays`() = runBlocking {
        val prefs = preferences()
        prefs.storeKeySet("cnOnly", "only")
        prefs.putString(WalletPreferenceKeys.PIN_CODE, "pin-ciphertext")

        prefs.removeAll("cnOnly")

        assertEquals(emptySet<String>(), prefs.retainedKeySetsNeedingPhrase())
        assertEquals("", prefs.getString(WalletPreferenceKeys.RETAINED_NEEDS_PHRASE))
    }

    @Test
    fun `removing one of several accounts marks nothing - the PIN still protects what stays`() = runBlocking {
        val prefs = preferences()
        prefs.storeKeySet("cnRemoved", "removed")
        val kept = prefs.storeKeySet("cnKept", "kept")
        val leftover = prefs.storeKeySet("cnLeftover", "leftover")
        prefs.putString(WalletPreferenceKeys.CURRENT_ACCOUNT_ADDRESS, "cnRemoved")
        prefs.putString(WalletPreferenceKeys.PIN_CODE, "pin-ciphertext")
        val stringFields = WalletPreferenceKeys.scopedStringKeys("cnRemoved").toSet()
        val booleanFields = WalletPreferenceKeys.scopedBooleanKeys("cnRemoved").toSet()
        val hashes = prefs.previewWalletDeletion(stringFields, booleanFields, "cnKept", clearAll = false)

        prefs.commitWalletDeletion(stringFields, booleanFields, "cnKept", false, hashes.before, hashes.after)

        assertEquals(emptySet<String>(), prefs.retainedKeySetsNeedingPhrase())
        assertEquals("pin-ciphertext", prefs.getString(WalletPreferenceKeys.PIN_CODE))
        (kept + leftover).forEach { (key, value) -> assertEquals(value, prefs.getString(key)) }
    }

    @Test
    fun `removing the account that owns a kept release-era set marks that set in the same edit`() =
        runBlocking {
            // The release-era set could not be proven to be the removed account's (for example
            // the account was read-only), so the removal keeps it. The PIN that stays must not
            // bring the removed account back from it: only its own recovery phrase does.
            val prefs = preferences()
            prefs.storeKeySet("cnRemoved", "removed")
            val kept = prefs.storeKeySet("cnKept", "kept")
            val releaseEra = prefs.storeKeySet("", "release-era")
            prefs.putString(WalletPreferenceKeys.LEGACY_ADDRESS, "cnRemoved")
            prefs.putString(WalletPreferenceKeys.CURRENT_ACCOUNT_ADDRESS, "cnRemoved")
            prefs.putString(WalletPreferenceKeys.PIN_CODE, "pin-ciphertext")
            val strings = WalletPreferenceKeys.scopedStringKeys("cnRemoved").toSet()
            val flags = WalletPreferenceKeys.scopedBooleanKeys("cnRemoved").toSet()
            val hashes = prefs.previewWalletDeletion(strings, flags, "cnKept", clearAll = false)

            // The journal applies the same edit again after a crash: it changes nothing.
            repeat(2) {
                prefs.commitWalletDeletion(
                    strings, flags, "cnKept", false, hashes.before, hashes.after, setOf("cnRemoved"),
                )
                assertTrue(prefs.walletDeletionPreferencesMatch(strings, flags, "cnKept", false, hashes.after))
            }

            assertEquals(
                "the kept release-era set of the removed account is not marked",
                setOf(WalletPreferenceKeys.RETAINED_UNSUFFIXED_ID),
                prefs.retainedKeySetsNeedingPhrase(),
            )
            // No key value is changed, moved or removed because of the mark.
            (kept + releaseEra).forEach { (key, value) -> assertEquals(value, prefs.getString(key)) }
            assertEquals("cnRemoved", prefs.getString(WalletPreferenceKeys.LEGACY_ADDRESS))
            assertEquals("pin-ciphertext", prefs.getString(WalletPreferenceKeys.PIN_CODE))
        }

    @Test
    fun `removing an account marks no release-era set it does not own or that goes with it`() =
        runBlocking {
            val prefs = preferences()
            prefs.storeKeySet("cnRemoved", "removed")
            prefs.storeKeySet("cnKept", "kept")
            prefs.storeKeySet("", "release-era")
            // The release-era set is the account's that stays: the PIN still protects it.
            prefs.putString(WalletPreferenceKeys.LEGACY_ADDRESS, "cnKept")
            prefs.putString(WalletPreferenceKeys.CURRENT_ACCOUNT_ADDRESS, "cnRemoved")
            val strings = WalletPreferenceKeys.scopedStringKeys("cnRemoved").toSet()
            val flags = WalletPreferenceKeys.scopedBooleanKeys("cnRemoved").toSet()
            var hashes = prefs.previewWalletDeletion(strings, flags, "cnKept", clearAll = false)
            prefs.commitWalletDeletion(
                strings, flags, "cnKept", false, hashes.before, hashes.after, setOf("cnRemoved"),
            )
            assertEquals(emptySet<String>(), prefs.retainedKeySetsNeedingPhrase())

            // The release-era set proven to be the removed account's is removed with it.
            prefs.storeKeySet("cnOther", "other")
            prefs.putString(WalletPreferenceKeys.LEGACY_ADDRESS, "cnKept")
            val withReleaseEra = WalletPreferenceKeys.scopedStringKeys("cnKept").toSet() +
                WalletPreferenceKeys.legacyUnsuffixedStringKeys
            val keptFlags = WalletPreferenceKeys.scopedBooleanKeys("cnKept").toSet()
            prefs.putString(WalletPreferenceKeys.CURRENT_ACCOUNT_ADDRESS, "cnKept")
            hashes = prefs.previewWalletDeletion(withReleaseEra, keptFlags, "cnOther", clearAll = false)
            prefs.commitWalletDeletion(
                withReleaseEra, keptFlags, "cnOther", false, hashes.before, hashes.after, setOf("cnKept"),
            )
            assertEquals(emptySet<String>(), prefs.retainedKeySetsNeedingPhrase())
            assertEquals("", prefs.getString(WalletPreferenceKeys.LEGACY_ADDRESS))
        }

    @Test
    fun `key sets that are not an account's are marked without touching a key value`() = runBlocking {
        // What UserRepositoryImpl.savePin asks for when a PIN is set for the first time.
        val prefs = preferences()
        val account = prefs.storeKeySet("cnAccount", "account")
        val abandoned = prefs.storeKeySet("cnAbandonedCreate", "abandoned")
        val releaseEra = prefs.storeKeySet("", "release-era")

        prefs.markKeySetsNeedingPhrase(exceptIds = setOf("cnAccount"))

        assertEquals(
            setOf("cnAbandonedCreate", WalletPreferenceKeys.RETAINED_UNSUFFIXED_ID),
            prefs.retainedKeySetsNeedingPhrase(),
        )
        (account + abandoned + releaseEra).forEach { (key, value) -> assertEquals(value, prefs.getString(key)) }

        // Earlier marks stay; the release-era set of a listed account is left out when asked.
        prefs.storeKeySet("cnLater", "later")
        prefs.markKeySetsNeedingPhrase(
            exceptIds = setOf("cnAccount", "cnLater", WalletPreferenceKeys.RETAINED_UNSUFFIXED_ID),
        )
        assertEquals(
            setOf("cnAbandonedCreate", WalletPreferenceKeys.RETAINED_UNSUFFIXED_ID),
            prefs.retainedKeySetsNeedingPhrase(),
        )
    }

    @Test
    fun `with nothing to mark nothing is written`() = runBlocking {
        val prefs = preferences()
        prefs.storeKeySet("cnAccount", "account")

        prefs.markKeySetsNeedingPhrase(exceptIds = setOf("cnAccount"))

        assertEquals("", prefs.getString(WalletPreferenceKeys.RETAINED_NEEDS_PHRASE))
    }
}
