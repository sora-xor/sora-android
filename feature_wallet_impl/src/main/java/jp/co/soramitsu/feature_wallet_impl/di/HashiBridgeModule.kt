package jp.co.soramitsu.feature_wallet_impl.di

import android.content.Context
import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.util.Optional
import javax.inject.Singleton
import jp.co.soramitsu.common.account.WalletRecoveryCapabilityGate
import jp.co.soramitsu.common.hashi.BoundedHashiRpcTransport
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.core_db.WalletSigningGate
import jp.co.soramitsu.common.hashi.EthereumRpcClient
import jp.co.soramitsu.common.hashi.HashiBridgeContract
import jp.co.soramitsu.common.hashi.HashiSoraRpcClient
import jp.co.soramitsu.common.network.BoundedHttpTextClient
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialsRepository
import jp.co.soramitsu.feature_account_api.domain.interfaces.WalletBridgeTransfersInFlight
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.HashiBridgeAssets
import jp.co.soramitsu.feature_wallet_impl.bridge.AppHashiEthereumAccounts
import jp.co.soramitsu.feature_wallet_impl.bridge.AppHashiEthereumGateway
import jp.co.soramitsu.feature_wallet_impl.bridge.AppHashiSoraGateway
import jp.co.soramitsu.feature_wallet_impl.bridge.FileHashiTransferStore
import jp.co.soramitsu.feature_wallet_impl.bridge.HashiBridgeAssetsImpl
import jp.co.soramitsu.feature_wallet_impl.bridge.HashiBridgeService
import jp.co.soramitsu.feature_wallet_impl.bridge.HashiBridgeTestChains
import jp.co.soramitsu.feature_wallet_impl.bridge.HashiTransferStore
import jp.co.soramitsu.feature_wallet_impl.bridge.HashiTransfersInFlight
import jp.co.soramitsu.feature_wallet_impl.bridge.RemoteConfigSignerReports
import jp.co.soramitsu.sora.substrate.runtime.Sora2BoundedRuntimeRpcClient
import jp.co.soramitsu.sora.substrate.substrate.EthBridgeChainSupport
import jp.co.soramitsu.sora.substrate.substrate.ExtrinsicManager
import jp.co.soramitsu.sora.substrate.substrate.Sora2PendingSubmissionCoordinator

@Module
@InstallIn(SingletonComponent::class)
object HashiBridgeModule {

    @Provides
    @Singleton
    fun provideHashiTransferStore(
        @ApplicationContext context: Context,
        testChains: Optional<HashiBridgeTestChains>,
    ): HashiTransferStore =
        // A debug build's stand-in chains keep their transfers apart (always absent in release builds).
        FileHashiTransferStore(testChains.orElse(null)?.transfersDirectory() ?: File(context.noBackupFilesDir, "hashi-bridge"))

    @Provides
    @Singleton
    fun provideHashiBridgeService(
        http: BoundedHttpTextClient,
        store: HashiTransferStore,
        chainSupport: EthBridgeChainSupport,
        extrinsicManager: ExtrinsicManager,
        runtimeRpcClient: Sora2BoundedRuntimeRpcClient,
        credentials: CredentialsRepository,
        assetsInteractor: AssetsInteractor,
        pendingSubmissions: Sora2PendingSubmissionCoordinator,
        database: AppDatabase,
        testChains: Optional<HashiBridgeTestChains>,
    ): HashiBridgeService {
        val transport = BoundedHashiRpcTransport(http)
        // Always absent in release builds: only a debug build has a provider (see HashiBridgeTestChains).
        val standIn = testChains.orElse(null)?.gateways()
        return HashiBridgeService(
            sora = standIn?.first ?: AppHashiSoraGateway(
                rpc = HashiSoraRpcClient(transport),
                signerReports = RemoteConfigSignerReports(http),
                chainSupport = chainSupport,
                extrinsicManager = extrinsicManager,
                runtimeRpcClient = runtimeRpcClient,
                credentials = credentials,
                assetsInteractor = assetsInteractor,
                pendingSubmissions = pendingSubmissions,
            ),
            ethereum = standIn?.second ?: AppHashiEthereumGateway(EthereumRpcClient(transport)),
            accounts = AppHashiEthereumAccounts(
                credentials, store,
                signingRefusal = { account ->
                    // Exactly the rule of the SORA signer (ExtrinsicManager): recovery mode signs
                    // nothing, and an account whose keys are unavailable is read-only.
                    if (WalletRecoveryCapabilityGate.isUserMutationBlocked()) {
                        "WALLET_RECOVERY_READ_ONLY"
                    } else {
                        WalletSigningGate.unavailableReason(database, account.substrateAddress)
                    }
                },
                // The bridge's files outlive "Forget account": what they hold is never sent for
                // an account that is no longer in the wallet's list.
                walletInstalled = { wallet -> database.accountDao().getAccount(wallet) != null },
            ),
            store = store,
            ethereumChainId = if (standIn != null) HashiBridgeTestChains.STAND_IN_CHAIN_ID else HashiBridgeContract.ETHEREUM_CHAIN_ID,
        )
    }

    @Provides
    @Singleton
    fun provideBridgeTransfersInFlight(store: HashiTransferStore): WalletBridgeTransfersInFlight =
        WalletBridgeTransfersInFlight { wallets -> HashiTransfersInFlight.count(store, wallets) }

    @Provides
    @Singleton
    fun provideHashiBridgeAssets(service: HashiBridgeService): HashiBridgeAssets = HashiBridgeAssetsImpl(service)
}

/** Declares that [HashiBridgeTestChains] may be absent: it is, in every release build. */
@Module
@InstallIn(SingletonComponent::class)
abstract class HashiBridgeTestChainsSlot {
    @BindsOptionalOf
    abstract fun testChains(): HashiBridgeTestChains
}
