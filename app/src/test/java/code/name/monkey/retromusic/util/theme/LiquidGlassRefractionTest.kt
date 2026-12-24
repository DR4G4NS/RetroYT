package code.name.monkey.retromusic.util.theme

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LiquidGlassRefractionTest {
    private val edges = listOf(100 to 22, 100 to 137, 22 to 80, 177 to 80)

    @Test fun refractionMovesAllFourStraightEdgesWhileLeavingTheCentreUndistorted() {
        val input = gradient()
        val baseline = render(input, 0f, 0f)
        val optics = LiquidGlassOptics.fromTransparency(65)
        val refracted = render(input, optics.refractionDp, optics.dispersionDp)

        assertEquals(baseline.getPixel(100, 80), refracted.getPixel(100, 80))
        // Sample well away from the rounded corners: a corner-only lens would leave these
        // pixels unchanged. A two-axis gradient exposes displacement along either normal.
        for ((x, y) in edges) {
            val before = baseline.getPixel(x, y)
            val after = refracted.getPixel(x, y)
            val change = difference(before, after)
            assertTrue("Straight edge ($x,$y) must refract the backdrop", change > 6)
            assertEquals("Refraction must not punch a transparent seam", 255, Color.alpha(after))
        }
    }

    @Test fun increasingClarityMakesTheActualEdgeDisplacementStrongerAt25Then65Then100() {
        val input = gradient()
        val baseline = render(input, 0f, 0f)
        val rendered = listOf(25, 65, 100).map { percent ->
            val optics = LiquidGlassOptics.fromTransparency(percent)
            render(input, optics.refractionDp, optics.dispersionDp, optics.edgeBandDp)
        }
        for ((x, y) in edges) {
            val intensities = rendered.map { difference(baseline.getPixel(x, y), it.getPixel(x, y)) }
            assertTrue("Clarity must strengthen the ($x,$y) edge: $intensities",
                intensities.zipWithNext().all { (before, after) -> after > before })
        }
        for (bitmap in rendered) {
            assertEquals("Even maximum clarity must leave the centre stable",
                baseline.getPixel(100, 80), bitmap.getPixel(100, 80))
        }
    }

    @Test fun floatingEdgeBlendsIntoTheSceneWithoutLosingInteriorRefraction() {
        val input = gradient()
        val hard = render(input, 14f, 4f)
        val soft = render(input, 14f, 4f, edgeFade = 4f)

        val transitions = listOf(
            listOf(100 to 19, 100 to 20, 100 to 22, 100 to 24),
            listOf(100 to 140, 100 to 139, 100 to 137, 100 to 135),
            listOf(19 to 80, 20 to 80, 22 to 80, 24 to 80),
            listOf(180 to 80, 179 to 80, 177 to 80, 175 to 80),
            listOf(27 to 27, 29 to 29, 30 to 30, 33 to 33)
        )
        for ((outside, edge, blend, inside) in transitions) {
            fun alpha(pixel: Pair<Int, Int>) = Color.alpha(soft.getPixel(pixel.first, pixel.second))
            assertEquals(0, alpha(outside))
            assertTrue(alpha(edge) in 1..128)
            assertTrue(alpha(blend) in (alpha(edge) + 1)..254)
            assertEquals(hard.getPixel(inside.first, inside.second), soft.getPixel(inside.first, inside.second))
            assertEquals(255, alpha(inside))
        }
        assertEquals(hard.getPixel(100, 80), soft.getPixel(100, 80))
    }

    private fun difference(first: Int, second: Int) = abs(Color.red(first) - Color.red(second)) +
        abs(Color.green(first) - Color.green(second)) + abs(Color.blue(first) - Color.blue(second))

    private fun gradient() = Bitmap.createBitmap(200, 160, Bitmap.Config.ARGB_8888).apply {
        setPixels(IntArray(200 * 160) { index ->
            val x = index % 200
            val y = index / 200
            Color.rgb(x, y, (x + y) / 2)
        }, 0, 200, 0, 0, 200, 160)
    }

    private fun render(input: Bitmap, refraction: Float, dispersion: Float,
        band: Float = LiquidGlassOptics.fromTransparency(65).edgeBandDp, edgeFade: Float = 0f): Bitmap {
        val shaderType = Class.forName("${LiquidGlassDrawable::class.java.name}\$Bend33")
        val source = shaderType.getDeclaredField("SOURCE").apply { isAccessible = true }.get(null) as String
        val effect = RuntimeShader(source).apply {
            setInputShader("backdrop", BitmapShader(input, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
            setFloatUniform("pane", 20f, 20f, 180f, 140f)
            setFloatUniform("radius", 30f)
            setFloatUniform("dp", 1f)
            setFloatUniform("refraction", refraction)
            setFloatUniform("dispersion", dispersion)
            setFloatUniform("band", band)
            setFloatUniform("edgeFade", edgeFade)
            setFloatUniform("size", input.width.toFloat(), input.height.toFloat())
        }
        // AGSL is a hardware feature even under Robolectric's native Skia backend. Record
        // the same hardware display list used by the app, then copy its rendered pixels.
        val node = RenderNode("Liquid Glass shader regression").apply {
            setPosition(0, 0, input.width, input.height)
        }
        val canvas = node.beginRecording(input.width, input.height)
        try {
            canvas.drawRect(0f, 0f, input.width.toFloat(), input.height.toFloat(), Paint().apply { shader = effect })
        } finally { node.endRecording() }
        val snapshot = HardwareRenderer::class.java.getDeclaredMethod("createHardwareBitmap",
            RenderNode::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(null, node, input.width, input.height) as Bitmap
        return try { checkNotNull(snapshot.copy(Bitmap.Config.ARGB_8888, false)) }
        finally { snapshot.recycle(); node.discardDisplayList() }
    }
}
