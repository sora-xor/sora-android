package jp.co.soramitsu.common_wallet.presentation.compose.send

import jp.co.soramitsu.common.nexus.IrohaAddressCodec
import jp.co.soramitsu.common.nexus.WalletNetworkId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who the money goes to: what the form accepts, refuses and offers. The addresses are stand-ins. */
class SendRecipientTest {
    private val own = "cn-own-address"
    private val savings = "cn-savings-address"
    private val friend = "cn-friend-address"
    private val taira = "test-taira-address"
    private val accepted = mutableListOf<String>()
    private val requests = mutableListOf<String>()
    private val model = SendRecipientModel(avatar = { null }, onRecipient = { accepted += it }, onRequest = { requests += it })
    private val state get() = model.state.value

    private fun rules(
        network: WalletNetworkId = WalletNetworkId.SORA2,
        ownAddress: String? = own,
        others: List<WalletNetworkId> = listOf(WalletNetworkId.TAIRA),
    ) = SendRecipientRules(network, ownAddress, others) { on, text ->
        text.startsWith(if (on == WalletNetworkId.SORA2) "cn-" else "test-") && text.endsWith("-address")
    }

    private fun form(rows: List<SendRecipientRow> = listOf(SendRecipientRow(savings, "Savings"), SendRecipientRow(friend))) {
        model.start(rules())
        model.suggest(rows)
    }

    // ── A full address is the recipient at once ───────────────────────────────────────────────

    @Test
    fun `a full address is accepted at once, typed, pasted or scanned`() {
        for (enter in listOf<(String) -> Unit>(model::edit, model::paste)) {
            form()
            accepted.clear()
            enter(friend)
            assertEquals(friend, state.chosen?.address)
            assertEquals("", state.text)
            assertTrue(state.rows.isEmpty())
            assertNull(state.notice)
            assertEquals(listOf(friend), accepted)
        }
    }

    @Test
    fun `an address is accepted on its last letter, not before`() {
        form()
        friend.indices.forEach { model.edit(friend.take(it)) }
        assertNull(state.chosen)
        assertTrue(accepted.isEmpty())
        model.edit(friend)
        assertEquals(friend, state.chosen?.address)
    }

    @Test
    fun `spaces and line ends around a pasted address do not matter`() {
        form()
        model.paste("  $friend\n")
        assertEquals(friend, state.chosen?.address)
        assertEquals(listOf(friend), accepted)
    }

    @Test
    fun `one of the phone's other wallets shows its name`() {
        form()
        model.paste(savings)
        assertEquals("Savings", state.chosen?.name)
        model.clear()
        model.paste(friend)
        assertNull(state.chosen?.name)
    }

    @Test
    fun `a name that arrives after the wallet was chosen is shown`() {
        model.start(rules())
        model.paste(savings)
        assertNull(state.chosen?.name)
        model.suggest(listOf(SendRecipientRow(savings, "Savings")))
        assertEquals("Savings", state.chosen?.name)
        assertEquals(listOf(savings), accepted)
        assertTrue(state.rows.isEmpty())
    }

    // ── Taira addresses from before 2026-12-11 ────────────────────────────────────────────────

    private val key = ByteArray(32) { 7 }
    private val currentTaira = IrohaAddressCodec.encode(key, 369)
    /** The old layout, which Minamoto still has. The network refuses it, but contacts and QR codes hold it. */
    private val oldTaira = "test" + IrohaAddressCodec.encode(key, 753).removePrefix("sora")
    private fun nexusRules(network: WalletNetworkId, ownAddress: String? = null) = SendRecipientRules(
        network, ownAddress, WalletNetworkId.entries,
    ) { on, text ->
        val discriminant = when (on) {
            WalletNetworkId.SORA2 -> return@SendRecipientRules text.startsWith("cn-")
            WalletNetworkId.TAIRA -> 369
            WalletNetworkId.MINAMOTO -> 753
        }
        runCatching { IrohaAddressCodec.parse(text, discriminant) }.isSuccess
    }

    @Test
    fun `an old Taira address is taken as the current address of the same key`() {
        for (enter in listOf<(String) -> Unit>(model::edit, model::paste)) {
            accepted.clear()
            model.start(nexusRules(WalletNetworkId.TAIRA))
            enter(" $oldTaira\n")
            assertEquals(currentTaira, state.chosen?.address)
            assertNull(state.notice)
            assertEquals(listOf(currentTaira), accepted)
        }
    }

    @Test
    fun `an old Taira address is still known as the wallet's own and as Taira's elsewhere`() {
        assertEquals(SendRecipientCheck.OwnAddress, nexusRules(WalletNetworkId.TAIRA, currentTaira).check(oldTaira))
        for (network in listOf(WalletNetworkId.SORA2, WalletNetworkId.MINAMOTO)) {
            assertEquals(SendRecipientCheck.OtherNetwork(WalletNetworkId.TAIRA, currentTaira), nexusRules(network).check(oldTaira))
        }
        // One wrong letter is no address at all, old or new.
        val damaged = oldTaira.dropLast(1) + if (oldTaira.last() == '1') '2' else '1'
        assertEquals(SendRecipientCheck.NotAnAddress, nexusRules(WalletNetworkId.TAIRA).check(damaged))
    }

    // ── The wallet's own address ──────────────────────────────────────────────────────────────

    @Test
    fun `the wallet's own address is refused, typed or pasted`() {
        for (enter in listOf<(String) -> Unit>(model::edit, model::paste)) {
            form()
            enter(own)
            assertNull(state.chosen)
            assertEquals(SendRecipientNotice.OwnAddress, state.notice)
            assertEquals(own, state.text)
        }
        assertTrue(accepted.isEmpty())
    }

    @Test
    fun `an own address that was taken before it was known as that is given back`() {
        model.start(rules(ownAddress = null))
        model.paste(own)
        assertEquals(own, state.chosen?.address)
        model.update(rules())
        assertNull(state.chosen)
        assertEquals(SendRecipientNotice.OwnAddress, state.notice)
        assertEquals(listOf(own, ""), accepted)
    }

    // ── An address of the wallet's other network ──────────────────────────────────────────────

    @Test
    fun `an address of the other network is named and never switches or is accepted by itself`() {
        for (enter in listOf<(String) -> Unit>(model::edit, model::paste)) {
            form()
            enter(taira)
            assertEquals(SendRecipientNotice.OtherNetwork(WalletNetworkId.TAIRA, taira), state.notice)
            assertNull(state.chosen)
            assertEquals(taira, state.text)
        }
        assertTrue(accepted.isEmpty())
    }

    @Test
    fun `the offer goes with the address`() {
        form()
        model.paste(taira)
        model.edit(taira.dropLast(1))
        assertNull(state.notice)
        model.paste(taira)
        model.clear()
        assertNull(state.notice)
        assertEquals("", state.text)
    }

    @Test
    fun `an address of a network the wallet does not have is just not valid`() {
        model.start(rules(others = emptyList()))
        model.paste(taira)
        assertEquals(SendRecipientNotice.NotAnAddress, state.notice)
    }

    @Test
    fun `a network that shows up later turns not valid into an offer`() {
        model.start(rules(others = emptyList()))
        model.paste(taira)
        model.update(rules())
        assertEquals(SendRecipientNotice.OtherNetwork(WalletNetworkId.TAIRA, taira), state.notice)
        assertTrue(accepted.isEmpty())
    }

    @Test
    fun `a network that disappears is no longer offered for a pasted address`() {
        form()
        model.paste(taira)
        model.update(rules(others = emptyList()))
        assertEquals(taira, state.text)
        assertEquals(SendRecipientNotice.NotAnAddress, state.notice)
        assertTrue(accepted.isEmpty())
    }

    @Test
    fun `on the other network it is SORA2's address that is named, also inside its payment request`() {
        val request = "substrate:$friend:0xkey:Friend:0xtoken:5"
        for (text in listOf(friend, request)) {
            model.start(rules(WalletNetworkId.TAIRA, "test-own-address", listOf(WalletNetworkId.SORA2)))
            model.paste(text)
            // The whole text is handed over: SORA2's form reads the token and the amount out of it.
            assertEquals(SendRecipientNotice.OtherNetwork(WalletNetworkId.SORA2, text), state.notice)
        }
        assertTrue(accepted.isEmpty() && requests.isEmpty())
    }

    // ── Not an address ────────────────────────────────────────────────────────────────────────

    @Test
    fun `text that is no address is said when pasted or when editing ends, never while typing`() {
        form()
        model.edit("h"); model.edit("he"); model.edit("hel")
        assertNull(state.notice)
        model.leave()
        assertEquals(SendRecipientNotice.NotAnAddress, state.notice)
        assertEquals("hel", state.text)
        model.edit("help")
        assertNull(state.notice)
        model.paste("not an address")
        assertEquals(SendRecipientNotice.NotAnAddress, state.notice)
        // The keyboard's own paste puts everything in at once.
        model.clear()
        model.edit("0x52908400098527886E0F7030069857D2E4169EE7")
        assertEquals(SendRecipientNotice.NotAnAddress, state.notice)
        assertTrue(accepted.all { it.isEmpty() })
    }

    @Test
    fun `an empty field says nothing`() {
        form()
        model.leave()
        model.paste("   ")
        assertNull(state.notice)
        assertEquals(2, state.rows.size)
    }

    @Test
    fun `before the rules are known nothing is accepted`() {
        model.edit(friend)
        model.paste(friend)
        assertNull(state.chosen)
        assertTrue(accepted.isEmpty())
    }

    // ── The people under the field ────────────────────────────────────────────────────────────

    @Test
    fun `the selected wallet and other networks' addresses are never among the people`() {
        form(listOf(SendRecipientRow(own, "This wallet"), SendRecipientRow(savings, "Savings"), SendRecipientRow(taira), SendRecipientRow(friend)))
        assertEquals(listOf(savings, friend), state.rows.map { it.address })
        assertEquals(listOf("Savings", null), state.rows.map { it.name })
    }

    @Test
    fun `at most five people stand under the field, own wallets first as they were given`() {
        val sent = (1..9).map { SendRecipientRow("cn-sent$it-address") }
        form(listOf(SendRecipientRow(savings, "Savings")) + sent)
        assertEquals(SendRecipientModel.MAX_ROWS, state.rows.size)
        assertEquals(savings, state.rows.first().address)
        assertEquals("cn-sent4-address", state.rows.last().address)
    }

    @Test
    fun `typing part of an address or of a wallet's name filters the people`() {
        form()
        model.edit("FRIEND")
        assertEquals(listOf(friend), state.rows.map { it.address })
        assertNull("a text that finds someone is not judged", state.notice)
        model.edit("savi")
        assertEquals(listOf(savings), state.rows.map { it.address })
        model.edit("nobody")
        assertTrue(state.rows.isEmpty())
        model.clear()
        assertEquals(listOf(savings, friend), state.rows.map { it.address })
    }

    @Test
    fun `keyboard searches check only matching addresses once and keep the first wallet name`() {
        var addressChecks = 0
        model.start(SendRecipientRules(WalletNetworkId.SORA2, own) { _, text ->
            text.startsWith("cn-").also { if (it) addressChecks++ }
        })
        val rows = List(999) { SendRecipientRow("cn-$it-address") }
        model.suggest(rows + SendRecipientRow(savings, "Savings") + SendRecipientRow(savings, "Duplicate"))
        addressChecks = 0

        model.edit("SAVINGS")
        assertEquals(listOf(SendRecipientItem(savings, "Savings")), state.rows)
        assertNull(state.notice)
        assertEquals(1, addressChecks)

        model.edit("Unknown wallet")
        assertTrue(state.rows.isEmpty())
        assertEquals(SendRecipientNotice.NotAnAddress, state.notice)
        assertEquals(1, addressChecks)
    }

    @Test
    fun `a suggestion that no longer passes the address check cannot be picked`() {
        var valid = true
        model.start(SendRecipientRules(WalletNetworkId.SORA2, own) { _, _ -> valid })
        model.suggest(listOf(SendRecipientRow(friend)))
        assertEquals(friend, state.rows.single().address)

        valid = false
        model.pick(friend)
        assertNull(state.chosen)
        assertTrue(accepted.isEmpty())
        assertTrue(state.rows.isEmpty())
    }

    @Test
    fun `picking one of them chooses exactly that address, and only one that was offered`() {
        form()
        model.pick("cn-stranger-address")
        assertNull(state.chosen)
        model.pick(savings)
        assertEquals(SendRecipientItem(savings, "Savings"), state.chosen)
        assertEquals(listOf(savings), accepted)
    }

    @Test
    fun `a tap on a row that became the wallet itself is ignored`() {
        model.start(rules(ownAddress = null))
        model.suggest(listOf(SendRecipientRow(own)))
        assertEquals(own, state.rows.single().address)
        model.update(rules())
        model.pick(own)
        assertNull(state.chosen)
        assertTrue(accepted.isEmpty())
    }

    @Test
    fun `an earlier row cannot replace a newer search or selection`() {
        form()
        model.edit("sav")
        model.pick(friend)
        assertNull(state.chosen)
        assertEquals("sav", state.text)
        model.pick(savings)
        model.pick(friend)
        assertEquals(savings, state.chosen?.address)
        assertEquals(listOf(savings), accepted)
    }

    @Test
    fun `a name typed before its wallet arrives is a match once loaded`() {
        model.start(rules())
        model.edit("savi")
        model.suggest(listOf(SendRecipientRow(savings, "Savings")))
        assertEquals(savings, state.rows.single().address)
        assertNull(state.notice)
        assertTrue(accepted.isEmpty())
    }

    @Test
    fun `dismissing the keyboard leaves a matching wallet search usable without an address error`() {
        form()
        model.edit("savi")
        model.leave()
        assertNull(state.notice)
        assertEquals(savings, state.rows.single().address)
        assertTrue(accepted.isEmpty())
    }

    @Test
    fun `taking the choice back empties the field and brings the people back`() {
        form()
        model.paste(friend)
        model.clear()
        assertNull(state.chosen)
        assertEquals("", state.text)
        assertEquals(2, state.rows.size)
        assertEquals(listOf(friend, ""), accepted)
    }

    @Test
    fun `closing the form keeps nobody of the wallet it was for`() {
        form()
        model.paste(friend)
        model.stop()
        assertEquals(SendRecipientState(), state)
        model.edit("cn")
        assertTrue(state.rows.isEmpty())
    }

    // ── Payment requests and what else has to be said ─────────────────────────────────────────

    @Test
    fun `a SORA2 payment request is handed over whole and chooses nobody by itself`() {
        form()
        val request = "substrate:$friend:0xkey:Friend:0xtoken:5"
        model.paste(request)
        assertEquals(listOf(request), requests)
        assertNull(state.chosen)
        assertNull(state.notice)
    }

    @Test
    fun `dismissing the keyboard does not resubmit the request being read`() {
        form()
        val request = "substrate:$friend:0xkey:Friend:0xtoken:5"
        model.edit(request)
        model.leave()
        assertEquals(listOf(request), requests)
        assertNull(state.chosen)
    }

    @Test
    fun `a request that cannot be read and a refused camera are said under the field`() {
        form()
        for (notice in listOf(SendRecipientNotice.UnreadableRequest, SendRecipientNotice.CameraUnavailable)) {
            model.say(notice)
            assertEquals(notice, state.notice)
        }
        model.paste(friend)
        model.say(SendRecipientNotice.CameraUnavailable)
        assertNull("a chosen recipient is not overruled", state.notice)
        assertEquals(friend, state.chosen?.address)
    }

    @Test
    fun `an address is shown by its two ends`() {
        assertEquals("cnVkoGs3…aSRe8qm1", shortAddress("cnVkoGs3rEMqLqY27c2nfVXJRGdzNJk2ns78DcqtppaSRe8qm1"))
        assertEquals("short", shortAddress("short"))
    }

    @Test
    fun `the rules name every kind of text`() {
        val rules = rules()
        assertEquals(SendRecipientCheck.Empty, rules.check("  "))
        assertEquals(SendRecipientCheck.Recipient(friend), rules.check(friend))
        assertEquals(SendRecipientCheck.OwnAddress, rules.check(own))
        assertEquals(SendRecipientCheck.OtherNetwork(WalletNetworkId.TAIRA, taira), rules.check(taira))
        assertEquals(SendRecipientCheck.PaymentRequest("substrate:x"), rules.check("substrate:x"))
        assertEquals(SendRecipientCheck.NotAnAddress, rules.check("x"))
        assertFalse(rules.offers(SendRecipientRow(own)))
        assertTrue(rules.offers(SendRecipientRow(friend)))
    }
}
