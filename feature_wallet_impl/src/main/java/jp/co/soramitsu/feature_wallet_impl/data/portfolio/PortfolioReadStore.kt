package jp.co.soramitsu.feature_wallet_impl.data.portfolio

import android.content.Context
import androidx.core.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

/** The cache stores the immutable token metadata already held by the portfolio. */
typealias SavedToken = PortfolioToken

/** One token's public balance as it was last read for a wallet. */
@Serializable
data class SavedBalance(
    val token: SavedToken,
    val total: String,
    val transferable: String,
    val hidden: Boolean = false,
)

/** XOR on another network as it was last read for a wallet. */
@Serializable
data class SavedNetworkBalance(
    val network: String,
    val address: String,
    val quantity: String,
)

/**
 * A wallet's last known public balances. [readAtMillis] is when they were read, if known. [read]
 * is false for a wallet that had not been read at all when this was saved: it holds "unknown",
 * not nothing.
 */
@Serializable
data class SavedWallet(
    val name: String = "",
    val read: Boolean = true,
    val readAtMillis: Long? = null,
    val sora2: List<SavedBalance> = emptyList(),
    val networks: List<SavedNetworkBalance> = emptyList(),
)

/** Everything the Portfolio view shows on a cold launch, before anything else has answered. */
@Serializable
data class SavedPortfolio(
    val fiatSymbol: String? = null,
    /** The scope's key, or null while the person has never chosen one. */
    val scope: String? = null,
    val xor: SavedToken? = null,
    val wallets: Map<String, SavedWallet> = emptyMap(),
    /** When the newest of the saved prices was read, if known. */
    val pricesReadAtMillis: Long? = null,
)

/**
 * The last balances read for every wallet, so a cold launch shows them at once and refreshes
 * quietly. It holds public chain data only (addresses, token ids, amounts, prices) and the wallet
 * names, never a key, seed, PIN or signature. It is its own file in the no-backup directory, so
 * these frequent writes never touch the preference store that holds wallet credentials, and it
 * leaves the device in no backup. A wallet's entry goes with the wallet ([retain]).
 */
@Singleton
@OptIn(ExperimentalSerializationApi::class)
class PortfolioReadStore internal constructor(private val file: File) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(File(context.noBackupFilesDir, FILE_NAME))

    private val atomic = AtomicFile(file)
    private val staging = File(file.path + ".new")
    private val legacyBackup = File(file.path + ".bak")

    /** The digest covers the exact UTF-8 JSON, including the wallets' display order. */
    private data class LastWrite(
        val scope: String?, val wallets: Set<String>, val digest: ByteArray?,
        val compressionUseful: Boolean, val jsonSize: Int, val storedSize: Int,
    )

    private var lastWrite: LastWrite? = null
    private var accountIds: Set<String>? = null
    private var accountGeneration = 0L

    /** The saved reads as they are now; null when there are none or they cannot be read back. */
    fun loadNow(): SavedPortfolio? = synchronized(this) {
        val saved = readFile() ?: return@synchronized null
        val ids = accountIds ?: return@synchronized saved
        try {
            retainDecoded(saved, ids)
        } catch (_: IOException) {
            // A removal can still be waiting for a filesystem retry.
            null
        }
    }

    private fun readFile(): SavedPortfolio? =
        try {
            atomic.openRead().use { stream ->
                val size = stream.channel.size()
                if (size > MAX_SNAPSHOT_BYTES) throw IOException("Portfolio cache is too large")
                val bufferSize = size.toInt().coerceIn(2, DEFAULT_BUFFER_SIZE)
                val input = stream.buffered(bufferSize)
                input.mark(2)
                val gzip = input.read() == 0x1f && input.read() == 0x8b
                input.reset()
                if (gzip) {
                    GZIPInputStream(input, bufferSize).use { loadCompressed(it, size.toInt()) }
                } else {
                    val bytes = ByteArray(size.toInt())
                    DataInputStream(input).readFully(bytes)
                    if (input.read() != -1) throw IOException("Portfolio cache changed during read")
                    val saved = json.decodeFromString(SavedPortfolio.serializer(), String(bytes, Charsets.UTF_8))
                    // An existing large raw cache gets a compression attempt on its next save.
                    val digest = if (size < COMPRESSION_THRESHOLD) MessageDigest.getInstance("SHA-256").digest(bytes) else null
                    saved.also { remember(it, digest, false, bytes.size, bytes.size) }
                }
            }
        } catch (_: Exception) {
            lastWrite = null
            null
        }

    suspend fun load(): SavedPortfolio? = withContext(Dispatchers.IO) { loadNow() }

    private fun loadCompressed(input: GZIPInputStream, storedSize: Int): SavedPortfolio {
        val digest = MessageDigest.getInstance("SHA-256")
        val checked = SnapshotInput(input, digest)
        val saved = json.decodeFromStream(SavedPortfolio.serializer(), checked)
        // Read through the gzip trailer before publishing a snapshot or its digest.
        if (checked.read() != -1) throw IOException("Trailing data in portfolio cache")
        return saved.also { remember(it, digest.digest(), true, checked.bytesRead, storedSize) }
    }

    private class SnapshotInput(private val source: InputStream, private val digest: MessageDigest) : InputStream() {
        private var remaining = MAX_SNAPSHOT_BYTES
        val bytesRead: Int get() = MAX_SNAPSHOT_BYTES - remaining
        private val single = ByteArray(1)

        override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            val count = source.read(bytes, offset, minOf(length, remaining + 1))
            if (count > remaining) throw IOException("Portfolio cache is too large")
            if (count > 0) {
                remaining -= count
                digest.update(bytes, offset, count)
            }
            return count
        }
    }

    /** Saves the picture; the person's scope stays as it was stored. */
    suspend fun save(saved: SavedPortfolio, generation: Long) = withContext(Dispatchers.IO) {
        synchronized(this@PortfolioReadStore) {
            // An address may have been forgotten and reimported since these balances were read.
            if (generation != accountGeneration || saved.wallets.keys != accountIds) return@synchronized
            val previous = lastWriteOrLoad()
            val removingWallet = previous?.wallets?.any { it !in saved.wallets } == true
            write(saved.copy(scope = previous?.scope), removingWallet)
        }
    }

    /** Stores the scope with the picture, so the first frame already has the right one. */
    suspend fun saveScope(scope: String?) = withContext(Dispatchers.IO) {
        synchronized(this@PortfolioReadStore) {
            if (lastWrite != null && lastWrite?.scope == scope && file.isFile && !hasRecoveryFile()) return@synchronized
            val saved = loadNow() ?: SavedPortfolio()
            if (saved.scope != scope) write(saved.copy(scope = scope))
        }
    }

    /** Prunes removed wallets before admitting any snapshot built from the new account list. */
    suspend fun retain(walletIds: Set<String>): Long = withContext(Dispatchers.IO) {
        synchronized(this@PortfolioReadStore) {
            if (accountIds != walletIds) {
                accountGeneration++
                accountIds = walletIds.toSet()
            }
            if (walletIds.isEmpty()) {
                deleteLocked()
                return@synchronized accountGeneration
            }
            val previous = lastWrite?.takeIf { file.isFile && !hasRecoveryFile() }
            when {
                previous != null && previous.wallets.isNotEmpty() && previous.wallets.none { it in walletIds } -> deleteLocked()
                previous == null || !walletIds.containsAll(previous.wallets) -> {
                    val saved = readFile()
                    if (saved == null) deleteLocked() else retainDecoded(saved, walletIds)
                }
            }
            accountGeneration
        }
    }

    /** Recovery can replace the base between roster updates. Apply the current roster before publishing it. */
    private fun retainDecoded(saved: SavedPortfolio, ids: Set<String>): SavedPortfolio? {
        if (hasRecoveryFile() || (saved.wallets.isNotEmpty() && saved.wallets.keys.none { it in ids })) {
            deleteLocked()
            return null
        }
        if (ids.containsAll(saved.wallets.keys)) return saved
        val surviving = saved.copy(wallets = saved.wallets.filterKeys { it in ids })
        write(surviving, removingWallet = true)
        return surviving
    }

    private fun lastWriteOrLoad(): LastWrite? {
        if (lastWrite == null || !file.isFile || hasRecoveryFile()) loadNow()
        return lastWrite
    }

    private fun remember(saved: SavedPortfolio, digest: ByteArray?, compressed: Boolean, jsonSize: Int, storedSize: Int) {
        lastWrite = LastWrite(
            saved.scope, saved.wallets.keys.toSet(), digest,
            compressed || lastWrite?.compressionUseful == true, jsonSize, storedSize,
        )
    }

    private fun hasRecoveryFile(): Boolean = staging.isFile || legacyBackup.isFile

    private fun deleteLocked() {
        atomic.delete()
        lastWrite = null
        // AtomicFile.delete() ignores unlink failures. Keep the account deletion journal retryable.
        if (file.exists() || hasRecoveryFile()) throw IOException("Portfolio cache deletion incomplete")
    }

    private fun write(saved: SavedPortfolio, removingWallet: Boolean = false) {
        try {
            val previous = lastWrite
            val bytes = SnapshotBytes(if (removingWallet) 0 else previous?.jsonSize ?: 0)
            json.encodeToStream(SavedPortfolio.serializer(), saved, bytes)
            val digest = bytes.digest()
            if (previous?.digest.contentEquals(digest)) return

            val encoded = bytes.forStorage(previous, removingWallet)
            val stream = atomic.startWrite()
            try {
                encoded.writeTo(stream)
                atomic.finishWrite(stream)
            } catch (error: IOException) {
                atomic.failWrite(stream)
                throw error
            }
            // AtomicFile logs failed renames and leaves its staging file behind.
            if (!file.isFile || staging.exists()) throw IOException("Portfolio cache write failed")
            remember(saved, digest, encoded !== bytes, bytes.size(), encoded.size())
        } catch (_: IOException) {
            // The live source rebuilds this cache. A failed prune must not leave a removed wallet on disk.
            if (removingWallet) deleteLocked()
        }
    }

    /** Caps the encoded JSON while serializing. */
    private class SnapshotBytes(previousSize: Int) : ByteArrayOutputStream() {
        private val capacityHint = bufferHint(previousSize)

        override fun write(value: Int) {
            checkSpace(1)
            super.write(value)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            checkSpace(length)
            // A wallet can spend most of its assets at once. Only reserve a large hint after
            // the new payload has reached at least one sixteenth of that size.
            val required = count + length
            if (count > 0 && required > buf.size && capacityHint > 2 * buf.size &&
                capacityHint >= 4096 && capacityHint in required..(16 * required)) {
                buf = buf.copyOf(capacityHint)
            }
            super.write(bytes, offset, length)
        }

        private fun checkSpace(length: Int) {
            if (length > MAX_SNAPSHOT_BYTES - count) throw IOException("Portfolio cache is too large")
        }

        fun digest(): ByteArray = MessageDigest.getInstance("SHA-256").run {
            update(buf, 0, count)
            digest()
        }

        fun forStorage(previous: LastWrite?, removingWallet: Boolean): ByteArrayOutputStream {
            // Once a live cache has benefited from gzip, keep comparing encodings across a prune
            // and its first small balance updates. Newly created small caches take the raw path.
            if (count < COMPRESSION_THRESHOLD && previous?.compressionUseful != true) return this
            val hint = if (!removingWallet && previous != null && count in (previous.jsonSize / 2)..(2 * previous.jsonSize)) {
                bufferHint(previous.storedSize).coerceAtMost(count)
            } else 32
            val compressed = ByteArrayOutputStream(hint)
            val level = when {
                count <= 4096 -> Deflater.BEST_SPEED
                removingWallet -> Deflater.BEST_COMPRESSION
                else -> Deflater.DEFAULT_COMPRESSION
            }
            object : GZIPOutputStream(compressed) {
                init { def.setLevel(level) }
            }.use { writeTo(it) }
            return if (compressed.size() < count) compressed else this
        }
    }

    companion object {
        internal const val FILE_NAME = "portfolio_reads_v1.json"
        internal const val MAX_SNAPSHOT_BYTES = 8 * 1024 * 1024
        private const val COMPRESSION_THRESHOLD = 1024

        // Allow modest growth between updates without reserving a previous multi-megabyte cache.
        private fun bufferHint(size: Int) = (size + size / 16).coerceIn(32, 256 * 1024)

        private val json = Json { ignoreUnknownKeys = true }
    }
}
