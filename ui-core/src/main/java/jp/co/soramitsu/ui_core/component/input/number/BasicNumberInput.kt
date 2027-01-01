package jp.co.soramitsu.ui_core.component.input.number

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.material.TextFieldColors
import androidx.compose.material.TextFieldDefaults
import androidx.compose.material.TextFieldDefaults.indicatorLine
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.ui_core.modifier.applyIf
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography
import kotlinx.coroutines.delay
import java.math.BigDecimal
import java.text.DecimalFormatSymbols
import java.util.Locale

/** How long the client can take to return a typed amount. */
private const val ANSWER_MILLIS = 1_000L

enum class DefaultCursorPosition {
    START, END
}

@OptIn(ExperimentalMaterialApi::class)
@Composable
fun BasicNumberInput(
    modifier: Modifier,
    initial: BigDecimal? = null,
    textStyle: TextStyle,
    contentPadding: PaddingValues =
        remember {
            PaddingValues(0.dp)
        },
    enabled: Boolean,
    precision: Int = 2,
    defaultCursorPosition: DefaultCursorPosition = DefaultCursorPosition.END,
    decimalFormatSymbols: DecimalFormatSymbols =
        remember(Locale.getDefault()) {
            DecimalFormatSymbols(
                Locale.getDefault()
            )
        },
    visualTransformation: VisualTransformation =
        remember {
            CurrencyGroupingVisualTransformation(
                decimalFormatSymbols = decimalFormatSymbols
            )
        },
    indicatorThickness: Dp = 0.dp,
    indicatorEnabled: Boolean = false,
    placeholder: (@Composable () -> Unit)? = null,
    cursorColor: Color = MaterialTheme.customColors.fgPrimary,
    textFieldColors: TextFieldColors = TextFieldDefaults.textFieldColors(
        textColor = MaterialTheme.customColors.fgPrimary,
        placeholderColor = MaterialTheme.customColors.fgSecondary,
        cursorColor = MaterialTheme.customColors.fgPrimary,
        focusedIndicatorColor = MaterialTheme.customColors.fgSecondary,
        unfocusedIndicatorColor = MaterialTheme.customColors.fgSecondary,
        backgroundColor = Color.Transparent
    ),
    focusRequester: FocusRequester? = null,
    onFocusChanged: ((Boolean) -> Unit)? = null,
    onKeyboardDone: (() -> Unit)? = null,
    onValueChanged: (BigDecimal) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }

    // Always validate the next edit with the current token's precision.
    val decimalFormatSymbolsValueFormatter by rememberUpdatedState(
        remember(precision) {
            DecimalFormatSymbolsBigDecimalFormatter().apply {
                decimalPrecision = precision
            }
        }
    )
    val currentOnValueChanged by rememberUpdatedState(onValueChanged)
    val currentSymbols by rememberUpdatedState(decimalFormatSymbols)

    val state = remember {
        NumberInputState().apply {
            show(initial, defaultCursorPosition, decimalFormatSymbolsValueFormatter, decimalFormatSymbols)
        }
    }

    /*
        The typed amount goes to the client and comes back as initial, a frame later or more.
        By then the next digits can be here, and an older amount must not replace them
     */
    LaunchedEffect(initial, precision) {
        when (state.compare(initial, decimalFormatSymbolsValueFormatter, decimalFormatSymbols)) {
            ScreenAmount.SHOWN -> return@LaunchedEffect
            /* A newer answer starts this effect again. Without one the client stays at this amount, and so does the field */
            ScreenAmount.LATE_ANSWER -> do {
                val told = state.toldCount
                delay(ANSWER_MILLIS)
            } while (told != state.toldCount)
            ScreenAmount.NEW -> Unit
        }

        state.show(initial, defaultCursorPosition, decimalFormatSymbolsValueFormatter, decimalFormatSymbols)
    }

    LaunchedEffect(state.toldCount) {
        delay(ANSWER_MILLIS)
        state.stopWaiting()
    }

    /* Using remember to prevent creation of new modifiers between recompositions */
    val reusableModifier = remember(
        focusRequester,
        onFocusChanged,
        indicatorEnabled,
        indicatorThickness,
        textFieldColors
    ) {
        modifier
            .applyIf(focusRequester != null) {
                focusRequester(focusRequester!!)
            }
            .applyIf(onFocusChanged != null) {
                onFocusChanged { onFocusChanged?.invoke(it.isFocused) }
            }
            .indicatorLine(
                enabled = indicatorEnabled,
                isError = false,
                interactionSource,
                textFieldColors,
                focusedIndicatorLineThickness = indicatorThickness,
                unfocusedIndicatorLineThickness = indicatorThickness,
            )
    }

    /* Using remember to prevent creation of new lambdas between recompositions */
    val reusableOnValueChange: (TextFieldValue) -> Unit = remember {
        { typed ->
            state.type(typed, decimalFormatSymbolsValueFormatter, currentSymbols)?.let { currentOnValueChanged(it) }
        }
    }

    /* Using remember to prevent creation of new objects between recompositions */
    val reusableKeyboardOptions = remember {
        KeyboardOptions.Default.copy(
            imeAction = ImeAction.Done,
            keyboardType = KeyboardType.Decimal,
        )
    }

    /* Using remember to prevent creation of new objects between recompositions */
    val reusableKeyboardActions = remember(onKeyboardDone) {
        KeyboardActions(
            onDone = { onKeyboardDone?.invoke() },
        )
    }

    /* Using remember to prevent creation of new objects between recompositions */
    val reusableCursorColor = remember(cursorColor) {
        SolidColor(cursorColor)
    }

    BasicTextField(
        value = state.value,
        onValueChange = reusableOnValueChange,
        modifier = reusableModifier,
        enabled = enabled,
        singleLine = true,
        maxLines = 1,
        textStyle = textStyle,
        keyboardOptions = reusableKeyboardOptions,
        keyboardActions = reusableKeyboardActions,
        visualTransformation = visualTransformation,
        cursorBrush = reusableCursorColor,
    ) { innerTextField: @Composable () -> Unit ->
        TextFieldDefaults.TextFieldDecorationBox(
            value = state.value.text,
            visualTransformation = visualTransformation,
            innerTextField = innerTextField,
            placeholder = placeholder,
            singleLine = true,
            enabled = enabled,
            interactionSource = interactionSource,
            contentPadding = contentPadding,
            colors = textFieldColors,
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xccdd23)
@Composable
private fun PreviewBasicNumberInput() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(18.dp)
    ) {
        BasicNumberInput(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight(),
//            initial = BigDecimal.valueOf(0.5),
            initial = null,
            enabled = true,
            onValueChanged = {

            },
            decimalFormatSymbols = DecimalFormatSymbols(Locale.getDefault()),
            textStyle = MaterialTheme.customTypography.textL,
            placeholder = {
                Text(
                    modifier = Modifier
                        .fillMaxWidth()
                        .wrapContentHeight(),
                    text = "0",
                    style = MaterialTheme.customTypography.displayS,
                    textAlign = TextAlign.End,
                    color = MaterialTheme.customColors.fgSecondary,
                )
            },
        )
    }
}
