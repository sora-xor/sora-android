package jp.co.soramitsu.sora.irohaconnect

import jp.co.soramitsu.feature_account_api.domain.WalletPinVerifier
import jp.co.soramitsu.feature_account_api.domain.WalletPinLockedException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.account.StoredSecretHex
import jp.co.soramitsu.common.irohaconnect.IrohaConnectCrypto
import jp.co.soramitsu.common.irohaconnect.IrohaConnectLaunch
import jp.co.soramitsu.common.irohaconnect.IrohaConnectIdentity
import jp.co.soramitsu.common.irohaconnect.IrohaConnectSigningKind
import jp.co.soramitsu.common.irohaconnect.IrohaConnectPairingReview
import jp.co.soramitsu.common.irohaconnect.IrohaConnectSessionEvent
import jp.co.soramitsu.common.irohaconnect.IrohaConnectSigningReview
import jp.co.soramitsu.common.irohaconnect.IrohaConnectUri
import jp.co.soramitsu.common.irohaconnect.IrohaConnectWalletSession
import jp.co.soramitsu.common.nexus.IrohaAddressCodec
import jp.co.soramitsu.common.nexus.IrohaKeyDerivation
import jp.co.soramitsu.common.nexus.NexusKeyAlgorithm
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.core_db.model.NetworkAccountLocal
import jp.co.soramitsu.core_db.model.WalletMigrationIds
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialsRepository
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class IrohaConnectUiPhase {
    LOADING,
    CONNECTING,
    WAITING_FOR_APP,
    PAIRING,
    AUTHORIZING,
    CONNECTED,
    SIGNING,
    CLOSED,
    ERROR,
}

data class IrohaConnectUiState(
    val phase: IrohaConnectUiPhase = IrohaConnectUiPhase.LOADING,
    val accountName: String = "",
    val accountAddress: String = "",
    val networkName: String = "SORA 3",
    val pairing: IrohaConnectPairingReview? = null,
    val signing: IrohaConnectSigningReview? = null,
    val appName: String = "",
    val message: String = "",
    val notice: String? = null,
    val error: String? = null,
    val authorizationError: String? = null,
    val signingPublicKey: String? = null,
)

@HiltViewModel
class IrohaConnectViewModel @Inject constructor(
    private val userRepository: UserRepository,
    private val credentialsRepository: CredentialsRepository,
    private val database: AppDatabase,
    private val transportFactory: IrohaConnectTransportFactory,
    private val resourceManager: jp.co.soramitsu.androidfoundation.resource.ResourceManager,
    private val pinVerifier: WalletPinVerifier = WalletPinVerifier(userRepository),
    private val signingKeyLookup: IrohaConnectSigningKeyLookup = IrohaConnectSigningKeyLookup(),
) : ViewModel() {
    private class Ed25519Required : IllegalStateException()

    private data class ActiveAccount(
        val walletId: String,
        val displayName: String,
        val networkAccount: NetworkAccountLocal,
    )

    private val protocolMutex = Mutex()
    private val _state = MutableStateFlow(IrohaConnectUiState())
    val state: StateFlow<IrohaConnectUiState> = _state.asStateFlow()

    private var generation = 0L
    @Volatile private var authorizationRevision = 0L
    private var launch: IrohaConnectLaunch? = null
    private var walletSession: IrohaConnectWalletSession? = null
    private var transport: IrohaConnectTransport? = null
    private var activeAccount: ActiveAccount? = null
    private var accountWatcher: Job? = null
    private var expiryJob: Job? = null

    fun start(rawUri: String?) {
        viewModelScope.launch {
            protocolMutex.withLock {
                // A later link never takes the place of a request or a connection that the user has in front of them.
                if (_state.value.phase in openPhases) {
                    _state.value = _state.value.copy(
                        notice = resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_busy),
                    )
                    return@withLock
                }
                authorizationRevision++
                val attempt = ++generation
                dispose(sendClose = true)
                _state.value = IrohaConnectUiState()
                if (rawUri.isNullOrBlank()) {
                    fail(resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_empty))
                    return@withLock
                }
                try {
                    val parsed = withContext(Dispatchers.Default) { IrohaConnectUri.parse(rawUri) }
                    val account = withContext(Dispatchers.IO) { loadActiveAccount(parsed) }
                    launch = parsed
                    activeAccount = account
                    walletSession = IrohaConnectWalletSession(parsed, System.currentTimeMillis())
                    _state.value = IrohaConnectUiState(
                        phase = IrohaConnectUiPhase.CONNECTING,
                        accountName = account.displayName,
                        accountAddress = IrohaConnectIdentity.address(
                            normalizeHex(account.networkAccount.publicKey).hexToByteArray(),
                        ),
                        networkName = parsed.networkName,
                        message = resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_opening_relay, parsed.network.displayName),
                    )
                    transport = transportFactory.connect(parsed, listenerFor(attempt))
                    watchSelectedAccount(attempt, account.walletId)
                    scheduleExpiry(attempt, OPEN_TTL_MILLIS, IrohaConnectUiPhase.WAITING_FOR_APP)
                } catch (error: Exception) {
                    dispose(sendClose = false)
                    fail(resourceManager.getString(
                        if (error is Ed25519Required) jp.co.soramitsu.common.R.string.nexus_key_connect
                        else jp.co.soramitsu.common.R.string.wallet_connect_cannot_open
                    ))
                }
            }
        }
    }

    fun approvePairing(pin: String, sessionFingerprint: String) {
        val attempt = generation
        val approval = authorizationRevision
        viewModelScope.launch {
            protocolMutex.withLock {
                if (attempt != generation || _state.value.phase != IrohaConnectUiPhase.PAIRING ||
                    _state.value.pairing?.sessionFingerprint != sessionFingerprint
                ) {
                    return@withLock
                }
                val session = walletSession ?: return@withLock
                if (!verifyPin(pin) || attempt != generation || approval != authorizationRevision) return@withLock
                _state.value = _state.value.copy(
                    phase = IrohaConnectUiPhase.AUTHORIZING,
                    message = resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_verifying),
                )
                try {
                    val raw = "sign_raw" in _state.value.pairing?.permissions?.methods.orEmpty()
                    val (event, publicKey) = withVerifiedDerivedAccount { derived ->
                        val publicKey = if (raw) {
                            val seed = IrohaConnectCrypto.deriveOffchainSeed(derived.privateKeySeed, session.launch.networkIdBytes)
                            try {
                                "ed0120" + IrohaConnectCrypto.publicKey(seed).toHex().uppercase()
                            } finally {
                                seed.fill(0)
                            }
                        } else null
                        session.approvePairing(
                            accountId = derived.address,
                            publicKey = derived.publicKey,
                            nowMillis = System.currentTimeMillis(),
                        ) { message ->
                            check(approval == authorizationRevision) { "APPROVAL_CANCELED" }
                            IrohaConnectCrypto.signEd25519(derived.privateKeySeed, message)
                        } to publicKey
                    }
                    send(event)
                    expiryJob?.cancel()
                    _state.value = _state.value.copy(
                        phase = IrohaConnectUiPhase.CONNECTED,
                        pairing = null,
                        signingPublicKey = publicKey,
                        message = resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_active),
                    )
                } catch (_: Exception) {
                    dispose(sendClose = false)
                    fail(resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_pairing_failed))
                }
            }
        }
    }

    fun rejectPairing() {
        authorizationRevision++
        viewModelScope.launch {
            protocolMutex.withLock {
                val session = walletSession ?: return@withLock
                runCatching { send(session.rejectPairing()) }
                dispose(sendClose = false)
                _state.value = _state.value.copy(
                    phase = IrohaConnectUiPhase.CLOSED,
                    pairing = null,
                    message = resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_declined),
                )
            }
        }
    }

    fun approveSigning(pin: String, requestToken: String) {
        val attempt = generation
        val approval = authorizationRevision
        viewModelScope.launch {
            protocolMutex.withLock {
                val review = _state.value.signing
                if (
                    attempt != generation ||
                    _state.value.phase != IrohaConnectUiPhase.SIGNING ||
                    review == null || !review.isReviewable || review.requestToken != requestToken
                ) {
                    return@withLock
                }
                val session = walletSession ?: return@withLock
                if (!verifyPin(pin) || attempt != generation || approval != authorizationRevision) return@withLock
                _state.value = _state.value.copy(
                    phase = IrohaConnectUiPhase.AUTHORIZING,
                    message = resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_signing),
                )
                try {
                    val raw = review.kind == IrohaConnectSigningKind.RAW
                    val registration = if (raw) {
                        val account = requireNotNull(session.approvedAccountId)
                        withContext(Dispatchers.IO) {
                            try {
                                signingKeyLookup.get(account)
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                        }
                    } else null
                    if (attempt != generation || approval != authorizationRevision) return@withLock
                    val response = withVerifiedDerivedAccount { derived ->
                        val authSeed = if (raw) {
                            IrohaConnectCrypto.deriveOffchainSeed(derived.privateKeySeed, session.launch.networkIdBytes)
                        } else null
                        try {
                            val registered = registration?.takeIf {
                                authSeed != null && it.publicKey.contentEquals(IrohaConnectCrypto.publicKey(authSeed))
                            }
                            session.approveRequest(
                                requestToken = review.requestToken,
                                nowMillis = System.currentTimeMillis(),
                                registration = registered,
                            ) { message ->
                                check(approval == authorizationRevision) { "APPROVAL_CANCELED" }
                                val seed = if (raw) requireNotNull(authSeed) else derived.privateKeySeed
                                IrohaConnectCrypto.signEd25519(seed, message)
                            }
                        } finally {
                            authSeed?.fill(0)
                        }
                    }
                    send(response)
                    expiryJob?.cancel()
                    _state.value = _state.value.copy(
                        phase = IrohaConnectUiPhase.CONNECTED,
                        signing = null,
                        message = if (response.signed) {
                            resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_signed)
                        } else if (raw) {
                            resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_registration_failed)
                        } else {
                            resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_sign_failed)
                        },
                    )
                } catch (_: Exception) {
                    dispose(sendClose = true)
                    fail(resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_identity_changed))
                }
            }
        }
    }

    fun rejectSigning() {
        authorizationRevision++
        viewModelScope.launch {
            protocolMutex.withLock {
                val review = _state.value.signing ?: return@withLock
                val session = walletSession ?: return@withLock
                runCatching {
                    send(session.rejectRequest(review.requestToken, System.currentTimeMillis()))
                }.onFailure {
                    dispose(sendClose = false)
                    fail(resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_decline_failed))
                    return@withLock
                }
                expiryJob?.cancel()
                _state.value = _state.value.copy(
                    phase = IrohaConnectUiPhase.CONNECTED,
                    signing = null,
                    message = resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_sign_declined),
                )
            }
        }
    }

    fun closeByUser() {
        authorizationRevision++
        viewModelScope.launch {
            protocolMutex.withLock {
                dispose(sendClose = true)
                _state.value = _state.value.copy(
                    phase = IrohaConnectUiPhase.CLOSED,
                    pairing = null,
                    signing = null,
                    message = resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_session_closed),
                )
            }
        }
    }

    fun onAppBackgrounded() {
        authorizationRevision++
        viewModelScope.launch {
            protocolMutex.withLock {
                if (walletSession == null) return@withLock
                dispose(sendClose = true)
                _state.value = _state.value.copy(
                    phase = IrohaConnectUiPhase.CLOSED,
                    pairing = null,
                    signing = null,
                    signingPublicKey = null,
                    message = resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_background_closed),
                )
            }
        }
    }

    private suspend fun verifyPin(pin: String): Boolean {
        val error = try {
            if (pinVerifier.verify(pin)) return true
            resourceManager.getString(jp.co.soramitsu.common.R.string.common_error_pincode_check_error)
        } catch (locked: WalletPinLockedException) {
            resourceManager.getString(
                jp.co.soramitsu.common.R.string.account_repair_pin_locked,
                ((locked.remainingMillis + 59_999) / 60_000).toString(),
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_pin_unavailable)
        }
        _state.value = _state.value.copy(authorizationError = error)
        return false
    }

    private fun listenerFor(attempt: Long) = object : IrohaConnectTransportListener {
        override fun onConnected() {
            viewModelScope.launch {
                protocolMutex.withLock {
                    if (attempt != generation || walletSession == null) return@withLock
                    _state.value = _state.value.copy(
                        phase = IrohaConnectUiPhase.WAITING_FOR_APP,
                        message = resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_relay_ready),
                    )
                }
            }
        }

        override fun onBinaryMessage(bytes: ByteArray): Job =
            viewModelScope.launch {
                protocolMutex.withLock {
                    try {
                        if (attempt != generation) return@withLock
                        val event = walletSession?.receive(bytes, System.currentTimeMillis())
                            ?: return@withLock
                        handle(event, attempt)
                    } catch (_: Exception) {
                        dispose(sendClose = false)
                        fail(resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_invalid_message))
                    }
                }
            }.also { job ->
                // Also clear frames cancelled before the coroutine starts or while it waits for the mutex.
                job.invokeOnCompletion { bytes.fill(0) }
            }

        override fun onClosed(reason: String) {
            viewModelScope.launch {
                protocolMutex.withLock {
                    if (attempt != generation || walletSession == null) return@withLock
                    dispose(sendClose = false)
                    _state.value = _state.value.copy(
                        phase = IrohaConnectUiPhase.CLOSED,
                        pairing = null,
                        signing = null,
                        message = reason.ifBlank { resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_app_closed) },
                    )
                }
            }
        }

        override fun onFailure() {
            viewModelScope.launch {
                protocolMutex.withLock {
                    if (attempt != generation || walletSession == null) return@withLock
                    dispose(sendClose = false)
                    fail(resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_interrupted))
                }
            }
        }
    }

    private fun handle(event: IrohaConnectSessionEvent, attempt: Long) {
        when (event) {
            is IrohaConnectSessionEvent.PairingRequested -> {
                expiryJob?.cancel()
                _state.value = _state.value.copy(
                    phase = IrohaConnectUiPhase.PAIRING,
                    authorizationError = null,
                    pairing = event.review,
                    appName = event.review.appName,
                    message = resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_review_app),
                )
                scheduleExpiryAt(attempt, event.review.expiresAtMillis, IrohaConnectUiPhase.PAIRING)
            }
            is IrohaConnectSessionEvent.SigningRequested -> {
                _state.value = _state.value.copy(
                    phase = IrohaConnectUiPhase.SIGNING,
                    authorizationError = null,
                    notice = null,
                    signing = event.review,
                    message = resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_review_scope),
                )
                scheduleExpiryAt(attempt, event.review.expiresAtMillis, IrohaConnectUiPhase.SIGNING)
            }
            is IrohaConnectSessionEvent.SendFrame -> send(event)
            is IrohaConnectSessionEvent.DisplayRequested -> {
                _state.value = _state.value.copy(
                    message = "${event.title.take(80)} — ${event.body.take(160)}",
                )
            }
            IrohaConnectSessionEvent.ServerEvent -> Unit
            is IrohaConnectSessionEvent.Closed -> {
                dispose(sendClose = false)
                _state.value = _state.value.copy(
                    phase = IrohaConnectUiPhase.CLOSED,
                    pairing = null,
                    signing = null,
                    message = event.reason.ifBlank { resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_app_closed_short) },
                )
            }
        }
    }

    private fun send(event: IrohaConnectSessionEvent.SendFrame) {
        try {
            transport?.send(event.bytes)
                ?: throw IllegalStateException("IrohaConnect transport is unavailable")
        } finally {
            event.bytes.fill(0)
        }
    }

    private suspend fun loadActiveAccount(parsed: IrohaConnectLaunch): ActiveAccount =
        userRepository.withWalletMutationLocked { snapshot ->
            val selected = snapshot.selectedAccount
                ?: throw IllegalStateException("No selected wallet")
            loadActiveAccountLocked(parsed, selected)
        }

    private suspend fun loadActiveAccountLocked(
        parsed: IrohaConnectLaunch,
        selected: SoraAccount,
    ): ActiveAccount {
        val dao = database.walletIdentityDao()
        val identity = dao.getWallet(selected.substrateAddress)
            ?: throw IllegalStateException("Wallet identity is missing")
        if (identity.migrationState != VERIFIED_STATE || identity.derivationVersion != DERIVATION_VERSION) {
            throw IllegalStateException("Wallet identity is not verified")
        }
        val journal = dao.getMigrationJournal(WalletMigrationIds.NETWORK_ACCOUNTS_V1)
        if (
            journal?.state != VERIFIED_STATE ||
            journal.selectedWalletId != selected.substrateAddress ||
            journal.failureCode != null ||
            dao.getActiveDeletionOperation() != null
        ) {
            throw IllegalStateException("Wallet migration is not verified")
        }
        val networkAccount = dao.getNetworkAccount(
            selected.substrateAddress,
            parsed.network.id.wireId,
        ) ?: throw IllegalStateException("SORA 3 network account is missing")
        // IrohaConnect's pairing frame commits an Ed25519 public key. Never reinterpret
        // another algorithm's child seed as Ed25519 or silently pair the wallet's old address.
        val algorithm = NexusKeyAlgorithm.forPath(parsed.network.derivationProfile, networkAccount.derivationPath)
        if (algorithm != null && algorithm != NexusKeyAlgorithm.ED25519) throw Ed25519Required()
        if (
            !networkAccount.enabled ||
            networkAccount.derivationVersion != DERIVATION_VERSION ||
            networkAccount.derivationPath != parsed.network.derivationPath
        ) {
            throw IllegalStateException("SORA 3 network account is disabled or stale")
        }
        val parsedAddress = IrohaAddressCodec.parse(
            networkAccount.address,
            parsed.network.chainDiscriminant,
        )
        if (!parsedAddress.belongsTo(normalizeHex(networkAccount.publicKey))) {
            throw IllegalStateException("SORA 3 address and public key do not match")
        }
        return ActiveAccount(
            walletId = selected.substrateAddress,
            displayName = selected.accountTitle(),
            networkAccount = networkAccount,
        )
    }

    private suspend fun <T> withVerifiedDerivedAccount(
        block: (IrohaKeyDerivation.DerivedAccount) -> T,
    ): T {
        val parsed = launch ?: throw IllegalStateException("IrohaConnect launch is missing")
        val expected = activeAccount ?: throw IllegalStateException("Selected account is missing")
        return withContext(Dispatchers.IO) {
            userRepository.withWalletMutationLocked { snapshot ->
                val selected = snapshot.selectedAccount
                    ?: throw IllegalStateException("Selected wallet disappeared")
                if (selected.substrateAddress != expected.walletId) {
                    throw IllegalStateException("Selected wallet changed")
                }
                val current = loadActiveAccountLocked(parsed, selected)
                if (current.networkAccount != expected.networkAccount) {
                    throw IllegalStateException("SORA 3 account changed")
                }
                if (credentialsRepository.isExplicitWatchOnly(selected)) {
                    throw IllegalStateException("Watch-only wallets cannot sign")
                }
                val mnemonic = credentialsRepository.retrieveMnemonic(selected)
                // The recorded account is re-derived exactly as it was first derived (from the
                // canonical words, or from the stored text of an earlier build). A phrase that
                // derives neither form of it never signs, and nothing is re-derived in its place.
                val derived = StoredSecretHex.decodeOrNull(current.networkAccount.publicKey)
                    ?.let { recordedPublicKey ->
                        IrohaKeyDerivation.deriveExisting(
                            mnemonic = mnemonic,
                            profile = parsed.network.derivationProfile,
                            existingAddress = current.networkAccount.address,
                            existingPublicKey = recordedPublicKey,
                        )
                    }
                    ?: throw IllegalStateException("Derived SORA 3 account does not match storage")
                try {
                    if (
                        derived.network != parsed.network.id ||
                        derived.derivationPath != current.networkAccount.derivationPath ||
                        derived.address != current.networkAccount.address ||
                        normalizeHex(current.networkAccount.publicKey) !=
                        derived.publicKey.toHex()
                    ) {
                        throw IllegalStateException("Derived SORA 3 account does not match storage")
                    }
                    block(derived)
                } finally {
                    derived.destroy()
                }
            }
        }
    }

    private fun watchSelectedAccount(attempt: Long, walletId: String) {
        accountWatcher?.cancel()
        accountWatcher = viewModelScope.launch {
            userRepository.flowCurSoraAccount()
                .map { account -> account.substrateAddress }
                .distinctUntilChanged()
                .collect { selectedId ->
                    if (attempt == generation && selectedId != walletId) {
                        protocolMutex.withLock {
                            if (attempt == generation && walletSession != null) {
                                dispose(sendClose = true)
                                fail(resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_wallet_changed))
                            }
                        }
                    }
                }
        }
    }

    private fun scheduleExpiry(
        attempt: Long,
        delayMillis: Long,
        expectedPhase: IrohaConnectUiPhase,
    ) = scheduleExpiryAt(attempt, System.currentTimeMillis() + delayMillis, expectedPhase)

    private fun scheduleExpiryAt(
        attempt: Long,
        expiresAtMillis: Long,
        expectedPhase: IrohaConnectUiPhase,
    ) {
        expiryJob?.cancel()
        expiryJob = viewModelScope.launch {
            delay((expiresAtMillis - System.currentTimeMillis()).coerceAtLeast(1))
            protocolMutex.withLock {
                if (attempt == generation && _state.value.phase == expectedPhase) {
                    dispose(sendClose = true)
                    _state.value = _state.value.copy(
                        phase = IrohaConnectUiPhase.CLOSED,
                        pairing = null,
                        signing = null,
                        message = resourceManager.getString(jp.co.soramitsu.common.R.string.wallet_connect_expired),
                    )
                }
            }
        }
    }

    private fun dispose(sendClose: Boolean) {
        expiryJob?.cancel()
        expiryJob = null
        accountWatcher?.cancel()
        accountWatcher = null
        val currentSession = walletSession
        val currentTransport = transport
        if (sendClose && currentSession != null && currentTransport != null) {
            currentSession.closeWithFrame()?.let { frame ->
                try {
                    currentTransport.send(frame)
                } catch (_: Exception) {
                    // Closing remains local and fail-closed when the relay is already gone.
                } finally {
                    frame.fill(0)
                }
            }
        }
        currentSession?.close()
        currentTransport?.close()
        walletSession = null
        transport = null
        launch = null
        activeAccount = null
    }

    private fun fail(message: String) {
        _state.value = _state.value.copy(
            phase = IrohaConnectUiPhase.ERROR,
            pairing = null,
            signing = null,
            message = message,
            error = message,
        )
    }

    override fun onCleared() {
        dispose(sendClose = true)
        super.onCleared()
    }

    private fun normalizeHex(value: String): String =
        value.removePrefix("0x").removePrefix("0X").lowercase().also {
            require(it.matches(Regex("^[0-9a-f]{64}$")))
        }

    private fun ByteArray.toHex(): String = joinToString("") {
        (it.toInt() and 0xff).toString(16).padStart(2, '0')
    }

    private companion object {
        const val VERIFIED_STATE = "VERIFIED"
        const val DERIVATION_VERSION = 1
        const val OPEN_TTL_MILLIS = 2 * 60_000L
        val openPhases = setOf(
            IrohaConnectUiPhase.PAIRING,
            IrohaConnectUiPhase.AUTHORIZING,
            IrohaConnectUiPhase.CONNECTED,
            IrohaConnectUiPhase.SIGNING,
        )
    }
}
