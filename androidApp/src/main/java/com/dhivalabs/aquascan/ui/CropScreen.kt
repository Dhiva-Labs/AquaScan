// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ScanViewModel
import com.dhivalabs.aquascan.core.Point
import com.dhivalabs.aquascan.core.Quad
import com.dhivalabs.aquascan.data.Images
import com.dhivalabs.aquascan.data.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.min

/** Where to draw a corner. One that lies outside the photo, because the page is cut off there, stays in reach at the edge. */
private fun handle(p: Point, photo: Offset, bmp: Bitmap, scale: Float, screen: Size, margin: Float) = Offset(
    (photo.x + p.x * bmp.width * scale).coerceIn(-margin, screen.width + margin),
    (photo.y + p.y * bmp.height * scale).coerceIn(-margin, screen.height + margin),
)

/** Drag the four corners of the page. Corners are kept relative (0..1) to the photo. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CropScreen(vm: ScanViewModel, pageId: String) {
    val page = remember(pageId) { vm.document.pages.firstOrNull { it.id == pageId } }
    if (page == null) {
        LaunchedEffect(Unit) { vm.back() }
        return
    }
    val scope = rememberCoroutineScope()
    val photo by produceState<Bitmap?>(null, page.sourceKey) {
        value = withContext(Dispatchers.Default) {
            Images.decode(vm.storage.original(page.sourceKey), 2_000_000L, vm.engine)?.image?.toBitmap()
        }
    }
    var quad by remember { mutableStateOf(page.edit.crop ?: Quad.fullFrame(1, 1)) }
    var shape by remember { mutableStateOf(page.edit.shape) }  // set while the page is bent
    var dragging by remember { mutableIntStateOf(-1) }
    val accent = MaterialTheme.colorScheme.primary

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.crop_title)) },
            navigationIcon = { IconAction(R.drawable.ic_arrow_back, stringResource(R.string.action_back)) { vm.back() } },
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                val bmp = photo
                if (bmp == null) {
                    CircularProgressIndicator()
                } else {
                    val image = remember(bmp) { bmp.asImageBitmap() }
                    Canvas(
                        Modifier.fillMaxSize().pointerInput(bmp) {
                            fun fit(): Pair<Offset, Float> {
                                val s = min(size.width.toFloat() / bmp.width, size.height.toFloat() / bmp.height)
                                return Offset((size.width - bmp.width * s) / 2, (size.height - bmp.height * s) / 2) to s
                            }
                            detectDragGestures(
                                onDragStart = { at ->
                                    val (o, s) = fit()
                                    val pts = quad.corners.map { handle(it, o, bmp, s, size.toSize(), 16.dp.toPx()) }
                                    val nearest = pts.indices.minBy { hypot(pts[it].x - at.x, pts[it].y - at.y) }
                                    dragging = if (hypot(pts[nearest].x - at.x, pts[nearest].y - at.y) < 64.dp.toPx()) nearest else -1
                                },
                                onDragEnd = { dragging = -1 },
                                onDragCancel = { dragging = -1 },
                            ) { change, drag ->
                                if (dragging < 0) return@detectDragGestures
                                change.consume()
                                val (_, s) = fit()
                                val c = quad.corners[dragging]
                                // Not out of the photo, unless the page was found to go on there.
                                val nx = (c.x + drag.x / (bmp.width * s)).coerceIn(minOf(0f, c.x), maxOf(1f, c.x))
                                val ny = (c.y + drag.y / (bmp.height * s)).coerceIn(minOf(0f, c.y), maxOf(1f, c.y))
                                quad = quad.withCorner(dragging, Point(nx, ny))
                                shape = shape?.withCorner(dragging, Point(nx, ny))
                            }
                        },
                    ) {
                        val s = min(size.width / bmp.width, size.height / bmp.height)
                        val o = Offset((size.width - bmp.width * s) / 2, (size.height - bmp.height * s) / 2)
                        drawImage(
                            image,
                            dstOffset = IntOffset(o.x.toInt(), o.y.toInt()),
                            dstSize = IntSize((bmp.width * s).toInt(), (bmp.height * s).toInt()),
                        )
                        val pts = quad.corners.map { handle(it, o, bmp, s, size, 16.dp.toPx()) }
                        val path = Path().apply {
                            (shape?.outline ?: quad.corners).forEachIndexed { i, p ->
                                val x = o.x + p.x * bmp.width * s
                                val y = o.y + p.y * bmp.height * s
                                if (i == 0) moveTo(x, y) else lineTo(x, y)
                            }
                            close()
                        }
                        drawPath(path, accent.copy(alpha = 0.15f))
                        drawPath(path, accent, style = Stroke(2.dp.toPx()))
                        pts.forEachIndexed { i, p ->
                            drawCircle(Color.White, 14.dp.toPx(), p)
                            drawCircle(accent, if (i == dragging) 11.dp.toPx() else 9.dp.toPx(), p)
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = {
                    quad = Quad.fullFrame(1, 1)
                    shape = null
                }) { Text(stringResource(R.string.crop_reset)) }
                OutlinedButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.Default) { vm.findPage(vm.storage.original(page.sourceKey)) }?.let {
                            quad = it.quad
                            shape = it.shape
                        }
                    }
                }) { Text(stringResource(R.string.crop_auto)) }
                Button(enabled = quad.isSheet, onClick = {
                    vm.mutate { setCrop(page.id, quad, shape) }
                    vm.back()
                }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.crop_apply)) }
            }
        }
    }
}
