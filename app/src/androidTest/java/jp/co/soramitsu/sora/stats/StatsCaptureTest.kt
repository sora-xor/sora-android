@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package jp.co.soramitsu.sora.stats

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import jp.co.soramitsu.common.domain.DEFAULT_ICON_URI
import jp.co.soramitsu.common.presentation.compose.neon.NeonBackground
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.feature_blockexplorer_api.domain.HistoryState
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.EventUiModel
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionStatus
import jp.co.soramitsu.feature_blockexplorer_api.stats.ActivityDay
import jp.co.soramitsu.feature_blockexplorer_api.stats.ActivityStats
import jp.co.soramitsu.feature_blockexplorer_impl.presentation.screen.AccountActivityScreen
import jp.co.soramitsu.feature_blockexplorer_impl.presentation.screen.NetworkActivityState
import jp.co.soramitsu.sora.testutil.captureDrawnBitmap
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Pictures of the Activity page with sample history, for review. Only on request (`-e statsCapture true`). */
@RunWith(AndroidJUnit4::class)
class StatsCaptureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val directory by lazy {
        File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "stats-capture").apply { mkdirs() }
    }

    @Before fun onlyOnRequest() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("statsCapture") == "true")
    }

    private fun shoot(name: String, language: String = "en", fontScale: Float = 1f, content: @Composable () -> Unit) {
        compose.setContent {
            val base = LocalContext.current
            val configuration = Configuration(LocalConfiguration.current).apply { setLocale(Locale.forLanguageTag(language)) }
            CompositionLocalProvider(
                LocalContext provides base.createConfigurationContext(configuration),
                LocalConfiguration provides configuration,
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) {
                SoraAppTheme {
                    Box(Modifier.fillMaxSize()) {
                        NeonBackground()
                        Box(Modifier.padding(horizontal = 16.dp, vertical = 48.dp)) { content() }
                    }
                }
            }
        }
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureDrawnBitmap()
        try {
            val background = bitmap.getPixel(0, 0)
            check((1..15).any { bitmap.getPixel(bitmap.width / 2, it * bitmap.height / 16) != background }) {
                "The Activity frame was blank"
            }
            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun stats(days: Int, fees: String?) = ActivityStats(
        firstDay = LocalDate.now().minusDays(days - 1L),
        days = List(days) {
            ActivityDay(sent = intArrayOf(0, 2, 1, 0, 3, 0, 1)[it % 7], received = intArrayOf(1, 0, 0, 2, 0, 0, 1)[it % 7], swapped = intArrayOf(0, 0, 3, 0, 1)[it % 5], other = if (it % 11 == 4) 1 else 0)
        },
        feesXor = fees?.toBigDecimal(),
    )

    private val yesterday = LocalDate.now().minusDays(1)

    private fun sampleTime(hour: Int, minute: Int) =
        yesterday.atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Composable
    private fun Activity(stats: ActivityStats) = AccountActivityScreen(
        modifier = Modifier.fillMaxSize(),
        historyState = HistoryState.History(
            endReached = stats.isComplete,
            events = listOf(
                EventUiModel.EventTimeSeparatorUiModel(yesterday.toString()),
                EventUiModel.EventTxUiModel.EventTransferOutUiModel("a", DEFAULT_ICON_URI, "cnVkoGs3rEMq…SRe8qm", "14:02", sampleTime(14, 2), "12.5 XOR", "~$0.03", TransactionStatus.COMMITTED),
                EventUiModel.EventTxUiModel.EventTransferInUiModel("b", sampleTime(11, 40), TransactionStatus.COMMITTED, DEFAULT_ICON_URI, "cnTQ1kbv7PBN…bbTZqK", "11:40", "+25 000 XOR", "~$0.05"),
            ),
            lastDays = stats,
        ),
        networkActivity = NetworkActivityState(walletId = "sample", accounts = emptyList(), loading = false),
        onRefreshClick = {}, onHistoryItemClick = {}, onMoreHistoryItemRequested = {}, onMoreNetworkHistoryRequested = {},
    )

    @Test fun activity() = shoot("activity-sample") { Activity(stats(30, "0.0274")) }
    @Test fun activityJapanese() = shoot("activity-sample-ja", "ja") { Activity(stats(30, "0.0274")) }
    @Test fun activityLargeText() = shoot("activity-sample-large", fontScale = 1.6f) { Activity(stats(30, "0.0274")) }
    @Test fun activityPart() = shoot("activity-sample-part") { Activity(stats(9, null)) }
}
