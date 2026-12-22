package az.odlaryurdu.fdp.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Icons the Material set does not have. */
val SquigglyIcon: ImageVector by lazy {
    ImageVector.Builder("Squiggly", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(8f, 14f); lineTo(12f, 4f); lineTo(16f, 14f)
            moveTo(9.4f, 10.5f); lineTo(14.6f, 10.5f)
        }
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(4f, 20f)
            quadTo(6f, 17f, 8f, 20f)
            quadTo(10f, 23f, 12f, 20f)
            quadTo(14f, 17f, 16f, 20f)
            quadTo(18f, 23f, 20f, 20f)
        }
    }.build()
}

val EraserIcon: ImageVector by lazy {
    ImageVector.Builder("Eraser", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(9f, 19f); lineTo(4.6f, 14.6f)
            quadTo(3.6f, 13.6f, 4.6f, 12.6f)
            lineTo(12.6f, 4.6f)
            quadTo(13.6f, 3.6f, 14.6f, 4.6f)
            lineTo(19.4f, 9.4f)
            quadTo(20.4f, 10.4f, 19.4f, 11.4f)
            lineTo(11.8f, 19f)
            close()
            moveTo(8.5f, 8.7f); lineTo(15.3f, 15.5f)
            moveTo(9f, 19f); lineTo(20f, 19f)
        }
    }.build()
}
