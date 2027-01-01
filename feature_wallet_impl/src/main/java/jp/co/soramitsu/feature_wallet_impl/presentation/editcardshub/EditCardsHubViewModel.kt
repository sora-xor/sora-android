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

package jp.co.soramitsu.feature_wallet_impl.presentation.editcardshub

import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.CardHubType
import jp.co.soramitsu.common.presentation.viewmodel.BaseViewModel
import jp.co.soramitsu.feature_wallet_impl.domain.CardsHubInteractorImpl
import jp.co.soramitsu.ui_core.component.toolbar.BasicToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarType
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class EditCardsHubViewModel @Inject constructor(
    private val cardsHubInteractor: CardsHubInteractorImpl
) : BaseViewModel() {

    private val pending = mutableSetOf<Pair<String, String>>()

    val state = cardsHubInteractor.subscribeVisibleCardsHubList().map { (account, cardsHubList) ->
        EditCardsHubScreenState(
            enabledCards = cardsHubList.filter { it.visibility }.map {
                HubCardState(
                    it.cardType.hubName,
                    it.cardType.mapToState(true),
                    it.cardType.userName
                )
            },
            disabledCards = cardsHubList.filter { it.visibility.not() }
                .map {
                    HubCardState(
                        it.cardType.hubName,
                        it.cardType.mapToState(false),
                        it.cardType.userName,
                    )
                },
            accountAddress = account.substrateAddress,
        )
    }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            EditCardsHubScreenState(emptyList(), emptyList()),
        )

    private fun CardHubType.mapToState(isVisible: Boolean) = when (this) {
        CardHubType.ASSETS -> HubCardVisibility.VISIBLE_AND_DISABLED
        CardHubType.POOLS -> if (isVisible) HubCardVisibility.VISIBLE_AND_ENABLED else HubCardVisibility.NOT_VISIBLE_ENABLED
        CardHubType.REFERRAL_SYSTEM -> if (isVisible) HubCardVisibility.VISIBLE_AND_ENABLED else HubCardVisibility.NOT_VISIBLE_ENABLED
        CardHubType.BACKUP -> if (isVisible) HubCardVisibility.VISIBLE_AND_DISABLED else HubCardVisibility.NOT_VISIBLE_DISABLED
    }

    init {
        _toolbarState.value = SoramitsuToolbarState(
            basic = BasicToolbarState(
                title = R.string.edit_view,
                navIcon = jp.co.soramitsu.ui_core.R.drawable.ic_cross
            ),
            type = SoramitsuToolbarType.SmallCentered(),
        )
    }

    fun onEnabledCardItemClick(position: Int) = changeVisibility(position, visible = false)

    fun onDisabledCardItemClick(position: Int) = changeVisibility(position, visible = true)

    private fun changeVisibility(position: Int, visible: Boolean) {
        fun source(screen: EditCardsHubScreenState) = if (visible) screen.disabledCards else screen.enabledCards

        // Resolve the tapped row before the animation. Other edits can shift the list in the meantime.
        val screen = state.value
        val card = source(screen).getOrNull(position)?.takeIf { it.isEnabled } ?: return
        val key = screen.accountAddress to card.hubName
        if (!pending.add(key)) return
        viewModelScope.launch {
            try {
                delay(ANIMATION_DURATION_DELAY)
                val current = state.value
                if (current.accountAddress != screen.accountAddress) return@launch
                if (source(current).none { it.hubName == card.hubName && it.isEnabled }) return@launch
                guarded {
                    cardsHubInteractor.updateCardVisibilityOnCardHub(screen.accountAddress, card.hubName, visible)
                }
            } finally {
                pending.remove(key)
            }
        }
    }

    private companion object {
        const val ANIMATION_DURATION_DELAY = 500L
    }
}
