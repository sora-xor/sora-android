package jp.co.soramitsu.common_wallet.presentation.compose.send

import androidx.compose.ui.text.SpanStyle
import java.math.BigDecimal
import jp.co.soramitsu.common.domain.OptionsProvider.nbspace
import jp.co.soramitsu.common.nexus.WalletNetworkAction
import jp.co.soramitsu.common.nexus.WalletNetworkChoices
import jp.co.soramitsu.common.nexus.WalletNetworkDirectory
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common_wallet.presentation.compose.util.AmountFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SendNetworksAndButtonTest {
    private val sora2 = WalletNetworkId.SORA2
    private val nexus = WalletNetworkId.MINAMOTO
    private val taira = WalletNetworkId.TAIRA

    private fun choices(
        vararg balances: Pair<WalletNetworkId, String?>,
        canSend: Set<WalletNetworkId> = setOf(sora2, taira),
        live: Set<WalletNetworkId> = setOf(sora2, taira),
    ) = WalletNetworkChoices.make(
        action = WalletNetworkAction.SEND,
        addresses = balances.associate { it.first to "${it.first.wireId}-address" },
        balances = balances.mapNotNull { (id, xor) -> xor?.let { id to it } }.toMap(),
        canSend = { it in canSend },
        directory = WalletNetworkDirectory { it in live },
    )

    // ── Pills ─────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the form starts on the main network while it has XOR or nobody knows`() {
        assertEquals(sora2, SendNetworkRules.start(choices(sora2 to "0.5", taira to "25000")))
        assertEquals(sora2, SendNetworkRules.start(choices(sora2 to null, taira to "25000")))
    }

    @Test
    fun `without XOR on the main network the form starts where there is some and it can be sent`() {
        assertEquals(taira, SendNetworkRules.start(choices(sora2 to "0", taira to "25000")))
        assertEquals(taira, SendNetworkRules.start(choices(sora2 to "0.000", taira to "0.1")))
        assertEquals(sora2, SendNetworkRules.start(choices(sora2 to "0", taira to "0")))
        assertEquals(sora2, SendNetworkRules.start(choices(sora2 to "0", taira to null)))
        assertEquals(sora2, SendNetworkRules.start(choices(sora2 to "0", taira to "25000", canSend = setOf(sora2))))
    }

    @Test
    fun `with one network there are no pills and nothing to start on but it`() {
        assertNull(SendNetworkRules.pills(choices(sora2 to "0"), sora2))
        assertNull(SendNetworkRules.pills(choices(sora2 to "1", nexus to null), sora2))
        assertEquals(sora2, SendNetworkRules.start(choices(sora2 to "0", nexus to "5")))
        assertEquals(sora2, SendNetworkRules.start(emptyList()))
    }

    @Test
    fun `a network that has not launched has no pill, the testnet's says so, the main one is first`() {
        val pills = SendNetworkRules.pills(choices(taira to "1", nexus to null, sora2 to "1"), taira)!!
        assertEquals(listOf(sora2, taira), pills.pills.map { it.id })
        assertEquals(listOf("SORA2", "Taira"), pills.pills.map { it.name })
        assertEquals(listOf(false, true), pills.pills.map { it.testnet })
        assertEquals(taira, pills.selected)
    }

    @Test
    fun `a network that cannot be sent on now keeps its pill, so its form can say why`() {
        val pills = SendNetworkRules.pills(choices(sora2 to "1", taira to null, canSend = setOf(sora2)), sora2)!!
        assertEquals(listOf(sora2, taira), pills.pills.map { it.id })
    }

    // ── The one button ────────────────────────────────────────────────────────────────────────

    private fun button(
        checking: Boolean = false,
        hasRecipient: Boolean = true,
        hasAmount: Boolean = true,
        shortOf: String? = null,
        balanceKnown: Boolean = true,
        feeUnavailable: Boolean = false,
        readingFee: Boolean = false,
        ready: Boolean = true,
    ) = SendButton.of(checking, hasRecipient, hasAmount, shortOf, balanceKnown, feeUnavailable, readingFee, ready)

    @Test
    fun `the button names what is missing, the first thing first`() {
        // Everything is wrong at once; each thing that is put right uncovers the next.
        assertEquals(SendButton.Checking, button(true, false, false, "XOR", false, true, true, false))
        assertEquals(SendButton.EnterRecipient, button(false, false, false, "XOR", false, true, true, false))
        assertEquals(SendButton.EnterAmount, button(false, true, false, "XOR", false, true, true, false))
        assertEquals(SendButton.NotEnough("XOR"), button(false, true, true, "XOR", false, true, true, false))
        assertEquals(SendButton.BalanceUnavailable, button(false, true, true, null, false, true, true, false))
        assertEquals(SendButton.Checking, button(false, true, true, null, true, true, true, false))
        assertEquals(SendButton.FeeUnavailable, button(false, true, true, null, true, true, false, false))
        assertEquals(SendButton.Review(false), button(false, true, true, null, true, false, false, false))
        assertEquals(SendButton.Review(true), button())
    }

    @Test
    fun `reading the fee never hides that somebody or something is missing`() {
        assertEquals(SendButton.EnterRecipient, button(hasRecipient = false, readingFee = true))
        assertEquals(SendButton.EnterAmount, button(hasAmount = false, readingFee = true))
        assertEquals(SendButton.NotEnough("VAL"), button(shortOf = "VAL", readingFee = true))
    }

    // ── The review's figures ──────────────────────────────────────────────────────────────────

    @Test
    fun `the review says every digit of what is sent`() {
        val numbers = NumbersFormatter()
        fun exact(amount: String) = AmountFormat.exact(BigDecimal(amount), "XOR", numbers)
        assertEquals("2 XOR", exact("2"))
        assertEquals("2 XOR", exact("2.000"))
        assertEquals("100 XOR", exact("1E+2"))
        assertEquals("0.000000000000000001 XOR", exact("0.000000000000000001"))
        assertEquals("25${nbspace}000.123456789012345678 XOR", exact("25000.123456789012345678"))
    }

    @Test
    fun `the review's address is whole, in groups of four, with both ends marked`() {
        val address = "cnVkoGs3rEMqLqY27c2nfVXJRGdzNJk2ns78DcqtppaSRe8qm"
        val ends = SpanStyle()
        val text = addressInGroups(address, ends)
        assertEquals(address, text.text.replace(" ", ""))
        assertEquals("cnVk oGs3 rEMq", text.text.take(14))
        // 49 letters: the one that is left over stays with the last group.
        assertEquals(" Re8qm", text.text.takeLast(6))
        assertEquals(listOf("cnVk", "Re8qm"), text.spanStyles.map { text.text.substring(it.start, it.end) })
        val even = addressInGroups("abcdefghijkl", ends)
        assertEquals(listOf("abcd", "ijkl"), even.spanStyles.map { even.text.substring(it.start, it.end) })
    }
}
