package jp.co.soramitsu.ui_core.sacred

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The send status scene, as the numbers its picture is made from at any moment.
 *
 * Three discs of mother of pearl lie on the page with the token on top. Each has a channel near its rim: the
 * innermost stands for signed, the middle one for sent, the outer one for confirmed. The step under way is a bead of
 * red light running round its channel with a tail behind it; when the step is done the red runs on round and closes,
 * and the channel is an inlay of cut red glass. While the transfer is on its way the token hovers over the stack. When
 * it has succeeded everything open closes at once, the token comes down, a ripple of shell colour runs out from where
 * it lands, and it turns over to a red glass tick.
 *
 * Nothing here is a running animation. What happened is kept as events with their times, and the picture is a function
 * of them and of now: the next event can come in any frame, and success never waits for anything that is still moving.
 * The iOS app computes the same numbers (SacredSendScene.swift). Times are seconds on any one clock.
 */
class SendScene private constructor(
    private val start: Double,
    val step: Step,
    private val sentAt: Double?,
    private val receivedAt: Double?,
    private val checkingAt: Double?,
    /** When nobody could say what became of it; an answer can still come. */
    private val unknownAt: Double?,
    private val endedAt: Double?,
) {
    constructor(start: Double) : this(start, Step.SIGNING, null, null, null, null, null)

    /** How far the send has come. Only ever goes forward. */
    enum class Step {
        SIGNING,
        SENDING,
        RECEIVED,

        /** Nobody could say what became of it. */
        UNKNOWN,
        FAILED,
        SUCCEEDED,
        ;

        /** Nothing comes after it. */
        val isEnd: Boolean get() = this >= FAILED
    }

    /** One channel of a disc. */
    data class Arc(
        /** Where the arc's head is, in turns, clockwise from the top. */
        val head: Float = 0f,
        /** How much of the ring it fills. */
        val span: Float = 0f,
        /** How bright its bead burns. */
        val bead: Float = 0f,
        /** Whether its tail runs out to a point (1) or is cut round (0). */
        val taper: Float = 1f,
        /** How hot the ring still burns from closing. */
        val flash: Float = 0f,
    ) {
        val isClosed: Boolean get() = span >= 1f
    }

    data class Frame(
        val arcs: List<Arc>,
        /** How far the discs have spread from under the token. */
        val spread: Float = 1f,
        /** How far the token is above the stack: 0 on it, 1 hovering. */
        val lift: Float = 0f,
        /** How far the ripple of the landing has run, 0..1; negative when there is none. */
        val ripple: Float = -1f,
        /** How far the token has turned over, in radians: 0 the token, pi the tick. */
        val flip: Float = 0f,
        /** How much of the tick is drawn. */
        val tick: Float = 0f,
        /** How far the bead has taken the colour of waiting. */
        val checking: Float = 0f,
        /** How far the red has left the channels. */
        val drained: Float = 0f,
    )

    /** The send came to [next] at [time]. The same scene if it is there already, or further: a step never goes back. */
    fun advance(next: Step, time: Double): SendScene {
        if (next <= step || step.isEnd) return this
        return when (next) {
            Step.SIGNING -> this
            Step.SENDING -> copy(next, sentAt = time)
            Step.RECEIVED -> copy(next, sentAt = sentAt ?: time, receivedAt = time)
            Step.UNKNOWN -> copy(next, unknownAt = time)
            Step.FAILED, Step.SUCCEEDED -> copy(next, endedAt = time)
        }
    }

    /** The call that sent it failed, and whether it arrived is being read. */
    fun beginChecking(time: Double): SendScene =
        if (step.isEnd || checkingAt != null) this else copy(step, checkingAt = time)

    val isChecking: Boolean get() = checkingAt != null && step < Step.UNKNOWN

    /** Whether the picture is still changing at [now]. */
    fun isMoving(now: Double): Boolean {
        val rested = endedAt ?: unknownAt ?: return true
        return now < rested + SETTLING
    }

    private fun copy(
        step: Step,
        sentAt: Double? = this.sentAt,
        receivedAt: Double? = this.receivedAt,
        checkingAt: Double? = this.checkingAt,
        unknownAt: Double? = this.unknownAt,
        endedAt: Double? = this.endedAt,
    ) = SendScene(start, step, sentAt, receivedAt, checkingAt, unknownAt, endedAt)

    // The picture.

    fun frame(now: Double): Frame {
        val since = endedAt?.let { now - it } ?: 0.0
        val succeeded = step == Step.SUCCEEDED
        val run = if (succeeded) (since - DESCENT * 0.85) / RIPPLE else -1.0
        val waiting = checkingAt?.let { smooth(0.0, 0.3, now - it) } ?: 0f
        return Frame(
            arcs = List(RING_COUNT) { arc(it, now) },
            spread = unit((now - start) / SPREADING),
            lift = lift(now),
            ripple = if (run > 0.0 && run < 1.0) run.toFloat() else -1f,
            flip = if (succeeded) PI.toFloat() * turnOver(unit((since - FLIP_DELAY) / FLIP)) else 0f,
            tick = if (succeeded) easeOut(unit((since - TICK_DELAY) / TICK)) else 0f,
            // Red again from the first frames of success, whatever was being waited for.
            checking = if (succeeded) waiting * (1f - unit(since / 0.1)) else waiting,
            drained = if (step == Step.FAILED) smooth(0.0, 0.3, since) else 0f,
        )
    }

    /**
     * The same moment with nothing moving: where motion is not wanted, and on devices that draw the scene in plain
     * paint. A step under way is a ring half drawn.
     */
    fun still(): Frame = Frame(
        arcs = List(RING_COUNT) { ring ->
            val closed = closedAt(ring) != null
            val active = startedAt(ring) != null && !closed
            Arc(
                head = if (closed) 0f else 0.5f,
                span = if (closed) 1f else if (active) 0.5f else 0f,
                bead = if (active && step < Step.UNKNOWN) 1f else 0f,
                taper = if (closed) 0f else 1f,
            )
        },
        lift = if (step == Step.SENDING || step == Step.RECEIVED) 1f else 0f,
        flip = if (step == Step.SUCCEEDED) PI.toFloat() else 0f,
        tick = if (step == Step.SUCCEEDED) 1f else 0f,
        checking = if (isChecking) 1f else 0f,
        drained = if (step == Step.FAILED) 1f else 0f,
    )

    private val successTime: Double? get() = endedAt.takeIf { step == Step.SUCCEEDED }

    /** When a ring's step began and was done. Null while it has not been. */
    private fun startedAt(ring: Int): Double? = when (ring) {
        0 -> start
        1 -> sentAt ?: successTime
        else -> receivedAt ?: successTime
    }

    private fun closedAt(ring: Int): Double? = when (ring) {
        0 -> sentAt ?: successTime
        1 -> receivedAt ?: successTime
        else -> successTime
    }

    private fun arc(ring: Int, now: Double): Arc {
        val began = startedAt(ring)
        if (began == null || now < began) return Arc()
        val closes = closedAt(ring)
        // An end that is not success stops the bead where it is, and so does giving up on an answer.
        val halts = listOfNotNull(closes, unknownAt, endedAt).minOrNull()
        val moving = max(began, min(now, halts ?: now))
        val head = headOf(ring, began, moving)
        val grown = TAIL * smooth(0.0, 0.35, moving - began)
        val lit = unit((moving - began) / 0.12)
        val faded = halts?.takeIf { it != closes && now >= it }?.let { 1f - unit((now - it) / 0.2) } ?: 1f
        if (closes == null || now < closes) {
            return Arc(fraction(head), grown, lit * faded, taper = 1f, flash = 0f)
        }
        // From wherever the bead is, the red runs on round and closes the ring.
        val way = easeOut(unit((now - closes) / CLOSING))
        val since = now - closes - CLOSING * 0.6
        return Arc(
            head = fraction(head + ((1f - grown) * way).toDouble()),
            span = grown + (1f - grown) * way,
            bead = lit * faded * (1f - way),
            taper = 1f - way,
            flash = unit(since / 0.08) * (1f - smooth(0.12, 0.7, since)),
        )
    }

    /**
     * How many turns the bead has made. It hurries a little through the top of each turn and lingers at the bottom,
     * and slows down once the send is only being checked on, without a jump.
     */
    private fun headOf(ring: Int, began: Double, now: Double): Double {
        val lead = ring * 0.07
        fun turns(seconds: Double): Double = (seconds / TURN).let { it - 0.045 * sin(2 * PI * it) }
        if (checkingAt == null || checkingAt >= now) return lead + turns(now - began)
        val until = max(checkingAt, began)
        return lead + turns(until - began) + (now - until) / SLOW_TURN
    }

    private fun lift(now: Double): Float {
        val sent = sentAt ?: return 0f
        if (now < sent) return 0f
        fun hover(time: Double): Float {
            val rise = rising(unit((time - sent) / 0.38))
            return rise * (1f + 0.07f * sin(2 * PI * (time - sent) / 1.6).toFloat())
        }
        fun sunk(time: Double): Float {
            val from = unknownAt ?: return hover(time)
            return if (time < from) hover(time) else hover(from) * (1f - smooth(0.0, 0.45, time - from))
        }
        val ended = endedAt
        if (ended == null || now < ended) return sunk(now)
        val from = sunk(ended)
        return if (step == Step.SUCCEEDED) {
            val x = unit((now - ended) / DESCENT)
            from * (1f - x * x)
        } else {
            from * (1f - smooth(0.0, 0.45, now - ended))
        }
    }

    companion object {
        const val RING_COUNT = 3

        /** The scene's side over the token's radius. Matches the shader's picture. */
        const val SIDE_TO_RADIUS = 7.2f

        /** One turn of the bead, and one while the send is only being checked on. */
        const val TURN = 1.15
        const val SLOW_TURN = 2.4

        /** The share of the ring the bead's tail reaches back. */
        const val TAIL = 0.34f
        const val CLOSING = 0.18
        const val DESCENT = 0.16
        const val FLIP_DELAY = 0.10
        const val FLIP = 0.42
        const val TICK_DELAY = 0.34
        const val TICK = 0.24
        const val RIPPLE = 0.9
        const val SPREADING = 0.5

        /** After an end nothing moves any more once this many seconds have gone by. */
        const val SETTLING = 1.4

        // The discs and their channels, in units of the token's radius. They match the shader.

        fun ringRadius(ring: Int): Float = 1.55f + 0.64f * ring + 0.015f * ring * ring

        const val RING_STEP = 0.10f
        const val CHANNEL_INSET = 0.19f
        const val CHANNEL_WIDTH = 0.132f

        private fun unit(x: Double): Float = min(1.0, max(0.0, x)).toFloat()

        private fun smooth(a: Double, b: Double, x: Double): Float {
            val t = unit((x - a) / (b - a))
            return t * t * (3f - 2f * t)
        }

        private fun easeOut(t: Float): Float = 1f - (1f - t) * (1f - t) * (1f - t)

        /** Runs a little past its end and comes back. */
        private fun rising(t: Float): Float {
            val y = t - 1f
            return 1f + 2.4f * y * y * y + 1.4f * y * y
        }

        /** Starts and stops gently, and tips a hair past flat before it lies still. */
        private fun turnOver(t: Float): Float {
            if (t >= 1f) return 1f
            val eased = t * t * (3f - 2f * t)
            return eased + 0.06f * sin(PI.toFloat() * t) * t
        }

        private fun fraction(x: Double): Float = (x - floor(x)).toFloat()
    }
}
