package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkQrPreviewTransformTest {
    @Test fun portraitDoesNotRotateTheSensorTwice() {
        val t = LinkQrPreviewTransform.calculate(1280, 720, 1220, 2400, 90, 0)
        assertEquals(0f, t.rotationDegrees, 0.001f)
        assertEquals(1220f / 720 * t.scaleX, 2400f / 1280 * t.scaleY, 0.001f)
    }

    @Test fun allRightAngleOrientationsPreserveSquarePixelsAndCoverTheViewport() {
        for (sensor in listOf(0, 90, 180, 270)) for (display in listOf(0, 90, 180, 270)) {
            for ((width, height) in listOf(1220 to 2400, 2400 to 1220, 900 to 900)) {
                val t = LinkQrPreviewTransform.calculate(1280, 720, width, height, sensor, display)
                val naturalW = if (sensor % 180 == 0) 1280 else 720
                val naturalH = if (sensor % 180 == 0) 720 else 1280
                assertEquals(width.toFloat() / naturalW * t.scaleX,
                    height.toFloat() / naturalH * t.scaleY, 0.001f)
                assertEquals(-display.toFloat(), t.rotationDegrees, 0.001f)
                val finalW = if (display % 180 == 0) width * t.scaleX else height * t.scaleY
                val finalH = if (display % 180 == 0) height * t.scaleY else width * t.scaleX
                assertTrue(finalW + 0.001f >= width)
                assertTrue(finalH + 0.001f >= height)
            }
        }
    }
}
