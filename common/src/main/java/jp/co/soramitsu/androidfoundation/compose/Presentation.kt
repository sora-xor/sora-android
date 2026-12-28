package jp.co.soramitsu.androidfoundation.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId

@Composable
fun Any.toTitle(): String = when (this) {
    is Int -> stringResource(this)
    is String -> this
    else -> error("A title needs text or a string resource")
}

@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.testTagAsId(main: String, tag: String): Modifier = semantics {
    testTagsAsResourceId = true
    testTag = "$main/$tag"
}
