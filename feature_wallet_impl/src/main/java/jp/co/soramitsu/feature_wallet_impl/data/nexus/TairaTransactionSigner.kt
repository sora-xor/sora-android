package jp.co.soramitsu.feature_wallet_impl.data.nexus

import java.security.SecureRandom
import jp.co.soramitsu.common.account.StoredSecretHex
import jp.co.soramitsu.common.nexus.*
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialsRepository
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Local testnet signing. Only unsigned drafts are cached; every key is derived, checked and wiped. */
class TairaTransactionSigner(
    private val credentials: CredentialsRepository,
    private val users: UserRepository,
    private val client: TairaSigningClient = TairaSigningClient(),
    private val policy: TairaSigningPolicySource,
    private val now: () -> Long = System::currentTimeMillis,
) : NexusTransactionSigner {
    private data class Cached(val draft: TairaSigningClient.Draft, val quote: TairaSigningClient.Quote?)
    private val mutex = Mutex()
    private val drafts = linkedMapOf<NexusTransferSigningRequest, Cached>()
    private val random = SecureRandom()

    override fun isQualifiedFor(network: NexusNetwork): Boolean = network == NexusNetworks.taira

    /** The drafts are never held while the network is asked: signing must not wait for another draft's quote. */
    override suspend fun quote(request: NexusTransferSigningRequest): NexusTransferFeeQuote {
        val authority = requireRequest(request)
        val recipient = IrohaAddressCodec.parseAccount(request.recipient, request.network)
        // Both review and confirm obtain a fresh quote. Reject unsupported keys before auth.
        try {
            policy.requireTairaSigning(authority.algorithm, recipient.algorithm)
        } catch (error: IllegalStateException) {
            // A previous quote can no longer authorize a signature after admission changes.
            mutex.withLock { drafts.remove(request) }
            throw error
        }
        val draft = mutex.withLock {
            drafts.entries.removeAll { now() >= it.value.draft.createdAt + 80_000 }
            drafts[request]?.draft ?: TairaSigningClient.Draft(
                authority = request.account.address, recipient = request.recipient,
                authorityKey = TairaTransferCodec.unhex(request.account.publicKey),
                recipientKey = TairaTransferCodec.unhex(recipient.publicKeyHex),
                amount = request.amount, createdAt = now(), nonce = (random.nextInt().toLong() and 0xffffffffL).coerceAtLeast(1),
            ).also {
                if (drafts.size >= 8) drafts.remove(drafts.keys.first())
                drafts[request] = Cached(it, quote = null)
            }
        }
        val quote = try {
            val derived = derive(request)
            try {
                client.quote(draft) { message ->
                    try { TairaTransferCodec.sign(derived, message) }
                    finally { derived.destroy() }
                }
            } finally { derived.destroy() }
        } catch (error: Throwable) {
            // A draft that was never quoted is not kept: the next one starts its time afresh.
            withContext(NonCancellable) {
                mutex.withLock { if (drafts[request]?.let { it.draft === draft && it.quote == null } == true) drafts.remove(request) }
            }
            throw error
        }
        return mutex.withLock {
            // A draft that was signed or dropped meanwhile is never brought back: it is signed once.
            check(drafts[request]?.draft === draft) { "TAIRA_QUOTE_MISSING" }
            drafts[request] = Cached(draft, quote)
            quoteFor(request, quote)
        }
    }

    override suspend fun sign(request: NexusTransferSigningRequest, quote: NexusTransferFeeQuote): NexusSignedTransaction = mutex.withLock {
        requireRequest(request)
        val cached = checkNotNull(drafts.remove(request)) { "TAIRA_QUOTE_MISSING" }
        val cachedQuote = checkNotNull(cached.quote) { "TAIRA_QUOTE_MISSING" }
        cached.draft.requireFresh(now())
        check(quoteFor(request, cachedQuote) == quote) { "TAIRA_QUOTE_CHANGED" }
        val payload = cachedQuote.payload
        val message = TairaTransferCodec.signingMessage(payload)
        val derived = derive(request)
        val signature = try {
            TairaTransferCodec.sign(derived, message)
        } finally { derived.destroy() }
        NexusSignedTransaction(
            TairaTransferCodec.envelope(payload, signature, derived.publicKey),
            TairaTransferCodec.transactionHash(payload),
            expiresAtMillis = cached.draft.createdAt + TairaSigningClient.TIME_TO_LIVE_MILLIS,
        )
    }

    private fun quoteFor(request: NexusTransferSigningRequest, quote: TairaSigningClient.Quote) = NexusTransferFeeQuote(
        networkId = request.network.id.wireId, authority = request.account.address,
        recipient = request.recipient, assetDefinitionId = request.assetDefinitionId, amount = request.amount,
        fee = quote.total, quoteIdentity = quote.identity, validUntilBlock = null,
    )

    private fun requireRequest(request: NexusTransferSigningRequest): IrohaAddressCodec.Parsed {
        check(isQualifiedFor(request.network)) { "TAIRA_SIGNER_WRONG_NETWORK" }
        check(request.account.networkId == WalletNetworkId.TAIRA.wireId && request.account.enabled &&
            request.account.derivationVersion == 1)
        check(request.assetDefinitionId == TairaTestnetContract.XOR_ASSET_DEFINITION_ID)
        check(TairaTransferCodec.canonicalQuantity(request.amount) == request.amount)
        val parsed = IrohaAddressCodec.parseAccount(request.account.address, request.network)
        check(parsed.publicKeyHex == request.account.publicKey &&
            parsed.algorithm.path(request.network.derivationProfile) == request.account.derivationPath)
        return parsed
    }

    private suspend fun derive(request: NexusTransferSigningRequest): IrohaKeyDerivation.DerivedAccount {
        val wallet = users.getSoraAccount(request.account.walletId)
        check(wallet.substrateAddress == request.account.walletId && !credentials.isExplicitWatchOnly(wallet)) { "TAIRA_WALLET_NOT_SIGNABLE" }
        // The recorded account is re-derived exactly as it was first derived (from the canonical
        // words, or from the stored text of an earlier build). A phrase that derives neither form
        // of it never signs, and nothing is re-derived in its place.
        val recordedPublicKey = StoredSecretHex.decodeOrNull(request.account.publicKey)
            ?: error("TAIRA_DERIVED_ACCOUNT_MISMATCH")
        val derived = IrohaKeyDerivation.deriveExisting(
            mnemonic = credentials.retrieveMnemonic(wallet),
            profile = request.network.derivationProfile,
            existingAddress = request.account.address,
            existingPublicKey = recordedPublicKey,
        ) ?: error("TAIRA_DERIVED_ACCOUNT_MISMATCH")
        if (derived.address != request.account.address || TairaTransferCodec.hex(derived.publicKey) != request.account.publicKey) {
            derived.destroy(); error("TAIRA_DERIVED_ACCOUNT_MISMATCH")
        }
        return derived
    }
}

/**
 * Taira deliberately uses node-reported HTTPS applied checkpoints (TairaSigningClient.checkpoint);
 * production remains unavailable.
 */
class TairaHttpsConfirmationReader(private val client: TairaSigningClient = TairaSigningClient()) : NexusFinalityReader {
    override fun isQualifiedFor(network: NexusNetwork): Boolean = network == NexusNetworks.taira
    override suspend fun finalizedCheckpoint(network: NexusNetwork): NexusFinalityCheckpoint {
        check(isQualifiedFor(network)) { "TAIRA_CONFIRMATION_WRONG_NETWORK" }
        val checkpoint = client.checkpoint()
        return NexusFinalityCheckpoint(network.id, network.chainId, checkpoint.height, checkpoint.hash)
    }
}
