package app.mathslice.mobile.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.mathslice.mobile.core.model.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val ACCENT = 0xFFDA6A38
private const val LINE = 0xFF087F72
private const val LONG_PRESS_MS = 550L
/**
 * Two taps on the same row within this window delete it. Deliberately more forgiving than the
 * system double-tap timeout: tapping a row has no other purpose, and correcting an over-eager
 * automatic cut should not require a fast, precise double tap.
 */
private const val DOUBLE_TAP_MS = 650L

private sealed interface Hit {
    data class Row(val id: String) : Hit
    data class Col(val id: String) : Hit
    data class Box(val id: String, val corner: Int = -1) : Hit
    data class CropCorner(val corner: Int) : Hit
}

/**
 * Canvas renderer + gesture surface.
 *
 * Gestures mutate a local draft and commit once on release, so dragging never writes storage per
 * frame. Pinch/pan only change the view transform and never touch edit coordinates.
 */
@Composable
fun PageCanvas(
    page: Page,
    bitmap: Bitmap,
    tool: CanvasTool,
    selected: String?,
    enabled: Boolean,
    cropDraft: Bounds,
    onCropDraft: (Bounds) -> Unit,
    onEdit: (Edit) -> Unit,
    onSelect: (String?) -> Unit,
    onToggle: (String) -> Unit,
    onExport: (String) -> Unit,
    onDeleteRow: (String) -> Unit,
    onDrawn: () -> Unit,
    onCropped: () -> Unit,
    onSwipe: (Int) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val density = LocalDensity.current
    val hitRadius = with(density) { 24.dp.toPx() }
    val haptic = LocalHapticFeedback.current
    var zoom by remember(page.id) { mutableFloatStateOf(1f) }
    var pan by remember(page.id) { mutableStateOf(Offset.Zero) }
    var draft by remember(page.id, page.revision, tool) { mutableStateOf(page.edit) }
    var drawing by remember(page.id, tool) { mutableStateOf<Bounds?>(null) }
    // Double-tapping or long-pressing a line removes it: the fastest way to fix an over-eager cut.
    var lastLineTap by remember(page.id) { mutableStateOf<Pair<String, Long>?>(null) }

    val latestEdit by rememberUpdatedState(onEdit)
    val latestToggle by rememberUpdatedState(onToggle)
    val latestDeleteRow by rememberUpdatedState(onDeleteRow)
    val latestExport by rememberUpdatedState(onExport)
    val latestSwipe by rememberUpdatedState(onSwipe)
    val latestCrop by rememberUpdatedState(onCropDraft)
    val currentCrop by rememberUpdatedState(cropDraft)
    val selection by rememberUpdatedState(selected)

    fun imageRect(width: Float, height: Float): Rect {
        val scale = min(width / page.width, height / page.height) * zoom
        val w = page.width * scale
        val h = page.height * scale
        return Rect((width - w) / 2 + pan.x, (height - h) / 2 + pan.y, (width + w) / 2 + pan.x, (height + h) / 2 + pan.y)
    }

    fun normalize(point: Offset, rect: Rect) = Offset(
        ((point.x - rect.left) / rect.width).coerceIn(0f, 1f),
        ((point.y - rect.top) / rect.height).coerceIn(0f, 1f)
    )

    fun screen(point: Offset, rect: Rect) = Offset(rect.left + point.x * rect.width, rect.top + point.y * rect.height)

    fun corners(bounds: Bounds) = listOf(
        Offset(bounds.left, bounds.top), Offset(bounds.right, bounds.top),
        Offset(bounds.right, bounds.bottom), Offset(bounds.left, bounds.bottom)
    )

    fun resized(bounds: Bounds, corner: Int, point: Offset): Bounds {
        val gx = max(2f / page.width, .003f)
        val gy = max(2f / page.height, .003f)
        return when (corner) {
            0 -> bounds.copy(left = point.x.coerceAtMost(bounds.right - gx), top = point.y.coerceAtMost(bounds.bottom - gy))
            1 -> bounds.copy(right = point.x.coerceAtLeast(bounds.left + gx), top = point.y.coerceAtMost(bounds.bottom - gy))
            2 -> bounds.copy(right = point.x.coerceAtLeast(bounds.left + gx), bottom = point.y.coerceAtLeast(bounds.top + gy))
            else -> bounds.copy(left = point.x.coerceAtMost(bounds.right - gx), bottom = point.y.coerceAtLeast(bounds.top + gy))
        }
    }

    Canvas(modifier.semantics {
        contentDescription = "作业编辑画布"
        stateDescription = "${if (page.edit.mode == EditMode.GRID) "切线" else "框选"}模式，" +
            "${Geometry.regions(page.edit).count { !it.excluded }} 个保留区域"
        customActions = buildList {
            Geometry.regions(page.edit).forEach { region ->
                add(CustomAccessibilityAction("${if (region.excluded) "恢复" else "忽略"}${region.label}") { if (enabled) latestToggle(region.id); enabled })
                if (!region.excluded) add(CustomAccessibilityAction("导出${region.label}") { if (enabled) latestExport(region.id); enabled })
            }
        }
    }.pointerInput(page.id, page.revision, tool, enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val startScreen = down.position
            val rect = imageRect(size.width.toFloat(), size.height.toFloat())
            val before = page.edit
            val beforeCrop = currentCrop
            val start = normalize(startScreen, rect)
            var hit: Hit? = null
            var moved = false
            var multi = false
            var cancelled = false
            var completed = false
            var lastDownTime = down.uptimeMillis
            var last = start
            var lastScreen = startScreen
            if (rect.contains(startScreen)) {
                hit = when {
                    tool == CanvasTool.CROP -> {
                        val corner = corners(beforeCrop).indexOfFirst { (screen(it, rect) - startScreen).getDistance() <= hitRadius }
                        Hit.CropCorner(if (corner >= 0) corner else -1)
                    }
                    tool == CanvasTool.EDIT && before.mode == EditMode.GRID -> {
                        val rows = before.rows.map { Hit.Row(it.id) to abs(screen(Offset(0f, it.position), rect).y - startScreen.y) }
                        val cols = before.cols.map { Hit.Col(it.id) to abs(screen(Offset(it.position, 0f), rect).x - startScreen.x) }
                        (rows + cols).minByOrNull { it.second }?.takeIf { it.second <= hitRadius }?.first?.also { onSelect((it as? Hit.Row)?.id ?: (it as? Hit.Col)?.id) }
                    }
                    tool == CanvasTool.EDIT -> {
                        val selectedBox = before.boxes.firstOrNull { it.id == selection }
                        val corner = selectedBox?.let { box -> corners(box.bounds).indexOfFirst { (screen(it, rect) - startScreen).getDistance() <= hitRadius } } ?: -1
                        val found = if (corner >= 0 && selectedBox != null) Hit.Box(selectedBox.id, corner)
                        else before.boxes.asReversed().firstOrNull { it.bounds.contains(start.x, start.y) }?.let { Hit.Box(it.id) }
                        onSelect(found?.id)
                        found
                    }
                    else -> null
                }
            }
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    if (event.changes.any { it.isConsumed }) { cancelled = true; break }
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.size > 1) {
                        multi = true; drawing = null; draft = before; latestCrop(beforeCrop)
                        val newZoom = (zoom * event.calculateZoom()).coerceIn(1f, 6f)
                        val ratio = newZoom / zoom
                        val centroid = event.calculateCentroid(useCurrent = true)
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val next = pan * ratio + (centroid - center) * (1 - ratio) + event.calculatePan()
                        zoom = newZoom
                        val base = min(size.width.toFloat() / page.width, size.height.toFloat() / page.height)
                        val maxX = max(0f, (page.width * base * zoom - size.width) / 2)
                        val maxY = max(0f, (page.height * base * zoom - size.height) / 2)
                        pan = Offset(next.x.coerceIn(-maxX, maxX), next.y.coerceIn(-maxY, maxY))
                    } else if (!multi) {
                        val change = event.changes.firstOrNull { it.id == down.id } ?: run { cancelled = true; break }
                        lastDownTime = change.uptimeMillis
                        last = normalize(change.position, rect)
                        lastScreen = change.position
                        moved = moved || (change.position - startScreen).getDistance() > viewConfiguration.touchSlop
                        if (moved && rect.contains(startScreen)) {
                            when (tool) {
                                CanvasTool.DRAW_BOX -> drawing = Bounds(min(start.x, last.x), min(start.y, last.y), max(start.x, last.x), max(start.y, last.y))
                                CanvasTool.CROP -> {
                                    val corner = (hit as? Hit.CropCorner)?.corner ?: -1
                                    latestCrop(
                                        if (corner >= 0) resized(beforeCrop, corner, last)
                                        else Bounds(min(start.x, last.x), min(start.y, last.y), max(start.x, last.x), max(start.y, last.y))
                                    )
                                }
                                CanvasTool.EDIT -> draft = when (val target = hit) {
                                    is Hit.Row -> Geometry.moveCut(before, target.id, true, last.y, page.height)
                                    is Hit.Col -> Geometry.moveCut(before, target.id, false, last.x, page.width)
                                    is Hit.Box -> before.copy(boxes = before.boxes.map { box ->
                                        if (box.id != target.id) box else {
                                            val bounds = if (target.corner >= 0) resized(box.bounds, target.corner, last) else {
                                                val dx = (last.x - start.x).coerceIn(-box.bounds.left, 1 - box.bounds.right)
                                                val dy = (last.y - start.y).coerceIn(-box.bounds.top, 1 - box.bounds.bottom)
                                                Bounds(box.bounds.left + dx, box.bounds.top + dy, box.bounds.right + dx, box.bounds.bottom + dy)
                                            }
                                            box.copy(bounds = bounds)
                                        }
                                    })
                                    else -> before
                                }
                            }
                        }
                        if (!change.pressed) break
                    }
                    event.changes.forEach { it.consume() }
                    if (pressed.isEmpty()) break
                }
                if (!cancelled && !multi && rect.contains(startScreen)) {
                    if (moved) {
                        if (tool == CanvasTool.DRAW_BOX) {
                            drawing?.takeIf { it.valid() && it.pixels(page.width, page.height).let { p -> p.width >= 2 && p.height >= 2 } }?.let { bounds ->
                                val box = Extraction(bounds = bounds)
                                latestEdit(before.copy(boxes = (before.boxes + box).take(Geometry.MAX_BOXES)))
                                onSelect(box.id)
                                onDrawn()
                            }
                        } else if (tool == CanvasTool.EDIT && draft != before) {
                            latestEdit(draft)
                        } else if (tool == CanvasTool.CROP) {
                            onCropped()
                        }
                    } else if (tool == CanvasTool.EDIT && (hit is Hit.Row || hit is Hit.Col)) {
                        val lineId = when (val line = hit) { is Hit.Row -> line.id; is Hit.Col -> line.id; else -> return@awaitEachGesture }
                        val previous = lastLineTap
                        val now = down.uptimeMillis
                        val held = lastDownTime - down.uptimeMillis >= LONG_PRESS_MS
                        // Long-press or a quick double tap on the same line removes it. Horizontal and
                        // vertical lines share this path so a column can be deleted like a row.
                        if (held || (previous?.first == lineId && now - previous.second <= DOUBLE_TAP_MS)) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            lastLineTap = null
                            latestDeleteRow(lineId)
                        } else {
                            lastLineTap = lineId to now
                            onSelect(lineId)
                        }
                    } else if (tool == CanvasTool.EDIT) {
                        val region = Geometry.regions(before).asReversed().firstOrNull { it.bounds.contains(start.x, start.y) }
                        if (region != null) {
                            if (lastDownTime - down.uptimeMillis >= LONG_PRESS_MS) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                if (!region.excluded) latestExport(region.id)
                            } else latestToggle(region.id)
                        }
                    }
                }
                // A quick horizontal drag that grabbed no line or box (and isn't zoomed in) flips pages.
                if (!cancelled && !multi && moved && hit == null && tool == CanvasTool.EDIT && zoom <= 1.05f) {
                    val dx = lastScreen.x - startScreen.x
                    val dy = lastScreen.y - startScreen.y
                    if (abs(dx) > size.width * .18f && abs(dx) > abs(dy) * 2f) latestSwipe(if (dx < 0) 1 else -1)
                }
                completed = !cancelled && !multi
            } finally {
                drawing = null
                draft = page.edit
                if (!completed) latestCrop(beforeCrop)
            }
        }
    }) {
        val rect = imageRect(size.width, size.height)
        fun map(bounds: Bounds) = Rect(
            rect.left + bounds.left * rect.width, rect.top + bounds.top * rect.height,
            rect.left + bounds.right * rect.width, rect.top + bounds.bottom * rect.height
        )
        clipRect {
            drawImage(image, dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                dstSize = IntSize(rect.width.roundToInt().coerceAtLeast(1), rect.height.roundToInt().coerceAtLeast(1)))
            val crop = if (tool == CanvasTool.CROP) cropDraft else draft.crop
            val retained = map(crop)
            val shade = Color.Black.copy(alpha = .35f)
            drawRect(shade, Offset(rect.left, rect.top), Size(rect.width, max(0f, retained.top - rect.top)))
            drawRect(shade, Offset(rect.left, retained.bottom), Size(rect.width, max(0f, rect.bottom - retained.bottom)))
            drawRect(shade, Offset(rect.left, retained.top), Size(max(0f, retained.left - rect.left), retained.height))
            drawRect(shade, Offset(retained.right, retained.top), Size(max(0f, rect.right - retained.right), retained.height))
            for (region in Geometry.regions(draft)) {
                val bounds = map(region.bounds)
                if (region.excluded) drawRect(Color(0xFF65716F).copy(alpha = .55f), bounds.topLeft, bounds.size)
                if (draft.mode == EditMode.BOXES) {
                    drawRect(if (region.id == selected) Color(ACCENT) else Color(LINE), bounds.topLeft, bounds.size,
                        style = Stroke(if (region.id == selected) 3.dp.toPx() else 2.dp.toPx()))
                }
            }
            if (draft.mode == EditMode.GRID && tool != CanvasTool.CROP) {
                for (cut in draft.rows) {
                    val y = rect.top + cut.position * rect.height
                    drawLine(if (cut.id == selected) Color(ACCENT) else Color(LINE), Offset(retained.left, y), Offset(retained.right, y), 2.dp.toPx())
                }
                for (cut in draft.cols) {
                    val x = rect.left + cut.position * rect.width
                    drawLine(if (cut.id == selected) Color(ACCENT) else Color(LINE), Offset(x, retained.top), Offset(x, retained.bottom), 2.dp.toPx())
                }
            }
            if (tool == CanvasTool.CROP) {
                drawRect(Color(ACCENT), retained.topLeft, retained.size, style = Stroke(2.dp.toPx()))
                corners(cropDraft).forEach { drawCircle(Color(ACCENT), 6.dp.toPx(), screen(it, rect)) }
            } else if (draft.mode == EditMode.BOXES) {
                draft.boxes.firstOrNull { it.id == selected }?.let { box ->
                    corners(box.bounds).forEach { drawCircle(Color(ACCENT), 6.dp.toPx(), screen(it, rect)) }
                }
            }
            drawing?.let { bounds ->
                val mapped = map(bounds)
                drawRect(Color(LINE).copy(alpha = .12f), mapped.topLeft, mapped.size)
                drawRect(Color(LINE), mapped.topLeft, mapped.size, style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f))))
            }
        }
    }
}
