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

package jp.co.soramitsu.feature_assets_impl.data

import androidx.room.withTransaction
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.data.network.dto.TokenInfoDto
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.domain.OptionsProvider
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.domain.WhitelistTokensManager
import jp.co.soramitsu.common.util.BuildUtils
import jp.co.soramitsu.common.util.Flavor
import jp.co.soramitsu.common.util.mapBalance
import jp.co.soramitsu.common_wallet.data.AssetLocalToAssetMapper
import jp.co.soramitsu.common_wallet.data.XorAssetBalance
import jp.co.soramitsu.common_wallet.data.XorBalanceDto
import jp.co.soramitsu.common_wallet.domain.BalanceWrapper
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.core_db.model.AssetLocal
import jp.co.soramitsu.core_db.model.AssetTokenWithFiatLocal
import jp.co.soramitsu.core_db.model.TokenBalanceMetadata
import jp.co.soramitsu.core_db.model.TokenLocal
import jp.co.soramitsu.feature_assets_api.data.AssetsRepository
import jp.co.soramitsu.feature_blockexplorer_api.data.SoraConfigManager
import jp.co.soramitsu.feature_blockexplorer_api.data.models.SoraCurrency
import jp.co.soramitsu.sora.substrate.models.ExtrinsicSubmitStatus
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider
import jp.co.soramitsu.sora.substrate.substrate.ExtrinsicManager
import jp.co.soramitsu.sora.substrate.substrate.Sora2SubmissionActivity
import jp.co.soramitsu.sora.substrate.substrate.SubstrateCalls
import jp.co.soramitsu.sora.substrate.substrate.faucetTransfer
import jp.co.soramitsu.sora.substrate.substrate.transfer
import jp.co.soramitsu.xsubstrate.encrypt.keypair.substrate.Sr25519Keypair
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Longest wait for one balance read of the last check before a transfer leaves the phone. An
 * answer normally takes well under a second.
 */
internal const val FRESH_BALANCE_READ_TIMEOUT_MILLIS = 15_000L

class AssetsRepositoryImpl @Inject constructor(
    private val db: AppDatabase,
    private val assetLocalToAssetMapper: AssetLocalToAssetMapper,
    private val extrinsicManager: ExtrinsicManager,
    private val substrateCalls: SubstrateCalls,
    private val soraConfigManager: SoraConfigManager,
    private val coroutineManager: CoroutineManager,
    private val whitelistTokensManager: WhitelistTokensManager,
) : AssetsRepository {

    private val tokensDeferred = CompletableDeferred<Unit>()
    private val assetsMutex = Mutex()

    /** Wallets whose balances were read before the token list walk of this run had finished. */
    private val readBeforeWalk = ConcurrentHashMap.newKeySet<String>()

    /** The walk changed which balances a wallet has; set before [tokensDeferred] completes. */
    @Volatile
    private var listChangedByWalk = false

    init {
        coroutineManager.applicationScope.launch {
            try {
                updateTokens()
            } catch (error: kotlinx.coroutines.CancellationException) {
                tokensDeferred.completeExceptionally(error)
                throw error
            } catch (error: Exception) {
                // Catalog availability must not terminate the wallet host. Consumers still fail
                // closed; no unverified runtime, token catalog or balance is substituted.
                tokensDeferred.completeExceptionally(error)
                jp.co.soramitsu.common.logger.WalletDiagnostics.recordException(error)
            }
        }
    }

    override suspend fun addFakeBalance(
        keypair: Sr25519Keypair,
        soraAccount: SoraAccount,
        assetIds: List<String>
    ) {
        if (!BuildUtils.isFlavors(Flavor.SORALUTION)) {
            return
        }
        assetIds.forEach { id ->
            extrinsicManager.submitExtrinsic(
                from = soraAccount.substrateAddress,
                keypair = keypair
            ) {
                faucetTransfer(
                    assetId = id,
                    target = soraAccount.substrateAddress,
                    amount = mapBalance(BigDecimal.valueOf(5), 18)
                )
            }
        }
    }

    // Catalog precision is u8. Reject fractions and overflow before constructing the u128 call.
    // A zero amount is allowed only for a fee estimate while the form is empty.
    private fun exactTransferUnits(value: BigDecimal, precision: Int): BigInteger? {
        if (precision !in 0..255 || value.signum() < 0) return null
        if (value.signum() == 0) return BigInteger.ZERO
        // A u128 has at most 39 digits. Bound expansion before shifting a large exponent.
        if (value.precision().toLong() - value.scale() + precision > 39) return null
        if (value.stripTrailingZeros().scale() > precision) return null
        return mapBalance(value, precision).takeIf { it.bitLength() <= 128 }
    }

    private fun transferUnits(amount: BigDecimal, token: Token): BigInteger =
        checkNotNull(exactTransferUnits(amount, token.precision)) { "SORA2_TRANSFER_AMOUNT_INVALID" }

    override suspend fun calcTransactionFee(
        from: String,
        to: String,
        token: Token,
        amount: BigDecimal
    ): BigDecimal? {
        val fee = extrinsicManager.calcFee(
            from = from,
        ) {
            transfer(
                token.id,
                to,
                transferUnits(amount, token)
            )
        }
        return fee?.let {
            // Transaction payment is always denominated in XOR, independently of the asset sent.
            mapBalance(it, OptionsProvider.defaultScale)
        }
    }

    override suspend fun displayAssets(assetIds: List<String>, soraAccount: SoraAccount) {
        db.assetDao().displayAssets(assetIds, soraAccount.substrateAddress)
    }

    private fun mapAsset(
        row: AssetTokenWithFiatLocal?,
        address: String,
        currency: SoraCurrency,
        requestedTokenId: String? = null,
        balance: AssetLocal? = row?.assetLocal,
    ): Asset? {
        if (row == null || balance?.accountAddress != address) return null
        if (requestedTokenId != null && row.token.id != requestedTokenId) return null
        return assetLocalToAssetMapper.map(row, currency, balance)
    }

    override suspend fun getAsset(assetId: String, address: String): Asset? {
        val selectedCurrency = soraConfigManager.getSelectedCurrency()
        val row = db.assetDao().getAssetWithToken(address, assetId, selectedCurrency.code)
        return mapAsset(row, address, selectedCurrency, assetId)
    }

    override suspend fun getAssetsActive(address: String): List<Asset> {
        val selectedCurrency = soraConfigManager.getSelectedCurrency()
        return db.assetDao().getAssetsActive(address, selectedCurrency.code)
            .mapNotNull { mapAsset(it, address, selectedCurrency) }
    }

    override suspend fun getAssetsWhitelist(address: String): List<Asset> {
        val selectedCurrency = soraConfigManager.getSelectedCurrency()
        val assetsLocal =
            db.assetDao().getAssetsWhitelist(address, selectedCurrency.code)
        val balances = insertAssetsInternal(address, assetsLocal, false)
        return assetsLocal.mapIndexedNotNull { index, local ->
            mapAsset(local, address, selectedCurrency, balance = balances[index])
        }
    }

    override suspend fun getToken(tokenId: String): Token? {
        val selectedCurrency = soraConfigManager.getSelectedCurrency()
        return db.assetDao().getTokensByList(listOf(tokenId), selectedCurrency.code)
            .firstOrNull { it.token.id == tokenId }
            ?.let { assetLocalToAssetMapper.map(it, selectedCurrency) }
    }

    override suspend fun getXORBalance(address: String, precision: Int, forDisplay: Boolean): XorAssetBalance {
        return substrateCalls.fetchXORBalances(address, forDisplay = forDisplay).let {
            BalanceWrapper.mapXorBalance(it, precision)
        }
    }

    override suspend fun hideAssets(assetIds: List<String>, soraAccount: SoraAccount) {
        db.assetDao().hideAssets(assetIds, soraAccount.substrateAddress)
    }

    override suspend fun isWhitelistedToken(tokenId: String): Boolean {
        return db.assetDao().getWhitelistOfToken(tokenId).isNullOrEmpty().not()
    }

    override suspend fun observeTransfer(
        keypair: Sr25519Keypair,
        from: String,
        to: String,
        token: Token,
        amount: BigDecimal,
        fee: BigDecimal,
        validateSelectedWallet: suspend () -> Unit,
        confirmedDuplicate: Boolean,
    ): ExtrinsicSubmitStatus {
        val transferAmount = transferUnits(amount, token)
        check(transferAmount > BigInteger.ZERO) { "SORA2_TRANSFER_AMOUNT_INVALID" }
        val reviewedFee = checkNotNull(exactTransferUnits(fee, OptionsProvider.defaultScale)?.takeIf { it.signum() > 0 }) {
            "SORA2_TRANSFER_REVIEWED_FEE_INVALID"
        }
        return extrinsicManager.submitFeeQualifiedAndWatchExtrinsic(
            from = from,
            keypair = keypair,
            reviewedFee = reviewedFee,
            useBatchAll = false,
            activity = Sora2SubmissionActivity.transfer(
                tokenId = token.id,
                amount = amount,
                recipient = to,
                fee = fee,
            ).copy(duplicateConfirmed = confirmedDuplicate),
            preSigningValidation = validateSelectedWallet,
            validateBalances = { exactFee ->
                validateSelectedWallet()
                requireExactTransferBalances(
                    from = from,
                    token = token,
                    transferAmount = transferAmount,
                    exactFee = exactFee,
                )
            },
        ) {
            transfer(
                assetId = token.id,
                to = to,
                amount = transferAmount
            )
        }
    }

    /**
     * Runs at ExtrinsicManager's last pre-transport boundary against fresh chain storage.
     *
     * This is the one read of a transfer that goes over the selected node's WebSocket, and it
     * runs while the wallet lock is held. A disconnected socket keeps a request queued without
     * any time limit, and switching to another node needs the same lock, so an unanswered read
     * would leave the transfer spinning on a node the app could no longer leave. Each read
     * therefore gets [FRESH_BALANCE_READ_TIMEOUT_MILLIS]; when it passes, the transfer ends as
     * "not sent" (nothing was handed to the network yet) and the lock is released.
     */
    private suspend fun requireExactTransferBalances(
        from: String,
        token: Token,
        transferAmount: BigInteger,
        exactFee: BigInteger,
    ) {
        val xorBalance = freshBalanceRead { substrateCalls.fetchXORBalances(from) }
        val xorTransferable = BalanceWrapper.calcTransferable(xorBalance)
        val xorRequired = exactFee + if (
            token.id == SubstrateOptionsProvider.feeAssetId
        ) {
            transferAmount
        } else {
            BigInteger.ZERO
        }
        check(xorTransferable >= xorRequired) {
            "SORA2_TRANSFER_XOR_BALANCE_INSUFFICIENT"
        }
        // The node withdraws the fee first and refuses the transaction when that would take the
        // free balance below the frozen amount, where the reserved balance gives no discount.
        // An account with reserved and frozen XOR can therefore have enough for the amount and
        // still be unable to pay the fee.
        check(BalanceWrapper.calcPayableAsFee(xorBalance) >= exactFee) {
            "SORA2_TRANSFER_XOR_FEE_LOCKED"
        }
        if (token.id != SubstrateOptionsProvider.feeAssetId) {
            val assetBalances = freshBalanceRead {
                substrateCalls.fetchTransferableBalances(
                    from,
                    listOf(token.id),
                )
            }
            check(assetBalances.size == 1 && assetBalances.single() >= transferAmount) {
                "SORA2_TRANSFER_ASSET_BALANCE_INSUFFICIENT"
            }
        }
    }

    private suspend fun <T : Any> freshBalanceRead(read: suspend () -> T): T =
        withTimeoutOrNull(FRESH_BALANCE_READ_TIMEOUT_MILLIS) { read() }
            // An IOException: screens say that the network could not be reached and that
            // nothing was sent.
            ?: throw IOException("SORA2_TRANSFER_BALANCE_READ_TIMED_OUT")

    override fun subscribeAsset(address: String, tokenId: String): Flow<Asset?> = flow {
        val selectedCurrency = soraConfigManager.getSelectedCurrency()
        val f = db.assetDao().subscribeAsset(address, tokenId, selectedCurrency.code)
            .distinctUntilChanged()
            .map { row -> mapAsset(row, address, selectedCurrency, tokenId) }
        emitAll(f)
    }

    override fun subscribeAssetsActive(address: String): Flow<List<Asset>> = flow {
        val selectedCurrency = soraConfigManager.getSelectedCurrency()
        val f = db.assetDao().subscribeAssetsActive(address, selectedCurrency.code).map {
            it.mapNotNull { row -> mapAsset(row, address, selectedCurrency) }
        }
        emitAll(f)
    }

    override fun subscribeAssetsOfWhitelist(address: String): Flow<List<Asset>> = flow {
        val selectedCurrency = soraConfigManager.getSelectedCurrency()
        val f = db.assetDao().subscribeAssetsOfWhitelist(address, selectedCurrency.code).map {
            it.mapNotNull { row -> mapAsset(row, address, selectedCurrency) }
        }
        emitAll(f)
    }

    override fun subscribeAssetsFavorite(address: String): Flow<List<Asset>> = flow {
        val selectedCurrency = soraConfigManager.getSelectedCurrency()
        val f = db.assetDao().subscribeAssetsFavorite(address, selectedCurrency.code).map {
            it.mapNotNull { row -> mapAsset(row, address, selectedCurrency) }
        }
        emitAll(f)
    }

    override fun subscribeAssetsVisible(address: String): Flow<List<Asset>> = flow {
        val selectedCurrency = soraConfigManager.getSelectedCurrency()
        val f = db.assetDao().subscribeAssetsVisible(address, selectedCurrency.code).map {
            it.mapNotNull { row -> mapAsset(row, address, selectedCurrency) }
        }
        emitAll(f)
    }

    override fun subscribeAssetsNotListed(address: String): Flow<List<Asset>> = flow {
        val selectedCurrency = soraConfigManager.getSelectedCurrency()
        // A blacklisted token is stored outside the whitelist, under the empty list name.
        val f = db.assetDao().subscribeAssetsOfWhitelist(address, selectedCurrency.code, whitelist = "").map { rows ->
            val notListed = whitelistTokensManager.blacklistIds
            rows.mapNotNull { row ->
                if (row.token.id !in notListed) return@mapNotNull null
                mapAsset(row, address, selectedCurrency)?.takeIf { it.balance.total > BigDecimal.ZERO }
            }
        }
        emitAll(f)
    }

    override suspend fun toggleVisibilityOfToken(
        tokenId: String,
        visibility: Boolean,
        soraAccount: SoraAccount
    ) {
        db.assetDao().toggleVisibilityOfToken(tokenId, visibility, soraAccount.substrateAddress)
    }

    override suspend fun tokensList(): List<Token> {
        tokensDeferred.await()
        val selectedCurrency = soraConfigManager.getSelectedCurrency()
        return db.assetDao().getTokensOfWhitelist(selectedCurrency.code).map { local ->
            assetLocalToAssetMapper.map(local, selectedCurrency)
        }
    }

    override fun subscribeTokensList(): Flow<List<Token>> = flow {
        val selectedCurrency = soraConfigManager.getSelectedCurrency()
        val tokens = db.assetDao().subscribeTokens(selectedCurrency.code).map { list ->
            list.map { assetLocalToAssetMapper.map(it, selectedCurrency) }
        }
        emitAll(tokens)
    }

    override fun subscribeNewestPriceMillis(): Flow<Long?> = flow {
        val selectedCurrency = soraConfigManager.getSelectedCurrency()
        emitAll(
            db.assetDao().subscribeNewestFiatPriceTime(selectedCurrency.code)
                .map { seconds -> seconds?.takeIf { it > 0 }?.let(TimeUnit.SECONDS::toMillis) }
        )
    }

    private suspend fun updateTokens() {
        val tokens: List<TokenInfoDto> = substrateCalls.fetchAssetsList()
        val notListedBefore = whitelistTokensManager.blacklistIds.toSet()
        whitelistTokensManager.updateWhitelistStorage()
        val whitelist = whitelistTokensManager.whitelistIds.toHashSet()
        val dao = db.assetDao()
        val stored = dao.getTokenLocals()
        val existing = stored.associateByTo(HashMap()) { it.id }
        val curTokens = stored.map { TokenBalanceMetadata(it.id, it.precision, it.whitelistName) }
        val inserts = mutableListOf<TokenLocal>()
        val updates = mutableListOf<TokenLocal>()
        for (token in tokens) {
            val local = TokenLocal(
                token.id,
                token.name,
                token.symbol,
                token.precision,
                token.isMintable,
                if (token.id in whitelist) AssetHolder.DEFAULT_WHITE_LIST_NAME else "",
                AssetHolder.isHiding(token.id),
            )
            // Compare repeated IDs against the last queued update. New IDs stay in insert order.
            val previous = existing.replace(local.id, local)
            if (previous == null) inserts += local
            else if (previous != local) updates += local
        }
        // Observers also read the blacklist and icon files, which refresh outside Room.
        // Keep one notification for an unchanged nonempty catalog so they remap those values.
        if (inserts.isEmpty() && updates.isEmpty() && tokens.isNotEmpty()) {
            updates += existing.getValue(tokens.first().id)
        }
        if (inserts.isNotEmpty()) dao.insertTokenList(inserts)
        if (updates.isNotEmpty()) dao.updateTokenList(updates)
        val allTokens = dao.getTokenBalanceMetadata()
        // A wallet with stored rows may have read its balances while this walk was running, with
        // the token list as it was. A full refresh reads the whitelisted tokens (the list's name
        // in their row, the test the queries make) and the blacklisted ones, each with its precision. The
        // walk changes the blacklist first and the rows after: when any of the three is different
        // at its end, such a wallet is read once more
        // ([updateWhitelistBalancesAfterTokenListWalk]), also when a token only moved from one
        // list to the other and was on neither for a moment in between.
        val notListedAfter = whitelistTokensManager.blacklistIds.toSet()
        fun isListed(row: TokenBalanceMetadata) = row.whitelistName == AssetHolder.DEFAULT_WHITE_LIST_NAME
        fun listed(rows: List<TokenBalanceMetadata>) =
            rows.asSequence().filter(::isListed).mapTo(HashSet()) { it.id }
        fun precisions(rows: List<TokenBalanceMetadata>, notListed: Set<String>) =
            rows.asSequence().filter { isListed(it) || it.id in notListed }
                .associate { it.id to it.precision }
        listChangedByWalk = listed(curTokens) != listed(allTokens) || notListedBefore != notListedAfter ||
            precisions(curTokens, notListedBefore) != precisions(allTokens, notListedAfter)
        tokensDeferred.complete(Unit)
    }

    override suspend fun updateWhitelistBalancesAfterTokenListWalk(address: String) {
        tokensDeferred.await()
        if (!listChangedByWalk) {
            readBeforeWalk -= address
        } else if (address in readBeforeWalk) {
            // Its mark is taken off by the full read itself, once that read has been written:
            // a read that fails here is still owed. Two callers asking together read once.
            readAllBalances(address, onlyWhenOwed = true)
        }
    }

    override suspend fun transfer(
        keypair: Sr25519Keypair,
        from: String,
        to: String,
        token: Token,
        amount: BigDecimal
    ): Result<String> {
        val transferAmount = exactTransferUnits(amount, token.precision)?.takeIf { it.signum() > 0 }
            ?: return Result.failure(IllegalStateException("SORA2_TRANSFER_AMOUNT_INVALID"))
        return extrinsicManager.submitExtrinsic(
            from = from,
            keypair = keypair,
            useBatchAll = false,
        ) {
            transfer(
                assetId = token.id,
                to = to,
                amount = transferAmount,
            )
        }
    }

    override suspend fun updateAssetPositions(
        assetPositions: Map<String, Int>,
        soraAccount: SoraAccount
    ) {
        if (assetPositions.isEmpty()) return
        db.withTransaction {
            val dao = db.assetDao()
            val address = soraAccount.substrateAddress
            // A retry may follow a committed save. Compare the full snapshot with storage each time.
            val stored = dao.getAssetPositions(address)
            for ((id, position) in assetPositions) {
                val current = stored[id] ?: continue
                if (current != position) dao.updateAssetPosition(id, position, address)
            }
        }
    }

    override suspend fun updateBalancesVisibleAssets(address: String) {
        if (assetsMutex.isLocked) return
        assetsMutex.withLock {
            val selectedCurrency = soraConfigManager.getSelectedCurrency()
            prepareRows(address)
            val assets = db.assetDao().getAssetsActive(address, selectedCurrency.code)
            refreshBalances(address, selectedCurrency.code, assets)
        }
    }

    override suspend fun updateWhitelistBalances(address: String) = readAllBalances(address, onlyWhenOwed = false)

    private suspend fun readAllBalances(address: String, onlyWhenOwed: Boolean) {
        assetsMutex.withLock {
            if (onlyWhenOwed && address !in readBeforeWalk) return
            withContext(coroutineManager.io) {
                val selectedCurrency = soraConfigManager.getSelectedCurrency()
                prepareRows(address)
                // A full read that begins after the walk reads the list as the walk left it.
                val afterWalk = tokensDeferred.isCompleted
                val assetsLocal =
                    db.assetDao().getAssetsWhitelist(address, selectedCurrency.code)
                val assetsLocalSorted = assetsLocal.sortedBy { it.token.symbol }
                refreshBalances(address, selectedCurrency.code, assetsLocalSorted)
                if (afterWalk) readBeforeWalk -= address
            }
        }
    }

    /**
     * Read held blacklisted tokens too. The blacklist can change before Room finishes updating
     * the whitelist. Fetch each token once so a duplicate XOR cannot shift later balances.
     */
    private suspend fun refreshBalances(address: String, code: String, listed: List<AssetTokenWithFiatLocal>) {
        val remaining = whitelistTokensManager.blacklistIds.toMutableSet()
        for (row in listed) {
            if (remaining.isEmpty()) break
            remaining.remove(row.token.id)
        }
        val rows = if (remaining.isEmpty()) listed else {
            listed + remaining.mapNotNull { id ->
                val row = db.assetDao().getAssetWithToken(address, id, code)
                check(row == null || row.token.id == id) { "SORA2_ASSET_BALANCE_IDENTITY_MISMATCH" }
                row
            }
        }
        insertAssetsInternal(address, rows, updateBalance = true)
    }

    private suspend fun insertAssetsInternal(
        address: String,
        locals: List<AssetTokenWithFiatLocal>,
        updateBalance: Boolean,
    ): List<AssetLocal> {
        if (locals.isEmpty()) return emptyList()
        // Check the full join before any read or write. Each token must have exactly one
        // position in the balance response, including XOR which is read separately.
        val ids = LinkedHashSet<String>(locals.size)
        var highestPosition: Int? = null
        for (row in locals) {
            check(row.token.id.isNotBlank() && ids.add(row.token.id)) { "SORA2_ASSET_BALANCE_IDENTITY_MISMATCH" }
            check(row.token.precision in 0..255) { "SORA2_ASSET_PRECISION_INVALID" }
            val local = row.assetLocal ?: continue
            check(local.accountAddress == address && local.tokenId == row.token.id) {
                "SORA2_ASSET_BALANCE_IDENTITY_MISMATCH"
            }
            if (highestPosition == null || local.position > highestPosition) highestPosition = local.position
        }
        val refreshed = if (updateBalance) fetchBalances(address, ids.toList()) else null
        var lastPosition = highestPosition ?: 0
        val writes = mutableListOf<AssetLocal>()
        val updated = locals.mapIndexed { index, assetTokenLocal ->
            val local = assetTokenLocal.assetLocal ?: AssetLocal(
                tokenId = assetTokenLocal.token.id,
                accountAddress = address,
                displayAsset = false,
                position = ++lastPosition,
                free = BigDecimal.ZERO,
                reserved = BigDecimal.ZERO,
                miscFrozen = BigDecimal.ZERO,
                feeFrozen = BigDecimal.ZERO,
                bonded = BigDecimal.ZERO,
                redeemable = BigDecimal.ZERO,
                unbonding = BigDecimal.ZERO,
                visibility = false,
            )
            val precision = assetTokenLocal.token.precision
            val next = when {
                refreshed == null -> local
                local.tokenId == SubstrateOptionsProvider.feeAssetId -> local.withXorAmounts(refreshed.second, precision)
                else -> {
                    val free = local.free.updatedAmount(refreshed.first[index], precision)
                    if (free == local.free) local else local.copy(free = free)
                }
            }
            if (next != assetTokenLocal.assetLocal) writes += next
            next
        }
        // Both refreshes hold assetsMutex across their read and save. Catalog reads can
        // overlap them, so only insert absent rows and never replace a concurrent balance.
        if (writes.isNotEmpty()) {
            if (updateBalance) db.assetDao().saveBalances(writes) else db.assetDao().insertMissingAssets(writes)
        }
        return updated
    }

    // Room keeps decimal scale. Equal values such as 1.2500 and 1.25 need no write.
    private fun BigDecimal.updatedAmount(units: BigInteger, precision: Int): BigDecimal {
        check(units.signum() >= 0) { "SORA2_ASSET_BALANCE_INVALID" }
        val amount = if (units.signum() == 0) BigDecimal.ZERO else mapBalance(units, precision)
        return if (compareTo(amount) == 0) this else amount
    }

    private fun AssetLocal.withXorAmounts(balance: XorBalanceDto, precision: Int) = copy(
        free = free.updatedAmount(balance.free, precision),
        reserved = reserved.updatedAmount(balance.reserved, precision),
        miscFrozen = miscFrozen.updatedAmount(balance.miscFrozen, precision),
        feeFrozen = feeFrozen.updatedAmount(balance.feeFrozen, precision),
        bonded = bonded.updatedAmount(balance.bonded, precision),
        redeemable = redeemable.updatedAmount(balance.redeemable, precision),
        unbonding = unbonding.updatedAmount(balance.unbonding, precision),
    )

    private suspend fun fetchBalances(
        address: String,
        assetIdList: List<String>
    ): Pair<List<BigInteger>, XorBalanceDto> = coroutineScope {
        // XOR and the other tokens are separate reads: both are asked for at once.
        val xorRead = async { substrateCalls.fetchXORBalances(address, forDisplay = true) }
        val xorIndex = assetIdList.indexOf(SubstrateOptionsProvider.feeAssetId)

        val nonXorIds = assetIdList.filter { it != SubstrateOptionsProvider.feeAssetId }
        val balances = substrateCalls.fetchBalances(address, nonXorIds)
        val xorBalance = xorRead.await()
        val transferable = BalanceWrapper.calcTransferable(dto = xorBalance)
        check(balances.size == nonXorIds.size) { "SORA2_ASSET_BALANCE_COUNT_MISMATCH" }
        val orderedBalances = balances.toMutableList()
        if (xorIndex >= 0) orderedBalances.add(xorIndex, transferable)
        orderedBalances to xorBalance
    }

    override suspend fun fetchBalance(
        address: String,
        ids: List<String>,
    ): List<BigInteger> {
        return substrateCalls.fetchBalances(address, ids)
    }

    /**
     * A wallet whose rows are stored reads its balances at once, with the token list as stored.
     * The token list walk at startup (every asset on the chain, then the whitelist download)
     * takes seconds on a good connection; when it changes the list, the wallet read meanwhile is
     * read once more ([updateWhitelistBalancesAfterTokenListWalk]). A walk that fails no longer
     * stops the stored tokens from being read. Only a wallet without rows (a first launch, a
     * wallet just imported) waits for the walk: its rows are made from that list.
     */
    private suspend fun prepareRows(address: String) {
        val dao = db.assetDao()
        if (!dao.hasWhitelistedAssets(address)) {
            tokensDeferred.await()
            if (!dao.hasWhitelistedAssets(address)) checkDefaultAssetData(address)
        } else if (!tokensDeferred.isCompleted) {
            // Remembered for [updateWhitelistBalancesAfterTokenListWalk].
            readBeforeWalk += address
        }
    }

    private suspend fun checkDefaultAssetData(address: String) {
        val ids = AssetHolder.getIds()
        val tokenList = ids.map {
            TokenLocal(
                it,
                AssetHolder.getName(it),
                AssetHolder.getSymbol(it),
                OptionsProvider.defaultScale,
                false,
                AssetHolder.DEFAULT_WHITE_LIST_NAME,
                AssetHolder.isHiding(it)
            )
        }
        val assetList = ids.map {
            AssetLocal(
                it,
                address,
                AssetHolder.isDisplay(it),
                AssetHolder.position(it),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                AssetHolder.isDisplay(it),
            )
        }
        db.assetDao().insertTokenListIgnore(tokenList)
        // The account may have acquired rows since the last hasWhitelistedAssets check.
        db.assetDao().insertMissingAssets(assetList)
    }
}
