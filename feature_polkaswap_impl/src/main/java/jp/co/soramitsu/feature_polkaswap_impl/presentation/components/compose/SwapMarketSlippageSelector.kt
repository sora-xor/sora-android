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

package jp.co.soramitsu.feature_polkaswap_impl.presentation.components.compose

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import jp.co.soramitsu.ui_core.lit.litPlate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Divider
import androidx.compose.material.Icon
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.compose.neon.BleachedButton
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.util.testTagAsId
import jp.co.soramitsu.ui_core.component.button.properties.Order
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography

@Composable
internal fun SwapMarketSlippageSelector(
    market: String,
    slippage: String,
    isMarketSelectorEnabled: Boolean,
    onMarketClick: () -> Unit,
    onSlippageClick: () -> Unit,
    isSlippageSelectorEnabled: Boolean = true,
) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(vertical = Dimens.x1).litPlate(Dimens.x2, elevation = 4.dp)
            .clip(RoundedCornerShape(Dimens.x2)),
    ) {
        // A single bar at regular text sizes. Stack the two controls when space is tight.
        val compact = maxWidth >= 336.dp && LocalDensity.current.fontScale <= 1.1f
        val controls: @Composable (Modifier) -> Unit = { cell ->
            SwapSetting(cell, stringResource(R.string.polkaswap_market), market, isMarketSelectorEnabled, onMarketClick)
            if (!compact) Divider(Modifier.padding(horizontal = Dimens.x2), color = MaterialTheme.neon.hairline)
            SwapSetting(cell, stringResource(R.string.slippage), slippage, isSlippageSelectorEnabled, onSlippageClick)
        }
        if (compact) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { controls(Modifier.weight(1f)) }
        } else {
            Column { controls(Modifier.fillMaxWidth()) }
        }
    }
}

@Composable
private fun SwapSetting(modifier: Modifier, label: String, value: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier.testTagAsId(label)
            .then(if (enabled) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = Dimens.x1),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.customTypography.textS, color = MaterialTheme.customColors.fgSecondary)
        Text(
            value, Modifier.weight(1f, fill = false), style = MaterialTheme.customTypography.textSBold,
            color = MaterialTheme.customColors.fgPrimary, textAlign = TextAlign.End,
        )
        if (enabled) {
            Icon(
                painterResource(R.drawable.ic_chevron_down_rounded_16),
                contentDescription = null,
                tint = MaterialTheme.neon.redText,
                modifier = Modifier.size(Dimens.x2).rotate(-90f),
            )
        }
    }
}

@Composable
internal fun MarketSelector(
    modifier: Modifier = Modifier,
    value: String,
    enabled: Boolean = true,
    description: String,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            modifier = Modifier.fillMaxWidth(),
            text = description,
            textAlign = TextAlign.Center,
            style = MaterialTheme.customTypography.textXSBold,
            color = MaterialTheme.customColors.fgSecondary,
        )
        BleachedButton(
            modifier = Modifier
                .testTagAsId(description)
                .fillMaxWidth(),
            size = 48.dp,
            order = Order.SECONDARY,
            text = value,
            enabled = enabled,
            maxLines = 2,
            onClick = onClick,
        )
    }
}

@Preview(showBackground = true, backgroundColor = 16717215)
@Composable
private fun Preview() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentHeight(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SwapMarketSlippageSelector(
            market = "Smart",
            slippage = "0.15%",
            onMarketClick = { },
            onSlippageClick = { },
            isMarketSelectorEnabled = true,
        )
        MarketSelector(
            value = "Value",
            description = "Desc",
            onClick = {},
        )
    }
}
