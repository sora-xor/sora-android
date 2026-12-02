package jp.co.soramitsu.common_wallet.presentation.compose.send

import java.util.Locale
import jp.co.soramitsu.ui_core.sacred.SendScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SendStatusModelTest {
    @Test
    fun `how long it took is written to a tenth of a second and only under a minute`() {
        assertEquals("1.4", SendStatusFormat.elapsed(1_000, 2_430, Locale.US))
        assertEquals("1,4", SendStatusFormat.elapsed(1_000, 2_430, Locale.GERMANY))
        assertEquals("59.9", SendStatusFormat.elapsed(0, 59_900, Locale.US))
        // Never "0.0".
        assertEquals("0.1", SendStatusFormat.elapsed(0, 3, Locale.US))
        assertNull(SendStatusFormat.elapsed(0, 60_000, Locale.US))
        assertNull(SendStatusFormat.elapsed(10, 0, Locale.US))
    }

    @Test
    fun `the screen can be closed from the hand-over on and offers its buttons at every end`() {
        val steps = SendStatusStep.entries
        assertEquals(
            listOf(SendStatusStep.PREPARING, SendStatusStep.SIGNING, SendStatusStep.PROCESSING),
            steps.filterNot { it.hasLeft },
        )
        assertEquals(
            listOf(SendStatusStep.UNKNOWN, SendStatusStep.REJECTED, SendStatusStep.EXPIRED, SendStatusStep.SUCCEEDED),
            steps.filter { it.isEnd },
        )
        val detailed = steps.filterNot { it == SendStatusStep.PROCESSING }
        assertEquals(detailed.size, detailed.map { it.word }.distinct().size)
        // SORA2 reports a single outcome, so this step says Sending without promising it has left the phone.
        assertEquals(SendStatusStep.SENDING.word, SendStatusStep.PROCESSING.word)
    }

    @Test
    fun `the steps move the scene forward only, and being checked on keeps it where it is`() {
        val order = listOf(
            SendStatusStep.PREPARING, SendStatusStep.SIGNING, SendStatusStep.SENDING, SendStatusStep.CONFIRMING,
            SendStatusStep.UNKNOWN,
        ).map { it.scene }
        assertEquals(order.sorted(), order)
        for (end in listOf(SendStatusStep.REJECTED, SendStatusStep.EXPIRED)) assertEquals(SendScene.Step.FAILED, end.scene)
        assertEquals(SendScene.Step.SUCCEEDED, SendStatusStep.SUCCEEDED.scene)
        val received = SendScene(0.0).advance(SendStatusStep.CONFIRMING.scene, 1.0)
        assertTrue(received === received.advance(SendStatusStep.CHECKING.scene, 2.0))
    }
}
