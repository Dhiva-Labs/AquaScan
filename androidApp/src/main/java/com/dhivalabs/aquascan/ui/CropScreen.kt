// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ScanViewModel
import com.dhivalabs.aquascan.Screen
import com.dhivalabs.aquascan.core.PageShape
import com.dhivalabs.aquascan.core.Point
import com.dhivalabs.aquascan.core.Quad
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** The page's outline, relative (0..1) to the original photo; [shape] is set while the page is bent. */
private data class Sheet(val quad: Quad, val shape: PageShape? = null) {
    fun withCorner(index: Int, p: Point) = Sheet(quad.withCorner(index, p), shape?.withCorner(index, p))

    val outline: List<Point> get() = shape?.outline ?: quad.corners

    /** Whether the corners still make a page: none pushed through a side, and not a sliver. */
    val isPage: Boolean get() = quad.isSheet && quad.area() > 0.005f
}

private val WholePhoto = Sheet(Quad.fullFrame(1, 1))

private val SheetSaver = listSaver<Sheet, Float>(
    save = { it.quad.toArray().toList() + it.shape?.toArray()?.toList().orEmpty() },
    restore = { v ->
        val sides = v.drop(8)
        Sheet(Quad.fromArray(v.toFloatArray()), if (sides.isEmpty()) null else PageShape(sides.chunked(2) { (x, y) -> Point(x, y) }))
    },
)

/** A corner of the original photo, as seen after [turns] clockwise quarter turns. Both are relative (0..1). */
private fun Point.turned(turns: Int): Point = when (turns) {
    1 -> Point(1 - y, x)
    2 -> Point(1 - x, 1 - y)
    3 -> Point(y, 1 - x)
    else -> this
}

/**
 * Drag the four corners of the page. The photo is shown turned the way the
 * page is, while the corners are kept relative (0..1) to the original.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CropScreen(vm: ScanViewModel, pageId: String) {
    val page = remember(pageId) { vm.document.pages.firstOrNull { it.id == pageId } }
    if (page == null) {
        LaunchedEffect(Unit) { if (vm.screen is Screen.Crop) vm.back() }
        return
    }
    val scope = rememberCoroutineScope()
    val photo by produceState<Bitmap?>(null, page.sourceKey) { value = vm.cropPhoto(page) }
    var sheet by rememberSaveable(stateSaver = SheetSaver) { mutableStateOf(page.edit.crop?.let { Sheet(it, page.edit.shape) } ?: WholePhoto) }

    val whole: () -> Unit = { sheet = WholePhoto }
    val detect: () -> Unit = {
        scope.launch {
            val before = sheet
            val found = vm.findPage(page)
            // A corner moved by hand meanwhile wins.
            if (sheet == before) if (found != null) sheet = Sheet(found.quad, found.shape) else vm.say(R.string.crop_none_found)
        }
    }
    val apply: () -> Unit = {
        if (vm.screen is Screen.Crop) {
            vm.mutate { setCrop(page.id, sheet.quad, sheet.shape) }
            vm.back()
        }
    }
    val canvas: @Composable (Modifier) -> Unit = { m ->
        Box(m, contentAlignment = Alignment.Center) {
            val bmp = photo
            when {
                bmp != null -> CornerEditor(bmp, page.edit.rotation, sheet) { sheet = it }
                page.id in vm.unreadable -> Text(stringResource(R.string.photo_unreadable))
                else -> CircularProgressIndicator()
            }
        }
    }
    val short = isShortWindow()

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbar.current) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.crop_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconAction(R.drawable.ic_arrow_back, stringResource(R.string.action_back)) { vm.back() } },
                expandedHeight = if (short) 48.dp else 64.dp,
            )
        },
    ) { pad ->
        val applyButton: @Composable () -> Unit = {
            Button(onClick = apply, enabled = photo != null && sheet.isPage, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text(stringResource(R.string.crop_apply))
            }
        }
        if (short) {
            Row(Modifier.padding(top = pad.calculateTopPadding()).consumeWindowInsets(pad).fillMaxSize()) {
                canvas(Modifier.weight(1f).fillMaxSize().padding(start = 40.dp, end = 24.dp, top = 8.dp, bottom = 24.dp))
                SidePanel(184.dp, pinned = applyButton) {
                    OutlinedButton(onClick = whole, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.crop_reset)) }
                    OutlinedButton(onClick = detect, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.crop_auto)) }
                }
            }
        } else {
            Column(Modifier.padding(pad).fillMaxSize()) {
                canvas(Modifier.weight(1f).fillMaxWidth().padding(24.dp))
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = whole, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(R.string.crop_reset)) }
                        OutlinedButton(onClick = detect, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(R.string.crop_auto)) }
                    }
                    applyButton()
                }
            }
        }
    }
}

private val CornerNames = listOf(R.string.corner_top_left, R.string.corner_top_right, R.string.corner_bottom_right, R.string.corner_bottom_left)

@Composable
private fun CornerEditor(bmp: Bitmap, turns: Int, sheet: Sheet, onChange: (Sheet) -> Unit) {
    var dragging by remember { mutableIntStateOf(-1) }
    val image = remember(bmp) { bmp.asImageBitmap() }
    val good = sheet.isPage
    val accent = if (good) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val s = min(w / bmp.width, h / bmp.height)
        val shown = Size(bmp.width * s, bmp.height * s)
        // A very small window has no room for the photo, and nothing that could be dragged.
        if (shown.minDimension < 1f) return@BoxWithConstraints
        val origin = Offset((w - shown.width) / 2, (h - shown.height) / 2)
        fun onScreen(p: Point) = p.turned(turns).let { Offset(origin.x + it.x * shown.width, origin.y + it.y * shown.height) }
        // A corner outside the photo, where the page is cut off, is held at the photo's edge, and moves from there.
        fun held(corner: Point) = Point(corner.x.coerceIn(0f, 1f), corner.y.coerceIn(0f, 1f))
        fun handles(of: Sheet) = of.quad.corners.map { onScreen(held(it)) }

        // The drag outlives recompositions: read the corners as they are now.
        val current = remember { mutableStateOf(sheet) }
        current.value = sheet
        fun move(corner: Int, dx: Float, dy: Float) {
            val c = held(current.value.quad.corners[corner]).turned(turns)
            val to = held(Point(c.x + dx, c.y + dy))
            val next = current.value.withCorner(corner, to.turned((4 - turns) % 4))
            current.value = next
            onChange(next)
        }

        Canvas(
            Modifier.fillMaxSize().pointerInput(bmp, turns, w, h) {
                detectDragGestures(
                    onDragStart = { at ->
                        val pts = handles(current.value)
                        val nearest = pts.indices.minBy { hypot(pts[it].x - at.x, pts[it].y - at.y) }
                        dragging = if (hypot(pts[nearest].x - at.x, pts[nearest].y - at.y) < 64.dp.toPx()) nearest else -1
                    },
                    onDragEnd = { dragging = -1 },
                    onDragCancel = { dragging = -1 },
                ) { change, drag ->
                    if (dragging < 0) return@detectDragGestures
                    change.consume()
                    move(dragging, drag.x / shown.width, drag.y / shown.height)
                }
            },
        ) {
            drawImage(
                image,
                dstOffset = IntOffset(origin.x.roundToInt(), origin.y.roundToInt()),
                dstSize = IntSize(shown.width.roundToInt(), shown.height.roundToInt()),
            )
            val pts = handles(sheet)
            val edge = sheet.outline.map(::onScreen)
            val outline = edge.outline()
            // What will be cut away goes dim, so the page stands out.
            val outside = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(origin, shown))
                addPath(outline)
            }
            if (good) {
                clipRect(origin.x, origin.y, origin.x + shown.width, origin.y + shown.height) { drawPath(outside, Color.Black.copy(alpha = 0.4f)) }
            } else {
                drawPath(outline, accent.copy(alpha = 0.2f))
            }
            drawPath(outline, accent, style = Stroke(2.dp.toPx()))
            pts.forEachIndexed { i, p ->
                drawCircle(Color.White, 14.dp.toPx(), p)
                drawCircle(accent, if (i == dragging) 11.dp.toPx() else 9.dp.toPx(), p)
            }
            if (dragging >= 0) drawLoupe(image, bmp, pts[dragging], edge, origin, shown, accent)
        }

        // One stop per corner for screen readers and keyboards; the system's
        // back swipe leaves these spots alone so edge corners can be dragged.
        for (i in 0 until 4) {
            val at = handles(sheet)[i]
            val name = stringResource(CornerNames[(i + turns) % 4])
            val seen = held(sheet.quad.corners[i]).turned(turns)
            val place = stringResource(R.string.corner_position, (seen.x * 100).roundToInt(), (seen.y * 100).roundToInt()) +
                if (good) "" else " " + stringResource(R.string.corners_invalid)
            val labels = listOf(R.string.move_left, R.string.move_right, R.string.move_up, R.string.move_down).map { stringResource(it) }
            var focused by remember { mutableStateOf(false) }
            fun nudge(x: Float, y: Float): Boolean {
                move(i, x * SPOKEN_STEP, y * SPOKEN_STEP)
                return true
            }
            Box(
                Modifier
                    .absoluteOffset { IntOffset((at.x - 24.dp.toPx()).roundToInt(), (at.y - 24.dp.toPx()).roundToInt()) }
                    .size(48.dp)
                    .systemGestureExclusion()
                    .onFocusChanged { focused = it.isFocused }
                    .onKeyEvent { e ->
                        val step = when (e.key) {
                            Key.DirectionLeft -> Offset(-STEP, 0f)
                            Key.DirectionRight -> Offset(STEP, 0f)
                            Key.DirectionUp -> Offset(0f, -STEP)
                            Key.DirectionDown -> Offset(0f, STEP)
                            else -> return@onKeyEvent false
                        }
                        if (e.type == KeyEventType.KeyDown) move(i, step.x, step.y)
                        true
                    }
                    .focusable()
                    .then(if (focused) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                    .semantics {
                        contentDescription = name
                        stateDescription = place
                        customActions = listOf(
                            CustomAccessibilityAction(labels[0]) { nudge(-1f, 0f) },
                            CustomAccessibilityAction(labels[1]) { nudge(1f, 0f) },
                            CustomAccessibilityAction(labels[2]) { nudge(0f, -1f) },
                            CustomAccessibilityAction(labels[3]) { nudge(0f, 1f) },
                        )
                    },
            )
        }
    }
}

/** How far an arrow key moves a corner: a hundredth of the photo. */
private const val STEP = 0.01f

/** The same for a step chosen from a screen reader's menu, which takes longer to repeat. */
private const val SPOKEN_STEP = 0.05f

private fun List<Offset>.outline() = Path().also { p ->
    p.moveTo(this[0].x, this[0].y)
    for (i in 1 until size) p.lineTo(this[i].x, this[i].y)
    p.close()
}

/** The spot under the finger, enlarged in the top corner on the other side. */
private fun DrawScope.drawLoupe(image: ImageBitmap, bmp: Bitmap, at: Offset, edge: List<Offset>, origin: Offset, shown: Size, accent: Color) {
    val r = 52.dp.toPx()
    val zoom = 2.5f
    val centre = Offset(if (at.x > size.width / 2) r else size.width - r, r)
    fun mapped(p: Offset) = centre + (p - at) * zoom
    val circle = Path().apply { addOval(Rect(centre, r)) }
    clipPath(circle) {
        drawRect(Color.Black)
        val o = mapped(origin)
        drawImage(
            image,
            srcSize = IntSize(bmp.width, bmp.height),
            dstOffset = IntOffset(o.x.roundToInt(), o.y.roundToInt()),
            dstSize = IntSize((shown.width * zoom).roundToInt(), (shown.height * zoom).roundToInt()),
        )
        drawPath(edge.map { mapped(it) }.outline(), accent, style = Stroke(2.dp.toPx()))
    }
    // White inside, dark outside: the edge shows on paper and on a dark table.
    drawCircle(Color.Black.copy(alpha = 0.35f), r + 2.dp.toPx(), centre, style = Stroke(1.dp.toPx()))
    drawCircle(Color.White, r, centre, style = Stroke(3.dp.toPx()))
    val arm = 7.dp.toPx()
    drawLine(accent, centre - Offset(arm, 0f), centre + Offset(arm, 0f), 2.dp.toPx())
    drawLine(accent, centre - Offset(0f, arm), centre + Offset(0f, arm), 2.dp.toPx())
}
