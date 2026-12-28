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

package jp.co.soramitsu.common.presentation.compose.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.AlertDialog
import androidx.compose.material.Icon
import androidx.compose.material.LinearProgressIndicator
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.DEFAULT_ICON_URI
import jp.co.soramitsu.common.presentation.compose.TokenIcon
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.ui_core.lit.NameAndFigures
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailsItem(
    modifier: Modifier = Modifier,
    text: String,
    value1: String,
    value2: String? = null,
    value1Bold: Boolean = false,
    value1Uri: String? = null,
    value1Percent: Float? = null,
    hint: String? = null,
    valueColor: Color = MaterialTheme.customColors.fgPrimary,
    transaction: Boolean = false,
    compactFigures: Boolean = false,
) {
    var hintVisible by remember { mutableStateOf(false) }
    if (hintVisible && hint != null) {
        AlertDialog(
            backgroundColor = MaterialTheme.customColors.bgPage,
            title = {
                Text(
                    text = text,
                    color = MaterialTheme.customColors.fgPrimary,
                    style = MaterialTheme.customTypography.textSBold
                )
            },
            text = {
                Text(
                    text = hint,
                    color = MaterialTheme.customColors.fgPrimary,
                    style = MaterialTheme.customTypography.paragraphSBold
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { hintVisible = false }
                ) {
                    Text(
                        text = stringResource(id = R.string.common_ok),
                        color = MaterialTheme.neon.redText,
                    )
                }
            },
            onDismissRequest = {
                hintVisible = false
            },
        )
    }
    val label: @Composable (Modifier) -> Unit = { labelModifier ->
        Row(
            modifier = labelModifier,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                modifier = Modifier.weight(1f, fill = false).padding(horizontal = Dimens.x1_2),
                text = text,
                style = MaterialTheme.customTypography.textXSBold,
                color = MaterialTheme.customColors.fgSecondary,
            )
            if (hint != null) {
                Icon(
                    modifier = Modifier.size(Dimens.x2),
                    painter = painterResource(R.drawable.ic_neu_exclamation),
                    tint = MaterialTheme.customColors.fgSecondary,
                    contentDescription = null,
                )
            }
        }
    }
    val figures: @Composable (Modifier) -> Unit = { figuresModifier ->
        Column(
            modifier = figuresModifier,
            horizontalAlignment = Alignment.End,
        ) {
            val amounts: @Composable () -> Unit = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (value1Uri != null) TokenIcon(uri = value1Uri, size = Dimens.x2)
                    Text(
                        text = value1,
                        textAlign = TextAlign.End,
                        style = if (value1Bold) MaterialTheme.customTypography.textSBold else MaterialTheme.customTypography.textS,
                        color = valueColor,
                    )
                }
                if (!value2.isNullOrBlank()) {
                    Text(
                        text = value2,
                        textAlign = TextAlign.End,
                        style = MaterialTheme.customTypography.textXSBold,
                        color = MaterialTheme.customColors.fgSecondary,
                    )
                }
            }
            if (compactFigures && !value2.isNullOrBlank()) {
                // Keep both figures legible at their normal sizes. A long value takes its own line.
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Dimens.x1, Alignment.End),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) { amounts() }
            } else {
                amounts()
            }
            if (value1Percent != null) {
                LinearProgressIndicator(
                    modifier = Modifier.width(64.dp).clip(RoundedCornerShape(Dimens.x2)),
                    progress = value1Percent,
                    color = MaterialTheme.customColors.accentPrimary,
                    backgroundColor = MaterialTheme.customColors.bgSurfaceVariant,
                )
            }
        }
    }
    val info = if (hint == null) Modifier else Modifier
        .clickable(role = Role.Button) { hintVisible = true }
        .heightIn(min = 48.dp)
    if (transaction) {
        // Keep an exact fee, limit or total together. Let it take the whole line when needed.
        // The explanation applies to the entire row, including the amount.
        NameAndFigures(
            modifier = modifier
                .fillMaxWidth()
                .then(if (hint == null) Modifier.semantics(mergeDescendants = true) {} else info)
                .padding(vertical = Dimens.x1_2),
            name = { label(Modifier) },
            figures = { figures(Modifier) },
        )
    } else {
        Row(
            modifier = modifier.fillMaxWidth().wrapContentHeight(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            label(Modifier.weight(1f).then(info))
            figures(Modifier.weight(1.2f).padding(start = Dimens.x1))
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun PreviewSwapDetailsItem() {
    Column {
        DetailsItem(
            text = "Min received",
            value1 = "1.234 XOR",
            value2 = "~$3.45",
            value1Bold = true,
            hint = null,
        )
        DetailsItem(
            text = "Min received",
            value1 = "1.234 XOR",
            value2 = "~$3.45",
            value1Uri = DEFAULT_ICON_URI,
            hint = "some hint",
        )
        DetailsItem(
            text = "Min received",
            value1 = "0.4 %",
            value1Percent = 0.4f,
        )
    }
}
