package com.nova.downloader.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Uygulamanın kendi ikon seti: 24 birimlik alan, yuvarlak uçlu 2 birimlik çizgi. */
object NovaIcons {
    private fun line(vararg d: String, fill: String? = null): Lazy<ImageVector> = lazy {
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
            d.forEach { addPath(addPathNodes(it), stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) }
            fill?.let { addPath(addPathNodes(it), fill = SolidColor(Color.Black)) }
        }.build()
    }
    /** Logo: ipin ucunda hasır sepet. */
    val Mark by lazy {
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
            addPath(addPathNodes("M12,0 V4.4 M4.4,11.4 L12,4.4 L19.6,11.4"), stroke = SolidColor(Color.Black), strokeLineWidth = 1.4f, strokeLineJoin = StrokeJoin.Round)
            addPath(addPathNodes("M2.6,11.4 H21.4 V13.2 H2.6Z M3.9,13.9 L9.06,13.9 L9.25,16.2 L4.51,16.2Z M9.76,13.9 L14.24,13.9 L14.05,16.2 L9.95,16.2Z M14.94,13.9 L20.1,13.9 L19.49,16.2 L14.75,16.2Z M4.69,16.9 L6.97,16.9 L7.34,19.1 L5.27,19.1Z M7.67,16.9 L11.65,16.9 L11.65,19.1 L8.04,19.1Z M12.35,16.9 L16.33,16.9 L15.96,19.1 L12.35,19.1Z M17.03,16.9 L19.31,16.9 L18.73,19.1 L16.66,19.1Z M5.45,19.8 L9.55,19.8 L9.71,21.6 L5.93,21.6Z M10.25,19.8 L13.75,19.8 L13.59,21.6 L10.41,21.6Z M14.45,19.8 L18.55,19.8 L18.07,21.6 L14.29,21.6Z"), fill = SolidColor(Color.Black))
        }.build()
    }
    val Basket by line("M3 10 H21 L18.5 20 H5.5 Z", "M7 10 L12 4 L17 10", "M9.5 13.5 V16.5", "M14.5 13.5 V16.5")
    val Lock by line("M6 10.5 H18 V20 H6 Z", "M8.5 10.5 V7.5 A3.5 3.5 0 0 1 15.5 7.5 V10.5", "M12 14 V16.5")
    val Cut by line("M8 8 L19 18", "M8 16 L19 6", "M6 4 A2.5 2.5 0 1 0 6 9 A2.5 2.5 0 1 0 6 4", "M6 15 A2.5 2.5 0 1 0 6 20 A2.5 2.5 0 1 0 6 15")
    val Turn by line("M4 12 A8 8 0 1 0 7 5.7", "M7.5 2.5 L6.5 6.2 L10.2 7.2")
    val Crop by line("M7 3 V17 H21", "M3 7 H17 V21")
    val Speed by line("M5.5 18 A9 9 0 1 1 18.5 18", "M12 13 L15.5 9")
    val Sound by line("M4 9.5 V14.5 H8 L13 19 V5 L8 9.5 Z", "M16.5 9 A4.2 4.2 0 0 1 16.5 15")
    val Join by line("M4 6 H9 V18 H4 Z", "M15 6 H20 V18 H15 Z", "M9 12 H15")
    val Camera by line("M4 8 H8 L9.5 5.5 H14.5 L16 8 H20 V19 H4 Z", "M12 10.5 A2.8 2.8 0 1 0 12 16.1 A2.8 2.8 0 1 0 12 10.5")
    val Skip by line("M5 5 L14.5 12 L5 19 Z", "M19 5 V19")
    val Chapters by line("M4 6.5 H4.01", "M8 6.5 H20", "M4 12 H4.01", "M8 12 H16", "M4 17.5 H4.01", "M8 17.5 H18")
    val Caption by line("M5 5 H19 A2 2 0 0 1 21 7 V17 A2 2 0 0 1 19 19 H5 A2 2 0 0 1 3 17 V7 A2 2 0 0 1 5 5 Z", "M7 11.5 H10", "M13.5 11.5 H17", "M7 15 H14")
    val Minus by line("M6 12 H18")
    val Plus by line("M6 12 H18", "M12 6 V18")
    val Home by line("M4 11 L12 4 L20 11 V19 A1 1 0 0 1 19 20 H5 A1 1 0 0 1 4 19 Z", "M10 20 V14 H14 V20")
    val Video by line("M5 6 H14 A2 2 0 0 1 16 8 V16 A2 2 0 0 1 14 18 H5 A2 2 0 0 1 3 16 V8 A2 2 0 0 1 5 6 Z", "M16 10.5 L21 7.5 V16.5 L16 13.5")
    val Image by line("M5 4 H19 A2 2 0 0 1 21 6 V18 A2 2 0 0 1 19 20 H5 A2 2 0 0 1 3 18 V6 A2 2 0 0 1 5 4 Z", "M3 16 L8.5 11 L13 15 L16 12.5 L21 17", "M15 8.5 H15.01")
    val Download by line("M12 4 V15", "M7 10.5 L12 15.5 L17 10.5", "M4 20 H20")
    val Settings by line("M4 7 H13", "M17 7 H20", "M4 17 H7", "M11 17 H20", "M15 5 A2 2 0 1 0 15 9 A2 2 0 1 0 15 5", "M9 15 A2 2 0 1 0 9 19 A2 2 0 1 0 9 15")
    val Bell by line("M6 16 V11 A6 6 0 0 1 18 11 V16 L19.5 18 H4.5 Z", "M10 21 H14")
    val Paste by line("M9 5 H6 A1 1 0 0 0 5 6 V20 A1 1 0 0 0 6 21 H18 A1 1 0 0 0 19 20 V6 A1 1 0 0 0 18 5 H15", "M9 3.5 H15 V7 H9 Z")
    val Search by line("M11 4 A7 7 0 1 0 11 18 A7 7 0 1 0 11 4", "M16 16 L20.5 20.5")
    val Close by line("M6 6 L18 18", "M18 6 L6 18")
    val Pause by line("M8 5 V19", "M16 5 V19")
    val Play by line("M7 4.5 L19 12 L7 19.5 Z")
    val PlayFill by line(fill = "M8 5 L19 12 L8 19 Z")
    val Back by line("M19 12 H5", "M11 6 L5 12 L11 18")
    val Forward by line("M5 12 H19", "M13 6 L19 12 L13 18")
    val Refresh by line("M19.5 12 A7.5 7.5 0 1 1 17 6.4", "M17.5 3 V7 H13.5")
    val Globe by line("M12 3 A9 9 0 1 0 12 21 A9 9 0 1 0 12 3", "M3 12 H21", "M12 3 C16 7.5 16 16.5 12 21 C8 16.5 8 7.5 12 3")
    val Folder by line("M3 7 A2 2 0 0 1 5 5 H9.5 L12 8 H19 A2 2 0 0 1 21 10 V17 A2 2 0 0 1 19 19 H5 A2 2 0 0 1 3 17 Z")
    val Trash by line("M4 7 H20", "M9 7 V4 H15 V7", "M6 7 L7 20 H17 L18 7", "M10 11 V16", "M14 11 V16")
    val Share by line("M12 15 V4", "M8 7.5 L12 3.5 L16 7.5", "M5 12 V20 H19 V12")
    val Star by line("M12 3.5 L14.6 9 L20.5 9.8 L16.2 14 L17.3 20 L12 17.1 L6.7 20 L7.8 14 L3.5 9.8 L9.4 9 Z")
    val StarFill by line("M12 3.5 L14.6 9 L20.5 9.8 L16.2 14 L17.3 20 L12 17.1 L6.7 20 L7.8 14 L3.5 9.8 L9.4 9 Z", fill = "M12 3.5 L14.6 9 L20.5 9.8 L16.2 14 L17.3 20 L12 17.1 L6.7 20 L7.8 14 L3.5 9.8 L9.4 9 Z")
    val Check by line("M5 12.5 L10 17.5 L19 7")
    val Music by line("M9 18 V6 L19 4 V16", "M6.5 15.5 A2.5 2.5 0 1 0 6.5 20.5 A2.5 2.5 0 1 0 6.5 15.5", "M16.5 13.5 A2.5 2.5 0 1 0 16.5 18.5 A2.5 2.5 0 1 0 16.5 13.5")
    val File by line("M6 3 H14 L19 8 V21 H6 Z", "M14 3 V8 H19")
    val Film by line("M4 4 H20 V20 H4 Z", "M8 4 V20", "M16 4 V20", "M4 9 H8", "M4 15 H8", "M16 9 H20", "M16 15 H20")
    val Zip by line("M5 3 H19 V21 H5 Z", "M12 3 V5", "M12 7.5 V9.5", "M10.5 13 H13.5 V17 H10.5 Z")
    val More by line("M12 5.4 A0.4 0.4 0 1 0 12 4.6 A0.4 0.4 0 1 0 12 5.4", "M12 12.4 A0.4 0.4 0 1 0 12 11.6 A0.4 0.4 0 1 0 12 12.4", "M12 19.4 A0.4 0.4 0 1 0 12 18.6 A0.4 0.4 0 1 0 12 19.4")
    val Up by line("M12 20 V5", "M6 11 L12 5 L18 11")
    val Info by line("M12 3 A9 9 0 1 0 12 21 A9 9 0 1 0 12 3", "M12 11 V16", "M12 8 H12.01")
    val Alert by line("M12 4 L21.5 20 H2.5 Z", "M12 10 V14", "M12 17 H12.01")
    val Sort by line("M7 5 V19", "M4 16 L7 19 L10 16", "M13 7 H20", "M13 12 H18", "M13 17 H16")
    val Chevron by line("M9 5 L16 12 L9 19")
    val Link by line("M10 14 A4 4 0 0 0 15.7 14.3 L19 11 A4 4 0 0 0 13.3 5.3 L12 6.6", "M14 10 A4 4 0 0 0 8.3 9.7 L5 13 A4 4 0 0 0 10.7 18.7 L12 17.4")
}
