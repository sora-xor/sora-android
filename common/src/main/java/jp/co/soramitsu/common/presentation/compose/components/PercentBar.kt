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

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography

private val percentages = listOf(100, 75, 50, 25)

@Composable
fun PercentBar(onOptionSelect: (Int) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().background(MaterialTheme.transactionSurface)) {
        // Reserve breathing room on both sides of the widest label, including at the screen edge.
        val inset = with(LocalDensity.current) { 4.dp.roundToPx() }
        val labelWidth = constraints.maxWidth / percentages.size - inset * 2
        val measurer = rememberTextMeasurer()
        val headline = MaterialTheme.customTypography.headline2
        // One size for the entire row. A wrapped 100% would take a line away from the editor.
        val style = remember(labelWidth, measurer, headline) {
            var candidate = headline
            while (candidate.fontSize.value > 11f && percentages.any {
                measurer.measure("$it%", candidate, softWrap = false, maxLines = 1).size.width > labelWidth
            }) {
                candidate = headline.copy(fontSize = (candidate.fontSize.value - 1f).sp)
            }
            candidate
        }
        Row(Modifier.fillMaxWidth()) {
            percentages.forEach { percent ->
                Box(
                    modifier = Modifier.weight(1f)
                        .clickable(role = Role.Button) { onOptionSelect(percent) }
                        .heightIn(min = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        modifier = Modifier.fillMaxWidth(),
                        text = "$percent%",
                        textAlign = TextAlign.Center,
                        style = style,
                        color = MaterialTheme.customColors.fgPrimary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Preview
@Composable
private fun PreviewPercentageBar() {
    PercentBar {}
}
