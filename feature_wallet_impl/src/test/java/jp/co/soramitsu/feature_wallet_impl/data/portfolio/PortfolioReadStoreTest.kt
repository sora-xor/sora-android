package jp.co.soramitsu.feature_wallet_impl.data.portfolio

import io.mockk.mockk
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PortfolioReadStoreTest {

    private val dir: File = Files.createTempDirectory("portfolio-reads").toFile()
    private val file = File(dir, PortfolioReadStore.FILE_NAME)

    private fun store() = PortfolioReadStore(file)

    private suspend fun PortfolioReadStore.saveCurrent(picture: SavedPortfolio) {
        save(picture, retain(picture.wallets.keys))
    }

    private val xor = SavedBalance(
        token = SavedToken(
            id = "xor", symbol = "XOR", name = "XOR", iconUri = "file:///xor.png", precision = 18,
            price = 0.004, change24h = 0.05,
        ),
        total = "12.5",
        transferable = "10",
        hidden = false,
    )
    private val saved = SavedPortfolio(
        fiatSymbol = "$",
        wallets = mapOf(
            "cnMain" to SavedWallet(
                name = "Main",
                readAtMillis = 1_000L,
                sora2 = listOf(xor),
                networks = listOf(SavedNetworkBalance("taira", "testu1", "25000")),
            ),
            "cnOther" to SavedWallet(name = "Other", read = false, readAtMillis = 2_000L),
        ),
    )

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `journal completion prunes a cold cache before the portfolio opens and invalidates old observations`() = runTest {
        store().saveCurrent(saved)
        val freshProcess = store()
        val cache = PortfolioAccountCache(freshProcess, mockk(relaxed = true))
        val original = cache.deletions.value
        val surviving = setOf("cnOther")
        cache.walletsRemoved(surviving)
        assertEquals(saved.copy(wallets = saved.wallets.filterKeys { it in surviving }), store().load())
        cache.observeRoster(saved.wallets.keys, original) { _, _ -> error("stale Room result published") }
        cache.walletsRemoved(surviving)
        val revision = cache.deletions.value
        cache.observeRoster(saved.wallets.keys, revision) { _, epochs ->
            assertTrue(epochs.getValue("cnMain") > epochs.getValue("cnOther"))
        }
        assertFalse(store().load()!!.wallets.containsKey("cnMain"))
        cache.walletsRemoved(emptySet())
        assertNull(store().load())
        assertFalse(file.exists())
    }

    @Test
    fun `saved reads come back after the app restarts`() = runTest {
        store().saveCurrent(saved)
        assertEquals(saved, store().load())
        assertEquals(saved, store().loadNow())
    }

    @Test
    fun `saved tokens preserve the v1 field names order and omitted defaults`() {
        val full = """{"id":"xor","symbol":"XOR","name":"XOR","iconUri":"file:///xor.png","precision":18,"price":0.004,"change":0.05}"""
        val minimal = """{"id":"xor","symbol":"XOR","name":"通貨","precision":18}"""
        val unpriced = xor.token.copy(name = "通貨", iconUri = null, price = null, change24h = null)
        for ((json, token) in listOf(full to xor.token, minimal to unpriced)) {
            assertEquals(token, Json.decodeFromString(SavedToken.serializer(), json))
            assertEquals(json, Json.encodeToString(SavedToken.serializer(), token))
        }
    }

    @Test
    fun `the person's scope stays with the picture when balances are saved again`() = runTest {
        val store = store()
        store.saveScope("selected")
        store.saveCurrent(saved)
        assertEquals("selected", store().load()?.scope)
        store.saveCurrent(saved.copy(fiatSymbol = "€"))
        assertEquals("selected", store().load()?.scope)
        assertEquals("€", store().load()?.fiatSymbol)
        store.saveScope(null)
        assertNull(store().load()?.scope)
    }

    @Test
    fun `nothing saved and an unreadable file both count as no reads`() = runTest {
        assertNull(store().load())
        file.writeText("{not json")
        assertNull(store().load())
    }

    @Test
    fun `only public balances are written`() = runTest {
        store().saveCurrent(saved)
        val text = file.readText()
        assertEquals(saved, store().load())
        listOf("seed", "mnemonic", "private", "secret", "pin", "signature").forEach {
            assertFalse(it, text.contains(it, ignoreCase = true))
        }
    }

    @Test
    fun `an entry of a later version still reads`() = runTest {
        val text = """{"fiatSymbol":"$","wallets":{"cnMain":{"readAtMillis":5,"future":true}},"more":1}"""
        file.writeText(text)
        assertEquals(SavedWallet(readAtMillis = 5L), store().load()?.wallets?.get("cnMain"))
    }

    @Test
    fun `a removed wallet's entry goes, and with none left the file goes`() = runTest {
        val store = store()
        store.saveCurrent(saved)
        store.retain(setOf("cnMain", "cnOther"))
        assertEquals(saved, store.load())
        store.retain(setOf("cnMain"))
        assertEquals(setOf("cnMain"), store().load()?.wallets?.keys)
        store.retain(emptySet())
        assertFalse(file.exists())
        assertNull(store().load())
        assertTrue(store.load() == null)
    }

    @Test
    fun `a prune checks recovery files even when the remembered base already contains only the survivor`() = runTest {
        val survivor = saved.copy(wallets = saved.wallets.filterKeys { it == "cnMain" })
        val cache = store()
        cache.saveCurrent(survivor)
        // AndroidX restores .bak in preference to the base and discards an interrupted .new.
        val backup = File(file.path + ".bak")
        val staging = File(file.path + ".new")
        for (recovery in listOf(backup, staging)) {
            recovery.writeText(Json.encodeToString(SavedPortfolio.serializer(), saved))
            cache.retain(survivor.wallets.keys)
            assertFalse(recovery.exists())
            assertEquals(survivor, store().loadNow())
        }
    }

    @Test
    fun `recovery before a read or a scope save must honor the known roster`() = runTest {
        val cache = store()
        val retained = setOf("cnMain")
        val survivor = saved.copy(wallets = saved.wallets.filterKeys { it in retained })
        val generation = cache.retain(retained)
        cache.save(survivor, generation)
        val backup = File(file.path + ".bak")
        fun restoreOldBackup() = backup.writeText(Json.encodeToString(SavedPortfolio.serializer(), saved))

        restoreOldBackup()
        assertEquals(survivor, cache.loadNow())
        assertEquals(survivor, store().loadNow())

        // Both the unchanged-scope shortcut and a scope edit must process recovery first.
        restoreOldBackup()
        cache.saveScope(null)
        assertEquals(survivor, store().loadNow())
        restoreOldBackup()
        cache.saveScope("selected")
        assertEquals(survivor.copy(scope = "selected"), store().loadNow())

        restoreOldBackup()
        cache.save(survivor, generation)
        assertEquals(retained, store().loadNow()!!.wallets.keys)
    }

    @Test
    fun `an incomplete deletion can be retried and never readmits the previous writer`() = runTest {
        var refuseDelete = true
        val cache = PortfolioReadStore(object : File(file.path) {
            override fun delete(): Boolean = !refuseDelete && super.delete()
        })
        val generation = cache.retain(saved.wallets.keys)
        cache.save(saved, generation)
        val result = runCatching { cache.retain(emptySet()) }
        assertTrue(result.exceptionOrNull() is IOException)
        assertTrue(file.isFile)
        assertNull(cache.loadNow())
        refuseDelete = false
        cache.retain(emptySet())
        cache.save(saved, generation)
        assertFalse(file.exists())
    }

    @Test
    fun `a pruned gzip snapshot remains ordinary JSON and an identical save skips rewriting it`() = runTest {
        val full = multiWalletPicture()
        val writer = store()
        writer.saveCurrent(full)
        val wallets = full.wallets.toList().drop(1).toMap()
        writer.retain(wallets.keys)
        val bytes = file.inputStream().use { input -> GZIPInputStream(input).use { it.readBytes() } }
        val expected = full.copy(wallets = wallets)
        assertEquals(Json.encodeToString(SavedPortfolio.serializer(), expected), bytes.toString(Charsets.UTF_8))
        assertTrue(file.setLastModified(1_600_000_000_000L))
        val modified = file.lastModified()
        store().saveCurrent(expected)
        assertEquals(modified, file.lastModified())
    }

    @Test
    fun `a size hint cannot admit an oversized write or lose the previous snapshot`() = runTest {
        val writer = store()
        val generation = writer.retain(saved.wallets.keys)
        writer.save(saved, generation)
        val oversize = saved.wallets.getValue("cnMain").copy(name = "w".repeat(PortfolioReadStore.MAX_SNAPSHOT_BYTES))
        writer.save(saved.copy(wallets = saved.wallets + ("cnMain" to oversize)), generation)
        assertEquals(saved, store().loadNow())
        writer.save(saved.copy(fiatSymbol = "€"), generation)
        assertEquals(saved.copy(fiatSymbol = "€"), store().loadNow())
    }

    @Test
    fun `a large portfolio is smaller on disk and preserves balances and wallet order`() = runTest {
        val picture = multiWalletPicture()
        val legacy = Json.encodeToString(SavedPortfolio.serializer(), picture)
        file.writeText(legacy)
        val store = store()
        assertEquals(picture, store.load())
        store.saveCurrent(picture)
        assertTrue(file.length() < legacy.toByteArray().size / 2)
        val fresh = store()
        val restored = fresh.load()!!
        assertEquals(picture, restored)
        assertEquals(picture.wallets.keys.toList(), restored.wallets.keys.toList())

        // Kotlin map equality ignores order, but the first frame draws wallets in saved order.
        val reversed = picture.copy(wallets = picture.wallets.toList().reversed().toMap())
        fresh.saveCurrent(reversed)
        assertEquals(reversed.wallets.keys.toList(), store().load()!!.wallets.keys.toList())
    }

    @Test
    fun `a large compressed cache stays compact after pruning to a small wallet`() = runTest {
        val wallets = (1..24).associate { "wallet-$it" to saved.wallets.getValue("cnMain") }
        val full = saved.copy(wallets = wallets)
        store().saveCurrent(full)
        val originalBytes = file.length()
        val survivor = setOf("wallet-1")
        store().retain(survivor)
        assertTrue(file.length() < originalBytes)
        assertEquals(0x1f, file.inputStream().use { it.read() })
        assertEquals(full.copy(wallets = wallets.filterKeys { it in survivor }), store().load())
    }

    @Test
    fun `a raw survivor stub can grow back into a compact subthreshold snapshot`() = runTest {
        val cache = store()
        val remaining = mapOf("k" to SavedWallet())
        val larger = remaining + (1..24).associate { "old-$it" to saved.wallets.getValue("cnMain") }
        cache.saveCurrent(SavedPortfolio(wallets = larger))
        val generation = cache.retain(remaining.keys)
        assertEquals('{'.code, file.inputStream().use { it.read() })
        val next = SavedPortfolio(wallets = mapOf("k" to saved.wallets.getValue("cnMain")))
        cache.save(next, generation)
        assertEquals(0x1f, file.inputStream().use { it.read() })
        assertEquals(next, store().load())
    }

    @Test
    fun `a damaged compressed picture is discarded even when its JSON is intact`() = runTest {
        store().saveCurrent(multiWalletPicture())
        RandomAccessFile(file, "rw").use {
            assertEquals(0x1f8b, it.readUnsignedShort())
            val crc = it.length() - 8
            it.seek(crc)
            val firstByte = it.read()
            it.seek(crc)
            it.write(firstByte xor 1)
        }
        assertNull(store().load())
    }

    @Test
    fun `compressed JSON can span gzip members and still requires exactly one complete document`() {
        val name = "財布🪙".repeat(2_000)
        val expected = SavedPortfolio(wallets = mapOf("main" to SavedWallet(name = name)))
        val bytes = Json.encodeToString(SavedPortfolio.serializer(), expected).toByteArray()
        val split = bytes.indexOfFirst { it < 0 } + 1 // Inside the first multibyte character.
        fun appendMember(data: ByteArray) = GZIPOutputStream(FileOutputStream(file, true)).use { it.write(data) }
        appendMember(bytes.copyOfRange(0, split))
        appendMember(bytes.copyOfRange(split, bytes.size))
        assertEquals(expected, store().loadNow())
        appendMember("{}".toByteArray())
        assertNull(store().loadNow())
    }

    @Test
    fun `restart skips an identical save of either cache encoding`() = runTest {
        for (picture in listOf(saved, multiWalletPicture())) {
            store().saveCurrent(picture)
            assertTrue(file.setLastModified(1_600_000_000_000L))
            val before = file.lastModified()
            val restarted = store()
            val generation = restarted.retain(picture.wallets.keys)
            restarted.save(picture, generation)
            assertEquals(before, file.lastModified())
        }
    }

    @Test
    fun `both plain and expanded snapshots have a size limit`() = runTest {
        // The whitespace is valid JSON padding. Without a byte limit both files would decode.
        fun writePadded(out: java.io.OutputStream, size: Int) = out.use {
            val content = "{}".toByteArray()
            it.write(content)
            val spaces = ByteArray(8192) { ' '.code.toByte() }
            val padding = size - content.size
            repeat(padding / spaces.size) { _ -> it.write(spaces) }
            it.write(spaces, 0, padding % spaces.size)
        }
        for (size in listOf(PortfolioReadStore.MAX_SNAPSHOT_BYTES, PortfolioReadStore.MAX_SNAPSHOT_BYTES + 1)) {
            val expected = if (size == PortfolioReadStore.MAX_SNAPSHOT_BYTES) SavedPortfolio() else null
            writePadded(file.outputStream(), size)
            assertEquals(expected, store().loadNow())
            writePadded(GZIPOutputStream(file.outputStream()), size)
            assertTrue(file.length() < PortfolioReadStore.MAX_SNAPSHOT_BYTES)
            assertEquals(expected, store().loadNow())
        }
    }

    @Test
    fun `reimport accepts the new generation and rejects an old snapshot arriving before or after it`() = runTest {
        val writer = store()
        val original = writer.retain(saved.wallets.keys)
        writer.save(saved, original)
        writer.retain(setOf("cnMain"))
        writer.save(saved, original)
        assertEquals(listOf("cnMain"), store().load()!!.wallets.keys.toList())

        val reimported = saved.copy(wallets = saved.wallets + ("cnOther" to SavedWallet(name = "Reimported")))
        val current = writer.retain(reimported.wallets.keys)
        writer.save(saved, original)
        assertEquals(listOf("cnMain"), store().load()!!.wallets.keys.toList())
        writer.save(reimported, current)
        writer.save(saved, original)
        assertEquals(reimported, store().load())

        writer.retain(emptySet())
        writer.save(reimported, current)
        assertFalse(file.exists())
    }

    @Test
    fun `an externally evicted snapshot can be saved again`() = runTest {
        val writer = store()
        writer.saveCurrent(saved)
        assertTrue(file.delete())
        writer.saveCurrent(saved)
        assertEquals(saved, store().load())
    }

    @Test
    fun `a failed prune discards the old picture and a later save recovers`() = runTest {
        val writer = store()
        writer.saveCurrent(saved)
        val staging = File(file.path + ".new")
        assertTrue(staging.mkdir())
        File(staging, "blocker").writeText("busy")
        writer.retain(setOf("cnMain"))
        assertFalse(file.exists())
        assertTrue(staging.deleteRecursively())
        val remaining = saved.copy(wallets = saved.wallets.filterKeys { it == "cnMain" })
        writer.saveCurrent(remaining)
        assertEquals(remaining, store().load())
    }

    private fun multiWalletPicture(): SavedPortfolio {
        fun hexId(name: String): String = MessageDigest.getInstance("SHA-256")
            .digest(name.toByteArray()).joinToString("") { "%02x".format(it) }

        val tokens = (1..24).map { index ->
            xor.token.copy(
                id = "0x" + hexId("asset-$index"),
                symbol = "T$index",
                name = "Token $index",
                iconUri = "https://assets.example.org/icons/${hexId("icon-$index")}.png",
            )
        }
        val wallets = (1..8).associate { wallet ->
            hexId("wallet-$wallet") to SavedWallet(
                name = "Wallet $wallet",
                readAtMillis = 1_800_000_000_000L + wallet,
                sora2 = tokens.mapIndexed { index, token ->
                    SavedBalance(token, "${wallet * 13 + index}.123456", "${wallet + index}.009")
                },
            )
        }
        return SavedPortfolio(fiatSymbol = "$", wallets = wallets)
    }
}
