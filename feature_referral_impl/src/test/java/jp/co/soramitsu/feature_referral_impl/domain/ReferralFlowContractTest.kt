package jp.co.soramitsu.feature_referral_impl.domain

import io.mockk.*
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.*
import jp.co.soramitsu.feature_account_api.domain.interfaces.*
import jp.co.soramitsu.feature_assets_api.data.AssetsRepository
import jp.co.soramitsu.feature_blockexplorer_api.data.TransactionHistoryRepository
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.*
import jp.co.soramitsu.feature_referral_api.data.ReferralRepository
import jp.co.soramitsu.feature_referral_api.data.ReferralReward
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.WalletRepository
import jp.co.soramitsu.sora.substrate.models.ExtrinsicSubmitStatus
import jp.co.soramitsu.sora.substrate.runtime.*
import jp.co.soramitsu.sora.substrate.substrate.*
import jp.co.soramitsu.xsubstrate.encrypt.keypair.substrate.Sr25519Keypair
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAccountId
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.Assert.*
import java.math.BigDecimal

class ReferralFlowContractTest {
    private val assets = mockk<AssetsRepository>()
    private val users = mockk<UserRepository>()
    private val repo = mockk<ReferralRepository>()
    private val credentials = mockk<CredentialsRepository>()
    private val runtime = mockk<RuntimeManager>()
    private val history = mockk<TransactionHistoryRepository>(relaxed = true)
    private val keys = Sr25519Keypair(ByteArray(32) { 1 }, ByteArray(32) { 2 }, ByteArray(32) { 3 })
    private var selected = SoraAccount("owner", "Main")
    private val token = Token(SubstrateOptionsProvider.feeAssetId, "XOR", "SORA", 18, false, null, 1.0, 0.0, "$")
    private val fee = BigDecimal("0.0007")
    private val amount = BigDecimal("2.123456789012345678")
    private val review = ReferralAmount("owner", 18, 1, amount, fee)
    private val target = ReferralTarget("owner", "other")
    private val ownerId = ByteArray(32) { (it + 1).toByte() }
    private val otherId = ByteArray(32) { (it + 2).toByte() }
    private val subject = ReferralInteractor(assets, users, repo, mockk<WalletRepository>(), credentials, runtime, history)

    @Before fun setup() {
        coEvery { users.getCurSoraAccount() } answers { selected }
        coEvery { assets.getToken(SubstrateOptionsProvider.feeAssetId) } returns token
        coEvery { credentials.retrieveKeyPair(any()) } returns keys
        coEvery { repo.calcBondFee(any(), token) } returns fee
        coEvery { repo.calcUnbondFee(any(), token) } returns fee
        coEvery { repo.getSetReferrerFee(any(), token) } returns amount
        every { runtime.soraPublicKeyOrNull(any()) } answers {
            when (firstArg<String>()) {
                "owner", "alias-owner" -> ownerId.copyOf()
                "other", "alias-other" -> otherId.copyOf()
                else -> null
            }
        }
        every { runtime.toSoraAddressOrNull(any()) } answers {
            val id = firstArg<ByteArray?>()
            when {
                ownerId.contentEquals(id) -> "owner"
                otherId.contentEquals(id) -> "other"
                else -> null
            }
        }
    }
    @Test fun `invitation follows the selected wallet`() = runTest {
        assertEquals("polkaswap.io/#/referral/owner", subject.getInvitationLink())
        selected = SoraAccount("other", "Other")
        assertEquals("polkaswap.io/#/referral/other", subject.getInvitationLink())
    }
    @Test fun `referral input accepts a valid other account or its link`() = runTest {
        assertEquals(true to "other", subject.isLinkOrAddressOk("other"))
        assertEquals(true to "other", subject.isLinkOrAddressOk("https://polkaswap.io/#/referral/other"))
    }
    @Test fun `referral input rejects self invalid and empty addresses`() = runTest {
        assertEquals(false to "owner", subject.isLinkOrAddressOk("polkaswap.io/#/referral/owner"))
        assertEquals(false to "invalid", subject.isLinkOrAddressOk("invalid"))
        assertEquals(false to "", subject.isLinkOrAddressOk(""))
    }
    @Test fun `referral reward refresh targets only the selected wallet`() = runTest {
        coEvery { repo.updateReferralRewards(any()) } just Runs
        subject.updateReferrals(); selected = SoraAccount("other", "Other"); subject.updateReferrals()
        coVerifySequence { repo.updateReferralRewards("owner"); repo.updateReferralRewards("other") }
    }
    @Test fun `bond fee refreshes when the selected account changes`() = runTest {
        coEvery { repo.calcBondFee("other", token) } returns BigDecimal("0.002")
        assertEquals(fee, subject.calcBondFee()); selected = SoraAccount("other", "Other")
        assertEquals(BigDecimal("0.002"), subject.calcBondFee())
    }
    @Test fun `missing bond fee is retried instead of cached as zero`() = runTest {
        coEvery { repo.calcBondFee(any(), token) } returnsMany listOf(null, fee)
        assertEquals(BigDecimal.ZERO, subject.calcBondFee()); assertEquals(fee, subject.calcBondFee())
    }
    @Test fun `set referrer fee uses current account and preserves unavailable fallback`() = runTest {
        coEvery { repo.getSetReferrerFee("owner", token) } returns null
        coEvery { repo.getSetReferrerFee("other", token) } returns fee
        assertEquals(BigDecimal.ZERO, subject.getSetReferrerFee())
        selected = SoraAccount("other", "Other"); assertEquals(fee, subject.getSetReferrerFee())
    }
    @Test fun `missing fee token cannot authorize a referral submission`() = runTest {
        coEvery { assets.getToken(any()) } returns null
        try { subject.observeSetReferrer(target); fail("No token metadata") } catch (_: IllegalArgumentException) { }
        coVerify(exactly = 0) { repo.observeSetReferrer(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { history.saveTransaction(any(), any()) }
    }
    @Test fun `bond preserves exact amount wallet fee and explicit duplicate consent`() = runTest {
        val activity = slot<Sora2SubmissionActivity>(); val saved = slot<Transaction>()
        coEvery { repo.observeBond(keys, "owner", amount, token, fee, capture(activity)) } returns ExtrinsicSubmitStatus(true, "hash", "block")
        every { history.saveTransaction("owner", capture(saved)) } just Runs
        assertEquals(TransactionOutcome.Confirmed("hash", "block"), subject.observeBond(review, true))
        assertEquals(listOf(amount.toPlainString()), activity.captured.amounts)
        assertEquals(listOf(token.id), activity.captured.tokenIds)
        assertEquals(fee.toPlainString(), activity.captured.fee); assertTrue(activity.captured.duplicateConfirmed)
        val tx = saved.captured as Transaction.ReferralBond
        assertEquals(amount, tx.amount); assertSame(token, tx.token); assertEquals(fee, tx.base.fee)
        assertEquals("hash", tx.base.txHash); assertEquals("block", tx.base.blockHash); assertEquals(TransactionStatus.PENDING, tx.base.status)
    }
    @Test fun `unbond uses distinct activity and leaves duplicate consent unset`() = runTest {
        val activity = slot<Sora2SubmissionActivity>(); val saved = slot<Transaction>()
        coEvery { repo.observeUnbond(keys, "owner", amount, token, fee, capture(activity)) } returns ExtrinsicSubmitStatus(true, "unbond", "block")
        every { history.saveTransaction("owner", capture(saved)) } just Runs
        assertEquals(TransactionOutcome.Confirmed("unbond", "block"), subject.observeUnbond(review))
        assertFalse(activity.captured.duplicateConfirmed); assertEquals(listOf(amount.toPlainString()), activity.captured.amounts)
        val tx = saved.captured as Transaction.ReferralUnbond
        assertEquals(amount, tx.amount); assertEquals("unbond", tx.base.txHash); assertEquals(TransactionStatus.PENDING, tx.base.status)
    }
    @Test fun `set referrer binds the recipient and creates a non amount activity`() = runTest {
        val activity = slot<Sora2SubmissionActivity>(); val saved = slot<Transaction>()
        coEvery { repo.observeSetReferrer(keys, "owner", "other", token, capture(activity)) } returns ExtrinsicSubmitStatus(true, "set", "block")
        every { history.saveTransaction("owner", capture(saved)) } just Runs
        assertEquals(TransactionOutcome.Confirmed("set", "block"), subject.observeSetReferrer(target, true))
        assertTrue(activity.captured.duplicateConfirmed)
        val tx = saved.captured as Transaction.ReferralSetReferrer
        assertEquals("other", tx.who); assertTrue(tx.myReferrer); assertEquals(BigDecimal.ZERO, tx.base.fee)
    }
    @Test fun `lost bond response remains waiting with a recoverable activity`() = runTest {
        coEvery { repo.observeBond(any(), any(), any(), any(), any(), any()) } throws ExtrinsicSubmissionUnknownException("waiting", IllegalStateException("disconnected"), true)
        val saved = slot<Transaction>(); every { history.saveTransaction("owner", capture(saved)) } just Runs
        assertEquals(TransactionOutcome.Waiting("waiting", true), subject.observeBond(review))
        assertEquals("waiting", saved.captured.base.txHash); assertNull(saved.captured.base.blockHash)
        assertEquals(TransactionStatus.PENDING, saved.captured.base.status)
    }
    @Test fun `on chain failure stays failed even though activity reconciliation is pending`() = runTest {
        coEvery { repo.observeUnbond(any(), any(), any(), any(), any(), any()) } returns ExtrinsicSubmitStatus(false, "failed", "block")
        assertEquals(TransactionOutcome.FailedOnChain("failed", "block", TransactionChainFailure.EXECUTION_FAILED), subject.observeUnbond(review))
        verify { history.saveTransaction("owner", ofType<Transaction.ReferralUnbond>()) }
    }
    @Test fun `activity storage failure never rewrites a confirmed referral`() = runTest {
        coEvery { repo.observeSetReferrer(any(), any(), any(), any(), any()) } returns ExtrinsicSubmitStatus(true, "set", "block")
        every { history.saveTransaction(any(), any()) } throws IllegalStateException("storage unavailable")
        assertEquals(TransactionOutcome.Confirmed("set", "block"), subject.observeSetReferrer(target))
    }
    @Test fun `the signing key is wiped after signing, a failure and a changed review`() = runTest {
        val handed = mutableListOf<List<ByteArray>>()
        coEvery { credentials.retrieveKeyPair(any()) } answers {
            signingKey(handed)
        }
        coEvery { repo.observeBond(any(), any(), any(), any(), any(), any()) } answers {
            assertEquals(false, handed.last().isWiped())
            ExtrinsicSubmitStatus(true, "bond", "block")
        }
        coEvery { repo.observeSetReferrer(any(), any(), any(), any(), any()) } answers {
            assertEquals(false, handed.last().isWiped())
            throw IllegalStateException("refused")
        }
        subject.observeBond(review)
        assertTrue("after a bond", handed.last().isWiped())
        assertTrue(runCatching { subject.observeSetReferrer(target) }.isFailure)
        assertTrue("after a failure", handed.last().isWiped())
        coEvery { credentials.retrieveKeyPair(any()) } answers {
            selected = SoraAccount("other", "Other")
            signingKey(handed)
        }
        rejectChanged { subject.observeUnbond(review) }
        assertTrue("after a changed review", handed.last().isWiped())
        assertEquals(3, handed.size)
    }
    /** A key whose private parts are noted in [handed]. */
    private fun signingKey(handed: MutableList<List<ByteArray>>): Sr25519Keypair {
        val private = ByteArray(32) { 1 }
        val nonce = ByteArray(32) { 3 }
        handed += listOf(private, nonce)
        return Sr25519Keypair(private, ByteArray(32) { 2 }, nonce)
    }
    private fun List<ByteArray>.isWiped() = all { part -> part.all { it == 0.toByte() } }
    @Test fun `cancelled credentials do not submit or create an activity`() = runTest {
        coEvery { credentials.retrieveKeyPair(any()) } throws CancellationException("closed")
        try { subject.observeBond(review); fail("Cancellation must propagate") } catch (_: CancellationException) { }
        coVerify(exactly = 0) { repo.observeBond(any(), any(), any(), any(), any(), any()) }
        verify(exactly = 0) { history.saveTransaction(any(), any()) }
    }
    @Test fun `balance flow keeps missing values distinct from zero`() = runTest {
        every { repo.observeReferrerBalance("owner", token) } returns flowOf(null, BigDecimal.ZERO, amount)
        assertEquals(listOf(null, BigDecimal.ZERO, amount), subject.observeReferrerBalance().toList())
    }
    @Test fun `referrer and referral subscriptions capture wallet at collection time`() = runTest {
        val referrals = subject.observeReferrals(); val referrer = subject.observeMyReferrer()
        selected = SoraAccount("other", "Other")
        every { repo.observerReferrals("other") } returns flowOf("first", "second")
        every { repo.observeMyReferrer("other") } returns flowOf("sponsor", "")
        assertEquals(listOf("first", "second"), referrals.toList()); assertEquals(listOf("sponsor", ""), referrer.toList())
    }
    @Test fun `rewards retain integer precision and updated empty snapshots`() = runTest {
        every { repo.getReferralRewards() } returns flowOf(listOf(ReferralReward("address", "2123456789012345678")), emptyList())
        val snapshots = subject.getReferrals().toList()
        assertEquals(amount, snapshots[0].single().xorAmount)
        assertTrue(snapshots[1].isEmpty())
    }

    private suspend fun rejectChanged(action: suspend () -> Unit) {
        try {
            action()
            fail("The changed referral review should have been refused")
        } catch (_: ReferralReviewChanged) {
            // A new review must be presented before another submission.
        }
    }

    private fun noSubmission() {
        coVerify(exactly = 0) { repo.observeBond(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { repo.observeUnbond(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { repo.observeSetReferrer(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { history.saveTransaction(any(), any()) }
    }

    @Test fun `a changed owner or invalid referral target cannot reach the signing key`() = runTest {
        rejectChanged { subject.observeSetReferrer(target.copy(address = "owner")) }
        rejectChanged { subject.observeSetReferrer(target.copy(address = "invalid")) }
        selected = SoraAccount("replacement", "Other")
        rejectChanged { subject.observeSetReferrer(target, true) }
        rejectChanged { subject.observeBond(review) }
        rejectChanged { subject.observeUnbond(review, true) }
        coVerify(exactly = 0) { credentials.retrieveKeyPair(any()) }
        noSubmission()
    }

    @Test fun `alternate spellings of self and peer cannot be reviewed or submitted`() = runTest {
        for (address in listOf("alias-owner", "alias-other")) {
            assertEquals(false to address, subject.isLinkOrAddressOk(address))
            assertEquals(false to address, subject.isLinkOrAddressOk("https://polkaswap.io/#/referral/$address"))
            rejectChanged { subject.observeSetReferrer(target.copy(address = address), true) }
        }
        coVerify(exactly = 0) { credentials.retrieveKeyPair(any()) }
        noSubmission()
    }

    @Test fun `a noncanonical or undecodable selected account cannot authorize activation`() = runTest {
        for (owner in listOf("alias-owner", "invalid")) {
            selected = SoraAccount(owner, "Main")
            assertEquals(false to "other", subject.isLinkOrAddressOk("other"))
            rejectChanged { subject.observeSetReferrer(target.copy(owner = owner)) }
        }
        coVerify(exactly = 0) { credentials.retrieveKeyPair(any()) }
        noSubmission()
    }

    @Test fun `matching an invalid selected address cannot authorize a bond or unbond`() = runTest {
        for (owner in listOf("alias-owner", "invalid")) {
            selected = SoraAccount(owner, "Main")
            val terms = review.copy(owner = owner)
            rejectChanged { subject.observeBond(terms) }
            rejectChanged { subject.observeUnbond(terms, true) }
        }
        coVerify(exactly = 0) { credentials.retrieveKeyPair(any()) }
        noSubmission()
    }

    @Test fun `a recipient that resolves to self or stops round tripping after review cannot sign`() = runTest {
        assertEquals(true to "other", subject.isLinkOrAddressOk("other"))
        every { runtime.soraPublicKeyOrNull("other") } returns ownerId.copyOf()
        rejectChanged { subject.observeSetReferrer(target) }
        every { runtime.soraPublicKeyOrNull("other") } returns otherId.copyOf()
        every { runtime.toSoraAddressOrNull(otherId) } returns "replacement"
        rejectChanged { subject.observeSetReferrer(target, true) }
        coVerify(exactly = 0) { credentials.retrieveKeyPair(any()) }
        noSubmission()
    }

    @Test fun `SORA SS58 round trip authorizes only the canonical other account`() = runTest {
        val prefix = 69.toShort()
        val owner = ownerId.toAddress(prefix)
        val peer = otherId.toAddress(prefix)
        val foreign = otherId.toAddress(42.toShort())
        selected = SoraAccount(owner, "Main")
        every { runtime.soraPublicKeyOrNull(any()) } answers {
            val address = firstArg<String>()
            address.toAccountId().takeIf { it.size == 32 && SS58Encoder.extractAddressByte(address) == prefix }
        }
        every { runtime.toSoraAddressOrNull(any()) } answers { firstArg<ByteArray?>()?.toAddress(prefix) }
        for (address in listOf(owner, foreign)) {
            assertEquals(false to address, subject.isLinkOrAddressOk(address))
            rejectChanged { subject.observeSetReferrer(ReferralTarget(owner, address)) }
        }
        coVerify(exactly = 0) { credentials.retrieveKeyPair(any()) }
        noSubmission()
        assertEquals(true to peer, subject.isLinkOrAddressOk("https://polkaswap.io/#/referral/$peer"))
        coEvery { repo.observeSetReferrer(keys, owner, peer, token, any()) } returns
            ExtrinsicSubmitStatus(true, "set", "block")
        assertEquals(TransactionOutcome.Confirmed("set", "block"), subject.observeSetReferrer(ReferralTarget(owner, peer)))
        coVerify(exactly = 1) { credentials.retrieveKeyPair(selected) }
        coVerify(exactly = 1) { repo.observeSetReferrer(keys, owner, peer, token, any()) }
    }

    @Test fun `a fee token with changed identity or precision invalidates the review`() = runTest {
        coEvery { assets.getToken(token.id) } returns token.copy(precision = 17)
        rejectChanged { subject.observeBond(review) }
        coEvery { assets.getToken(token.id) } returns token.copy(id = "different")
        rejectChanged { subject.observeUnbond(review) }
        rejectChanged { subject.observeSetReferrer(target) }
        coVerify(exactly = 0) { credentials.retrieveKeyPair(any()) }
        noSubmission()
    }

    @Test fun `missing or changed invitation price and operation fee stop even confirmed retries`() = runTest {
        coEvery { repo.getSetReferrerFee("owner", token) } returns null
        rejectChanged { subject.observeBond(review, true) }
        coEvery { repo.getSetReferrerFee("owner", token) } returns amount + BigDecimal("0.000000000000000001")
        rejectChanged { subject.observeUnbond(review, true) }
        coEvery { repo.getSetReferrerFee("owner", token) } returns amount
        coEvery { repo.calcBondFee("owner", token) } returns null
        rejectChanged { subject.observeBond(review) }
        coEvery { repo.calcUnbondFee("owner", token) } returns fee + BigDecimal("0.000000000000000001")
        rejectChanged { subject.observeUnbond(review) }
        coVerify(exactly = 0) { credentials.retrieveKeyPair(any()) }
        noSubmission()
    }

    @Test fun `invitation count price and fee must map exactly to positive u128 amounts`() = runTest {
        val insufficientPrecision = BigDecimal("0.0000000000000000001")
        val invalid = listOf(
            review.copy(count = 0),
            review.copy(count = -1),
            review.copy(price = BigDecimal.ZERO),
            review.copy(price = -amount),
            review.copy(fee = BigDecimal.ZERO),
            review.copy(fee = -fee),
            review.copy(count = 10, price = insufficientPrecision),
            review.copy(fee = insufficientPrecision),
            review.copy(price = BigDecimal("170141183460469231731.687303715884105728"), count = 2),
        )
        for (terms in invalid) {
            assertFalse(terms.valid())
            val error = runCatching { subject.observeBond(terms) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
            assertFalse(error is ReferralReviewChanged)
        }
        coVerify(exactly = 0) { credentials.retrieveKeyPair(any()) }
        noSubmission()
    }

    @Test fun `changing the selected account during the fee request prevents key retrieval`() = runTest {
        coEvery { repo.calcBondFee("owner", token) } answers {
            selected = SoraAccount("replacement", "Other")
            fee
        }
        rejectChanged { subject.observeBond(review) }
        coVerify(exactly = 0) { credentials.retrieveKeyPair(any()) }
        noSubmission()
    }

    @Test fun `changing accounts during credential retrieval prevents submission and history writes`() = runTest {
        coEvery { credentials.retrieveKeyPair(any()) } answers {
            selected = SoraAccount("replacement", "Other")
            keys
        }
        rejectChanged { subject.observeUnbond(review) }
        coVerify(exactly = 1) { credentials.retrieveKeyPair(SoraAccount("owner", "Main")) }
        noSubmission()
    }

    @Test fun `equal prices with different scales preserve the reviewed amount and unbond fee`() = runTest {
        val quote = review.copy(count = 3, price = BigDecimal("0.07"), fee = BigDecimal("0.04"))
        val unbondFee = BigDecimal("0.040")
        coEvery { repo.getSetReferrerFee("owner", token) } returns BigDecimal("0.070")
        coEvery { repo.calcUnbondFee("owner", token) } returns unbondFee
        coEvery { repo.observeUnbond(keys, "owner", BigDecimal("0.21"), token, unbondFee, any()) } returns
            ExtrinsicSubmitStatus(true, "hash", "block")
        assertEquals(TransactionOutcome.Confirmed("hash", "block"), subject.observeUnbond(quote))
        coVerify(exactly = 0) { repo.calcBondFee(any(), any()) }
    }
}
