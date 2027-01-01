package jp.co.soramitsu.feature_wallet_impl.bridge

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import jp.co.soramitsu.common.ethereum.EthHex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The bridge transfers of each SORA account and the Ethereum address of each account. */
interface HashiTransferStore {
    suspend fun transfers(wallet: String): List<HashiTransferRecord>
    fun observe(wallet: String): Flow<List<HashiTransferRecord>>
    suspend fun get(wallet: String, id: String): HashiTransferRecord?

    /** The transfers of every account that are not final yet. */
    suspend fun openTransfers(): List<HashiTransferRecord>

    /**
     * False while a saved account file cannot be read: the open Ethereum transactions in it (and
     * so the nonces in use) are unknown, and nothing new may be signed on Ethereum.
     */
    suspend fun isComplete(): Boolean = true

    /** Every saved transfer of every account, final ones included. */
    suspend fun allTransfers(): List<HashiTransferRecord> = openTransfers()

    /** Writes [record] durably before returning (a crash right after keeps it). */
    suspend fun put(record: HashiTransferRecord)

    suspend fun ethereumAddress(wallet: String): String?
    suspend fun putEthereumAddress(wallet: String, address: String)
}

/**
 * The bridge transfers of an account that have a signed transaction on its way: a SORA transfer
 * whose result is not known yet, or an Ethereum transaction that is not settled. While there is
 * one, the account is not removed from the phone (see [WalletBridgeTransfersInFlight]). A transfer
 * that only waits (for the bridge, or for the person to claim) does not count: its file stays on
 * the phone and it is there again when the account is imported again.
 */
object HashiTransfersInFlight {
    fun isInFlight(record: HashiTransferRecord): Boolean =
        !record.state.isFinal && (record.state.isSoraUnresolved || record.ethSteps.any { it.state.isOpen })

    suspend fun count(store: HashiTransferStore, wallets: Set<String>): Int {
        // A saved file that cannot be read may hold exactly such a transfer.
        check(store.isComplete()) { "HASHI_STORE_UNREADABLE" }
        return wallets.sumOf { wallet -> store.transfers(wallet).count(::isInFlight) }
    }
}

/**
 * One JSON file per SORA account in `no_backup/hashi-bridge/` (not in cloud backups), replaced
 * atomically: written to a temporary file, synced, then renamed over the old one. The data is
 * public chain data plus the signed raw Ethereum transactions of the account's own transfers.
 */
class FileHashiTransferStore(private val directory: File) : HashiTransferStore {

    @Serializable
    private data class AccountFile(
        val version: Int = 1,
        val ethereumAddress: String? = null,
        val transfers: List<HashiTransferRecord> = emptyList(),
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()
    private val cache = mutableMapOf<String, MutableStateFlow<AccountFile>>()
    private var allLoaded = false
    private var unreadableFiles = 0

    private fun fileOf(wallet: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(wallet.toByteArray(Charsets.UTF_8))
        return File(directory, EthHex.encode(digest, withPrefix = false).take(32) + ".json")
    }

    private suspend fun state(wallet: String): MutableStateFlow<AccountFile> = cache[wallet] ?: run {
        val file = fileOf(wallet)
        val loaded = withContext(Dispatchers.IO) {
            if (file.isFile) json.decodeFromString(AccountFile.serializer(), file.readText()) else AccountFile()
        }
        MutableStateFlow(loaded).also { cache[wallet] = it }
    }

    private suspend fun write(wallet: String, content: AccountFile) = withContext(Dispatchers.IO) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("HASHI_STORE_DIRECTORY")
        val target = fileOf(wallet)
        val temporary = File(directory, target.name + ".tmp")
        temporary.outputStream().use { stream ->
            stream.write(json.encodeToString(AccountFile.serializer(), content).toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        if (!temporary.renameTo(target)) {
            temporary.delete()
            throw IOException("HASHI_STORE_RENAME")
        }
    }

    override suspend fun transfers(wallet: String): List<HashiTransferRecord> = mutex.withLock {
        state(wallet).value.transfers.sortedByDescending { it.createdAt }
    }

    override fun observe(wallet: String): Flow<List<HashiTransferRecord>> = flow {
        val flow = mutex.withLock { state(wallet) }
        emitAll(flow.map { file -> file.transfers.sortedByDescending { it.createdAt } })
    }

    override suspend fun get(wallet: String, id: String): HashiTransferRecord? = mutex.withLock {
        // Only this account's own records: put() files every record under its own wallet.
        state(wallet).value.transfers.firstOrNull { it.id == id && it.wallet == wallet }
    }

    /**
     * Every account's file is read once per process and then answered from memory. A file that
     * cannot be read is left alone (never rewritten) and read again on the next call; until it
     * reads, [isComplete] is false.
     */
    override suspend fun openTransfers(): List<HashiTransferRecord> = mutex.withLock {
        if (!allLoaded) {
            // null is an I/O error, never "no files" (unless the folder does not exist yet).
            val listed = withContext(Dispatchers.IO) {
                directory.listFiles { file -> file.isFile && file.name.endsWith(".json") }
                    ?.toList() ?: if (directory.exists()) null else emptyList()
            }
            val files = listed.orEmpty()
            val known = cache.keys.map(::fileOf).toSet()
            var unreadable = if (listed == null) 1 else 0
            files.filterNot { it in known }.forEach { file ->
                val loaded = withContext(Dispatchers.IO) {
                    runCatching { json.decodeFromString(AccountFile.serializer(), file.readText()) }.getOrNull()
                }
                if (loaded == null) {
                    unreadable += 1
                    return@forEach
                }
                val wallet = loaded.transfers.firstOrNull()?.wallet
                val own = wallet?.takeIf { fileOf(it) == file && loaded.transfers.all { record -> record.wallet == it } }
                if (own != null) {
                    if (own !in cache) cache[own] = MutableStateFlow(loaded)
                } else if (loaded.transfers.any { !it.state.isFinal }) {
                    // Readable, but not where the app writes this account's transfers (a renamed or
                    // altered file): its open steps and nonces would be missed. Counted as unreadable.
                    unreadable += 1
                }
            }
            unreadableFiles = unreadable
            allLoaded = unreadable == 0
        }
        cache.values.flatMap { flow -> flow.value.transfers.filterNot { it.state.isFinal } }
    }

    override suspend fun allTransfers(): List<HashiTransferRecord> {
        openTransfers()
        return mutex.withLock { cache.values.flatMap { flow -> flow.value.transfers } }
    }

    override suspend fun isComplete(): Boolean {
        openTransfers()
        return mutex.withLock { unreadableFiles == 0 }
    }

    override suspend fun put(record: HashiTransferRecord) = mutex.withLock {
        val flow = state(record.wallet)
        val others = flow.value.transfers.filterNot { it.id == record.id }
        val next = flow.value.copy(transfers = others + record)
        // The file and the copy in memory change together, whatever cancels the caller (a screen
        // that closes): a file ahead of memory would lose its newest transfer with the next save.
        withContext(NonCancellable) {
            write(record.wallet, next)
            flow.value = next
        }
    }

    override suspend fun ethereumAddress(wallet: String): String? = mutex.withLock { state(wallet).value.ethereumAddress }

    override suspend fun putEthereumAddress(wallet: String, address: String) = mutex.withLock {
        val flow = state(wallet)
        val next = flow.value.copy(ethereumAddress = address)
        withContext(NonCancellable) {
            write(wallet, next)
            flow.value = next
        }
    }
}
