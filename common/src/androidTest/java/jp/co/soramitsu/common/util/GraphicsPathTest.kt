package jp.co.soramitsu.common.util

import android.graphics.Path
import androidx.graphics.path.PathIterator
import androidx.graphics.path.PathIterator.ConicEvaluation
import androidx.graphics.path.PathSegment.Type
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GraphicsPathTest {
    @Test
    fun readsSegmentsAndCoordinates() {
        val path = Path().apply {
            moveTo(1f, 2f)
            lineTo(3f, 4f)
            quadTo(5f, 6f, 7f, 8f)
            cubicTo(9f, 10f, 11f, 12f, 13f, 14f)
            close()
        }
        val iterator = PathIterator(path, ConicEvaluation.AsConic)
        assertEquals(5, iterator.calculateSize())
        val segments = iterator.asSequence().toList()
        assertEquals(listOf(Type.Move, Type.Line, Type.Quadratic, Type.Cubic, Type.Close), segments.map { it.type })
        assertEquals(1f, segments[0].points[0].x, 0f)
        assertEquals(2f, segments[0].points[0].y, 0f)
        assertEquals(3f, segments[1].points[1].x, 0f)
        assertEquals(4f, segments[1].points[1].y, 0f)
    }

    @Test
    fun convertsConicsWithThePackagedNativeLibrary() {
        // Newer Android versions iterate in the platform but still use JNI for this conversion.
        val path = Path().apply { addCircle(20f, 20f, 10f, Path.Direction.CW) }
        val raw = PathIterator(path, ConicEvaluation.AsConic).asSequence().map { it.type }.toList()
        assertTrue(Type.Conic in raw)
        val converted = PathIterator(path, ConicEvaluation.AsQuadratics).asSequence().map { it.type }.toList()
        assertTrue(Type.Quadratic in converted)
        assertFalse(Type.Conic in converted)
        assertEquals(Type.Close, converted.last())
    }
}
