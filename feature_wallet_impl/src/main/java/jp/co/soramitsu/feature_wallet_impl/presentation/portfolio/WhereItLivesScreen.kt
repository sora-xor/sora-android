package jp.co.soramitsu.feature_wallet_impl.presentation.portfolio

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.IconButton
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import java.math.BigDecimal
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.compose.neon.NeonButton
import jp.co.soramitsu.common.presentation.compose.neon.NeonVariant
import jp.co.soramitsu.common.presentation.compose.neon.neonChrome
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.presentation.compose.theme.tokens.NeonType
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.TokenMarketBlock
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.rememberStatsFormat
import jp.co.soramitsu.feature_blockexplorer_api.stats.RangedStats
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsPoint
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import jp.co.soramitsu.feature_blockexplorer_api.stats.TokenMarket
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.MoveBlock
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioCalculator
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioHolding
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioReadiness
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioScope
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioToken
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.Readiness
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.TokenLocations
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.isTestnet
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.motion.TiltState
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.motion.tiltLayer
import jp.co.soramitsu.ui_core.component.button.properties.Size as ButtonSize
import jp.co.soramitsu.ui_core.component.text.FittedText
import jp.co.soramitsu.ui_core.lit.LitCutGlassPiece
import jp.co.soramitsu.ui_core.lit.litWell
import jp.co.soramitsu.ui_core.theme.customTypography
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal interface WhereItLivesActions {
    fun onBack()
    fun onSwapSheet(holdingKey: String)
    fun onMoveSheet(holdingKey: String)
    fun onSend(holdingKey: String)
    fun onReceiveOnSora2(walletId: String)
    fun onAssetDetails(holdingKey: String)
    fun onOpenPolkaswap(tokenId: String, holdingKey: String?)
}

/** Depths of the orbit at full deflection, x then y (portfolio-view SPEC §8). */
private object OrbitDepth {
    const val RING = 3f
    const val ORB = 8f
    const val SATELLITES = 15f
    const val POLKASWAP = 24f
    const val Y_RATIO = 0.6f
}

internal val ORBIT_HEIGHT = 252.dp

/** The orbit, and each satellite's amount on it, for tests. */
internal const val ORBIT_TEST_TAG = "WhereItLivesOrbit"
internal const val ORBIT_AMOUNT_TEST_TAG = "WhereItLivesOrbitAmount"
internal const val ORBIT_BADGE_TEST_TAG = "WhereItLivesOrbitBadge"

/** The orbit is on screen while the scroll has not passed its bottom (top bar space plus the orbit). */
/** The top bar: its row starts where the home's top row does. */
private val TOP_BAR_INSET = 16.dp
private val TOP_BAR_HEIGHT = 60.dp

/** The orbit starts under the top bar; its ring may pass behind the bar's lower part. */
private val ORBIT_TOP = TOP_BAR_INSET + TOP_BAR_HEIGHT - 16.dp

internal val ORBIT_BOTTOM = ORBIT_TOP + ORBIT_HEIGHT

/** "Where it lives" for one token (portfolio-view SPEC §5). The holdings list is the accessible truth. */
@Composable
internal fun WhereItLivesScreen(
    model: PortfolioModel,
    tokenId: String,
    format: PortfolioFormat,
    tilt: TiltState,
    scroll: ScrollState,
    actions: WhereItLivesActions,
    holdingKey: String? = null,
    market: RangedStats<TokenMarket>? = null,
    onRange: (StatsRange) -> Unit = {},
) {
    val n = MaterialTheme.neon
    val group = model.groups.firstOrNull { it.key == tokenId }
    val locations = remember(group) { group?.tokenLocations() }
    Box(Modifier.fillMaxSize()) {
        if (locations == null || group == null) {
            Text(
                stringResource(R.string.portfolio_token_gone),
                style = MaterialTheme.customTypography.paragraphM,
                color = n.textSecondary,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
            )
            TopBar(title = "", chrome = { 0f }, onBack = actions::onBack)
            return@Box
        }
        var selectedKey by rememberSaveable(tokenId, holdingKey) { mutableStateOf(holdingKey) }
        val selected = selectedKey?.let { key -> locations.holdings.firstOrNull { it.matchesKey(key) } }
            ?: locations.holdings.first()
        val tokenColor = tokenColor(model, tokenId, isDarkTheme)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(bottom = 28.dp)
        ) {
            Spacer(Modifier.height(ORBIT_TOP))
            Orbit(
                locations = locations,
                selectedNetwork = selected.network,
                tilt = tilt,
                format = format,
                onSatellite = { network ->
                    selectedKey = locations.holdings.firstOrNull { it.network == network }?.key
                },
            )
            TokenHeader(model, locations, format, group.amount)
            if (market != null) {
                Spacer(Modifier.height(18.dp))
                MarketCard(locations.token, market, format, onRange, Modifier.padding(horizontal = 16.dp))
            }
            Spacer(Modifier.height(22.dp))
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(
                    stringResource(R.string.portfolio_where_it_lives),
                    style = MaterialTheme.customTypography.headline1,
                    color = n.textPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(4.dp))
                Overline(
                    pluralStringResource(R.plurals.portfolio_holdings, locations.holdings.size, locations.holdings.size) + " · " +
                        pluralStringResource(R.plurals.portfolio_networks, locations.networks.size, locations.networks.size)
                )
            }
            Spacer(Modifier.height(12.dp))
            PortfolioCard(Modifier.padding(horizontal = 14.dp)) {
                locations.holdings.forEachIndexed { index, holding ->
                    if (index > 0) RowDivider()
                    HoldingItem(
                        model = model,
                        holding = holding,
                        rowCount = locations.holdings.size,
                        selected = holding.walletId == selected.walletId && holding.network == selected.network,
                        format = format,
                        color = tokenColor,
                        actions = actions,
                        onSelect = { selectedKey = holding.key },
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            PolkaswapCard(model, locations, actions, Modifier.padding(horizontal = 16.dp))
        }
        val threshold = with(LocalDensity.current) { 280.dp.toPx() }
        TopBar(
            title = stringResource(R.string.portfolio_where_it_lives_title, locations.token.symbol),
            chrome = { (scroll.value / threshold).coerceIn(0f, 1f) },
            onBack = actions::onBack,
        )
    }
}

private fun tokenColor(model: PortfolioModel, tokenId: String, dark: Boolean): Color =
    PortfolioPalette.slot(model.slots[tokenId] ?: 0, dark)

@Composable
private fun TopBar(title: String, chrome: () -> Float, onBack: () -> Unit) {
    val n = MaterialTheme.neon
    val titleAlpha by animateFloatAsState(if (chrome() >= 1f) 1f else 0f, label = "titleAlpha")
    Row(
        Modifier
            .fillMaxWidth()
            .neonChrome(n, chrome)
            .padding(top = TOP_BAR_INSET)
            .height(TOP_BAR_HEIGHT)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val back = stringResource(R.string.common_back)
        IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = back }) {
            PortfolioGlyph(Glyph.BACK, n.link, Modifier.size(20.dp))
        }
        Text(
            text = title,
            style = MaterialTheme.customTypography.textMBold,
            textAlign = TextAlign.Center,
            color = n.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp)
                .alpha(titleAlpha),
        )
        Spacer(Modifier.width(48.dp))
    }
}

/** Satellite angles per count (degrees, 0 = right, positive = down): left, right, then in front. */
private val SATELLITE_ANGLES = mapOf(
    1 to listOf(200.0),
    2 to listOf(195.0, 345.0),
    3 to listOf(190.0, 350.0, 100.0),
)

@Composable
private fun Orbit(
    locations: TokenLocations,
    selectedNetwork: WalletNetworkId,
    tilt: TiltState,
    format: PortfolioFormat,
    onSatellite: (WalletNetworkId) -> Unit,
) {
    val n = MaterialTheme.neon
    val dark = n.isDark
    // One satellite per network, in the wallet's order of networks.
    val networks = locations.networks
    val (amounts, swapReady) = remember(locations) {
        val totals = mutableMapOf<WalletNetworkId, BigDecimal>()
        val ready = mutableSetOf<WalletNetworkId>()
        for (holding in locations.holdings) {
            val network = holding.network
            totals[network] = (totals[network] ?: BigDecimal.ZERO) + holding.total
            if (network !in ready && PortfolioReadiness.swapBlock(holding) == null) ready.add(network)
        }
        totals to ready
    }
    val angles = SATELLITE_ANGLES[networks.size.coerceIn(1, 3)].orEmpty()
    val routeColor = MaterialTheme.neon.redText
    val lineColor = n.textPrimary.copy(alpha = if (dark) 0.22f else 0.18f)
    val ringColor = n.textPrimary.copy(alpha = if (dark) 0.16f else 0.14f)
    val muted = n.textTertiary.copy(alpha = 0.7f)
    val accent = n.polkaswapText
    val edge = Color.White.copy(alpha = if (dark) 0.2f else 0.9f)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val cy = ORBIT_HEIGHT * 0.54f
    val ry = 48.dp
    // The orbit is a picture drawn on a canvas that is not mirrored: it is laid out left to right in every language,
    // so the satellites and the gate stand where their lines are drawn.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = maxWidth
            val cx = width / 2
            // Narrow enough that the side satellites' amounts stay on screen.
            val rx = min(150.dp, (width - 96.dp) / 2)
            val gateX = width - 62.dp
            val gateY = 48.dp
            val places = with(density) {
                val onRing = networks.mapIndexed { index, network ->
                    val angle = (angles.getOrNull(index) ?: 0.0) * PI / 180
                    val text = format.amount(amounts.getValue(network))
                    // The pill is never wider than its satellite: a longer amount is set smaller or wraps there, and
                    // it is never taller than the amount set at full size within that width.
                    val oneLine = measurer.measure(text, NeonType.amountS, maxLines = 1, softWrap = false).size.width.toDp()
                    val pillWidth = min(oneLine + SATELLITE_PILL_PADDING * 2, SATELLITE_WIDTH)
                    val pillHeight = measurer.measure(
                        text = AnnotatedString(text),
                        style = NeonType.amountS,
                        constraints = Constraints(maxWidth = (SATELLITE_WIDTH - SATELLITE_PILL_PADDING * 2).roundToPx()),
                    ).size.height.toDp() + 2.dp
                    val x = cx + rx * cos(angle).toFloat()
                    // A side satellite stands near the screen's edge on a narrow phone: where its amount would not be
                    // whole on the screen however the phone is tilted, the satellite moves in as far as it must and
                    // its badge stays on the ring, so the amount stands a little off its badge's middle.
                    val inward = when {
                        x - pillWidth / 2 < SATELLITE_EDGE -> SATELLITE_EDGE - (x - pillWidth / 2)
                        x + pillWidth / 2 > width - SATELLITE_EDGE -> width - SATELLITE_EDGE - (x + pillWidth / 2)
                        else -> 0.dp
                    }.coerceIn(-SATELLITE_SHIFT_MAX, SATELLITE_SHIFT_MAX)
                    SatellitePlace(network, x, cy + ry * sin(angle).toFloat(), inward, pillWidth, pillHeight, front = sin(angle) > 0.5)
                }
                // The satellite in front of the ring stands below a side satellite's amount wherever the two would
                // meet (a long amount, a narrow phone, large text): never one over the other.
                onRing.map { place ->
                    val lowest = if (!place.front) null else onRing
                        .filter { !it.front && it.meets(place) }
                        .maxOfOrNull { it.pillBottom }
                    if (lowest == null) place else place.copy(y = maxOf(place.y, lowest + SATELLITE_GAP + SATELLITE_TOP))
                }
            }
            // As tall as its lowest amount needs (tilted as far as it goes): no digit is drawn over what comes under it.
            val orbitHeight = maxOf(
                ORBIT_HEIGHT,
                (places.maxOfOrNull { it.pillBottom } ?: 0.dp) + (OrbitDepth.SATELLITES * OrbitDepth.Y_RATIO).dp,
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(orbitHeight)
                    .testTag(ORBIT_TEST_TAG)
            ) {
                // The ring in perspective.
                Canvas(
                    Modifier
                        .fillMaxSize()
                        .tiltLayer(tilt, OrbitDepth.RING, OrbitDepth.RING * OrbitDepth.Y_RATIO)
                        .semantics { hideFromAccessibility() }
                ) {
                    val center = Offset(cx.toPx(), cy.toPx())
                    val radius = rx.toPx()
                    drawOval(
                        color = ringColor,
                        topLeft = Offset(center.x - radius, center.y - ry.toPx()),
                        size = Size(radius * 2, ry.toPx() * 2),
                        style = Stroke(1.dp.toPx()),
                    )
                }
                // The token's orb.
                Box(
                    Modifier
                        .offset(cx - ORB_SIZE / 2, cy - ORB_SIZE / 2)
                        .size(ORB_SIZE)
                        .tiltLayer(tilt, OrbitDepth.ORB, OrbitDepth.ORB * OrbitDepth.Y_RATIO)
                        .semantics { hideFromAccessibility() }
                ) {
                    TokenOrb(locations.token, ORB_SIZE)
                }
                // Links and satellites.
                Box(
                    Modifier
                        .fillMaxSize()
                        .tiltLayer(tilt, OrbitDepth.SATELLITES, OrbitDepth.SATELLITES * OrbitDepth.Y_RATIO)
                ) {
                    Canvas(
                        Modifier
                            .fillMaxSize()
                            .semantics { hideFromAccessibility() }
                    ) {
                        val center = Offset(cx.toPx(), cy.toPx())
                        val gate = Offset(gateX.toPx(), gateY.toPx())
                        places.forEach { place ->
                            val network = place.network
                            val p = Offset(place.x.toPx(), place.y.toPx())
                            // Up to the orb's edge, so the line never crosses the token's icon.
                            val toOrb = center - p
                            val orbEdge = center - toOrb / toOrb.getDistance() * (ORB_SIZE / 2).toPx()
                            drawLine(lineColor, p, orbEdge, strokeWidth = 1.dp.toPx(), cap = StrokeCap.Round)
                            val control = Offset((p.x + gate.x) / 2, minOf(p.y, gate.y) - 38.dp.toPx())
                            val path = Path().apply {
                                moveTo(p.x, p.y)
                                quadraticTo(control.x, control.y, gate.x, gate.y)
                            }
                            val ready = network in swapReady
                            drawPath(
                                path = path,
                                color = if (ready) routeColor else muted,
                                style = Stroke(
                                    width = if (ready) 2.dp.toPx() else 1.5.dp.toPx(),
                                    cap = StrokeCap.Round,
                                    pathEffect = if (ready) null else PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 6.dp.toPx())),
                                ),
                            )
                        }
                    }
                    val largest = amounts.values.maxOf { it.toDouble() }.takeIf { it > 0.0 } ?: 1.0
                    places.forEach { place ->
                        val network = place.network
                        val inward = place.inward
                        // Satellites are sized by amount: 32 dp for the smallest, 46 dp for the largest.
                        val amount = amounts.getValue(network)
                        val badge = 32.dp + 14.dp * (amount.toDouble() / largest).toFloat()
                        val label = networkName(network) + ", " + format.amount(amount, locations.token.symbol)
                        Column(
                            modifier = Modifier
                                .offset(place.x + inward - SATELLITE_WIDTH / 2, place.y - SATELLITE_TOP)
                                .width(SATELLITE_WIDTH)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(onClickLabel = label, role = Role.Button, onClick = { onSatellite(network) })
                                .semantics {
                                    contentDescription = label
                                    selected = network == selectedNetwork
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                Modifier
                                    .offset(x = -inward)
                                    .size(SATELLITE_BADGE_BOX)
                                    .testTag(ORBIT_BADGE_TEST_TAG),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier
                                        .clip(CircleShape)
                                        .border(2.dp, if (network in swapReady) routeColor else edge, CircleShape)
                                ) {
                                    NetworkBadge(network, badge)
                                }
                            }
                            Spacer(Modifier.height(2.dp))
                            // Set smaller where the pill is narrow, then on a second line: never cut.
                            FittedText(
                                AnnotatedString(format.amount(amount)),
                                NeonType.amountS.copy(color = n.textPrimary, textAlign = TextAlign.Center),
                                maxLines = Int.MAX_VALUE,
                                modifier = Modifier
                                    .testTag(ORBIT_AMOUNT_TEST_TAG)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (dark) Color.Black.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.85f))
                                    .padding(horizontal = SATELLITE_PILL_PADDING, vertical = 1.dp),
                            )
                        }
                    }
                }
                // The Polkaswap node.
                Column(
                    Modifier
                        .offset(gateX - 56.dp, gateY - 26.dp)
                        .width(112.dp)
                        .tiltLayer(tilt, OrbitDepth.POLKASWAP, OrbitDepth.POLKASWAP * OrbitDepth.Y_RATIO)
                        .semantics { hideFromAccessibility() },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PolkaswapDisc(52.dp)
                    Spacer(Modifier.height(4.dp))
                    Overline("Polkaswap")
                }
            }
        }
    }
}

/** The token's icon in the middle of the orbit. */
private val ORB_SIZE = 76.dp

/** Wide enough for a whole amount under the satellite. */
private val SATELLITE_WIDTH = 112.dp

/** The least between a satellite's amount and the screen's edge: a margin, and as far as the tilt moves it. */
private val SATELLITE_EDGE = 4.dp + OrbitDepth.SATELLITES.dp

/** Inside the amount's pill, at each side. */
private val SATELLITE_PILL_PADDING = 7.dp

/** The furthest a satellite moves in: its badge, moved back onto the ring, stays inside the satellite. */
private val SATELLITE_SHIFT_MAX = (SATELLITE_WIDTH - 52.dp) / 2

/** A satellite's badge in its square, from the satellite's top; its amount's pill starts under it. */
private val SATELLITE_BADGE_BOX = 52.dp

/** From a satellite's place on the ring up to its top (the badge's middle is on the ring). */
private val SATELLITE_TOP = SATELLITE_BADGE_BOX / 2

/** Room kept between the amount of a side satellite and the satellite in front of the ring. */
private val SATELLITE_GAP = 4.dp

/**
 * Where one satellite stands: its badge's middle at [x], [y] (on the ring, or under it in front), its amount's pill
 * [inward] from the badge's middle, [pillWidth] wide and at most [pillHeight] tall.
 */
private data class SatellitePlace(
    val network: WalletNetworkId,
    val x: Dp,
    val y: Dp,
    val inward: Dp,
    val pillWidth: Dp,
    val pillHeight: Dp,
    /** In front of the ring, under the token, rather than to one side. */
    val front: Boolean,
) {
    private val pillLeft get() = x + inward - pillWidth / 2
    private val pillRight get() = x + inward + pillWidth / 2
    private val pillTop get() = y - SATELLITE_TOP + SATELLITE_BADGE_BOX + 2.dp
    val pillBottom get() = pillTop + pillHeight

    /** Whether this satellite's amount and [other]'s badge or amount would stand in the same columns. */
    fun meets(other: SatellitePlace): Boolean {
        val otherLeft = minOf(other.x - SATELLITE_TOP, other.pillLeft)
        val otherRight = maxOf(other.x + SATELLITE_TOP, other.pillRight)
        return pillLeft < otherRight + SATELLITE_GAP && otherLeft < pillRight + SATELLITE_GAP
    }
}

@Composable
internal fun PolkaswapDisc(size: Dp, modifier: Modifier = Modifier) {
    // Cut red glass with the flower inlaid in white, as the Polkaswap disc is in the tab bar.
    LitCutGlassPiece(
        size = DpSize(size, size),
        radius = size / 2,
        glyph = painterResource(R.drawable.ic_polkaswap_40),
        glyphSize = DpSize(size * 0.56f, size * 0.56f),
        glyphKey = "polkaswap",
        pressed = false,
        modifier = modifier,
    )
}

/** The token's price: now, or at the moment under a finger, over the line it came along and its day. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MarketCard(
    token: PortfolioToken,
    market: RangedStats<TokenMarket>,
    format: PortfolioFormat,
    onRange: (StatsRange) -> Unit,
    modifier: Modifier = Modifier,
) {
    val n = MaterialTheme.neon
    val stats = rememberStatsFormat(format.fiatSymbol)
    var moment by remember { mutableStateOf<StatsPoint?>(null) }
    val line = market.value?.line?.takeIf { it.isDrawable }
    val touched = moment.takeIf { line != null }
    val change = line?.takeIf { market.shown != StatsRange.DAY }?.change ?: token.change24h
    PortfolioCard(modifier) {
        Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 18.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    (touched?.value ?: market.value?.price ?: token.price)?.let(stats::price) ?: PortfolioFormat.NO_VALUE,
                    style = MaterialTheme.customTypography.headline2,
                    color = n.textPrimary,
                    modifier = Modifier.alignByBaseline(),
                )
                if (touched != null) {
                    Text(
                        stats.moment(touched.at, market.shown),
                        style = NeonType.amountM,
                        color = n.textSecondary,
                        modifier = Modifier.alignByBaseline(),
                    )
                } else if (change != null) {
                    Text(
                        (if (change >= 0) "▲ " else "▼ ") + format.signedPercent(change),
                        style = NeonType.amountM,
                        color = if (change >= 0) n.textPrimary else n.redText,
                        modifier = Modifier.alignByBaseline(),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            TokenMarketBlock(
                stats = market,
                title = token.symbol,
                format = stats,
                onRange = onRange,
                onScrub = { moment = it },
                bleed = 18.dp,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TokenHeader(model: PortfolioModel, locations: TokenLocations, format: PortfolioFormat, amount: BigDecimal) {
    val n = MaterialTheme.neon
    val token = locations.token
    val testnetOnly = locations.networks.all { it.isTestnet }
    Column(Modifier.padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(token.symbol, style = MaterialTheme.customTypography.displayM, color = n.textPrimary)
            if (token.name.isNotBlank() && token.name != token.symbol) {
                Spacer(Modifier.width(10.dp))
                Text(
                    token.name,
                    style = MaterialTheme.customTypography.textM,
                    color = n.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        // The amount held is the page's figure: set smaller on a narrow screen or under larger text (never as small as
        // its value under it), then wrapped; never cut.
        FittedText(
            AnnotatedString(format.amount(amount, token.symbol)),
            NeonType.displayHero.copy(fontSize = 28.sp, lineHeight = (36f / 28f).em, color = n.textPrimary),
            maxLines = Int.MAX_VALUE,
            steps = 10,
            smallest = 18.sp,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // The value stands under the amount only when there is one: on a testnet, or with no price, the amount
            // stands alone, with no dash and no price note under it.
            format.holdingValue(locations.holdings, locations.countedFiat)?.let { value ->
                Text(
                    value,
                    style = NeonType.amountM.copy(fontWeight = FontWeight.Normal),
                    color = n.textSecondary,
                )
            }
            token.change24h?.takeIf { kotlin.math.abs(it) >= 0.0005 && !testnetOnly }?.let { change ->
                val up = change > 0
                Text(
                    (if (up) "▲ " else "▼ ") + format.signedPercent(change),
                    style = NeonType.amountM,
                    color = if (up) n.textPrimary else n.redText,
                )
            }
            // Without a price a token has no share of a total: the page does not say 0%.
            if (locations.countedFiat > 0.0) {
                Text(
                    if (model.scope == PortfolioScope.ALL) {
                        stringResource(R.string.portfolio_share_of_all, format.share(locations.share))
                    } else {
                        stringResource(R.string.portfolio_share_of_wallet, format.share(locations.share), model.selectedWallet?.name.orEmpty())
                    },
                    style = MaterialTheme.customTypography.textM,
                    color = n.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun HoldingItem(
    model: PortfolioModel,
    holding: PortfolioHolding,
    rowCount: Int,
    selected: Boolean,
    format: PortfolioFormat,
    color: Color,
    actions: WhereItLivesActions,
    onSelect: () -> Unit,
) {
    val n = MaterialTheme.neon
    val edge = n.polkaswapBrand
    val wallet = model.snapshot.walletForRow(holding.walletId, rowCount)
    Column(
        Modifier
            .animateContentSize()
            .background(if (selected) edge.copy(alpha = if (n.isDark) 0.08f else 0.04f) else Color.Transparent)
            .drawBehind {
                if (selected) {
                    drawRoundRect(
                        color = edge,
                        topLeft = Offset(0f, 12.dp.toPx()),
                        size = Size(3.dp.toPx(), size.height - 24.dp.toPx()),
                        cornerRadius = CornerRadius(2.dp.toPx()),
                    )
                }
            }
    ) {
        Box(Modifier.semantics { this.selected = selected }) {
            HoldingRow(model, holding, wallet, format, showLockedSummary = !selected, onClick = onSelect)
        }
        if (selected) {
            Column(
                Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Breakdown(holding, format, color)
                RouteCard(holding)
                HoldingActions(model, holding, actions)
                if (wallet != null && !wallet.selected) {
                    Text(
                        stringResource(R.string.portfolio_switch_note, wallet.name),
                        style = MaterialTheme.customTypography.textS,
                        color = n.textSecondary,
                    )
                }
            }
        }
    }
}

/** Transferable, Locked and Total counted, with a bar that uses a pattern, never colour alone. */
@Composable
private fun Breakdown(holding: PortfolioHolding, format: PortfolioFormat, color: Color) {
    val n = MaterialTheme.neon
    val symbol = holding.token.symbol
    val total = holding.total
    val locked = holding.locked
    val transferable = holding.transferable
    val stripe = Color.White.copy(alpha = if (n.isDark) 0.55f else 0.8f)
    val lockedColor = PortfolioPalette.locked(n.isDark)
    val exclusion = PortfolioCalculator.exclusion(holding)
    Column(
        Modifier
            .fillMaxWidth()
            .litWell(radius = 12.dp, depth = 2.6.dp)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val share = if (total.signum() > 0) transferable.toDouble() / total.toDouble() else 1.0
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .semantics { hideFromAccessibility() }
        ) {
            val gap = if (locked.signum() > 0) 2.dp.toPx() else 0f
            val a = (size.width - gap) * share.toFloat().coerceIn(0f, 1f)
            drawRect(color, size = Size(a, size.height))
            if (locked.signum() > 0) {
                val left = a + gap
                drawRect(lockedColor, topLeft = Offset(left, 0f), size = Size(size.width - left, size.height))
                clipRect(left = left) {
                    var x = left - size.height
                    while (x < size.width) {
                        drawLine(stripe, Offset(x, size.height), Offset(x + size.height, 0f), strokeWidth = 1.5.dp.toPx())
                        x += 4.dp.toPx()
                    }
                }
            }
        }
        BreakdownRow(stringResource(R.string.portfolio_transferable), format.amount(transferable, symbol)) {
            Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(color))
        }
        if (locked.signum() > 0) {
            BreakdownRow(stringResource(R.string.portfolio_locked), format.amount(locked, symbol)) {
                Canvas(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp))) {
                    drawRect(lockedColor)
                    drawLine(stripe, Offset(0f, size.height), Offset(size.width, 0f), strokeWidth = 2.dp.toPx())
                }
            }
        }
        BreakdownRow(
            if (exclusion == null) stringResource(R.string.portfolio_total_counted) else stringResource(R.string.portfolio_total_not_counted),
            format.amount(total, symbol),
            bold = true,
        )
    }
}

@Composable
private fun BreakdownRow(label: String, value: String, bold: Boolean = false, key: (@Composable () -> Unit)? = null) {
    val n = MaterialTheme.neon
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        key?.let {
            it()
            Spacer(Modifier.width(8.dp))
        }
        Text(label, style = MaterialTheme.customTypography.textM, color = n.textSecondary, modifier = Modifier.weight(1f))
        Text(
            value,
            style = NeonType.amountM.copy(fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold),
            color = n.textPrimary,
        )
    }
}

/** What stands between this holding and a swap. Never invents a route. */
@Composable
private fun RouteCard(holding: PortfolioHolding) {
    val n = MaterialTheme.neon
    val readiness = PortfolioReadiness.readiness(holding)
    val ready = PortfolioReadiness.swapBlock(holding) == null
    Column(
        Modifier
            .fillMaxWidth()
            .litWell(radius = 14.dp, depth = 2.2.dp)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HopChip(networkName(holding.network)) { NetworkBadge(holding.network, 22.dp) }
            Spacer(Modifier.width(8.dp))
            if (readiness == Readiness.TEST) {
                ReadinessChip(ready = false)
            } else {
                PortfolioGlyph(
                    Glyph.ARROW_RIGHT,
                    n.textTertiary,
                    Modifier
                        .size(16.dp)
                        .alpha(if (ready) 1f else 0.45f),
                )
                Spacer(Modifier.width(8.dp))
                HopChip("Polkaswap", muted = !ready) {
                    PolkaswapFlower(Modifier.size(16.dp), tint = n.polkaswapBrand)
                }
            }
        }
        val text = when (readiness) {
            Readiness.READY -> if (ready) stringResource(R.string.portfolio_route_runs_on_sora2)
                else stringResource(R.string.portfolio_nothing_transferable)
            Readiness.NONE -> stringResource(R.string.portfolio_route_runs_on_sora2) + " " +
                stringResource(R.string.portfolio_route_none, networkName(holding.network))
            Readiness.TEST -> stringResource(R.string.portfolio_route_test)
        }
        Text(text, style = MaterialTheme.customTypography.paragraphS, color = n.textPrimary)
    }
}

@Composable
private fun HopChip(label: String, muted: Boolean = false, icon: @Composable () -> Unit) {
    val n = MaterialTheme.neon
    Row(
        Modifier
            .alpha(if (muted) 0.72f else 1f)
            .clip(RoundedCornerShape(14.dp))
            .background(n.glassSolid)
            .padding(start = 4.dp, end = 10.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.customTypography.textSBold, color = n.textPrimary, maxLines = 1)
    }
}

/** One primary and two secondary actions, each with a reason when unavailable. */
@Composable
private fun HoldingActions(model: PortfolioModel, holding: PortfolioHolding, actions: WhereItLivesActions) {
    val n = MaterialTheme.neon
    val readiness = PortfolioReadiness.readiness(holding)
    val moveBlock = PortfolioReadiness.moveBlock(model.snapshot, holding)
    val network = networkName(holding.network)
    val reasons = mutableListOf<String>()
    val moveLabel = stringResource(R.string.portfolio_move)
    val sendLabel = stringResource(R.string.common_send)
    when (moveBlock) {
        MoveBlock.NO_OTHER_WALLET -> reasons += stringResource(R.string.portfolio_move_no_other_wallet, network)
        MoveBlock.SEND_UNAVAILABLE -> reasons += stringResource(R.string.portfolio_send_unavailable, network)
        MoveBlock.NOTHING_TRANSFERABLE -> Unit
        null -> Unit
    }
    val transferable = holding.transferable.signum() > 0
    if (!transferable && readiness != Readiness.READY) reasons += stringResource(R.string.portfolio_nothing_transferable)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (readiness) {
            Readiness.READY -> {
                NeonButton(
                    modifier = Modifier.fillMaxWidth(),
                    size = ButtonSize.Large,
                    variant = if (transferable) NeonVariant.Swap else NeonVariant.Primary,
                    text = stringResource(if (transferable) R.string.portfolio_swap_on_polkaswap else R.string.portfolio_receive_on_sora2),
                    leftIcon = if (transferable) painterResource(R.drawable.ic_polkaswap) else rememberGlyphPainter(Glyph.RECEIVE),
                    onClick = {
                        if (transferable) actions.onSwapSheet(holding.key) else actions.onReceiveOnSora2(holding.walletId)
                    },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    NeonButton(
                        modifier = Modifier.weight(1f),
                        size = ButtonSize.Small,
                        variant = NeonVariant.Secondary,
                        text = sendLabel,
                        leftIcon = rememberGlyphPainter(Glyph.SEND),
                        enabled = holding.sendAvailable && transferable,
                        onClick = { actions.onSend(holding.key) },
                    )
                    NeonButton(
                        modifier = Modifier.weight(1f),
                        size = ButtonSize.Small,
                        variant = NeonVariant.Secondary,
                        text = moveLabel,
                        leftIcon = rememberGlyphPainter(Glyph.MOVE),
                        enabled = moveBlock == null,
                        onClick = { actions.onMoveSheet(holding.key) },
                    )
                }
            }
            Readiness.NONE, Readiness.TEST -> {
                if (!holding.sendAvailable) reasons.add(0, stringResource(R.string.portfolio_send_unavailable, network))
                NeonButton(
                    modifier = Modifier.fillMaxWidth(),
                    size = ButtonSize.Large,
                    variant = NeonVariant.Primary,
                    text = stringResource(R.string.portfolio_send_on, network),
                    enabled = holding.sendAvailable && transferable,
                    onClick = { actions.onSend(holding.key) },
                )
                // One under the other: "Receive on SORA2" does not fit half a row in every language.
                NeonButton(
                    modifier = Modifier.fillMaxWidth(),
                    size = ButtonSize.Small,
                    variant = NeonVariant.Secondary,
                    text = stringResource(R.string.portfolio_receive_on_sora2),
                    onClick = { actions.onReceiveOnSora2(holding.walletId) },
                )
                NeonButton(
                    modifier = Modifier.fillMaxWidth(),
                    size = ButtonSize.Small,
                    variant = NeonVariant.Secondary,
                    text = moveLabel,
                    leftIcon = rememberGlyphPainter(Glyph.MOVE),
                    enabled = moveBlock == null,
                    onClick = { actions.onMoveSheet(holding.key) },
                )
            }
        }
        reasons.distinct().forEach { reason ->
            Text(reason, style = MaterialTheme.customTypography.textS, color = n.textSecondary)
        }
        if (!model.sample) {
            Text(
                text = stringResource(R.string.portfolio_asset_details),
                style = MaterialTheme.customTypography.textSBold,
                color = n.link,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(role = Role.Button, onClick = { actions.onAssetDetails(holding.key) })
                    .heightIn(min = 48.dp)
                    .wrapContentHeight(Alignment.CenterVertically),
            )
        }
    }
}

/** The checks that gate a swap, and one call to action. */
@Composable
private fun PolkaswapCard(model: PortfolioModel, locations: TokenLocations, actions: WhereItLivesActions, modifier: Modifier = Modifier) {
    val n = MaterialTheme.neon
    val sora2 = locations.holdings.firstOrNull { PortfolioReadiness.swapBlock(it) == null }
    val walletName = (sora2?.walletId?.let(model::wallet) ?: model.selectedWallet)?.name.orEmpty()
    PortfolioCard(modifier) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PolkaswapDisc(44.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Polkaswap", style = MaterialTheme.customTypography.headline2, color = n.textPrimary)
                    Text(stringResource(R.string.portfolio_polkaswap_body), style = MaterialTheme.customTypography.paragraphS, color = n.textSecondary)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                CheckLine(stringResource(R.string.portfolio_check_account, walletName), ok = true)
                CheckLine(
                    stringResource(if (sora2 != null) R.string.portfolio_swap_ready else R.string.portfolio_nothing_to_swap),
                    ok = sora2 != null,
                )
                CheckLine(stringResource(R.string.portfolio_check_available), ok = true)
                CheckLine(
                    stringResource(if (model.swapDisclaimerPending) R.string.portfolio_check_disclaimer_pending else R.string.portfolio_check_disclaimer_done),
                    ok = !model.swapDisclaimerPending,
                )
            }
            NeonButton(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                size = ButtonSize.Large,
                variant = NeonVariant.Swap,
                text = stringResource(R.string.portfolio_open_polkaswap),
                leftIcon = painterResource(R.drawable.ic_polkaswap),
                onClick = { actions.onOpenPolkaswap(locations.token.id, sora2?.key) },
            )
        }
    }
}
