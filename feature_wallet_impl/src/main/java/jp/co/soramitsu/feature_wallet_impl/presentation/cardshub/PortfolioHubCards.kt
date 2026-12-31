package jp.co.soramitsu.feature_wallet_impl.presentation.cardshub

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.compose.neon.BleachedButton
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.util.StringPair
import jp.co.soramitsu.common_wallet.presentation.compose.components.PoolsList
import jp.co.soramitsu.common_wallet.presentation.compose.states.AssetCardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.BackupWalletState
import jp.co.soramitsu.common_wallet.presentation.compose.states.BasicBannerCardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.CardsState
import jp.co.soramitsu.common_wallet.presentation.compose.states.FavoriteAssetsCardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.FavoritePoolsCardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.ReferralState
import jp.co.soramitsu.common_wallet.presentation.compose.states.TitledAmountCardState
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPortfolioBalance
import jp.co.soramitsu.ui_core.component.button.properties.Order
import jp.co.soramitsu.ui_core.component.button.properties.Size
import jp.co.soramitsu.ui_core.lit.PearlChartPerformance
import jp.co.soramitsu.ui_core.lit.litStanding
import jp.co.soramitsu.ui_core.resources.Dimens

/**
 * The home's existing secondary cards under the Portfolio view's list: the same cards with the same
 * actions as the home draws with the Portfolio view off (the other networks' XOR, pools, referral,
 * backup, Edit view). Only the Assets card is left out: the list above replaces it. With the
 * Portfolio view off, the home is drawn unchanged.
 */
@Composable
internal fun PortfolioSecondaryCards(
    state: CardsState,
    sora2Portfolio: Sora2PortfolioBalance?,
    nexusPortfolio: List<NexusPortfolioBalance>,
    onPoolClick: (StringPair) -> Unit,
    onOpenFullCardClick: (AssetCardState) -> Unit,
    onReferralClick: () -> Unit,
    onReferralClose: () -> Unit,
    onBackupBannerClick: () -> Unit,
    onEdit: () -> Unit,
    onNexusOpen: (NexusPortfolioBalance) -> Unit,
    isNexusBalanceCurrent: (NexusPortfolioBalance) -> Boolean,
    selectedWalletName: String? = null,
) {
    // Each card lies back a little until the page has brought it in.
    val standing = Modifier.litStanding(LocalFx.current.litMotion && !PearlChartPerformance.isSlow)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.x2),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val walletNetworks = nexusPortfolio.filter { it.walletId == sora2Portfolio?.address }
        if (walletNetworks.isNotEmpty()) {
            Box(standing) {
                OtherNetworksCard(
                    balances = walletNetworks,
                    xorIcon = sora2Portfolio?.xorIcon,
                    xorName = sora2Portfolio?.xorName,
                    isNexusBalanceCurrent = isNexusBalanceCurrent,
                    onOpen = onNexusOpen,
                    walletName = selectedWalletName,
                )
            }
            Spacer(modifier = Modifier.size(size = 16.dp))
        }
        // Pools, then backup, then the invitation; the Assets card is the list above.
        state.cards
            .filterNot { it is TitledAmountCardState && it.state is FavoriteAssetsCardState }
            .sortedBy {
                when (it) {
                    is TitledAmountCardState -> 0
                    BackupWalletState -> 1
                    else -> 2
                }
            }
            .forEach { cardState ->
                Box(standing) {
                    when (cardState) {
                        is TitledAmountCardState -> {
                            CommonHubCard(
                                title = cardState.title,
                                amount = cardState.amount,
                                onOpenFullCardClick = { onOpenFullCardClick.invoke(cardState.state) },
                                collapseState = cardState.collapsedState,
                                onCollapseClick = cardState.onCollapseClick,
                            ) {
                                (cardState.state as? FavoritePoolsCardState)?.let { pools ->
                                    PoolsList(pools.state, onPoolClick)
                                }
                            }
                        }

                        is BasicBannerCardState -> {
                            when (cardState) {
                                BackupWalletState -> BackupCard(onStartClicked = onBackupBannerClick)
                                ReferralState -> ReferralCard(
                                    onStartClicked = onReferralClick,
                                    onCloseCard = onReferralClose,
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.size(size = 16.dp))
            }

        if (state.cards.isNotEmpty()) {
            BleachedButton(
                modifier = Modifier
                    .padding(bottom = Dimens.x4)
                    .align(Alignment.CenterHorizontally),
                size = Size.Small,
                order = Order.SECONDARY,
                text = stringResource(id = R.string.edit_view),
                onClick = onEdit,
            )
        }
    }
}
