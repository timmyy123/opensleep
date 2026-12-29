package app.opensleep.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The AI Chat tab icon: the app icon's hexagon as six solid blades turning around the hub. Same drawing as ai-chat.svg on
 * iOS. Larger places show the logo itself (R.drawable.logo_icon).
 */
val AiChatIcon: ImageVector by lazy {
    ImageVector.Builder(name = "AiChat", defaultWidth = 26.dp, defaultHeight = 26.dp, viewportWidth = 28f, viewportHeight = 28f)
        .addPath(addPathNodes(PATH), pathFillType = PathFillType.EvenOdd, fill = SolidColor(Color.Black))
        .build()
}

private const val PATH =
    "M22.909,22.125L21.724,24.178C21.152,25.168 20.096,25.778 18.952,25.778L13.381,25.778L19.2,15.7ZM11.419,25.778L9.048,25.778C7.904,25.778 6.848,25.168 6.276,24.178L3.491,19.353L15.128,19.353ZM26.676,12.4C27.248,13.39 27.248,14.61 26.676,15.6L23.891,20.425L18.072,10.347L25.491,10.347ZM9.928,17.653L2.509,17.653L1.324,15.6C0.752,14.61 0.752,13.39 1.324,12.4L4.109,7.575ZM8.8,12.3L5.091,5.875L6.276,3.822C6.848,2.832 7.904,2.222 9.048,2.222L14.619,2.222ZM21.724,3.822L24.509,8.647L12.872,8.647L16.581,2.222L18.952,2.222C20.096,2.222 21.152,2.832 21.724,3.822Z"
