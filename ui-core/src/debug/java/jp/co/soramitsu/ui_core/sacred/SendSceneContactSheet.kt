package jp.co.soramitsu.ui_core.sacred

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/**
 * DEBUG BUILDS ONLY. The send status scene standing still at each of [times] (seconds), after the [events] up to then:
 * what its moving picture is made of, on the device's own GPU however slow it is.
 */
@Composable
fun SendSceneContactSheet(
    events: List<Pair<Double, String>>,
    times: List<Double>,
    columns: Int,
    side: Dp,
    moves: Boolean,
    token: @Composable (diameter: Dp) -> Unit,
) {
    val tracer = remember { if (moves) SendSceneShader.build() else null }
    Column {
        times.chunked(columns).forEach { row ->
            Row {
                row.forEach { time ->
                    val state = remember(time) { standing(events, time) }
                    Box(Modifier.size(side), contentAlignment = Alignment.Center) {
                        if (tracer != null) {
                            SendSceneTraced(state, side, tracer)
                        } else {
                            val still = remember { SendSceneStill() }
                            Canvas(Modifier.size(side)) { with(still) { draw(state.frame(moves = false)) } }
                        }
                        SendSceneToken(state, side / SendScene.SIDE_TO_RADIUS, tracer != null, token)
                    }
                }
            }
        }
    }
}

private fun standing(events: List<Pair<Double, String>>, time: Double): SendSceneState {
    var now = 1_000.0
    val state = SendSceneState(SendScene.Step.SIGNING, checking = false) { now }
    var step = SendScene.Step.SIGNING
    for ((at, event) in events) {
        if (at > time) break
        now = 1_000.0 + at
        if (event == "CHECKING") {
            state.show(step, checking = true)
        } else {
            step = SendScene.Step.valueOf(event)
            state.show(step, checking = false)
        }
    }
    state.tick(((1_000.0 + time) * SendSceneState.NANOS).toLong())
    return state
}
