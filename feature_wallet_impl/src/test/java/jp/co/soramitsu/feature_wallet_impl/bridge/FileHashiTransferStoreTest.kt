package jp.co.soramitsu.feature_wallet_impl.bridge

import java.io.File
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileHashiTransferStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun record(id: String, wallet: String = "cnA", createdAt: Long = 1L) = HashiTransferRecord(
        id = id, wallet = wallet, direction = HashiDirection.SORA_TO_ETHEREUM, assetId = "0x02", symbol = "XOR",
        soraPrecision = 18, ethDecimals = 18, ethToken = "0x00", soraAmount = "1", ethAmount = "1",
        recipient = "0x01", ethAccount = "0x02", state = HashiTransferState.SORA_SIGNED,
        ethSteps = listOf(
            HashiEthStep(
                HashiEthIntent.CLAIM, "3", "0x0a", "0", "0x", "21000",
                listOf(HashiEthAttempt("0x02f8", "0xaa", "10", "1", 5L)), HashiEthStepState.SIGNED,
            )
        ),
        createdAt = createdAt, updatedAt = createdAt,
    )

    @Test
    fun `transfers survive a restart, per account, with the signed raw transactions`() = runBlocking {
        val directory = File(folder.root, "hashi-bridge")
        val first = FileHashiTransferStore(directory)
        first.put(record("a", createdAt = 1))
        first.put(record("b", createdAt = 2))
        first.put(record("c", wallet = "cnB"))
        first.put(record("a", createdAt = 1).copy(state = HashiTransferState.SORA_SUBMITTED))
        first.putEthereumAddress("cnA", "0x9858EfFD232B4033E47d90003D41EC34EcaEda94")

        val reopened = FileHashiTransferStore(directory)
        assertEquals(listOf("b", "a"), reopened.transfers("cnA").map { it.id })
        assertEquals(HashiTransferState.SORA_SUBMITTED, reopened.get("cnA", "a")!!.state)
        assertEquals("0x02f8", reopened.get("cnA", "a")!!.ethSteps.single().latest.raw)
        assertNull(reopened.get("cnA", "c"))
        assertEquals(listOf("c"), reopened.transfers("cnB").map { it.id })
        assertEquals("0x9858EfFD232B4033E47d90003D41EC34EcaEda94", reopened.ethereumAddress("cnA"))
        assertNull(reopened.ethereumAddress("cnB"))
        assertEquals(listOf("b", "a"), reopened.observe("cnA").first().map { it.id })
        // Only the account files are left: no temporary file, and no address in a file name.
        val names = directory.list()!!.toList()
        assertTrue(names.all { it.endsWith(".json") })
        assertFalse(names.any { it.contains("cnA") })
    }

    @Test
    fun `a file that cannot be read keeps the store incomplete, is left as it is, and counts once it reads`() = runBlocking {
        val directory = File(folder.root, "hashi-bridge")
        val first = FileHashiTransferStore(directory)
        first.put(record("a"))
        first.put(record("c", wallet = "cnB"))
        val fileB = directory.listFiles()!!.single { file -> file.readText().contains("\"cnB\"") }
        val good = fileB.readText()
        // Written by a newer app version (an unknown state), or damaged.
        fileB.writeText(good.replace("SORA_SIGNED", "STATE_FROM_THE_FUTURE"))

        val reopened = FileHashiTransferStore(directory)
        assertEquals(listOf("a"), reopened.openTransfers().map { it.id })
        assertFalse(reopened.isComplete())
        assertTrue(fileB.readText().contains("STATE_FROM_THE_FUTURE"))
        // Readable again: read on the next call, and the store is complete.
        fileB.writeText(good)
        assertEquals(setOf("a", "c"), reopened.openTransfers().map { it.id }.toSet())
        assertTrue(reopened.isComplete())
    }

    @Test
    fun `a readable file under another name with an open transfer keeps the store incomplete`() = runBlocking {
        val directory = File(folder.root, "hashi-bridge")
        val first = FileHashiTransferStore(directory)
        first.put(record("a"))
        first.put(record("c", wallet = "cnB"))
        val fileB = directory.listFiles()!!.single { file -> file.readText().contains("\"cnB\"") }
        // Renamed (or copied in by hand): readable, but not where the app keeps cnB's transfers.
        check(fileB.renameTo(File(directory, "0".repeat(32) + ".json")))

        val reopened = FileHashiTransferStore(directory)
        assertEquals(listOf("a"), reopened.openTransfers().map { it.id })
        // Its open claim (and the nonce it holds) would be missed: nothing new may be signed.
        assertFalse(reopened.isComplete())
    }

    @Test
    fun `a renamed file holding only finished transfers does not block the store`() = runBlocking {
        val directory = File(folder.root, "hashi-bridge")
        val first = FileHashiTransferStore(directory)
        first.put(record("c", wallet = "cnB").copy(state = HashiTransferState.DONE))
        val fileB = directory.listFiles()!!.single()
        check(fileB.renameTo(File(directory, "0".repeat(32) + ".json")))
        assertTrue(FileHashiTransferStore(directory).isComplete())
    }

    @Test
    fun `an account's file answers only that account's own transfers`() = runBlocking {
        val directory = File(folder.root, "hashi-bridge")
        val first = FileHashiTransferStore(directory)
        first.put(record("a"))
        val fileA = directory.listFiles()!!.single()
        // An altered file: another account's transfer written into cnA's file.
        fileA.writeText(fileA.readText().replace("\"id\":\"a\",\"wallet\":\"cnA\"", "\"id\":\"a\",\"wallet\":\"cnB\""))
        check(fileA.readText().contains("\"cnB\""))
        assertNull(FileHashiTransferStore(directory).get("cnA", "a"))
    }

    @Test
    fun `a save whose caller is cancelled right after the file is written still reaches memory`() {
        val directory = File(folder.root, "hashi-bridge")
        val store = FileHashiTransferStore(directory)
        // The caller runs on a dispatcher this test steps by hand; the file is written on a real
        // I/O thread. So the caller can be cancelled exactly between the write and its return.
        val scheduler = kotlinx.coroutines.test.TestCoroutineScheduler()
        val caller = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.test.StandardTestDispatcher(scheduler))
        val seed = caller.launch { store.put(record("a")) }
        fun runUntil(done: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 30_000
            while (!done()) {
                scheduler.runCurrent()
                check(System.currentTimeMillis() < deadline) { "timed out" }
                Thread.sleep(5)
            }
        }
        runUntil { seed.isCompleted }

        val files = { directory.listFiles { file -> file.name.endsWith(".json") }.orEmpty() }
        // The caller is cancelled while the save of "b" has written its file and not yet returned.
        // Real I/O can rarely finish inside the one step below; that try is repeated with another
        // transfer (a save that returned first proves nothing either way).
        var cancelledInTime = false
        var id = "b"
        for (attempt in 1..5) {
            id = "b$attempt"
            val before = files().single().readText()
            val save = caller.launch { store.put(record(id, createdAt = 1L + attempt)) }
            // One step of the caller: the save runs until it hands the file write to an I/O thread.
            scheduler.runCurrent()
            // Wait until the file on disk has the new transfer (and no temporary file is left).
            val deadline = System.currentTimeMillis() + 30_000
            while (files().single().readText() == before || directory.listFiles().orEmpty().any { it.name.endsWith(".tmp") }) {
                check(System.currentTimeMillis() < deadline) { "timed out" }
                Thread.sleep(5)
            }
            if (save.isCompleted) continue
            // The screen that asked for the save closes now, while the save has not returned to it.
            save.cancel()
            runUntil { save.isCompleted }
            cancelledInTime = true
            break
        }
        assertTrue("a save was cancelled between its write and its return", cancelledInTime)

        // The file has the cancelled save's transfer, and memory has what the file has: the next
        // save keeps every transfer.
        val onDisk = runBlocking { FileHashiTransferStore(directory).transfers("cnA").map { it.id } }
        assertTrue(id in onDisk)
        val check = caller.launch {
            assertEquals(onDisk, store.transfers("cnA").map { it.id })
            store.put(record("c", createdAt = 100))
        }
        runUntil { check.isCompleted }
        assertTrue(!check.isCancelled)
        runBlocking {
            assertEquals(listOf("c") + onDisk, FileHashiTransferStore(directory).transfers("cnA").map { it.id })
        }
        caller.cancel()
    }
}
