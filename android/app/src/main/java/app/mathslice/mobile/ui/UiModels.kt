package app.mathslice.mobile.ui

/** Which bottom-sheet panel is open, if any. */
enum class Sheet(val title: String) {
    TOOLS("编辑工具"),
    REGIONS("区域与导出记录"),
    TRASH("应用回收站"),
    MODELS("离线模型"),
    SETTINGS("设置与数据")
}

/** How the next canvas drag should be interpreted. */
enum class CanvasTool { EDIT, DRAW_BOX, CROP }

/**
 * True on a short landscape window. Both the bottom bar and the editor must use this single rule;
 * when they disagreed, the bar collapsed while the editor still reserved rows for chips,
 * thumbnails and hints, squeezing the canvas to a strip.
 */
fun isCompactHeight(configuration: android.content.res.Configuration): Boolean =
    configuration.screenWidthDp > configuration.screenHeightDp && configuration.screenHeightDp < 600
