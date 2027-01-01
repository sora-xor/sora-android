package jp.co.soramitsu.feature_blockexplorer_api.data

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PiIndexerResponseCacheTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `qualified response persists across cache instances and expires`() = runTest {
        var now = 1_800_000_000_000L
        val directory = temporaryFolder.newFolder("pi-cache")
        val first = cache(directory) { now }
        val entry = entry(savedAt = now, response = """{"data":{"value":"1"}}""")

        first.store(KEY, entry)

        val reopened = cache(directory) { now }
        assertThat(reopened.load(KEY, maximumAgeMillis = ONE_DAY_MILLIS))
            .isEqualTo(entry)

        now += ONE_DAY_MILLIS + 1
        assertThat(reopened.load(KEY, maximumAgeMillis = ONE_DAY_MILLIS)).isNull()
        assertThat(directory.listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun `cache writes all seven health integer fields as strings and reads numeric tokens`() = runTest {
        val now = 1_800_000_000_000L
        val directory = temporaryFolder.newFolder("pi-integer-cache")
        val cache = cache(directory) { now }
        val baseEntry = entry(savedAt = now, response = """{"data":{"value":"1"}}""")
        val entry = baseEntry.copy(
            qualification = baseEntry.qualification.copy(
                health = baseEntry.qualification.health.copy(
                    workerLastErrorTimestamp = "1799999999",
                ),
            ),
        )

        cache.store(KEY, entry)

        val file = directory.listFiles().orEmpty().single()
        val canonical = file.readText()
        assertThat(canonical).contains("\"latestIndexedBlock\":\"26000001\"")
        assertThat(canonical).contains("\"latestIndexedAt\":\"1800000000\"")
        assertThat(canonical).contains("\"workerLatestFinalizedBlock\":\"26000005\"")
        assertThat(canonical).contains("\"workerLatestIndexedBlock\":\"26000001\"")
        assertThat(canonical).contains("\"workerLag\":\"4\"")
        assertThat(canonical).contains(
            "\"workerLastSuccessfulIndexTimestamp\":\"1800000000\""
        )
        assertThat(canonical).contains(
            "\"workerLastErrorTimestamp\":\"1799999999\""
        )

        val deployedNumeric = canonical
            .replace(
                "\"latestIndexedBlock\":\"26000001\"",
                "\"latestIndexedBlock\":26000001",
            )
            .replace(
                "\"latestIndexedAt\":\"1800000000\"",
                "\"latestIndexedAt\":1800000000",
            )
            .replace(
                "\"workerLatestFinalizedBlock\":\"26000005\"",
                "\"workerLatestFinalizedBlock\":26000005",
            )
            .replace(
                "\"workerLatestIndexedBlock\":\"26000001\"",
                "\"workerLatestIndexedBlock\":26000001",
            )
            .replace("\"workerLag\":\"4\"", "\"workerLag\":4")
            .replace(
                "\"workerLastSuccessfulIndexTimestamp\":\"1800000000\"",
                "\"workerLastSuccessfulIndexTimestamp\":1800000000",
            )
            .replace(
                "\"workerLastErrorTimestamp\":\"1799999999\"",
                "\"workerLastErrorTimestamp\":1799999999",
            )
        assertThat(deployedNumeric).isNotEqualTo(canonical)
        file.writeText(deployedNumeric)

        assertThat(cache.load(KEY, maximumAgeMillis = ONE_DAY_MILLIS)).isEqualTo(entry)
    }

    @Test
    fun `oversized response and invalid key are never persisted`() = runTest {
        val now = 1_800_000_000_000L
        val directory = temporaryFolder.newFolder("bounded-cache")
        val cache = cache(directory) { now }

        cache.store(
            KEY,
            entry(
                savedAt = now,
                response = "\"" + "x".repeat(4 * 1_024 * 1_024) + "\"",
            ),
        )
        cache.store(
            "../not-a-request-digest",
            entry(savedAt = now, response = "{}"),
        )
        cache.store(
            KEY,
            entry(savedAt = now, response = """{"data":1,"data":2}"""),
        )

        assertThat(directory.listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun `ambiguous cache envelope is deleted before materialization`() = runTest {
        val now = 1_800_000_000_000L
        val directory = temporaryFolder.newFolder("ambiguous-cache")
        val cache = cache(directory) { now }
        cache.store(
            KEY,
            entry(savedAt = now, response = """{"data":{"value":"1"}}"""),
        )
        val file = directory.listFiles().orEmpty().single()
        val original = file.readText()
        val corrupted = original.replace(
            "\"requestKey\":\"$KEY\"",
            "\"requestKey\":\"$KEY\",\"requestKey\":\"$KEY\"",
        )
        assertThat(corrupted).isNotEqualTo(original)
        file.writeText(corrupted)

        assertThat(cache.load(KEY, maximumAgeMillis = ONE_DAY_MILLIS)).isNull()
        assertThat(directory.listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun `ambiguous cached response is deleted before publication`() = runTest {
        val now = 1_800_000_000_000L
        val directory = temporaryFolder.newFolder("ambiguous-response-cache")
        val cache = cache(directory) { now }
        cache.store(
            KEY,
            entry(savedAt = now, response = """{"data":{"value":"1"}}"""),
        )
        val file = directory.listFiles().orEmpty().single()
        val original = file.readText()
        val corrupted = original.replace(
            "\\\"value\\\":\\\"1\\\"",
            "\\\"value\\\":\\\"1\\\",\\\"value\\\":\\\"2\\\"",
        )
        assertThat(corrupted).isNotEqualTo(original)
        file.writeText(corrupted)

        assertThat(cache.load(KEY, maximumAgeMillis = ONE_DAY_MILLIS)).isNull()
        assertThat(directory.listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun `response is rejected when health did not immediately precede it`() = runTest {
        val now = 1_800_000_000_000L
        val directory = temporaryFolder.newFolder("qualification-cache")
        val cache = cache(directory) { now }
        val late = entry(
            savedAt = now,
            response = """{"data":{"value":"1"}}""",
        ).copy(
            qualification = qualification(now - 30_001),
        )

        cache.store(KEY, late)

        assertThat(cache.load(KEY, maximumAgeMillis = ONE_DAY_MILLIS)).isNull()
        assertThat(directory.listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun `corrupt extreme timestamps are rejected without arithmetic overflow`() = runTest {
        val now = 1_800_000_000_000L
        val directory = temporaryFolder.newFolder("timestamp-cache")
        val cache = cache(directory) { now }

        cache.store(
            KEY,
            entry(savedAt = 0, response = "{}").copy(
                savedAtEpochMillis = Long.MIN_VALUE,
                qualification = qualification(Long.MIN_VALUE),
            ),
        )
        cache.store(
            KEY,
            entry(savedAt = 0, response = "{}").copy(
                savedAtEpochMillis = Long.MAX_VALUE,
                qualification = qualification(0),
            ),
        )

        assertThat(cache.load(KEY, maximumAgeMillis = ONE_DAY_MILLIS)).isNull()
        assertThat(directory.listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun `empty and oversized files do not evict the oldest usable response`() = runTest {
        val now = 1_800_000_000_000L
        val directory = temporaryFolder.newFolder()
        val cache = cache(directory) { now }
        val response = entry(now, "{}")
        cache.store(KEY, response)
        repeat(63) { index -> cacheFile(directory, index, now + 1_000, 2) }
        val empty = cacheFile(directory, 63, now + 2_000, 0)
        val oversized = cacheFile(directory, 64, now + 2_000, 8L * 1_024 * 1_024 + 1)

        assertThat(cache.load(KEY, ONE_DAY_MILLIS)).isEqualTo(response)
        assertThat(directory.list().orEmpty()).hasLength(64)
        assertThat(empty.exists()).isFalse()
        assertThat(oversized.exists()).isFalse()
    }

    @Test
    fun `the byte budget keeps the newest files and then any older response that fits`() = runTest {
        val now = 1_800_000_000_000L
        val directory = temporaryFolder.newFolder()
        val limit = 8L * 1_024 * 1_024
        val oldest = cacheFile(directory, 0, now - 3_000, 32)
        val tooLarge = cacheFile(directory, 1, now - 2_000, 33)
        val newer = cacheFile(directory, 2, now - 1_000, limit - 32)
        repeat(3) { index -> cacheFile(directory, 3 + index, now, limit) }

        assertThat(cache(directory) { now }.load(KEY, ONE_DAY_MILLIS)).isNull()
        assertThat(directory.listFiles().orEmpty().sumOf { it.length() }).isEqualTo(4 * limit)
        assertThat(oldest.exists()).isTrue()
        assertThat(tooLarge.exists()).isFalse()
        assertThat(newer.exists()).isTrue()
    }

    @Test
    fun `account cleanup only reads retained regular entries from its first listing`() = runTest {
        val now = 1_800_000_000_000L
        val directory = object : File(temporaryFolder.newFolder().path) {
            var listings = 0
            override fun listFiles(): Array<File>? {
                listings++
                return super.listFiles()
            }
        }
        val cache = cache(directory) { now }
        val outside = temporaryFolder.newFile().apply { writeText("outside") }
        val link = File(directory, "0".repeat(64) + ".json")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        cache.store(KEY, entry(now, "{}").copy(accounts = listOf(REMOVED)))

        directory.listings = 0
        cache.retainAccounts(setOf(KEPT))
        assertThat(directory.listings).isEqualTo(1)
        assertThat(File(directory, "$KEY.json").exists()).isFalse()
        assertThat(Files.isSymbolicLink(link.toPath())).isTrue()
        assertThat(outside.readText()).isEqualTo("outside")
    }

    @Test
    fun `removing a response cannot traverse a linked cache directory`() = runTest {
        val directory = temporaryFolder.newFolder()
        val outside = File(directory, "$KEY.json").apply { writeText("outside") }
        val link = File(temporaryFolder.root, "cache-link")
        Files.createSymbolicLink(link.toPath(), directory.toPath())

        cache(link) { 1_800_000_000_000L }.remove(KEY)
        assertThat(outside.exists()).isTrue()
        assertThat(outside.readText()).isEqualTo("outside")
    }

    @Test
    fun `only what was read about removed accounts is deleted`() = runTest {
        var now = 1_800_000_000_000L
        val directory = temporaryFolder.newFolder("removed-accounts")
        val cache = cache(directory) { now }
        suspend fun store(digit: Char, response: String, accounts: List<String>?) {
            val key = digit.toString().repeat(64)
            cache.store(key, entry(now, response).copy(requestKey = key, accounts = accounts))
        }
        store('0', """{"data":"history of the removed account, paid to $KEPT"}""", listOf(REMOVED))
        store('1', """{"data":"history of the kept account, paid to $REMOVED"}""", listOf(KEPT))
        store('2', """{"data":"a market created by $REMOVED"}""", emptyList())
        // Files of earlier builds do not say which account they are about.
        store('3', """{"data":"$REMOVED"}""", null)
        store('4', """{"data":"$KEPT"}""", null)
        store('5', """{"data":"prices"}""", null)

        cache.retainAccounts(setOf(KEPT))

        assertThat(directory.list().orEmpty().map { it.first() }.sorted()).isEqualTo("1245".toList())
        // Nothing is kept past its age, and a listing with no account left empties the history.
        now += ONE_DAY_MILLIS + 1
        store('6', """{"data":"$KEPT"}""", listOf(KEPT))
        cache.retainAccounts(setOf(KEPT))
        assertThat(directory.list().orEmpty().map { it.first() }).containsExactly('6')
        cache.retainAccounts(emptySet())
        assertThat(directory.list().orEmpty()).isEmpty()
    }

    @Test
    fun `an answer that was still on its way when its account was removed is not saved`() = runTest {
        var now = 1_800_000_000_000L
        val directory = temporaryFolder.newFolder("late-answer")
        val cache = cache(directory) { now }
        suspend fun store(digit: Char, accounts: List<String>) {
            val key = digit.toString().repeat(64)
            cache.store(key, entry(now, "{}").copy(requestKey = key, accounts = accounts))
        }
        cache.retainAccounts(setOf(KEPT))
        now += AccountRemoval.LATE_ANSWER_MILLIS - 1
        store('0', listOf(REMOVED))
        store('1', listOf(KEPT))
        store('2', emptyList())
        store('3', listOf(REMOVED, KEPT))
        assertThat(directory.list().orEmpty().map { it.first() }.sorted()).isEqualTo("123".toList())
        now += 1
        store('4', listOf(REMOVED))
        assertThat(directory.list().orEmpty()).hasLength(4)
    }

    private fun cacheFile(directory: File, index: Int, modified: Long, bytes: Long): File =
        File(directory, index.toString(16).padStart(64, '0') + ".json").apply {
            RandomAccessFile(this, "rw").use { it.setLength(bytes) }
            check(setLastModified(modified))
        }

    private fun cache(
        directory: File,
        now: () -> Long,
    ) = FilePiIndexerResponseCache(
        directory = directory,
        json = JSON,
        nowEpochMillis = now,
        testOnly = Unit,
    )

    private fun entry(
        savedAt: Long,
        response: String,
    ) = PiIndexerCacheEntry(
        requestKey = KEY,
        savedAtEpochMillis = savedAt,
        qualification = qualification(savedAt),
        responseJson = response,
    )

    private fun qualification(
        qualifiedAt: Long,
    ) = PiIndexerCacheQualification(
        health = PiIndexerHealth(
            ok = true,
            repositoryReady = true,
            service = "polkaswap-indexer",
            serviceId = "pi.soramitsu.io",
            schemaVersion = 1,
            ecosystem = "sora2",
            chainId = "sora:mainnet",
            network = "mainnet",
            publicBaseUrl = "https://pi.soramitsu.io/graphql",
            readOnly = true,
            genesisHash =
                "0x7e4e32d0feafd4f9c9414b0be86373f9a1efa904809b683453a9af6856d38ad5",
            latestIndexedBlock = "26000001",
            latestIndexedBlockHash = null,
            latestIndexedAt = (qualifiedAt / 1_000).toString(),
            workerAvailable = true,
            workerReady = true,
            workerReadinessReason = null,
            workerLifecycle = "running",
            workerStartupComplete = true,
            workerLatestFinalizedBlock = "26000005",
            workerLatestIndexedBlock = "26000001",
            workerLag = "4",
            workerLastSuccessfulIndexTimestamp = (qualifiedAt / 1_000).toString(),
            workerLastError = null,
            workerLastErrorTimestamp = null,
        ),
        qualifiedAtEpochMillis = qualifiedAt,
    )

    private companion object {
        const val KEPT = "cnVkoGs3rEMqLqY27c2nfVXJRGdzNJk2ns78DcqtppaSRe8qm"
        const val REMOVED = "cnRemoved3rEMqLqY27c2nfVXJRGdzNJk2ns78DcqtppaSRe8"
        const val KEY =
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val ONE_DAY_MILLIS = 24L * 60 * 60 * 1_000
        val JSON = Json { ignoreUnknownKeys = false }
    }
}
