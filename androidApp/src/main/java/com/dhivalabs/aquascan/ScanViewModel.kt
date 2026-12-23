// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dhivalabs.aquascan.core.Detection
import com.dhivalabs.aquascan.core.NativeScanEngine
import com.dhivalabs.aquascan.core.Page
import com.dhivalabs.aquascan.core.PageEdit
import com.dhivalabs.aquascan.core.PageFinder
import com.dhivalabs.aquascan.core.PageSize
import com.dhivalabs.aquascan.core.ScanDocument
import com.dhivalabs.aquascan.core.ScanImage
import com.dhivalabs.aquascan.core.ScanFilter
import com.dhivalabs.aquascan.core.exportPages
import com.dhivalabs.aquascan.core.ocr.OcrLanguage
import com.dhivalabs.aquascan.cloud.CloudSync
import com.dhivalabs.aquascan.cloud.createCloudSync
import com.dhivalabs.aquascan.data.Images
import com.dhivalabs.aquascan.data.Ocr
import com.dhivalabs.aquascan.data.Storage
import com.dhivalabs.aquascan.data.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.min

sealed interface Screen {
    data object Library : Screen
    data object Camera : Screen
    data object Review : Screen
    data class Crop(val pageId: String) : Screen
    data class Page(val pageId: String) : Screen
    data object Text : Screen
    data object Settings : Screen
}

enum class Quality(val jpeg: Int) { SMALL(60), BALANCED(78), HIGH(90) }

class ScanViewModel(app: Application) : AndroidViewModel(app) {
    val engine = NativeScanEngine()
    val storage = AquaScanApp.storage
    val settings = AppSettings(app.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE))

    /** Upload to the user's own cloud; null in the offline build. */
    val cloud: CloudSync? = createCloudSync(app)

    /**
     * Largest photo that is worked on at full size. Phone photos are 12 to 13
     * million pixels, up to 4208 x 3156; anything above the limit is halved.
     * The app's own memory holds the photo and the finished page at 3 bytes
     * per pixel each, so the limit also follows the memory the phone allows.
     */
    private val maxPixels: Long = run {
        val am = app.getSystemService(ActivityManager::class.java)
        val total = ActivityManager.MemoryInfo().also(am::getMemoryInfo).totalMem
        Images.saveMemory = am.isLowRamDevice || total < 4_500_000_000L
        val wanted = if (am.isLowRamDevice) 8_000_000L else if (Images.saveMemory) 13_300_000L else 17_000_000L
        min(wanted, Runtime.getRuntime().maxMemory() / 12)
    }

    init {
        // The page finder is optional: without it, pages are found by the classic edge search.
        viewModelScope.launch(Dispatchers.Default) {
            val finder = try {
                PageFinder.load(app.assets.open("models/pagenet.onnx").use { it.readBytes() }).also {
                    Log.i("AquaScan", "page finder ready: ${it.runtime}, ${it.lastMillis} ms")
                }
            } catch (e: Exception) {
                Log.w("AquaScan", "no page finder", e)
                null
            } catch (e: LinkageError) {
                Log.w("AquaScan", "no page finder", e)
                null
            }
            engine.finder = finder
            if (!isActive) finder?.close()  // the app was left meanwhile
        }
    }

    var screen by mutableStateOf<Screen>(Screen.Library)
        private set
    private val backStack = ArrayDeque<Screen>()

    /** Number of screens under the current one; Compose reads it to enable the back gesture. */
    private var stackDepth by mutableIntStateOf(0)
    val canGoBack: Boolean get() = stackDepth > 0
    val previousScreen: Screen? get() = if (stackDepth > 0) backStack.lastOrNull() else null

    /** Set by a screen that handles back itself (e.g. to leave selection mode). */
    var consumesBack by mutableStateOf(false)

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

    /** A document just saved, announced once on the library screen. */
    var exportNotice by mutableStateOf<File?>(null)

    // Rendered thumbnails keyed by page id + edit; about 24 MB at most.
    private val thumbs = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    // Native rendering is thread-safe; two at a time keeps tiles flowing without starving the UI.
    private val renderSlots = Semaphore(2)

    // Text recognition --------------------------------------------------------

    private val ocr = Ocr(app, engine)
    private val prefs = app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)

    /** OCR languages bundled in this build; empty when the build has no models. */
    val ocrLanguages: List<OcrLanguage> = ocr.availableLanguages()

    var ocrLanguage by mutableStateOf(
        OcrLanguage.entries.firstOrNull { it.code == prefs.getString("ocr_language", null) && it in ocrLanguages }
            ?: ocrLanguages.firstOrNull() ?: OcrLanguage.ENGLISH,
    )
        private set

    fun chooseOcrLanguage(lang: OcrLanguage) {
        ocrLanguage = lang
        prefs.edit().putString("ocr_language", lang.code).apply()
    }

    /** Text read from the pages last sent to the Text screen; the user may edit it. */
    var recognizedText by mutableStateOf("")

    init {
        storage.cleanLeftovers()
        refreshLibrary()
    }

    // Navigation -------------------------------------------------------------

    fun go(next: Screen) {
        backStack.addLast(screen)
        stackDepth = backStack.size
        screen = next
    }

    /** Returns false when there is nowhere to go back to (the activity should close). */
    fun back(): Boolean {
        val prev = backStack.removeLastOrNull() ?: return false
        stackDepth = backStack.size
        consumesBack = false
        screen = prev
        return true
    }

    private fun resetTo(s: Screen) {
        backStack.clear()
        stackDepth = 0
        consumesBack = false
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

    /** Documents matching [query], in the order chosen in settings. */
    fun visibleDocuments(query: String): List<File> {
        val q = query.trim()
        val list = if (q.isEmpty()) documents.toList() else documents.filter { it.nameWithoutExtension.contains(q, ignoreCase = true) }
        return when (settings.sort) {
            SortOrder.NEWEST -> list.sortedByDescending { it.lastModified() }
            SortOrder.OLDEST -> list.sortedBy { it.lastModified() }
            SortOrder.NAME -> list.sortedBy { it.nameWithoutExtension.lowercase(Locale.getDefault()) }
            SortOrder.SIZE -> list.sortedByDescending { it.length() }
        }
    }

    fun deleteDocument(f: File) {
        storage.deleteDocument(f)
        if (lastExport == f) lastExport = null
        cloud?.forget(f)
        refreshLibrary()
    }

    /** Renames a saved PDF (a taken name gets a number added); false if the file could not be renamed. */
    fun renameDocument(f: File, title: String): Boolean {
        val renamed = storage.renameDocument(f, title)
        if (renamed != null && renamed != f) {
            if (lastExport == f) lastExport = renamed
            cloud?.renamed(f, renamed)
        }
        refreshLibrary()
        return renamed != null
    }

    // First-page previews of saved PDFs, rendered with the platform's PdfRenderer.
    private val pdfThumbs = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun pdfThumbKey(f: File) = "${f.path}:${f.lastModified()}"

    fun cachedPdfThumb(f: File): Bitmap? = pdfThumbs.get(pdfThumbKey(f))

    suspend fun pdfThumbnail(f: File, widthPx: Int = 360): Bitmap? = withContext(Dispatchers.IO) {
        pdfThumbs.get(pdfThumbKey(f))?.let { return@withContext it }
        runCatching {
            storage.openPlain(f).use { fd ->
                PdfRenderer(fd).use { r ->
                    if (r.pageCount == 0) return@runCatching null
                    r.openPage(0).use { page ->
                        val h = (widthPx.toFloat() * page.height / page.width).toInt().coerceIn(1, widthPx * 3)
                        val bmp = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            }
        }.getOrNull()?.also { pdfThumbs.put(pdfThumbKey(f), it) }
    }

    /** Page count of a saved PDF, or 0 if it cannot be read. */
    private val pageCounts = HashMap<String, Int>()

    suspend fun pdfPageCount(f: File): Int = withContext(Dispatchers.IO) {
        synchronized(pageCounts) { pageCounts[pdfThumbKey(f)] }?.let { return@withContext it }
        val n = runCatching {
            storage.openPlain(f).use { fd -> PdfRenderer(fd).use { it.pageCount } }
        }.getOrDefault(0)
        if (n > 0) synchronized(pageCounts) { pageCounts[pdfThumbKey(f)] = n }
        n
    }

    /** Copies a document to a place the user picked; [onDone] gets false when that failed. */
    fun copyToUri(f: File, uri: Uri, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            onDone(withContext(Dispatchers.IO) { runCatching { storage.vault.input(f).use { writeToUri(uri, it) } }.isSuccess })
        }
    }

    /**
     * Replaces what is at [uri]. When it fails half way, a file made for this
     * is deleted again; an older one is not, as its place may still hold it.
     */
    private fun writeToUri(uri: Uri, content: InputStream) {
        val resolver = getApplication<Application>().contentResolver
        val isNew = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { it.moveToFirst() && !it.isNull(0) && it.getLong(0) == 0L }
        }.getOrNull() == true
        // "wt" empties a file that is replaced; plain "w" may keep the end of
        // a longer old one. A few providers only know "w".
        val out = runCatching { resolver.openOutputStream(uri, "wt") }.getOrElse { resolver.openOutputStream(uri, "w") }
            ?: throw IOException("cannot open the file")
        try {
            out.use { content.copyTo(it) }
        } catch (t: Throwable) {
            if (isNew) runCatching { DocumentsContract.deleteDocument(resolver, uri) }
            throw t
        }
    }

    // Building a scan ----------------------------------------------------------

    fun mutate(block: ScanDocument.() -> Unit) {
        document.block()
        revision++
    }

    /** Every photo of this scan, those of removed pages included: they are kept for Undo. */
    private val photos = HashSet<String>()

    /** The scan was saved or discarded. Another window may hold a scan of its own, so only these go. */
    private fun dropPhotos() {
        storage.dropOriginals(photos)
        photos.clear()
    }

    private val addLock = Mutex()

    /**
     * Adds a captured or imported original. The page outline is found first
     * (on a small copy, off the main thread), so the auto crop is part of the
     * page from the start rather than an undoable step. Pages keep capture order.
     */
    fun addOriginal(file: File) {
        val scan = document
        viewModelScope.launch {
            addLock.withLock {
                val edit = withContext(Dispatchers.Default) { runCatching { autoEdit(file) }.getOrNull() }
                    ?: PageEdit(filter = settings.defaultFilter)
                // The scan was saved or discarded in the meantime: the photo belongs to no page.
                if (document !== scan) {
                    storage.dropOriginal(file)
                } else {
                    mutate { add(Page(UUID.randomUUID().toString(), file.name, edit)) }
                    photos += file.name
                    storage.settled(file)
                }
            }
        }
    }

    /** The page in an original, in relative coordinates, or null when none is visible. */
    fun findPage(file: File): Detection? =
        Images.decode(file, 1_000_000L, engine)?.image?.let { engine.detect(it)?.toCrop(it.width, it.height) }

    /**
     * The automatic edit for a new photo: page outline, and the quarter turns
     * that make the page upright (sideways or upside-down shots).
     */
    private fun autoEdit(file: File): PageEdit {
        val filter = settings.defaultFilter
        val d = Images.decode(file, 1_000_000L, engine) ?: return PageEdit(filter = filter)
        val img = d.image
        val found = engine.detect(img)?.toCrop(img.width, img.height)?.takeUnless { it.fillsPhoto }
        val turns = if (!settings.autoRotate) 0 else runCatching {
            val page = found?.let { engine.warp(img, it.quad.toPixels(img.width, img.height)) } ?: img
            ocr.orientation()?.correction(page) ?: 0
        }.getOrDefault(0)
        return PageEdit(crop = found?.quad, rotation = turns, filter = filter, shape = found?.shape)
    }

    /** Gives memory back while the app is in the background; pictures are redrawn when needed. */
    private val memory = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            if (level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
            bases.evictAll()
            previews.evictAll()
            if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) thumbs.evictAll()
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)

        override fun onConfigurationChanged(newConfig: Configuration) = Unit
    }.also(app::registerComponentCallbacks)

    override fun onCleared() {
        getApplication<Application>().unregisterComponentCallbacks(memory)
        ocr.releaseOrientation()
        engine.finder?.close()
        super.onCleared()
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
                        storage.vault.output(dest).use { input.copyTo(it) }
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
        dropPhotos()
        document = newDocument()
        selection.clear()
        clearCaches()
        revision++
        resetTo(Screen.Library)
    }

    // Rendering --------------------------------------------------------------

    private fun clearCaches() {
        thumbs.evictAll()
        bases.evictAll()
        previews.evictAll()
        synchronized(lastShown) { lastShown.clear() }
    }

    fun thumbKey(p: Page) = "${p.id}:${p.sourceKey}:${p.edit.hashCode()}"

    fun cachedThumb(p: Page): Bitmap? = thumbs.get(thumbKey(p))

    /** The last picture shown for each page, kept while a new edit renders so tiles never blink. */
    private val lastShown = HashMap<String, Bitmap>()

    fun lastThumb(pageId: String): Bitmap? = synchronized(lastShown) { lastShown[pageId] }

    // Decoded, upright small originals by source: a filter or rotation change
    // re-runs only the cheap native steps, not the JPEG decode.
    private val bases = object : LruCache<String, ScanImage>(min(40L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: ScanImage) = value.pixels.size
    }

    private suspend fun base(key: String, maxPixels: Long): ScanImage? {
        val k = "$key@$maxPixels"
        bases.get(k)?.let { return it }
        return withContext(Dispatchers.IO) {
            Images.decode(storage.original(key), maxPixels, engine)?.image
        }?.also { bases.put(k, it) }
    }

    /** A finished page for the screen; null instead of closing the app when it cannot be drawn. */
    private fun draw(img: ScanImage, edit: PageEdit): Bitmap? = runCatching { engine.render(img, edit).toBitmap() }.getOrNull()

    suspend fun thumbnail(p: Page): Bitmap? = withContext(Dispatchers.Default) {
        thumbs.get(thumbKey(p))?.let { return@withContext it }
        renderSlots.withPermit {
            val img = base(p.sourceKey, 600_000L) ?: return@withPermit null
            val bmp = draw(img, p.edit) ?: return@withPermit null
            thumbs.put(thumbKey(p), bmp)
            synchronized(lastShown) { lastShown[p.id] = bmp }
            bmp
        }
    }

    // Large pictures for the page viewer; only a few are kept.
    private val previews = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun cachedPreview(p: Page): Bitmap? = previews.get(thumbKey(p))

    suspend fun preview(p: Page): Bitmap? = withContext(Dispatchers.Default) {
        previews.get(thumbKey(p))?.let { return@withContext it }
        renderSlots.withPermit {
            val img = base(p.sourceKey, 2_400_000L) ?: return@withPermit null
            draw(img, p.edit)?.also { previews.put(thumbKey(p), it) }
        }
    }

    /** A filtered look of one page, small, for the filter picker. */
    suspend fun filterSample(p: Page, filter: ScanFilter): Bitmap? = withContext(Dispatchers.Default) {
        val edit = p.edit.copy(filter = filter)
        val key = "sample:${p.sourceKey}:${edit.hashCode()}"
        thumbs.get(key)?.let { return@withContext it }
        renderSlots.withPermit {
            val img = base(p.sourceKey, 160_000L) ?: return@withPermit null
            draw(img, edit)?.also { thumbs.put(key, it) }
        }
    }

    /** Moves one page to [to] (drag and drop in the review grid). */
    fun movePage(from: Int, to: Int) {
        if (from == to || from !in 0 until document.size || to !in 0 until document.size) return
        mutate { move(from, to) }
    }

    /**
     * Reads the text of the selected pages (or all pages) in page order and
     * opens the Text screen. Runs entirely on the phone.
     */
    fun readText(onError: (String) -> Unit) {
        val ids = targets()
        val pages = document.pages.filter { it.id in ids }
        if (pages.isEmpty() || ocrLanguages.isEmpty()) return
        val app = getApplication<Application>()
        val lang = ocrLanguage
        bases.evictAll()  // room for full-size pages
        viewModelScope.launch {
            busyMessage = app.getString(R.string.reading_text, 0, pages.size)
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    ocr.open(lang).use { session ->
                        pages.mapIndexed { i, page ->
                            val original = Images.decode(storage.original(page.sourceKey), maxPixels, engine)?.image
                                ?: error("cannot read photo")
                            val text = session.read(engine.render(original, page.edit)).text
                            busyMessage = app.getString(R.string.reading_text, i + 1, pages.size)
                            text
                        }
                    }
                }
            }
            busyMessage = null
            result.onSuccess { texts ->
                recognizedText = texts.joinToString("\n\n").trim()
                if (screen != Screen.Text) go(Screen.Text)
            }.onFailure { onError(it.message ?: it.toString()) }
        }
    }

    fun saveTextToUri(text: String, uri: Uri, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { writeToUri(uri, text.byteInputStream()) }.isSuccess
            }
            onDone(ok)
        }
    }

    // Export -----------------------------------------------------------------

    fun export(title: String, size: PageSize, quality: Quality, searchable: Boolean, onDone: (File?) -> Unit) {
        val doc = document
        if (doc.size == 0) return
        doc.rename(title)
        bases.evictAll()  // room for full-size pages
        viewModelScope.launch {
            val app = getApplication<Application>()
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val session = if (searchable && ocrLanguages.isNotEmpty()) ocr.open(ocrLanguage) else null
                    session.use {
                        storage.saveDocument(title) { fd ->
                            engine.exportPages(
                                doc.pages,
                                // No title inside the PDF: it would keep the old name after a rename.
                                engine.openPdf(fd, jpegQuality = quality.jpeg),
                                loadOriginal = { key ->
                                    // Full quality, capped for memory.
                                    Images.decode(storage.original(key), maxPixels, engine)?.image ?: error("cannot read photo")
                                },
                                pageSize = size,
                                pageText = session?.let { s -> { image: ScanImage -> s.read(image).toTextBoxes() } },
                                onProgress = { done, total ->
                                    busyMessage = app.getString(R.string.exporting, done, total)
                                },
                            )
                        }
                    }
                }
            }
            busyMessage = null
            result.onSuccess { out ->
                dropPhotos()
                document = newDocument()
                selection.clear()
                clearCaches()
                revision++
                refreshLibrary()
                lastExport = out
                exportNotice = out
                cloud?.documentSaved(out)
                resetTo(Screen.Library)
                onDone(out)
            }.onFailure {
                onDone(null)
            }
        }
    }

    private fun newDocument(): ScanDocument {
        val name = SimpleDateFormat("'Scan' yyyy-MM-dd HH.mm", Locale.getDefault()).format(Date())
        return ScanDocument(name)
    }
}
