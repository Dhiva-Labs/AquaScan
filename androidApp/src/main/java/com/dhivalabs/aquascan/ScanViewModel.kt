// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan

import android.app.ActivityManager
import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dhivalabs.aquascan.core.NativeScanEngine
import com.dhivalabs.aquascan.core.Page
import com.dhivalabs.aquascan.core.PageEdit
import com.dhivalabs.aquascan.core.PageSize
import com.dhivalabs.aquascan.core.Quad
import com.dhivalabs.aquascan.core.ScanDocument
import com.dhivalabs.aquascan.core.exportPdf
import com.dhivalabs.aquascan.core.render
import com.dhivalabs.aquascan.data.Images
import com.dhivalabs.aquascan.data.Storage
import com.dhivalabs.aquascan.data.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

sealed interface Screen {
    data object Library : Screen
    data object Camera : Screen
    data object Review : Screen
    data class Crop(val pageId: String) : Screen
}

enum class Quality(val jpeg: Int) { SMALL(60), BALANCED(78), HIGH(90) }

class ScanViewModel(app: Application) : AndroidViewModel(app) {
    val engine = NativeScanEngine()
    val storage = Storage(app.filesDir)

    /** Low-memory phones get smaller working images. */
    private val maxPixels: Long = run {
        val am = app.getSystemService(ActivityManager::class.java)
        if (am.isLowRamDevice || am.memoryClass < 256) 8_000_000L else 12_000_000L
    }

    var screen by mutableStateOf<Screen>(Screen.Library)
        private set
    private val backStack = ArrayDeque<Screen>()

    var document = newDocument()
        private set

    /** Bumped after every change to [document], so Compose redraws. */
    var revision by mutableIntStateOf(0)
        private set

    val selection = mutableStateListOf<String>()
    val documents = mutableStateListOf<File>()

    var busyMessage by mutableStateOf<String?>(null)
        private set
    var lastExport by mutableStateOf<File?>(null)

    // Rendered thumbnails keyed by page id + edit; about 24 MB at most.
    private val thumbs = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val renderLock = Mutex()

    init {
        refreshLibrary()
    }

    // Navigation -------------------------------------------------------------

    fun go(next: Screen) {
        backStack.addLast(screen)
        screen = next
    }

    /** Returns false when there is nowhere to go back to (the activity should close). */
    fun back(): Boolean {
        val prev = backStack.removeLastOrNull() ?: return false
        screen = prev
        return true
    }

    private fun resetTo(s: Screen) {
        backStack.clear()
        screen = s
    }

    /** Leaves the camera for the page review, without stacking a second review screen. */
    fun finishCamera() {
        if (backStack.lastOrNull() == Screen.Review) back() else screen = Screen.Review
    }

    fun startScan() {
        if (document.size == 0) document = newDocument()
        go(Screen.Camera)
    }

    // Library ----------------------------------------------------------------

    fun refreshLibrary() {
        documents.clear()
        documents.addAll(storage.listDocuments())
    }

    fun deleteDocument(f: File) {
        f.delete()
        refreshLibrary()
    }

    fun copyToUri(f: File, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                f.inputStream().use { it.copyTo(out) }
            }
        }
    }

    // Building a scan ----------------------------------------------------------

    fun mutate(block: ScanDocument.() -> Unit) {
        document.block()
        revision++
    }

    private val addLock = Mutex()

    /**
     * Adds a captured or imported original. The page outline is found first
     * (on a small copy, off the main thread), so the auto crop is part of the
     * page from the start rather than an undoable step. Pages keep capture order.
     */
    fun addOriginal(file: File) {
        viewModelScope.launch {
            addLock.withLock {
                val crop = withContext(Dispatchers.Default) { runCatching { detectCrop(file) }.getOrNull() }
                mutate { add(Page(UUID.randomUUID().toString(), file.name, PageEdit(crop = crop))) }
            }
        }
    }

    /** Relative page outline of an original, or null when none is visible. */
    fun detectCrop(file: File): Quad? {
        val d = Images.decode(file, 1_000_000L, engine) ?: return null
        return engine.detect(d.image)?.quad?.toRelative(d.image.width, d.image.height)
    }

    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (document.size == 0) document = newDocument()
        viewModelScope.launch {
            busyMessage = ""
            for (uri in uris) {
                val f = withContext(Dispatchers.IO) {
                    val dest = storage.newOriginal()
                    getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { input.copyTo(it) }
                    } ?: return@withContext null
                    dest
                }
                if (f != null) addOriginal(f)
            }
            busyMessage = null
            if (screen != Screen.Review) go(Screen.Review)
        }
    }

    fun toggleSelect(id: String) {
        if (!selection.remove(id)) selection.add(id)
    }

    /** Pages an edit applies to: the selection, or every page when nothing is selected. */
    fun targets(): Set<String> = if (selection.isEmpty()) document.pages.map { it.id }.toSet() else selection.toSet()

    fun moveSelected(delta: Int) {
        val ids = selection.toSet()
        if (ids.isEmpty()) return
        val indices = document.pages.withIndex().filter { it.value.id in ids }.map { it.index }
        val first = indices.minOrNull() ?: return
        val rest = document.size - ids.size
        mutate { moveAll(ids, (first + delta).coerceIn(0, rest)) }
    }

    fun deleteSelected() {
        val ids = selection.toSet()
        mutate { remove(ids) }
        selection.clear()
    }

    fun duplicateSelected() {
        val ids = selection.toList()
        mutate { ids.forEach { duplicate(it, UUID.randomUUID().toString()) } }
    }

    fun discardScan() {
        storage.deleteOriginals(document.pages.map { it.sourceKey })
        document = newDocument()
        selection.clear()
        thumbs.evictAll()
        revision++
        resetTo(Screen.Library)
    }

    // Rendering --------------------------------------------------------------

    fun thumbKey(p: Page) = "${p.id}:${p.sourceKey}:${p.edit.hashCode()}"

    fun cachedThumb(p: Page): Bitmap? = thumbs.get(thumbKey(p))

    suspend fun thumbnail(p: Page): Bitmap? = withContext(Dispatchers.Default) {
        thumbs.get(thumbKey(p))?.let { return@withContext it }
        renderLock.withLock {
            val d = Images.decode(storage.original(p.sourceKey), 700_000L, engine) ?: return@withLock null
            val bmp = engine.render(d.image, p.edit).toBitmap()
            thumbs.put(thumbKey(p), bmp)
            bmp
        }
    }

    // Export -----------------------------------------------------------------

    fun export(title: String, size: PageSize, quality: Quality, onDone: (File?) -> Unit) {
        val doc = document
        if (doc.size == 0) return
        doc.rename(title)
        viewModelScope.launch {
            val app = getApplication<Application>()
            val out = storage.newDocument(title)
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    engine.exportPdf(
                        doc, out.path,
                        loadOriginal = { key ->
                            // Full quality, capped for memory.
                            Images.decode(storage.original(key), maxPixels, engine)?.image ?: error("cannot read photo")
                        },
                        pageSize = size,
                        jpegQuality = quality.jpeg,
                        onProgress = { done, total ->
                            busyMessage = app.getString(R.string.exporting, done, total)
                        },
                    )
                }
            }
            busyMessage = null
            result.onSuccess {
                storage.deleteOriginals(doc.pages.map { it.sourceKey })
                document = newDocument()
                selection.clear()
                thumbs.evictAll()
                revision++
                refreshLibrary()
                lastExport = out
                resetTo(Screen.Library)
                onDone(out)
            }.onFailure {
                out.delete()
                onDone(null)
            }
        }
    }

    private fun newDocument(): ScanDocument {
        val name = SimpleDateFormat("'Scan' yyyy-MM-dd HH.mm", Locale.getDefault()).format(Date())
        return ScanDocument(name)
    }
}
