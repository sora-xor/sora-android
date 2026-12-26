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

package jp.co.soramitsu.feature_referral_impl.domain

import java.math.BigDecimal
import java.math.BigInteger
import java.util.Date
import javax.inject.Inject
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.domain.TransactionOutcome
import jp.co.soramitsu.common.util.ext.truncateUserAddress
import jp.co.soramitsu.common.util.mapBalance
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialsRepository
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import jp.co.soramitsu.feature_account_api.domain.interfaces.withKeyPair
import jp.co.soramitsu.feature_assets_api.data.AssetsRepository
import jp.co.soramitsu.feature_blockexplorer_api.data.TransactionHistoryRepository
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.Transaction
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionBase
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionStatus
import jp.co.soramitsu.feature_referral_api.data.ReferralRepository
import jp.co.soramitsu.feature_referral_impl.domain.model.Referral
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.WalletRepository
import jp.co.soramitsu.sora.substrate.runtime.RuntimeManager
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider
import jp.co.soramitsu.sora.substrate.substrate.Sora2SubmissionActivity
import jp.co.soramitsu.sora.substrate.substrate.sora2TransactionOutcome
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

class ReferralInteractor @Inject constructor(
    private val assetsRepository: AssetsRepository,
    private val userRepository: UserRepository,
    private val referralRepository: ReferralRepository,
    private val walletRepository: WalletRepository,
    private val credentialsRepository: CredentialsRepository,
    private val runtimeManager: RuntimeManager,
    private val transactionHistoryRepository: TransactionHistoryRepository,
) {

    private val referralLinkTemplate = "polkaswap.io/#/referral/"
    private var feeToken: Token? = null
    private suspend fun getFeeToken(): Token {
        return feeToken ?: fetchFeeToken().also { feeToken = it }
    }

    suspend fun selectedAddress(): String = userRepository.getCurSoraAccount().substrateAddress

    suspend fun updateReferrals() {
        val address = userRepository.getCurSoraAccount().substrateAddress
        referralRepository.updateReferralRewards(address)
    }

    suspend fun isLinkOrAddressOk(input: String): Pair<Boolean, String> {
        val address = if (input.contains(referralLinkTemplate)) {
            input.substringAfterLast(delimiter = "/")
        } else {
            input
        }
        val myAddress = userRepository.getCurSoraAccount().substrateAddress
        return validReferrer(myAddress, address) to address
    }

    // Identity belongs to the account ID. Require the runtime's canonical
    // spelling too, since Activity records the recipient as text.
    private fun validReferrer(owner: String, address: String): Boolean {
        val sender = runtimeManager.soraPublicKeyOrNull(owner) ?: return false
        val recipient = runtimeManager.soraPublicKeyOrNull(address) ?: return false
        return !sender.contentEquals(recipient) &&
            runtimeManager.toSoraAddressOrNull(sender) == owner &&
            runtimeManager.toSoraAddressOrNull(recipient) == address
    }

    suspend fun getInvitationLink(): String {
        val address = userRepository.getCurSoraAccount().substrateAddress
        return "$referralLinkTemplate$address"
    }

    suspend fun getSetReferrerFee(): BigDecimal {
        val address = userRepository.getCurSoraAccount().substrateAddress
        return referralRepository.getSetReferrerFee(address, getFeeToken()) ?: BigDecimal.ZERO
    }

    suspend fun calcBondFee(): BigDecimal {
        // A quote belongs to the current account and runtime; an unavailable fee must be retryable.
        return fetchBondFee(getFeeToken())
    }

    suspend fun calcUnbondFee(): BigDecimal =
        referralRepository.calcUnbondFee(selectedAddress(), getFeeToken()) ?: BigDecimal.ZERO

    private suspend fun fetchBondFee(feeToken: Token): BigDecimal {
        val address = userRepository.getCurSoraAccount().substrateAddress
        return referralRepository.calcBondFee(address, feeToken) ?: BigDecimal.ZERO
    }

    private suspend fun fetchFeeToken(): Token {
        return requireNotNull(assetsRepository.getToken(SubstrateOptionsProvider.feeAssetId))
    }

    suspend fun observeBond(
        review: ReferralAmount,
        confirmedDuplicate: Boolean = false,
    ): TransactionOutcome = submitAmount(review, bond = true, confirmedDuplicate)

    suspend fun observeUnbond(
        review: ReferralAmount,
        confirmedDuplicate: Boolean = false,
    ): TransactionOutcome = submitAmount(review, bond = false, confirmedDuplicate)

    private suspend fun submitAmount(
        review: ReferralAmount,
        bond: Boolean,
        confirmedDuplicate: Boolean,
    ): TransactionOutcome {
        require(review.valid())
        val soraAccount = userRepository.getCurSoraAccount()
        val owner = soraAccount.substrateAddress
        if (owner != review.owner) throw ReferralReviewChanged()
        val sender = runtimeManager.soraPublicKeyOrNull(owner) ?: throw ReferralReviewChanged()
        if (runtimeManager.toSoraAddressOrNull(sender) != owner) throw ReferralReviewChanged()
        val token = fetchFeeToken()
        if (token.id != SubstrateOptionsProvider.feeAssetId || token.precision != review.precision) {
            throw ReferralReviewChanged()
        }
        val price = referralRepository.getSetReferrerFee(owner, token)
        val fee = if (bond) referralRepository.calcBondFee(owner, token) else referralRepository.calcUnbondFee(owner, token)
        if (price == null || fee == null || price.compareTo(review.price) != 0 ||
            fee.compareTo(review.fee) != 0 || selectedAddress() != owner
        ) throw ReferralReviewChanged()

        val amount = review.amount
        val activity = Sora2SubmissionActivity.referralBond(
            bond = bond,
            tokenId = token.id,
            amount = amount,
            fee = fee,
        ).copy(duplicateConfirmed = confirmedDuplicate)
        val outcome = credentialsRepository.withKeyPair(soraAccount) { keypair ->
            if (selectedAddress() != owner) throw ReferralReviewChanged()
            sora2TransactionOutcome {
                if (bond) {
                    referralRepository.observeBond(keypair, owner, amount, token, fee, activity)
                } else {
                    referralRepository.observeUnbond(keypair, owner, amount, token, fee, activity)
                }
            }
        }
        saveToActivityBestEffort(owner) {
            val base = activityBase(outcome, fee)
            if (bond) Transaction.ReferralBond(base, amount, token)
            else Transaction.ReferralUnbond(base, amount, token)
        }
        return outcome
    }

    suspend fun observeSetReferrer(
        target: ReferralTarget,
        confirmedDuplicate: Boolean = false,
    ): TransactionOutcome {
        val soraAccount = userRepository.getCurSoraAccount()
        val referrer = target.address
        if (target.owner != soraAccount.substrateAddress || !validReferrer(target.owner, referrer)) {
            throw ReferralReviewChanged()
        }
        val feeToken = requireNotNull(assetsRepository.getToken(SubstrateOptionsProvider.feeAssetId))
        if (feeToken.id != SubstrateOptionsProvider.feeAssetId || selectedAddress() != target.owner) {
            throw ReferralReviewChanged()
        }
        val outcome = credentialsRepository.withKeyPair(soraAccount) { keypair ->
            if (selectedAddress() != target.owner) throw ReferralReviewChanged()
            sora2TransactionOutcome {
                referralRepository.observeSetReferrer(
                    keypair,
                    soraAccount.substrateAddress,
                    referrer,
                    feeToken,
                    Sora2SubmissionActivity.referralSetReferrer(
                        tokenId = feeToken.id,
                        referrer = referrer,
                    ).copy(duplicateConfirmed = confirmedDuplicate),
                )
            }
        }
        saveToActivityBestEffort(soraAccount.substrateAddress) {
            Transaction.ReferralSetReferrer(
                activityBase(outcome, BigDecimal.ZERO),
                who = referrer,
                myReferrer = true,
                token = feeToken,
            )
        }
        return outcome
    }

    private fun activityBase(outcome: TransactionOutcome, fee: BigDecimal) = TransactionBase(
        txHash = outcome.txHash,
        blockHash = (outcome as? TransactionOutcome.Confirmed)?.blockHash,
        fee = fee,
        status = TransactionStatus.PENDING,
        timestamp = Date().time,
    )

    private fun saveToActivityBestEffort(walletId: String, build: () -> Transaction) {
        try {
            transactionHistoryRepository.saveTransaction(walletId, build())
        } catch (_: Exception) {
            // Activity is rebuilt from the durable journal; it never changes a result.
        }
    }

    fun observeReferrerBalance(): Flow<BigDecimal?> = flow {
        val address = userRepository.getCurSoraAccount().substrateAddress
        emitAll(referralRepository.observeReferrerBalance(address, getFeeToken()))
    }

    fun observeReferrals(): Flow<String> = flow {
        val address = userRepository.getCurSoraAccount().substrateAddress
        emitAll(referralRepository.observerReferrals(address))
    }

    fun observeMyReferrer(): Flow<String> = flow {
        val address = userRepository.getCurSoraAccount().substrateAddress
        emitAll(referralRepository.observeMyReferrer(address))
    }

    fun getReferrals(): Flow<List<Referral>> {
        return referralRepository.getReferralRewards().map { list ->
            list.map {
                Referral(
                    it.referral.truncateUserAddress(),
                    mapBalance(BigInteger(it.amount), 18)
                )
            }
        }
    }
}
