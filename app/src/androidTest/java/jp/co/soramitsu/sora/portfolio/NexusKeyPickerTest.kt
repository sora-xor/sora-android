@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package jp.co.soramitsu.sora.portfolio

import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.nexus.IrohaAddressCodec
import jp.co.soramitsu.common.nexus.IrohaKeyDerivation
import jp.co.soramitsu.common.nexus.NexusKeyAlgorithm
import jp.co.soramitsu.common.nexus.NexusNetworks
import jp.co.soramitsu.common.nexus.TairaSigningPolicy
import jp.co.soramitsu.common.nexus.TairaTransferCodec
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPortfolioBalance
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.NexusKeyPicker
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.NexusLongAddressScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NexusKeyPickerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val taira = NexusPortfolioBalance(
        walletId = "selected", networkId = WalletNetworkId.TAIRA, networkName = "Taira Testnet", isTestnet = true,
        address = "test-current", xorQuantity = "42", assetDefinitionId = null, explorerBaseUrl = "",
        sendAvailable = true, pendingTransactions = emptyList(), confirmedTransfers = emptyList(),
        historyErrorCode = null, errorCode = null,
    )
    private val production = taira.copy(networkId = WalletNetworkId.MINAMOTO, networkName = "Minamoto",
        isTestnet = false, networkLive = false, sendAvailable = false, address = "sora-current", xorQuantity = null)
    private val address = "sora" + "ｵ".repeat(3100)

    @Test fun deniedKeysNeverDeriveAnAddressAndRetryPicksUpNewAdmission() {
        var reads = 0
        var derivations = 0
        val current = mutableStateOf(taira)
        val candidate = address.replaceFirst("sora", "test")
        compose.setContent {
            SoraAppTheme {
                NexusKeyPicker(current.value, { _, _ ->
                    derivations++
                    candidate
                }, { row, key, target ->
                    current.value = row.copy(keyAlgorithm = key, address = target)
                }, loadPolicy = { TairaSigningPolicy(setOfNotNull(NexusKeyAlgorithm.ED25519, NexusKeyAlgorithm.SECP256K1, NexusKeyAlgorithm.ML_DSA_65.takeIf { ++reads > 1 })) })
            }
        }
        compose.onNodeWithTag("NexusKeyPicker").performClick()
        compose.onNodeWithTag("NexusKey.ED25519").assertIsSelected()
        compose.onNodeWithTag("NexusKey.ML_DSA_65").assertIsNotEnabled()
        compose.onNodeWithTag("NexusKey.ML_DSA_87").assertIsNotEnabled()
        compose.onNodeWithText(compose.activity.getString(R.string.nexus_key_admission)).performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, derivations)
            assertEquals(taira, current.value)
        }
        compose.onNodeWithTag("NexusKeyRetry").performScrollTo().performClick()
        compose.onNodeWithTag("NexusKey.ML_DSA_87").assertIsNotEnabled()
        compose.onNodeWithTag("NexusKey.ML_DSA_65").assertIsEnabled().performScrollTo().performClick()
        compose.onNodeWithTag("NexusKeyApply").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, derivations)
            assertEquals(taira.copy(keyAlgorithm = NexusKeyAlgorithm.ML_DSA_65, address = candidate), current.value)
        }
    }

    /** The addresses come from the packaged signing library, as in the wallet. */
    @Test fun everyAlgorithmTheNetworkAdmitsCanBeChosenAndSigns() {
        val phrase = "abandon ".repeat(11) + "about"
        val current = mutableStateOf(taira)
        val addresses = mutableSetOf<String>()
        compose.setContent {
            SoraAppTheme {
                NexusKeyPicker(current.value, { _, key ->
                    IrohaKeyDerivation.derive(phrase, NexusNetworks.taira, algorithm = key).address
                }, { row, key, target ->
                    current.value = row.copy(keyAlgorithm = key, address = target)
                }, loadPolicy = { TairaSigningPolicy(NexusKeyAlgorithm.entries.toSet()) })
            }
        }
        for (key in NexusKeyAlgorithm.entries.drop(1) + NexusKeyAlgorithm.ED25519) {
            compose.onNodeWithTag("NexusKeyPicker").performClick()
            compose.onNodeWithTag("NexusKey.${key.name}").performScrollTo().assertIsEnabled().performClick()
            compose.onNodeWithTag("NexusKeyApply").assertIsEnabled().performClick()
            compose.runOnIdle {
                assertEquals(key, current.value.keyAlgorithm)
                assertEquals(key, IrohaAddressCodec.parseAccount(current.value.address, NexusNetworks.taira).algorithm)
                addresses += current.value.address
            }
            compose.onNodeWithTag("NexusKeyPicker").assertTextContains(key.label)
            val account = IrohaKeyDerivation.derive(phrase, NexusNetworks.taira, algorithm = key)
            val message = ByteArray(32) { it.toByte() }
            val signature = TairaTransferCodec.sign(account, message)
            assertTrue(key.label, TairaTransferCodec.verify(account.publicKey, message, signature, key))
            assertFalse(key.label, TairaTransferCodec.verify(account.publicKey, ByteArray(32), signature, key))
        }
        assertEquals(13, addresses.size)
    }

    @Test fun withdrawalBeforeApplyRemovesTheAddressAndRequiresAFreshCheck() {
        compose.setContent {
            SoraAppTheme {
                NexusKeyPicker(taira, { _, _ -> "test-candidate" }, { _, _, _ ->
                    error(TairaSigningPolicy.DENIED)
                }, loadPolicy = { TairaSigningPolicy(setOf(NexusKeyAlgorithm.ED25519, NexusKeyAlgorithm.SECP256K1, NexusKeyAlgorithm.ML_DSA_65, NexusKeyAlgorithm.ML_DSA_87)) })
            }
        }
        compose.onNodeWithTag("NexusKeyPicker").performClick()
        compose.onNodeWithTag("NexusKey.ML_DSA_87").assertIsEnabled().performScrollTo().performClick()
        compose.onNodeWithTag("NexusKeyAddress").assertExists()
        compose.onNodeWithTag("NexusKeyApply").assertIsEnabled().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.nexus_key_denied)).assertIsDisplayed()
        compose.onNodeWithTag("NexusKeyAddress").assertDoesNotExist()
        compose.onNodeWithTag("NexusKey.ML_DSA_87").assertIsNotEnabled()
        compose.onNodeWithTag("NexusKeyApply").assertIsNotEnabled()
        compose.onNodeWithTag("NexusKeyRetry").assertExists()
    }

    @Test fun failedPolicyCheckKeepsClassicalKeysAvailable() {
        compose.setContent {
            SoraAppTheme {
                NexusKeyPicker(taira, { _, _ -> "test-secp" }, { _, _, _ -> }, loadPolicy = { error("offline") })
            }
        }
        compose.onNodeWithTag("NexusKeyPicker").performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.nexus_key_policy_failed)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("NexusKey.ML_DSA_65").assertIsNotEnabled()
        compose.onNodeWithTag("NexusKey.ML_DSA_87").assertIsNotEnabled()
        compose.onNodeWithTag("NexusKey.SECP256K1").assertIsEnabled().performScrollTo().performClick()
        compose.onNodeWithTag("NexusKeyApply").assertIsEnabled()
        compose.onNodeWithTag("NexusKeyRetry").assertExists()
    }

    @Test fun applyingAKeyUsesOnlyTheReviewedNetworkAndChoice() {
        val current = mutableStateOf(production)
        compose.setContent {
            SoraAppTheme {
                NexusKeyPicker(current.value, { _, _ -> address }, { row, key, target ->
                    current.value = row.copy(keyAlgorithm = key, address = target)
                }, loadPolicy = { error("Minamoto must never query Taira") })
            }
        }
        compose.onNodeWithTag("NexusKeyPicker").performClick()
        compose.onNodeWithTag("NexusKey.ML_DSA_87").performScrollTo().performClick()
        compose.onNodeWithTag("NexusKeyApply").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(production.copy(keyAlgorithm = NexusKeyAlgorithm.ML_DSA_87, address = address), current.value)
        }
        compose.onNodeWithTag("NexusKeyPicker").assertTextContains("ML-DSA-87")
    }

    @Test fun copyingALongAddressIncludesAllCharacters() {
        val tairaAddress = address.replaceFirst("sora", "test")
        var copied = ""
        compose.setContent {
            SoraAppTheme {
                NexusLongAddressScreen(taira.copy(address = tairaAddress, keyAlgorithm = NexusKeyAlgorithm.ML_DSA_87),
                    rememberScrollState()) { copied = it; true }
            }
        }
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.qr_code)).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.receive_copy_address)).performClick()
        compose.runOnIdle { assertEquals(tairaAddress, copied) }
    }
}
