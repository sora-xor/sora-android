package jp.co.soramitsu.feature_wallet_impl.data.portfolio

import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton
import jp.co.soramitsu.common.data.PortfolioChartStorage
import jp.co.soramitsu.common.data.SoraPreferences
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class StoredSlotMaps(val raw: String) {
    // These values can stand in for the exact disk bytes during a later compare-and-set.
    val maps: Map<String, Map<String, Int>> = Collections.unmodifiableMap(
        PortfolioChartStorage.decode(raw).mapValues { Collections.unmodifiableMap(it.value) },
    )
}

internal data class PortfolioSlotState(val maps: Map<String, Map<String, Int>>, val generation: Long?) {
    private var observed: StoredSlotMaps? = null

    internal constructor(stored: StoredSlotMaps, walletIds: Set<String>?, generation: Long?) : this(
        when {
            walletIds == null -> stored.maps
            walletIds.isEmpty() -> emptyMap()
            else -> PortfolioChartStorage.retain(stored.maps, walletIds::contains)
        }, generation,
    ) {
        if (generation != null && maps === stored.maps) observed = stored
    }

    internal fun diskMaps(raw: String?): Map<String, Map<String, Int>> =
        observed?.takeIf { it.raw == raw.orEmpty() }?.maps ?: PortfolioChartStorage.decode(raw.orEmpty())
}

/** Stored chart choices include public wallet addresses in scope keys and wallet colour assignments. */
@Singleton
class PortfolioPreferences @Inject constructor(
    private val preferences: SoraPreferences,
) {

    suspend fun scope(): PortfolioScope? = PortfolioScope.fromKey(preferences.getString(SCOPE_KEY))

    suspend fun setScope(scope: PortfolioScope) = preferences.putString(SCOPE_KEY, scope.key)

    private data class Roster(val ids: Set<String>, val generation: Long?)

    private val roster = MutableStateFlow<Roster?>(null)
    private val writer = Mutex()

    internal fun observeSlots(): Flow<PortfolioSlotState> = combine(
        preferences.getStringFlow(SLOTS_KEY).map(::StoredSlotMaps), roster,
    ) { stored, admitted -> PortfolioSlotState(stored, admitted?.ids, admitted?.generation) }

    /** Called only by the ordered account-list collector, including when its first roster is empty. */
    internal suspend fun retainWallets(ids: Set<String>, rosterGeneration: Long) = writer.withLock {
        val admitted = roster.value?.generation
        if (admitted != null && rosterGeneration <= admitted) return@withLock
        // An unsuccessful prune must also invalidate writers from the previous roster.
        val currentIds = ids.toSet()
        roster.value = Roster(currentIds, null)
        preferences.updateString(SLOTS_KEY) { raw ->
            if (currentIds.isEmpty()) null else PortfolioChartStorage.retain(raw, currentIds::contains)
        }
        roster.value = Roster(currentIds, rosterGeneration)
    }

    /** Drain old writers before the deletion journal reapplies the chart edit in DataStore. */
    internal suspend fun invalidateWriters(remainingWalletIds: Set<String>) = writer.withLock {
        roster.value = Roster(remainingWalletIds.toSet(), null)
    }

    /** Compare each changed scope with the version the dashboard read, inside the DataStore edit. */
    internal suspend fun updateSlots(expected: PortfolioSlotState, changes: Map<String, Map<String, Int>>) =
        writer.withLock {
            val admitted = roster.value ?: return@withLock
            if (admitted.generation == null || admitted.generation != expected.generation || changes.isEmpty()) return@withLock
            preferences.updateString(SLOTS_KEY) { raw ->
                if (admitted.ids.isEmpty()) return@updateString null
                val disk = expected.diskMaps(raw)
                val current = PortfolioChartStorage.retain(disk, admitted.ids::contains)
                var edited: MutableMap<String, Map<String, Int>>? = null
                for ((key, slots) in changes) {
                    if (current[key] != expected.maps[key]) continue
                    val allowed = PortfolioChartStorage.retainedSlots(key, slots, admitted.ids::contains) ?: continue
                    val explicit = allowed.takeUnless { PortfolioChartStorage.isImplicitTokenMap(key, it) }
                    if (explicit == current[key]) continue
                    val result = edited ?: LinkedHashMap(current).also { edited = it }
                    if (explicit == null) result.remove(key) else result[key] = explicit
                }
                val result = edited ?: current
                when {
                    result === disk -> raw
                    result.isEmpty() -> null
                    else -> encodeSlotMaps(result)
                }
            }
        }

    companion object {
        const val SCOPE_KEY = "portfolio.scope.v1"
        const val SLOTS_KEY = PortfolioChartStorage.KEY

        internal fun encodeSlotMaps(maps: Map<String, Map<String, Int>>) = PortfolioChartStorage.encode(maps)

        internal fun decodeSlotMaps(value: String) = PortfolioChartStorage.decode(value)
    }
}
