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

package jp.co.soramitsu.common.data

import jp.co.soramitsu.common.util.EncryptionUtil

class EncryptedPreferences(
    private val soraPreferences: SoraPreferences,
    private val encryptionUtil: EncryptionUtil
) {

    suspend fun putEncryptedString(field: String, value: String) {
        soraPreferences.putString(field, encryptionUtil.encryptPreference(field, value))
    }

    /** Finish all encryption before publishing any component. */
    suspend fun putSigningKey(suffix: String, privateKey: String, publicKey: String, nonce: String) {
        soraPreferences.putSigningKey(
            suffix,
            encryptionUtil.encryptPreference(WalletPreferenceKeys.PRIVATE_KEY + suffix, privateKey),
            encryptionUtil.encryptPreference(WalletPreferenceKeys.PUBLIC_KEY + suffix, publicKey),
            encryptionUtil.encryptPreference(WalletPreferenceKeys.KEY_NONCE + suffix, nonce),
        )
    }

    fun interface Snapshot {
        /** Null is an absent ciphertext. Errors and decrypted empty strings remain distinct. */
        fun read(field: String): String?
    }

    /** Decrypt only requested fields from the same immutable preferences. */
    suspend fun snapshot(): Snapshot {
        val stored = soraPreferences.stringSnapshot()
        return Snapshot { field ->
            val ciphertext = stored(field)
            if (ciphertext.isEmpty()) null else encryptionUtil.decryptPreference(field, ciphertext)
        }
    }

    /** Binds [value] to the exact destination [field] before the atomic edit. */
    fun encrypt(field: String, value: String): String = encryptionUtil.encryptPreference(field, value)

    /** Proves the stored key material can be unlocked on this device; writes nothing. */
    fun requireKeyMaterialReadable() = encryptionUtil.requireKeyMaterialReadable()

    suspend fun getDecryptedString(field: String): String {
        val encryptedString = soraPreferences.getString(field)

        return if (encryptedString.isEmpty()) "" else encryptionUtil.decryptPreference(field, encryptedString)
    }

}
