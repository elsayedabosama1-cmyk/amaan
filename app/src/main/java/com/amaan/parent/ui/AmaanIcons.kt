package com.amaan.parent.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * The two glyphs the small icon set does not have. Drawn here so the app can drop the
 * multi-megabyte material-icons-extended artifact.
 */
object AmaanIcons {

    val Camera: ImageVector by lazy {
        build(
            "Camera",
            "M4,6 L7.2,6 L8.6,4 L15.4,4 L16.8,6 L20,6 C21.1,6 22,6.9 22,8 L22,17 C22,18.1 21.1,19 20,19 L4,19 " +
                "C2.9,19 2,18.1 2,17 L2,8 C2,6.9 2.9,6 4,6 Z " +
                "M12,9 C14.2,9 16,10.8 16,13 C16,15.2 14.2,17 12,17 C9.8,17 8,15.2 8,13 C8,10.8 9.8,9 12,9 Z",
            PathFillType.EvenOdd
        )
    }

    val Zone: ImageVector by lazy {
        build(
            "Zone",
            "M12,2 C6.5,2 2,6.5 2,12 C2,17.5 6.5,22 12,22 C17.5,22 22,17.5 22,12 C22,6.5 17.5,2 12,2 Z " +
                "M12,5 C15.9,5 19,8.1 19,12 C19,15.9 15.9,19 12,19 C8.1,19 5,15.9 5,12 C5,8.1 8.1,5 12,5 Z " +
                "M12,9.5 C13.4,9.5 14.5,10.6 14.5,12 C14.5,13.4 13.4,14.5 12,14.5 C10.6,14.5 9.5,13.4 9.5,12 C9.5,10.6 10.6,9.5 12,9.5 Z",
            PathFillType.EvenOdd
        )
    }

    /** The shield of the app mark: used in the header and in the household status banner. */
    val Shield: ImageVector by lazy {
        build(
            "Shield",
            "M12,2 L20,5 L20,11.5 C20,16.2 16.6,20.4 12,22 C7.4,20.4 4,16.2 4,11.5 L4,5 Z",
            PathFillType.NonZero
        )
    }

    /** A check mark, drawn as a filled path so it can sit inside the shield without a second icon. */
    val Check: ImageVector by lazy {
        build(
            "Check",
            "M9.6,16.2 L5.4,12 L4,13.4 L9.6,19 L20,8.6 L18.6,7.2 Z",
            PathFillType.NonZero
        )
    }

    private fun build(name: String, pathData: String, fillType: PathFillType): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).addPath(
            pathData = PathParser().parsePathString(pathData).toNodes(),
            fill = SolidColor(Color.Black),
            fillAlpha = 1f,
            strokeAlpha = 1f,
            pathFillType = fillType
        ).build()
}

