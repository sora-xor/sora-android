package jp.co.soramitsu.ui_core.sacred

import androidx.compose.ui.geometry.Offset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SendSceneTest {
    private val signing = SendScene(0.0)
    private val sending = signing.advance(SendScene.Step.SENDING, 1.0)
    private val received = sending.advance(SendScene.Step.RECEIVED, 2.0)
    private val unknown = received.advance(SendScene.Step.UNKNOWN, 3.0)

    @Test
    fun `a step only ever goes forward and nothing comes after an end`() {
        assertSame(received, received.advance(SendScene.Step.SENDING, 5.0))
        assertSame(received, received.advance(SendScene.Step.RECEIVED, 5.0))
        for (end in listOf(SendScene.Step.SUCCEEDED, SendScene.Step.FAILED)) {
            val ended = received.advance(end, 4.0)
            for (next in SendScene.Step.entries) assertSame(ended, ended.advance(next, 5.0))
            assertSame(ended, ended.beginChecking(5.0))
        }
    }

    @Test
    fun `an answer after nobody could say still ends it`() {
        assertEquals(SendScene.Step.SUCCEEDED, unknown.advance(SendScene.Step.SUCCEEDED, 9.0).step)
        assertEquals(SendScene.Step.FAILED, unknown.advance(SendScene.Step.FAILED, 9.0).step)
        assertSame(unknown, unknown.advance(SendScene.Step.RECEIVED, 9.0))
    }

    @Test
    fun `success comes from any step at any moment and waits for nothing that still moves`() {
        val checking = sending.beginChecking(1.4)
        for (before in listOf(signing, sending, received, checking, unknown)) {
            for (at in listOf(3.0, 3.01, 3.37, 4.2)) {
                val scene = before.advance(SendScene.Step.SUCCEEDED, at)
                // Every ring is closed 0.18 s later, the token is down after 0.16 s, the tick is drawn after 0.58 s.
                assertTrue(scene.frame(at + SendScene.CLOSING).arcs.all { it.isClosed })
                assertTrue(scene.frame(at + 10).arcs.all { it.isClosed && it.bead == 0f && it.flash == 0f })
                assertEquals(0f, scene.frame(at + SendScene.DESCENT).lift, 0.0001f)
                assertEquals(PI.toFloat(), scene.frame(at + SendScene.FLIP_DELAY + SendScene.FLIP).flip, 0.0001f)
                assertEquals(1f, scene.frame(at + SendScene.TICK_DELAY + SendScene.TICK).tick, 0.0001f)
                assertEquals(0f, scene.frame(at + 0.1).checking, 0.0001f)
                assertFalse(scene.isMoving(at + SendScene.SETTLING))
                assertTrue(scene.isMoving(at + SendScene.SETTLING - 0.01))
            }
        }
    }

    @Test
    fun `success changes nothing by a jump`() {
        for (before in listOf(signing, sending, received, sending.beginChecking(1.4), unknown)) {
            val at = 3.3
            val was = before.frame(at)
            val now = before.advance(SendScene.Step.SUCCEEDED, at).frame(at)
            for (ring in 0 until SendScene.RING_COUNT) {
                assertEquals(was.arcs[ring].span, now.arcs[ring].span, 0.0001f)
                if (was.arcs[ring].span > 0f) assertEquals(was.arcs[ring].head, now.arcs[ring].head, 0.0001f)
            }
            assertEquals(was.lift, now.lift, 0.0001f)
            assertEquals(0f, now.flip, 0f)
            assertEquals(-1f, now.ripple, 0f)
        }
    }

    @Test
    fun `a ring closes when its step is done and the next one starts`() {
        val before = sending.frame(0.99)
        assertFalse(before.arcs[0].isClosed)
        assertEquals(0f, before.arcs[1].span, 0f)
        val after = sending.frame(1.0 + SendScene.CLOSING)
        assertTrue(after.arcs[0].isClosed)
        assertTrue(after.arcs[1].span > 0f && after.arcs[1].span < SendScene.TAIL)
        // It burns once from closing and goes out.
        assertTrue(sending.frame(1.0 + SendScene.CLOSING * 0.6 + 0.1).arcs[0].flash > 0.9f)
        assertEquals(0f, sending.frame(2.0).arcs[0].flash, 0.0001f)
        // Received before sending was ever seen closes both.
        val skipped = signing.advance(SendScene.Step.RECEIVED, 1.0).frame(2.0)
        assertTrue(skipped.arcs[0].isClosed && skipped.arcs[1].isClosed && !skipped.arcs[2].isClosed)
    }

    @Test
    fun `the bead runs on without a jump when it slows down to wait`() {
        val checking = sending.beginChecking(1.6)
        val step = 1.0 / 120
        var last = checking.frame(1.0).arcs[1].head.toDouble()
        var t = 1.0 + step
        while (t < 4.0) {
            val head = checking.frame(t).arcs[1].head.toDouble()
            val moved = (head - last + 1.0) % 1.0
            assertTrue("at $t it moved $moved", moved > 0.0 && moved < 0.013)
            if (t > 1.7) assertEquals(step / SendScene.SLOW_TURN, moved, 0.0001)
            last = head
            t += step
        }
        assertEquals(1f, checking.frame(1.9).checking, 0.0001f)
        assertTrue(checking.isChecking)
    }

    @Test
    fun `an end that is not success drains the red and leaves the rings as they were`() {
        val failed = received.advance(SendScene.Step.FAILED, 3.0)
        val late = failed.frame(5.0)
        assertEquals(1f, late.drained, 0f)
        assertEquals(0f, late.lift, 0.0001f)
        assertEquals(0f, late.flip, 0f)
        assertEquals(0f, late.tick, 0f)
        assertEquals(-1f, late.ripple, 0f)
        assertFalse(late.arcs[2].isClosed)
        assertEquals(failed.frame(3.5).arcs[2].head, late.arcs[2].head, 0f)
        assertEquals(0f, late.arcs[2].bead, 0f)
    }

    @Test
    fun `giving up on an answer stops the bead and an answer closes the ring from there`() {
        val stopped = unknown.frame(5.0)
        assertEquals(unknown.frame(6.0).arcs[2].head, stopped.arcs[2].head, 0f)
        assertEquals(0f, stopped.arcs[2].bead, 0f)
        assertEquals(0f, stopped.lift, 0.0001f)
        assertEquals(0f, stopped.drained, 0f)
        assertFalse(unknown.isMoving(3.0 + SendScene.SETTLING))
        assertTrue(unknown.advance(SendScene.Step.SUCCEEDED, 9.0).isMoving(9.1))
    }

    @Test
    fun `with nothing moving a ring is full, empty or half drawn and the tick is simply there`() {
        assertEquals(listOf(0.5f, 0f, 0f), signing.still().arcs.map { it.span })
        assertEquals(listOf(1f, 0.5f, 0f), sending.still().arcs.map { it.span })
        assertEquals(listOf(1f, 1f, 0.5f), received.still().arcs.map { it.span })
        val done = received.advance(SendScene.Step.SUCCEEDED, 3.0).still()
        assertEquals(listOf(1f, 1f, 1f), done.arcs.map { it.span })
        assertEquals(PI.toFloat(), done.flip, 0f)
        assertEquals(1f, done.tick, 0f)
        assertEquals(-1f, done.ripple, 0f)
        assertEquals(1f, received.advance(SendScene.Step.FAILED, 3.0).still().drained, 0f)
        assertEquals(1f, sending.beginChecking(2.0).still().checking, 0f)
        // The same at every moment.
        assertEquals(sending.still(), sending.still())
    }

    @Test
    fun `the same moment is the same picture and every number stays in its range`() {
        val scenes = listOf(
            signing, sending, received, unknown, sending.beginChecking(1.3),
            received.advance(SendScene.Step.SUCCEEDED, 2.5), received.advance(SendScene.Step.FAILED, 2.5),
        )
        for (scene in scenes) {
            var t = -0.1
            while (t < 8.0) {
                val frame = scene.frame(t)
                assertEquals(frame, scene.frame(t))
                for (arc in frame.arcs) {
                    assertTrue(arc.head >= 0f && arc.head < 1.0001f)
                    assertTrue(arc.span in 0f..1f && arc.bead in 0f..1f && arc.taper in 0f..1f && arc.flash in 0f..1f)
                }
                assertTrue(frame.spread in 0f..1f && frame.tick in 0f..1f && frame.checking in 0f..1f && frame.drained in 0f..1f)
                assertTrue(frame.lift in -0.01f..1.4f)
                t += 0.013
            }
        }
    }

    @Test
    fun `the state shows a step with the next frame and takes none back`() {
        var now = 100.0
        val state = SendSceneState(SendScene.Step.SIGNING, checking = false) { now }
        now = 100.5
        state.show(SendScene.Step.SENDING, checking = false)
        val sent = state.scene
        state.show(SendScene.Step.SIGNING, checking = false)
        assertSame(sent, state.scene)
        state.show(SendScene.Step.SENDING, checking = true)
        assertNotSame(sent, state.scene)
        assertTrue(state.scene.isChecking)
        now = 100.6
        state.show(SendScene.Step.SUCCEEDED, checking = false)
        state.tick(((100.6 + SendScene.CLOSING) * SendSceneState.NANOS).toLong())
        assertTrue(state.frame(moves = true).arcs.all { it.isClosed })
        // Where nothing moves the picture follows the step, not the clock.
        assertEquals(1f, state.frame(moves = false).tick, 0f)
    }

    @Test
    fun `a screen made again does not play what was already seen`() {
        val done = SendSceneState(SendScene.Step.SUCCEEDED, checking = false) { 500.0 }
        assertFalse(done.isMoving)
        val frame = done.frame(moves = true)
        assertEquals(1f, frame.tick, 0f)
        assertEquals(-1f, frame.ripple, 0f)
        assertEquals(1f, frame.spread, 0f)
        val following = SendSceneState(SendScene.Step.RECEIVED, checking = true) { 500.0 }
        assertTrue(following.isMoving)
        assertEquals(1f, following.frame(moves = true).spread, 0f)
        assertTrue(following.scene.isChecking)
    }

    @Test
    fun `a channel's tail runs out to a point and does not fade`() {
        val arc = SendScene.Arc(head = 0.5f, span = 0.5f, taper = 1f)
        val outline = SendSceneTail.outline(arc, radius = 100f, width = 12f)
        // Its first point and its last are the same one: the point the tail runs out to.
        assertEquals(outline.first().x, outline.last().x, 0.001f)
        assertEquals(outline.first().y, outline.last().y, 0.001f)
        // At its head it is as wide as the channel.
        val half = outline.size / 2
        assertEquals(12f, distance(outline[half - 1], outline[half]), 0.001f)
        // It starts at the top, where half a ring behind its head is.
        assertEquals(100f, abs(outline.first().y), 0.001f)
        assertTrue(outline.first().y < 0f)
    }

    @Test
    fun `the tick is drawn from its first corner to its last`() {
        assertEquals(1, SendTick.points(0f).distinct().size)
        val whole = SendTick.points(1f)
        assertEquals(3, whole.size)
        assertEquals(Offset(0.54f, 1.02f), whole.first())
        assertTrue(distance(Offset(1.50f, 0.66f), whole.last()) < 0.001f)
        assertEquals(2, SendTick.points(0.2f).size)
    }

    @Test
    fun `the shader is given the picture's numbers under its own names`() {
        val scene = received.advance(SendScene.Step.SUCCEEDED, 3.0)
        val frame = scene.frame(3.0 + SendScene.FLIP_DELAY + SendScene.FLIP / 2)
        val uniforms = SendSceneUniforms.of(frame, pixels = 720f, seconds = 1.5f, tiltX = 1f, tiltY = -1f)
        assertEquals(listOf(720f, 720f, 1.5f), uniforms.view.take(3))
        // Half way over the token is seen from its edge: its shadow is at its narrowest.
        assertTrue(uniforms.view[3] < 0.15f)
        assertEquals(1f, SendSceneUniforms.of(signing.frame(1.0), 720f, 0f, 0f, 0f).view[3], 0.0001f)
        assertEquals(100f, uniforms.token[3], 0.001f)
        assertEquals(listOf(0.5f, -0.5f, 0.9f, -0.9f), uniforms.lamp.toList())
        assertEquals(0.95f, uniforms.tint[0], 0.0001f)
        val waiting = SendSceneUniforms.of(sending.beginChecking(1.2).frame(2.0), 720f, 0f, 0f, 0f)
        assertEquals(0.541f, waiting.tint[0], 0.0001f)
        for (name in listOf("view", "lamp", "ring0", "ring1", "ring2", "flash", "token", "tint")) {
            assertTrue(name, SEND_SHADER.contains("uniform float4 $name;"))
        }
        // What the plain picture is drawn by is what the shader has.
        assertTrue(SEND_SHADER.contains("const float STEP = 0.10;") && SendScene.RING_STEP == 0.10f)
        assertTrue(SEND_SHADER.contains("const float INSET = 0.19;") && SendScene.CHANNEL_INSET == 0.19f)
        assertTrue(SEND_SHADER.contains("const float HALF_WIDTH = 0.066;") && SendScene.CHANNEL_WIDTH == 0.132f)
        assertTrue(SEND_SHADER.contains("1.55 + 0.64 * i + 0.015 * i * i"))
        assertEquals(1.55f + 0.64f * 2 + 0.06f, SendScene.ringRadius(2), 0.0001f)
        // Metal's leftovers would not build.
        assertFalse(SEND_SHADER.contains("[[") || SEND_SHADER.contains("constant ") || SEND_SHADER.contains("atan2"))
    }

    private fun distance(a: Offset, b: Offset) = hypot(a.x - b.x, a.y - b.y)
}
