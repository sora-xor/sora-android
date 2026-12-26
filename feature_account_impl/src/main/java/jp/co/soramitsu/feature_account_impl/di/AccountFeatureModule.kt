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

package jp.co.soramitsu.feature_account_impl.di

import android.app.KeyguardManager
import android.content.Context
import android.os.SystemClock
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import dagger.multibindings.Multibinds
import javax.inject.Provider
import javax.inject.Singleton
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.common.data.EncryptedPreferences
import jp.co.soramitsu.common.data.SoraPreferences
import jp.co.soramitsu.common.io.FileManager
import jp.co.soramitsu.common.nexus.NexusToriiClient
import jp.co.soramitsu.common.resourses.LanguagesHolder
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.feature_account_api.domain.PhoneScreenLock
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialsDatasource
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserDatasource
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import jp.co.soramitsu.feature_account_api.domain.interfaces.WalletRemovalListener
import jp.co.soramitsu.feature_account_api.domain.interfaces.WalletBridgeTransfersInFlight
import jp.co.soramitsu.feature_account_impl.data.repository.UserRepositoryImpl
import jp.co.soramitsu.feature_account_impl.data.repository.UserRepositorySr25519Crypto
import jp.co.soramitsu.feature_account_impl.data.repository.datasource.PrefsUserDatasource
import jp.co.soramitsu.common.account.Sora2AddressCodec
import jp.co.soramitsu.common.account.SelectedAccountSigningSource
import jp.co.soramitsu.common.backup.CloudBackupProvider
import kotlinx.coroutines.CancellationException

@Module
@InstallIn(SingletonComponent::class)
class AccountFeatureModule {

    @Provides
    @Singleton
    fun provideUserRepository(
        ud: UserDatasource,
        db: AppDatabase,
        cd: CredentialsDatasource,
        cm: CoroutineManager,
        lh: LanguagesHolder,
        sora2AddressCodec: Sora2AddressCodec,
        userRepositorySr25519Crypto: UserRepositorySr25519Crypto,
        phoneScreenLock: PhoneScreenLock,
        fileManager: FileManager,
        removalListeners: Provider<Set<@JvmSuppressWildcards WalletRemovalListener>>,
        bridgeTransfersInFlight: WalletBridgeTransfersInFlight,
        torii: NexusToriiClient,
    ): UserRepository =
        UserRepositoryImpl(
            ud,
            cd,
            db,
            cm,
            lh,
            sora2AddressCodec,
            userRepositorySr25519Crypto,
            phoneScreenLock,
            fileManager,
            removalListeners,
            bridgeTransfersInFlight,
            torii,
        )

    /**
     * One for the whole app: the PIN screen records the system prompt's success in it and the
     * repository checks it before a new PIN replaces one that cannot be read.
     */
    @Provides
    @Singleton
    fun providePhoneScreenLock(@ApplicationContext context: Context): PhoneScreenLock =
        PhoneScreenLock(
            deviceSecure = {
                // No service means the lock state is unknown. Only Keyguard can report false.
                checkNotNull(context.getSystemService(KeyguardManager::class.java)).isDeviceSecure
            },
            elapsedMillis = SystemClock::elapsedRealtime,
        )

    /** The selected account's ability to sign, for every screen host (`SoraBaseFragment`). */
    @Provides
    @Singleton
    fun provideSelectedAccountSigningSource(
        userRepository: UserRepository,
    ): SelectedAccountSigningSource =
        SelectedAccountSigningSource { userRepository.flowSelectedAccountSigning() }

    /** A removed account's Drive file ID goes with it. The backup in Drive stays. */
    @Provides
    @IntoSet
    fun provideBackupFilesRemovalListener(cloudBackup: CloudBackupProvider): WalletRemovalListener =
        WalletRemovalListener { remaining ->
            try {
                cloudBackup.serviceOrNull()?.retainAccounts(remaining)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Only known file IDs: the next listing or removal replaces them.
            }
        }

    @Provides
    @Singleton
    fun provideUserDatasource(
        sp: SoraPreferences,
        ep: EncryptedPreferences
    ): UserDatasource =
        PrefsUserDatasource(sp, ep)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class WalletRemovalModule {
    @Multibinds
    abstract fun removalListeners(): Set<WalletRemovalListener>
}
