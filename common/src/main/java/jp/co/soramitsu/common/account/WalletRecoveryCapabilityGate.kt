package jp.co.soramitsu.common.account

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide capability boundary used while wallet modernization is not verified.
 *
 * The durable source of truth remains the migration journal. This in-memory gate is populated
 * from that journal before dependency injection can open Room, and prevents an already-open
 * process from bypassing the same recovery state. Only the migration coordinator may use
 * [requireMigrationWriteAllowed]; every user initiated wallet/secret mutation and signer must use
 * [requireUserMutationAllowed].
 */
object WalletRecoveryCapabilityGate {

    enum class Mode {
        NORMAL,
        BLOCKED,
        RECOVERY_INSPECTED,
        LEGACY_READ_ONLY,
        MIGRATION_RETRY_AUTHORIZED,
    }

    @Volatile
    private var mode: Mode = Mode.NORMAL
        set(value) {
            field = value
            modeState.value = value
        }

    private val modeState = MutableStateFlow(Mode.NORMAL)

    fun mode(): Mode = mode

    /**
     * The current mode for screens (read-only banner, disabled Send and Swap). The same value as
     * [mode]; screens never decide anything security-relevant from it, the signer still calls
     * [requireUserMutationAllowed].
     */
    val modeFlow: StateFlow<Mode> = modeState.asStateFlow()

    /** True exactly when [requireUserMutationAllowed] would refuse (any mode but NORMAL). */
    fun isUserMutationBlocked(mode: Mode = this.mode): Boolean = mode != Mode.NORMAL

    @Synchronized
    fun enterNormal() {
        mode = Mode.NORMAL
    }

    @Synchronized
    fun enterBlocked() {
        mode = Mode.BLOCKED
    }

    @Synchronized
    fun enterInspectedRecovery() {
        mode = Mode.RECOVERY_INSPECTED
    }

    @Synchronized
    fun enterLegacyReadOnly() {
        check(
            mode == Mode.BLOCKED ||
                mode == Mode.RECOVERY_INSPECTED ||
                mode == Mode.LEGACY_READ_ONLY
        ) {
            "WALLET_RECOVERY_MODE_TRANSITION_INVALID"
        }
        mode = Mode.LEGACY_READ_ONLY
    }

    @Synchronized
    fun authorizeMigrationRetry() {
        check(
            mode == Mode.BLOCKED ||
                mode == Mode.RECOVERY_INSPECTED ||
                mode == Mode.LEGACY_READ_ONLY ||
                mode == Mode.MIGRATION_RETRY_AUTHORIZED
        ) {
            "WALLET_RECOVERY_MODE_TRANSITION_INVALID"
        }
        mode = Mode.MIGRATION_RETRY_AUTHORIZED
    }

    fun isLegacyReadOnly(): Boolean = mode == Mode.LEGACY_READ_ONLY

    fun requiresWalletWriteGuards(): Boolean {
        val mode = this.mode
        return mode == Mode.RECOVERY_INSPECTED || mode == Mode.LEGACY_READ_ONLY
    }

    fun isMigrationRetryAuthorized(): Boolean =
        mode == Mode.MIGRATION_RETRY_AUTHORIZED

    fun mayResumeWalletDeletion(): Boolean = mode == Mode.NORMAL

    fun requireDatabaseAccessAllowed() {
        // A Room refresh can overlap the transition from authorized retry to normal.
        // Comparing separate volatile reads can reject both allowed states.
        val mode = this.mode
        check(
            mode == Mode.NORMAL ||
                mode == Mode.RECOVERY_INSPECTED ||
                mode == Mode.LEGACY_READ_ONLY ||
                mode == Mode.MIGRATION_RETRY_AUTHORIZED
        ) { "WALLET_DATABASE_RECOVERY_BLOCKED" }
    }

    fun requireUserMutationAllowed() {
        check(mode == Mode.NORMAL) { "WALLET_RECOVERY_READ_ONLY" }
    }

    fun requireMigrationWriteAllowed() {
        val mode = this.mode
        check(
            mode == Mode.NORMAL || mode == Mode.MIGRATION_RETRY_AUTHORIZED
        ) { "WALLET_MIGRATION_RETRY_NOT_AUTHORIZED" }
    }
}
