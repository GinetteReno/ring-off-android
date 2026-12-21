package io.github.ginettereno.ringoff.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

object RingOffIcons {
    /** A video doorbell, the same shape as the launcher icon. */
    val Doorbell: ImageVector = ImageVector.Builder("Doorbell", 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = addPathNodes(
            "M12,2a4,4 0,0 1,4 4v12a4,4 0,0 1,-8 0v-12a4,4 0,0 1,4 -4z" +
                "M12,7m-2.7,0a2.7,2.7 0,1 0,5.4 0a2.7,2.7 0,1 0,-5.4 0z" +
                "M12,7m-1.4,0a1.4,1.4 0,1 0,2.8 0a1.4,1.4 0,1 0,-2.8 0z" +
                "M12,16.6m-2.1,0a2.1,2.1 0,1 0,4.2 0a2.1,2.1 0,1 0,-4.2 0z" +
                "M12,16.6m-1.3,0a1.3,1.3 0,1 0,2.6 0a1.3,1.3 0,1 0,-2.6 0z",
        ),
        pathFillType = PathFillType.EvenOdd,
        fill = SolidColor(Color.Black),
    ).build()
}
