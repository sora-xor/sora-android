package jp.co.soramitsu.feature_polkaswap_impl.domain

import io.mockk.*
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.*
import jp.co.soramitsu.common_wallet.domain.model.WithDesired
import jp.co.soramitsu.feature_account_api.domain.interfaces.*
import jp.co.soramitsu.feature_assets_api.data.AssetsRepository
import jp.co.soramitsu.feature_blockexplorer_api.data.TransactionHistoryRepository
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.*
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.*
import jp.co.soramitsu.feature_polkaswap_api.domain.model.*
import jp.co.soramitsu.sora.substrate.models.ExtrinsicSubmitStatus
import jp.co.soramitsu.sora.substrate.substrate.Sora2SubmissionActivity
import jp.co.soramitsu.xsubstrate.encrypt.keypair.substrate.Sr25519Keypair
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.Assert.*
import java.math.BigDecimal

@OptIn(ExperimentalCoroutinesApi::class)
class SwapInteractorBehaviorTest {
    private val assets = mockk<AssetsRepository>()
    private val credentials = mockk<CredentialsRepository>()
    private val users = mockk<UserRepository>()
    private val history = mockk<TransactionHistoryRepository>(relaxed = true)
    private val repo = mockk<PolkaswapRepository>()
    private val extrinsic = mockk<PolkaswapExtrinsicRepository>()
    private val subscription = mockk<PolkaswapSubscriptionRepository>()
    private val builder = mockk<TransactionBuilder>()
    private val keys = Sr25519Keypair(ByteArray(32) { 1 }, ByteArray(32) { 2 }, ByteArray(32) { 3 })
    private val transaction = mockk<Transaction.Swap>()
    private val wallet = SoraAccount("owner", "Main")
    private fun token(id: String) = Token(id, id.uppercase(), id.uppercase(), 18, true, null, 1.0, 0.0, "$")
    private val xor = token("xor")
    private val valToken = token("val")
    private val fee = BigDecimal("0.01")
    private val dex = PoolDex(0, "xor", "XOR")
    private val secondDex = PoolDex(1, "val", "VAL")
    private val subject = SwapInteractorImpl(assets, credentials, users, history, repo, extrinsic, subscription, builder)

    @Before fun setUp() {
        coEvery { users.getCurSoraAccount() } returns wallet
        coEvery { credentials.retrieveKeyPair(wallet) } returns keys
        coEvery { extrinsic.calcSwapNetworkFee(xor, "owner") } returns fee
        every { builder.buildSwap(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns transaction
    }

    private suspend fun discover() {
        coEvery { repo.getPoolBaseTokens() } returns listOf(dex, secondDex)
        coEvery { subscription.isSwapAvailable("xor", "val", any()) } returns true
        coEvery { subscription.getAvailableSources("xor", "val", 0) } returns listOf(Market.XYK)
        coEvery { subscription.getAvailableSources("xor", "val", 1) } returns listOf(Market.TBC)
        subject.fetchAvailableSources("xor", "val")
    }

    private suspend fun quote(desired: WithDesired = WithDesired.INPUT) = subject.calcDetails(
        xor, valToken, xor, BigDecimal("10.00"), desired, 1.0,
    )

    @Test fun `rate change uses the chosen market and the right side of the quote`() = runTest {
        discover()
        coEvery { subscription.getSwapQuote(xor, valToken, any(), any(), any(), 0) } returns
            SwapQuote(BigDecimal("9"), amountWithoutImpact = BigDecimal.TEN)
        coEvery { subscription.getSwapQuote(xor, valToken, any(), any(), any(), 1) } returns
            SwapQuote(BigDecimal("8"), amountWithoutImpact = BigDecimal("6"))
        assertEquals(0, quote()!!.priceImpactPercent!!.compareTo(BigDecimal("-10")))
        assertEquals(0, quote(WithDesired.OUTPUT)!!.priceImpactPercent!!.compareTo(BigDecimal("-25")))
        assertNull(SwapQuote(BigDecimal.ONE).priceImpactPercent(true))
        assertNull(SwapQuote(BigDecimal.ONE, amountWithoutImpact = BigDecimal.ZERO).priceImpactPercent(true))
    }

    @Test fun `input quote maximizes output and preserves route and minimum received`() = runTest {
        discover()
        coEvery { subscription.getSwapQuote(xor, valToken, any(), WithDesired.INPUT, emptyList(), 0) } returns SwapQuote(BigDecimal("20.00"))
        coEvery { subscription.getSwapQuote(xor, valToken, any(), WithDesired.INPUT, emptyList(), 1) } returns SwapQuote(BigDecimal("25.00"), listOf("xor", "missing", "val"))
        coEvery { assets.getToken("xor") } returns xor
        coEvery { assets.getToken("val") } returns valToken
        coEvery { assets.getToken("missing") } returns null
        val result = checkNotNull(quote())
        assertEquals(secondDex, result.dex)
        assertEquals(BigDecimal("25.00"), result.amount)
        assertEquals(0, result.per1.compareTo(BigDecimal("0.40")))
        assertEquals(0, result.per2.compareTo(BigDecimal("2.50")))
        assertEquals(0, result.minmax.compareTo(BigDecimal("24.75")))
        assertEquals(listOf("XOR", "VAL"), result.swapRoute)
        assertEquals(fee, result.networkFee)
    }

    @Test fun `output quote minimizes required input and adds slippage allowance`() = runTest {
        discover()
        coEvery { subscription.getSwapQuote(xor, valToken, any(), WithDesired.OUTPUT, any(), 0) } returns SwapQuote(BigDecimal("20.00"))
        coEvery { subscription.getSwapQuote(xor, valToken, any(), WithDesired.OUTPUT, any(), 1) } returns SwapQuote(BigDecimal("25.00"))
        val result = checkNotNull(quote(WithDesired.OUTPUT))
        assertEquals(dex, result.dex)
        assertEquals(BigDecimal("20.00"), result.amount)
        assertEquals(0, result.minmax.compareTo(BigDecimal("20.20")))
        assertNull(result.swapRoute)
    }

    @Test fun `missing fee stays unavailable and the next request retries`() = runTest {
        coEvery { extrinsic.calcSwapNetworkFee(xor, "owner") } returns null andThen fee
        val failure = runCatching { subject.fetchSwapNetworkFee(xor) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(fee, subject.fetchSwapNetworkFee(xor))
        assertEquals(fee, subject.fetchSwapNetworkFee(xor))
        coVerify(exactly = 3) { extrinsic.calcSwapNetworkFee(xor, "owner") }
    }

    @Test fun `opening the screen again reads the fee of the current runtime and quotes use it`() = runTest {
        discover()
        coEvery { subscription.getSwapQuote(any(), any(), any(), any(), any(), any()) } returns SwapQuote(BigDecimal("25"))
        coEvery { extrinsic.calcSwapNetworkFee(xor, "owner") } returnsMany listOf(fee, BigDecimal("0.02"))
        assertEquals(fee, subject.fetchSwapNetworkFee(xor))
        assertEquals(fee, checkNotNull(quote()).networkFee)
        assertEquals(BigDecimal("0.02"), subject.fetchSwapNetworkFee(xor))
        assertEquals(BigDecimal("0.02"), checkNotNull(quote()).networkFee)
        assertEquals(BigDecimal("0.02"), checkNotNull(quote()).networkFee)
        coVerify(exactly = 2) { extrinsic.calcSwapNetworkFee(xor, "owner") }
    }

    @Test fun `whole amounts preserve fractional exchange rates`() = runTest {
        discover()
        coEvery { subscription.getSwapQuote(any(), any(), any(), any(), any(), any()) } returns SwapQuote(BigDecimal("25"))
        val result = checkNotNull(subject.calcDetails(xor, valToken, xor, BigDecimal.TEN, WithDesired.INPUT, 1.0))
        assertEquals(0, result.per1.compareTo(BigDecimal("0.4")))
        assertEquals(0, result.per2.compareTo(BigDecimal("2.5")))
    }

    @Test fun `slippage limits stay within tolerance in whole units of the quoted token`() = runTest {
        discover()
        val token = valToken.copy(precision = 2)
        coEvery { subscription.getSwapQuote(any(), any(), any(), any(), any(), any()) } returns SwapQuote(BigDecimal("1.23"))
        val input = checkNotNull(subject.calcDetails(xor, token, xor, BigDecimal.ONE, WithDesired.INPUT, 1.0))
        assertEquals(BigDecimal("1.22"), input.minmax)
        val output = checkNotNull(
            subject.calcDetails(xor.copy(precision = 2), valToken, xor, BigDecimal.ONE, WithDesired.OUTPUT, 1.0)
        )
        assertEquals(BigDecimal("1.24"), output.minmax)
    }

    @Test fun `slippage cannot reduce a one unit output to a zero minimum`() = runTest {
        discover()
        val smallest = BigDecimal("0.000000000000000001")
        coEvery { subscription.getSwapQuote(any(), any(), any(), any(), any(), any()) } returns SwapQuote(smallest)
        assertEquals(smallest, checkNotNull(quote()).minmax)
    }

    @Test fun `explicit market only queries DEXes supporting that market`() = runTest {
        discover(); subject.setSwapMarket(Market.XYK)
        coEvery { subscription.getSwapQuote(any(), any(), any(), any(), listOf(Market.XYK), 0) } returns SwapQuote(BigDecimal.ONE)
        assertEquals(dex, quote()?.dex)
        assertEquals(Market.XYK, subject.observeSelectedMarket().first())
        coVerify(exactly = 0) { subscription.getSwapQuote(any(), any(), any(), any(), any(), 1) }
    }

    @Test fun `missing and zero quotes yield no executable swap`() = runTest {
        discover()
        coEvery { subscription.getSwapQuote(any(), any(), any(), any(), any(), 0) } returns null
        coEvery { subscription.getSwapQuote(any(), any(), any(), any(), any(), 1) } returns SwapQuote(BigDecimal.ZERO)
        assertNull(quote())
        coVerify(exactly = 0) { extrinsic.calcSwapNetworkFee(any(), any()) }
    }

    @Test fun `pair discovery falls back to smart when the selected market disappears`() = runTest {
        subject.setSwapMarket(Market.TBC)
        coEvery { repo.getPoolBaseTokens() } returns listOf(dex, secondDex)
        coEvery { subscription.isSwapAvailable("xor", "val", 0) } returns true
        coEvery { subscription.isSwapAvailable("xor", "val", 1) } returns false
        coEvery { subscription.getAvailableSources("xor", "val", 0) } returns listOf(Market.XYK)
        assertEquals(setOf(Market.SMART, Market.XYK), subject.fetchAvailableSources("xor", "val"))
        assertEquals(Market.SMART, subject.observeSelectedMarket().first())
        coVerify(exactly = 0) { subscription.getAvailableSources(any(), any(), 1) }
    }

    @Test fun `fixed output requires the maximum sold plus any fee charged to the pay token`() {
        val estimate = BigDecimal("2.00")
        val details = SwapDetails(estimate, BigDecimal.ONE, BigDecimal.ONE, BigDecimal("2.02"), fee, dex)
        fun check(pay: Token, balance: String) = subject.checkSwapBalances(
            pay, BigDecimal(balance), estimate, fee, if (pay.id == xor.id) BigDecimal(balance) else fee, xor,
            if (pay.id == xor.id) valToken else xor, BigDecimal.ZERO, estimate, WithDesired.OUTPUT, details,
        )

        assertEquals(valToken, check(valToken, "2.01"))
        assertNull(check(valToken, "2.02"))
        assertEquals(xor, check(xor, "2.02"))
        assertNull(check(xor, "2.03"))
    }

    @Test fun `balance checks distinguish input shortfall from fee shortfall and output funded fees`() {
        val details = SwapDetails(BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, BigDecimal("9"), fee, dex)
        fun check(from: Token = valToken, balance: String = "10", amount: String = "2", feeBalance: String = "1", to: Token = valToken, toBalance: String = "0", output: String = "10", desired: WithDesired = WithDesired.INPUT) = subject.checkSwapBalances(
            from, BigDecimal(balance), BigDecimal(amount), BigDecimal("1"), BigDecimal(feeBalance), xor,
            to, BigDecimal(toBalance), BigDecimal(output), desired, details,
        )
        assertEquals(valToken, check(amount = "11"))
        assertEquals(xor, check(from = xor, feeBalance = "2"))
        assertEquals(xor, check(feeBalance = "0"))
        assertNull(check(feeBalance = "0", to = xor))
        assertNull(check(feeBalance = "0", to = xor, output = "2", desired = WithDesired.OUTPUT))
        // The fee is 1. An output that is exactly the fee pays it; one unit less does not.
        val unit = BigDecimal("0.000000000000000001")
        assertNull(check(feeBalance = "0", to = xor, output = "1", desired = WithDesired.OUTPUT))
        assertEquals(xor, check(feeBalance = "0", to = xor, output = (BigDecimal.ONE - unit).toPlainString(), desired = WithDesired.OUTPUT))
        assertNull(check())
    }

    @Test fun `disclaimer changes and block subscriptions retain repository values`() = runTest {
        every { repo.getPolkaswapDisclaimerVisibility() } returns flowOf(true, false)
        coEvery { repo.setPolkaswapDisclaimerVisibility(false) } just Runs
        every { subscription.subscribeEachBlock() } returns flowOf("block-1", "block-2")
        assertEquals(listOf(true, false), subject.getPolkaswapDisclaimerVisibility().toList())
        subject.setPolkaswapDisclaimerVisibility(false)
        coVerify(exactly = 1) { repo.setPolkaswapDisclaimerVisibility(false) }
        assertEquals(listOf("block-1", "block-2"), subject.observePoolReserves().toList())
    }

    @Test fun `confirmed input swap persists exact reviewed amounts and duplicate consent`() = runTest {
        val activity = slot<Sora2SubmissionActivity>()
        coEvery { extrinsic.observeSwap(xor, valToken, keys, "owner", emptyList(), WithDesired.INPUT, BigDecimal("2.01"), BigDecimal("3.99"), 0, capture(activity)) } returns ExtrinsicSubmitStatus(true, "hash", "block")
        val outcome = subject.swap(xor, valToken, WithDesired.INPUT, BigDecimal("2.01"), BigDecimal("3.99"), fee, 0, BigDecimal("4.03"), true)
        assertEquals(TransactionOutcome.Confirmed("hash", "block"), outcome)
        assertTrue(subject.observeSwap().first())
        assertEquals(listOf("2.01", "4.03"), activity.captured.amounts)
        assertTrue("The signing key was not wiped", (keys.privateKey + keys.nonce).all { it == 0.toByte() })
        assertTrue(activity.captured.duplicateConfirmed)
        verify { builder.buildSwap("hash", "block", fee, TransactionStatus.PENDING, any(), xor, valToken, BigDecimal("2.01"), BigDecimal("4.03"), Market.SMART) }
        verify { history.saveTransaction("owner", transaction) }
    }

    @Test fun `output swap uses selected market and activity failures preserve the chain result`() = runTest {
        subject.setSwapMarket(Market.XYK)
        val activity = slot<Sora2SubmissionActivity>()
        coEvery { extrinsic.observeSwap(xor, valToken, keys, "owner", listOf(Market.XYK), WithDesired.OUTPUT, BigDecimal("4.03"), BigDecimal("2.02"), 0, capture(activity)) } returns ExtrinsicSubmitStatus(true, "hash", "block")
        every { history.saveTransaction(any(), any()) } throws IllegalStateException("cache unavailable")
        assertEquals(TransactionOutcome.Confirmed("hash", "block"), subject.swap(xor, valToken, WithDesired.OUTPUT, BigDecimal("4.03"), BigDecimal("2.02"), fee, 0, BigDecimal("2.01"), false))
        assertEquals(listOf("2.01", "4.03"), activity.captured.amounts)
        assertFalse(activity.captured.duplicateConfirmed)
        assertEquals(Market.XYK.name, activity.captured.market)
    }
}
