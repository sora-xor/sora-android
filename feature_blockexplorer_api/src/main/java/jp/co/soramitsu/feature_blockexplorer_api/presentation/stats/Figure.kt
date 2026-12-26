package jp.co.soramitsu.feature_blockexplorer_api.presentation.stats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.presentation.compose.theme.tokens.NeonType
import jp.co.soramitsu.ui_core.theme.customTypography

/** Text this large needs the whole width for one figure. */
const val LARGE_TEXT = 1.3f

/** What stands for a figure that is not known: never a zero. */
const val NO_FIGURE = "—"

/** One figure under its name. */
@Composable
fun Figure(label: String, value: String, modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null) {
    val n = MaterialTheme.neon
    Column(modifier.semantics(mergeDescendants = true) { }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            leading?.invoke()
            Text(label, style = MaterialTheme.customTypography.textXS, color = n.textSecondary)
        }
        Spacer(Modifier.height(2.dp))
        Text(value, style = NeonType.amountM, color = n.textPrimary)
    }
}

/** Figures side by side, or one under another when the text is large. Each is given the modifier of its place. */
@Composable
fun Figures(vararg figures: @Composable (Modifier) -> Unit) {
    if (LocalDensity.current.fontScale >= LARGE_TEXT) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { figures.forEach { it(Modifier) } }
    } else {
        // The figures stand on one line also where one name takes two.
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Bottom) {
            figures.forEach { it(Modifier.weight(1f)) }
        }
    }
}

/** The first and the last day under a row of bars. Time runs from left to right in every language. */
@Composable
fun DaysFoot(first: String, last: String) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            Modifier.fillMaxWidth().clearAndSetSemantics { },
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            listOf(first, last).forEach {
                Text(it, style = MaterialTheme.customTypography.textXS, color = MaterialTheme.neon.textTertiary)
            }
        }
    }
}
