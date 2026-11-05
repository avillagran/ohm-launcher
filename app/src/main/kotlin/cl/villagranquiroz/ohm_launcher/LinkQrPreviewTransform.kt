package cl.villagranquiroz.ohm_launcher

/** TextureView already applies sensor orientation; compensate stretching and display rotation only. */
internal object LinkQrPreviewTransform {
    data class Transform(val scaleX: Float, val scaleY: Float, val rotationDegrees: Float)

    fun calculate(bufferWidth: Int, bufferHeight: Int, viewWidth: Int, viewHeight: Int,
        sensorOrientation: Int, displayDegrees: Int): Transform {
        require(bufferWidth > 0 && bufferHeight > 0 && viewWidth > 0 && viewHeight > 0)
        require(sensorOrientation in setOf(0, 90, 180, 270) && displayDegrees in setOf(0, 90, 180, 270))
        val naturalWidth = if (sensorOrientation % 180 == 0) bufferWidth else bufferHeight
        val naturalHeight = if (sensorOrientation % 180 == 0) bufferHeight else bufferWidth
        val rotatedWidth = if (displayDegrees % 180 == 0) naturalWidth else naturalHeight
        val rotatedHeight = if (displayDegrees % 180 == 0) naturalHeight else naturalWidth
        val scale = maxOf(viewWidth.toFloat() / rotatedWidth, viewHeight.toFloat() / rotatedHeight)
        return Transform(naturalWidth * scale / viewWidth, naturalHeight * scale / viewHeight,
            -displayDegrees.toFloat())
    }
}
