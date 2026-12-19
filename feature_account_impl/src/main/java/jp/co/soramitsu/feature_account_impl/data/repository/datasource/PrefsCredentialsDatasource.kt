/*
This file is part of the SORA network and Polkaswap app.

Copyright (c) 2020, 2021, Polka Biome Ltd. All rights reserved.
SPDX-License-Identifier: Apache-2.0

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

package jp.co.soramitsu.feature_account_impl.data.repository.datasource

import jp.co.soramitsu.common.data.EncryptedPreferences
import jp.co.soramitsu.common.data.SoraPreferences
import jp.co.soramitsu.common.data.WalletPreferenceIntegrity
import jp.co.soramitsu.common.account.StoredSecretHex
import jp.co.soramitsu.common.data.WalletPreferenceKeys
import jp.co.soramitsu.common.util.WalletDecryptionException
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialField
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialInspection
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialsDatasource
import jp.co.soramitsu.feature_account_api.domain.interfaces.SigningKeyRead
import jp.co.soramitsu.feature_account_api.domain.interfaces.StoredCredential
import jp.co.soramitsu.xcrypto.util.toHexString
import jp.co.soramitsu.xsubstrate.encrypt.keypair.substrate.Sr25519Keypair

class PrefsCredentialsDatasource constructor(
    private val encryptedPreferences: EncryptedPreferences,
    private val soraPreferences: SoraPreferences,
) : CredentialsDatasource {

    companion object {
        private const val PREFS_PRIVATE_KEY = WalletPreferenceKeys.PRIVATE_KEY
        private const val PREFS_PUBLIC_KEY = WalletPreferenceKeys.PUBLIC_KEY
        private const val PREFS_KEY_NONCE = WalletPreferenceKeys.KEY_NONCE
        private const val PREFS_MNEMONIC = WalletPreferenceKeys.MNEMONIC
        private const val PREFS_SEED = WalletPreferenceKeys.SEED
        private const val PREFS_ADDRESS = WalletPreferenceKeys.LEGACY_ADDRESS
        private const val PREFS_WATCH_ONLY = WalletPreferenceKeys.WATCH_ONLY
    }

    override suspend fun getAddress(): String {
        return soraPreferences.getString(PREFS_ADDRESS)
    }

    override suspend fun saveKeys(keyPair: Sr25519Keypair, suffixAddress: String) {
        encryptedPreferences.putSigningKey(
            suffixAddress,
            keyPair.privateKey.toHexString(),
            keyPair.publicKey.toHexString(),
            keyPair.nonce.toHexString(),
        )
    }

    override suspend fun retrieveKeys(suffixAddress: String): Sr25519Keypair? =
        encryptedPreferences.snapshot().keys(suffixAddress)

    override suspend fun readSigningKey(address: String): SigningKeyRead? {
        val snapshot = encryptedPreferences.snapshot()
        snapshot.keys(address)?.let { return SigningKeyRead(it, fromLegacy = false) }
        if (address.isEmpty()) return null
        return snapshot.keys("")?.let { SigningKeyRead(it, fromLegacy = true) }
    }

    private fun EncryptedPreferences.Snapshot.keys(suffix: String): Sr25519Keypair? {
        val privateKey = storedKeyBytes(PREFS_PRIVATE_KEY + suffix)
        var nonce: ByteArray? = null
        var handedOff = false
        try {
            val publicKey = storedKeyBytes(PREFS_PUBLIC_KEY + suffix)
            nonce = storedKeyBytes(PREFS_KEY_NONCE + suffix)
            if (privateKey.isEmpty() || publicKey.isEmpty()) return null
            val key = Sr25519Keypair(privateKey, publicKey, nonce)
            handedOff = true
            return key
        } finally {
            if (!handedOff) {
                privateKey.fill(0)
                nonce?.fill(0)
            }
        }
    }

    /** Malformed hex is a read failure. It must never enable legacy fallback. */
    private fun EncryptedPreferences.Snapshot.storedKeyBytes(field: String): ByteArray =
        StoredSecretHex.decodeOrNull(read(field).orEmpty())
            ?: throw WalletDecryptionException("WALLET_KEY_VALUE_NOT_HEX")

    override suspend fun saveMnemonic(mnemonic: String, suffixAddress: String) {
        encryptedPreferences.putEncryptedString(PREFS_MNEMONIC + suffixAddress, mnemonic)
    }

    override suspend fun retrieveMnemonic(suffixAddress: String): String {
        return encryptedPreferences.getDecryptedString(PREFS_MNEMONIC + suffixAddress)
    }

    override suspend fun saveSeed(seed: String, suffixAddress: String) {
        encryptedPreferences.putEncryptedString(PREFS_SEED + suffixAddress, seed)
    }

    override suspend fun retrieveSeed(suffixAddress: String): String {
        return encryptedPreferences.getDecryptedString(PREFS_SEED + suffixAddress)
    }

    override suspend fun readStoredCredential(
        field: CredentialField,
        address: String,
    ): StoredCredential = encryptedPreferences.snapshot().credential(field, address)

    override suspend fun readStoredCredentials(address: String): Map<CredentialField, StoredCredential> {
        val snapshot = encryptedPreferences.snapshot()
        return CredentialField.entries.associateWith { field -> snapshot.credential(field, address) }
    }

    private fun EncryptedPreferences.Snapshot.credential(
        field: CredentialField,
        address: String,
    ): StoredCredential = try {
        when (val value = read(field.preferenceKey(address))) {
            null -> StoredCredential.Absent
            "" -> StoredCredential.Unreadable
            else -> StoredCredential.Present(value)
        }
    } catch (_: WalletDecryptionException) {
        StoredCredential.Unreadable
    }

    override suspend fun writeCredentialsIfAbsent(
        address: String,
        values: Map<CredentialField, String>,
    ) {
        require(address.isNotBlank()) { "WALLET_CREDENTIAL_ADDRESS_EMPTY" }
        if (values.isEmpty()) return
        val encrypted = values.entries.associate { (field, value) ->
            require(value.isNotEmpty()) { "WALLET_CREDENTIAL_VALUE_EMPTY" }
            val key = field.preferenceKey(address)
            key to encryptedPreferences.encrypt(key, value)
        }
        soraPreferences.putStringsIfAbsent(encrypted)
    }

    override suspend fun replaceCredentialsForRepair(
        address: String,
        values: Map<CredentialField, String>,
    ) {
        require(address.isNotBlank()) { "WALLET_CREDENTIAL_ADDRESS_EMPTY" }
        require(values.isNotEmpty()) { "WALLET_CREDENTIAL_VALUES_EMPTY" }
        val encrypted = values.entries.associate { (field, value) ->
            require(value.isNotEmpty()) { "WALLET_CREDENTIAL_VALUE_EMPTY" }
            val key = field.preferenceKey(address)
            key to encryptedPreferences.encrypt(key, value)
        }
        soraPreferences.replaceStringsForConfirmedRepair(encrypted)
    }

    private fun CredentialField.preferenceKey(address: String): String = when (this) {
        CredentialField.PRIVATE_KEY -> PREFS_PRIVATE_KEY
        CredentialField.PUBLIC_KEY -> PREFS_PUBLIC_KEY
        CredentialField.KEY_NONCE -> PREFS_KEY_NONCE
        CredentialField.MNEMONIC -> PREFS_MNEMONIC
        CredentialField.SEED -> PREFS_SEED
    } + address

    override suspend fun requireKeyMaterialReadable() {
        encryptedPreferences.requireKeyMaterialReadable()
    }

    override suspend fun isExplicitWatchOnly(suffixAddress: String): Boolean =
        soraPreferences.getBoolean(PREFS_WATCH_ONLY + suffixAddress)

    override suspend fun setExplicitWatchOnly(suffixAddress: String, watchOnly: Boolean) {
        soraPreferences.putBoolean(PREFS_WATCH_ONLY + suffixAddress, watchOnly)
    }

    override suspend fun retainedKeySetsNeedingPhrase(): Set<String> =
        soraPreferences.retainedKeySetsNeedingPhrase()

    override suspend fun markKeySetsNeedingPhrase(exceptIds: Set<String>) {
        soraPreferences.markKeySetsNeedingPhrase(exceptIds)
    }

    override suspend fun unmarkKeySetsNeedingPhrase(ids: Set<String>) {
        soraPreferences.unmarkKeySetsNeedingPhrase(ids)
    }

    override suspend fun requireWalletPreferenceCoverage(
        walletIds: Set<String>,
        selectedAddress: String,
        requiredCoverage: Set<String>,
    ) {
        soraPreferences.requireWalletPreferenceCoverage(
            walletIds = walletIds,
            selectedAddress = selectedAddress,
            requiredCoverage = requiredCoverage,
        )
    }

    override suspend fun previewWalletDeletionPreferences(
        walletIds: Set<String>,
        selectedAfter: String,
        removeLegacyUnsuffixed: Boolean,
        clearAll: Boolean,
    ): WalletPreferenceIntegrity.Hashes {
        val stringFields = walletIds.flatMap { walletId ->
            WalletPreferenceKeys.scopedStringKeys(walletId)
        }
            .toMutableSet()
        if (removeLegacyUnsuffixed) {
            stringFields += WalletPreferenceKeys.legacyUnsuffixedStringKeys
        }
        val booleanFields = walletIds
            .flatMap { walletId ->
                WalletPreferenceKeys.scopedBooleanKeys(walletId)
            }
            .toSet()
        return soraPreferences.previewWalletDeletion(
            stringFields = stringFields,
            booleanFields = booleanFields,
            selectedAddress = selectedAfter,
            clearAll = clearAll,
        )
    }

    override suspend fun commitWalletDeletionPreferences(
        walletIds: Set<String>,
        selectedAfter: String,
        removeLegacyUnsuffixed: Boolean,
        clearAll: Boolean,
        expectedBeforeHash: String,
        expectedAfterHash: String,
    ) {
        val stringFields = walletIds.flatMap { walletId ->
            WalletPreferenceKeys.scopedStringKeys(walletId)
        }
            .toMutableSet()
        if (removeLegacyUnsuffixed) {
            stringFields += WalletPreferenceKeys.legacyUnsuffixedStringKeys
        }
        val booleanFields = walletIds
            .flatMap { walletId ->
                WalletPreferenceKeys.scopedBooleanKeys(walletId)
            }
            .toSet()
        soraPreferences.commitWalletDeletion(
            stringFields = stringFields,
            booleanFields = booleanFields,
            selectedAddress = selectedAfter,
            clearAll = clearAll,
            expectedBeforeHash = expectedBeforeHash,
            expectedAfterHash = expectedAfterHash,
            removedWalletIds = walletIds,
        )
        check(
            soraPreferences.walletDeletionPreferencesMatch(
                stringFields = stringFields,
                booleanFields = booleanFields,
                selectedAddress = selectedAfter,
                clearAll = clearAll,
                expectedAfterHash = expectedAfterHash,
            )
        ) { "WALLET_DELETION_PREFERENCES_MISMATCH" }
    }

    override suspend fun inspection(): CredentialInspection {
        val snapshot = encryptedPreferences.snapshot()
        return object : CredentialInspection {
            override suspend fun retrieveKeys(suffixAddress: String): Sr25519Keypair? =
                snapshot.keys(suffixAddress)

            override suspend fun retrieveMnemonic(suffixAddress: String): String =
                snapshot.read(PREFS_MNEMONIC + suffixAddress).orEmpty()

            override suspend fun retrieveSeed(suffixAddress: String): String =
                snapshot.read(PREFS_SEED + suffixAddress).orEmpty()
        }
    }
}
