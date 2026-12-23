package com.programulsky.forgetmenot.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Значки 0.10.0, которых нет в material-icons-core: закрепление, палитра, ИИ,
 * облако. Те же линии, что у значков компьютера (windows/src/panel/icons.tsx);
 * цвет даёт Icon(tint).
 */
object FmnIcons {
    private fun outline(name: String, vararg paths: String): ImageVector {
        val builder = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        for (d in paths) {
            builder.addPath(
                addPathNodes(d),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
        return builder.build()
    }

    private fun filled(name: String, d: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(addPathNodes(d), fill = SolidColor(Color.Black))
            .build()

    private const val PIN = "M14.5 3.5l6 6-3 1-3.5 3.5.5 4-1.5 1.5-4-4L4 20l4.5-5-4-4L6 9.5l4 .5 3.5-3.5z"

    val Pin: ImageVector by lazy { filled("pin", PIN) }

    val PinOutline: ImageVector by lazy { outline("pin_outline", PIN) }

    val Palette: ImageVector by lazy {
        outline(
            "palette",
            "M12 3a9 9 0 1 0 0 18c1.1 0 1.6-.8 1.6-1.6 0-.5-.2-.8-.4-1.1-.3-.3-.4-.7-.4-1.1 0-.9.7-1.6 1.6-1.6H16a5 5 0 0 0 5-5c0-4-4-7.6-9-7.6z",
            "M7.5 11h.01M10 7h.01M15 7.5h.01",
        )
    }

    val Sparkle: ImageVector by lazy {
        outline(
            "sparkle",
            "M12 3l1.8 4.9L19 9.7l-5.2 1.8L12 16.5l-1.8-5L5 9.7l5.2-1.8z",
            "M19 15l.8 2.2L22 18l-2.2.8L19 21l-.8-2.2L16 18l2.2-.8z",
        )
    }

    val Cloud: ImageVector by lazy { outline("cloud", "M17.5 19H7a5 5 0 1 1 1-9.9A6 6 0 0 1 19.4 11 4 4 0 0 1 17.5 19z") }

    val Link: ImageVector by lazy {
        outline(
            "link",
            "M10 13a5 5 0 0 0 7.5.5l3-3a5 5 0 0 0-7-7l-1.7 1.7",
            "M14 11a5 5 0 0 0-7.5-.5l-3 3a5 5 0 0 0 7 7l1.7-1.7",
        )
    }
}
