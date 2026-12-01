package jp.co.soramitsu.feature_wallet_impl.di

import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import jp.co.soramitsu.feature_account_api.domain.interfaces.WalletRemovalListener
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.PortfolioAccountCache
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.PortfolioDebugHooks

@Module
@InstallIn(SingletonComponent::class)
interface PortfolioModule {

    @Binds
    @IntoSet
    fun walletRemovalListener(cache: PortfolioAccountCache): WalletRemovalListener

    /**
     * The Portfolio view's debug switches (sample portfolio, pinned parallax). Bound only in the
     * developDebug source set; every other build, production included, has no binding.
     */
    @BindsOptionalOf
    fun portfolioDebugHooks(): PortfolioDebugHooks
}
