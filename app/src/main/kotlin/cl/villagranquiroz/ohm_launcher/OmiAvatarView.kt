package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.core.graphics.PathParser

/** Omi's Omarchy vector, adapted from task-manager 491245e2 (BarWidget.qml).
 * Original mascot idea: tahayvr; brand geometry: Omarchy, David Heinemeier
 * Hansson. Attribution and MIT notice: assets/omi-attribution.txt.
 */
internal class OmiAvatarView(context: Context, private val tint: Int, private val attention: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = checkNotNull(PathParser.createPathFromPathData("m1200 1200h-480v-80h400v-1040h-479.996v160h-400v720h720v-720h-80v-80h159.996v880h-400v160h-640v-1200h1200zm-1120-80h480v-80h-400l.004-400h-80.004zm0-560h80.004v-400h400v-80h-480.004z"))
        .apply { fillType = android.graphics.Path.FillType.EVEN_ODD }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = minOf(width,height).toFloat()
        canvas.save(); canvas.translate((width-size)/2,(height-size)/2); canvas.scale(size/1200,size/1200)
        paint.color=tint; canvas.drawPath(path,paint)
        canvas.drawRect(340f,420f,420f,650f,paint);canvas.drawRect(650f,420f,730f,650f,paint)
        canvas.restore()
        if (attention > 0) {
            paint.color=0xFFE06C75.toInt();canvas.drawCircle(width*.87f,height*.13f,size*.12f,paint)
        }
    }
}
