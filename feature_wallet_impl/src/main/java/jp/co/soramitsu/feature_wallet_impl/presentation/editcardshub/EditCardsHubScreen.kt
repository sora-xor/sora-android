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

import androidx.annotation.StringRes
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Icon
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.CardHubType
import jp.co.soramitsu.common.presentation.compose.neon.ContentCard
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography

enum class HubCardVisibility {
    VISIBLE_AND_ENABLED,
    VISIBLE_AND_DISABLED,
    NOT_VISIBLE_ENABLED,
    NOT_VISIBLE_DISABLED,
}

data class HubCardState(
    val hubName: String,
    val visibility: HubCardVisibility,
    @StringRes val hubTitle: Int,
) {

    val icon
        get() = when (visibility) {
            HubCardVisibility.VISIBLE_AND_ENABLED,
            HubCardVisibility.VISIBLE_AND_DISABLED -> R.drawable.ic_selected_accent_pin_24

            HubCardVisibility.NOT_VISIBLE_DISABLED,
            HubCardVisibility.NOT_VISIBLE_ENABLED -> R.drawable.ic_selected_pin_empty_24
        }

    val alpha
        get() = when (visibility) {
            HubCardVisibility.VISIBLE_AND_ENABLED,
            HubCardVisibility.NOT_VISIBLE_ENABLED -> 1f

            HubCardVisibility.NOT_VISIBLE_DISABLED,
            HubCardVisibility.VISIBLE_AND_DISABLED -> .3f
        }

    val isEnabled
        get() = when (visibility) {
            HubCardVisibility.VISIBLE_AND_ENABLED,
            HubCardVisibility.NOT_VISIBLE_ENABLED -> true

            HubCardVisibility.NOT_VISIBLE_DISABLED,
            HubCardVisibility.VISIBLE_AND_DISABLED -> false
        }
}

data class EditCardsHubScreenState(
    val enabledCards: List<HubCardState>,
    val disabledCards: List<HubCardState>,
    val accountAddress: String = "",
)

@Composable
fun EditCardsHubScreen(
    state: EditCardsHubScreenState,
    scrollState: ScrollState,
    onCardEnabled: (position: Int) -> Unit,
    onCardDisabled: (position: Int) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = Dimens.x2)
            .verticalScroll(scrollState),
    ) {
        if (state.enabledCards.isNotEmpty()) {
            EnabledCards(
                cardTitle = R.string.common_enabled,
                cards = state.enabledCards,
                onClick = onCardEnabled,
            )
        }

        if (state.disabledCards.isNotEmpty()) {
            EnabledCards(
                cardTitle = R.string.common_disabled,
                cards = state.disabledCards,
                onClick = onCardDisabled,
            )
        }
    }
}

@Composable
private fun EnabledCards(
    @StringRes cardTitle: Int,
    cards: List<HubCardState>,
    onClick: (Int) -> Unit,
) {
    ContentCard(
        modifier = Modifier.padding(top = Dimens.x2)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Dimens.x3),
            verticalArrangement = Arrangement.spacedBy(Dimens.x2)
        ) {
            Text(
                modifier = Modifier.padding(bottom = Dimens.x1_2),
                text = stringResource(id = cardTitle).uppercase(),
                style = MaterialTheme.customTypography.textS,
                color = MaterialTheme.customColors.fgSecondary,
            )
            cards.forEachIndexed { index, state ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(
                            enabled = state.isEnabled,
                            onClick = { onClick.invoke(index) }
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Dimens.x1)
                ) {
                    Icon(
                        modifier = Modifier
                            .size(size = Dimens.x3).alpha(state.alpha),
                        painter = painterResource(id = state.icon),
                        contentDescription = null,
                        tint = MaterialTheme.customColors.accentPrimary,
                    )
                    Text(
                        text = stringResource(id = state.hubTitle),
                        style = MaterialTheme.customTypography.textM,
                        color = MaterialTheme.customColors.fgPrimary,
                    )
                }
            }
        }
    }
}

@Preview
@Composable
private fun PreviewEditCardsHubScreen() {
    EditCardsHubScreen(
        state = EditCardsHubScreenState(
            enabledCards = listOf(
                HubCardState(
                    "a",
                    HubCardVisibility.VISIBLE_AND_ENABLED,
                    CardHubType.REFERRAL_SYSTEM.userName,
                )
            ),
            disabledCards = listOf(
                HubCardState(
                    "b",
                    HubCardVisibility.NOT_VISIBLE_ENABLED,
                    CardHubType.POOLS.userName,
                )
            ),
        ),
        scrollState = rememberScrollState(),
        onCardEnabled = { },
        onCardDisabled = { },
    )
}
