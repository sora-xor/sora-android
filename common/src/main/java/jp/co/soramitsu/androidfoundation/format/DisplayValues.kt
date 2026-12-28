package jp.co.soramitsu.androidfoundation.format

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes as AndroidStringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource

sealed interface TextValue {
    data class SimpleText(val text: String) : TextValue
    data class StringRes(@AndroidStringRes val id: Int) : TextValue
}

@Composable
fun TextValue.retrieveString(): String = when (this) {
    is TextValue.SimpleText -> text
    is TextValue.StringRes -> stringResource(id)
}

fun TextValue.retrieveString(context: Context): String = when (this) {
    is TextValue.SimpleText -> text
    is TextValue.StringRes -> context.getString(id)
}

sealed interface ImageValue {
    data class ResImage(@DrawableRes val id: Int) : ImageValue
}

@Composable
fun ImageValue.retrievePainter(): Painter = when (this) {
    is ImageValue.ResImage -> painterResource(id)
}
