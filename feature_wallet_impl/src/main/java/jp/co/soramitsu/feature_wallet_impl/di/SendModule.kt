package jp.co.soramitsu.feature_wallet_impl.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.components.ActivityRetainedComponent
import jp.co.soramitsu.feature_assets_api.presentation.OtherNetworkSends
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.NexusSends

@Module
@InstallIn(ActivityRetainedComponent::class)
interface SendModule {

    @Binds
    fun bindOtherNetworkSends(sends: NexusSends): OtherNetworkSends
}
