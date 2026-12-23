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
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.dhivalabs.aquascan.cloud.CloudSync
import com.dhivalabs.aquascan.cloud.createCloudSync
import com.dhivalabs.aquascan.core.Detection
import com.dhivalabs.aquascan.core.Draft
import com.dhivalabs.aquascan.core.NativeScanEngine
import com.dhivalabs.aquascan.core.Page
import com.dhivalabs.aquascan.core.PageEdit
import com.dhivalabs.aquascan.core.PageFinder
import com.dhivalabs.aquascan.core.PageSize
import com.dhivalabs.aquascan.core.ScanDocument
import com.dhivalabs.aquascan.core.ScanFilter
import com.dhivalabs.aquascan.core.ScanImage
import com.dhivalabs.aquascan.core.exportPages
import com.dhivalabs.aquascan.core.ocr.OcrLanguage
import com.dhivalabs.aquascan.data.Decoded
import com.dhivalabs.aquascan.data.Images
import com.dhivalabs.aquascan.data.Ocr
import com.dhivalabs.aquascan.data.Storage
import com.dhivalabs.aquascan.data.toBitmap
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject

sealed interface Screen {
    data object Library : Screen
    data object Camera : Screen
    data object Review : Screen
    data class Crop(val pageId: String) : Screen
    data class Page(val pageId: String) : Screen
    data object Text : Screen
    data object Settings : Screen
}

/** JPEG quality in the PDF, and what a pixel of a typical page then takes up (measured). */
enum class Quality(val jpeg: Int, val bytesPerPixel: Float) { SMALL(60, 0.11f), BALANCED(78, 0.145f), HIGH(90, 0.2f) }

/** The same for a black and white page, which is stored without JPEG. */
private const val BLACK_WHITE_BYTES_PER_PIXEL = 0.02f

/** A long job in progress. The UI shows it, blocks editing under it and offers to cancel it. */
data class Work(val kind: Kind, val done: Int, val total: Int, val cancelling: Boolean = false) {
    enum class Kind { IMPORT, EXPORT, READ_TEXT }
}

/** A saved PDF as the library shows it. Read from disk once, off the main thread. */
data class Doc(val file: File, val modified: Long, val size: Long) {
    val name: String = file.nameWithoutExtension
    /** Changes when the file does, so cached previews never go stale. */
    val key: String = "${file.path}:$modified:$size"
}

/** Text read from [pages], as kept on disk while the scan is not saved. The user changed that of the [corrected] ones. */
private class OpenText(val texts: List<String>, val pages: List<Page>, val lang: OcrLanguage, val corrected: Set<Page>) {
    fun encode(): String = JSONObject()
        .put("text", JSONArray(texts)).put("pages", Draft.encode(ScanDocument("", pages))).put("language", lang.code)
        .put("corrected", JSONArray(pages.indices.filter { pages[it] in corrected })).toString()

    companion object {
        fun decode(text: String): OpenText? = runCatching {
            val o = JSONObject(text)
            val texts = o.getJSONArray("text").let { a -> List(a.length()) { a.getString(it) } }
            val pages = Draft.decode(o.getString("pages"))?.pages.orEmpty()
            val lang = OcrLanguage.entries.first { it.code == o.getString("language") }
            val corrected = o.getJSONArray("corrected").let { a -> List(a.length()) { pages[a.getInt(it)] } }.toSet()
            OpenText(texts, pages, lang, corrected).takeIf { texts.size == pages.size }
        }.getOrNull()

        /** The text of scans that were joined, oldest first. Like their pages, see [joinPages]. */
        fun join(all: List<OpenText>): OpenText? = all.reduceOrNull { old, new ->
            val pages = joinPages(old.pages, new.pages)
            val text = old.pages.zip(old.texts).toMap() + new.pages.zip(new.texts)
            OpenText(pages.map { text.getValue(it) }, pages, new.lang, (old.corrected + new.corrected).filter { it in pages }.toSet())
        }
    }
}

/** Pages of an older scan, then those of a newer one. A page that is in both is as the newer one has it. */
private fun joinPages(old: List<Page>, new: List<Page>): List<Page> {
    val ids = new.map { it.id }.toSet()
    return old.filter { it.id !in ids } + new
}

/** Which pages to read, and in which language. */
class Reading(val lang: OcrLanguage, val pages: Set<String>)

/** A page whose photo cannot be decoded, met while saving or reading text. */
private class UnreadablePage(val page: Page) : Exception()

/** What a look inside a PDF gives the library: 0 pages when it cannot be read. */
class PdfInfo(val pages: Int, val thumb: Bitmap?)

class ScanViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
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
    val maxPixels: Long = run {
        val am = app.getSystemService(ActivityManager::class.java)
        val total = ActivityManager.MemoryInfo().also(am::getMemoryInfo).totalMem
        Images.saveMemory = am.isLowRamDevice || total < 4_500_000_000L
        val wanted = if (am.isLowRamDevice) 8_000_000L else if (Images.saveMemory) 13_300_000L else 17_000_000L
        min(wanted, Runtime.getRuntime().maxMemory() / 12)
    }

    // The page finder is optional: without it, pages are found by the classic edge search.
    private val loadFinder = viewModelScope.launch(Dispatchers.Default) {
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

    /** A sixteenth of the memory the phone allows the app: the unit the picture caches are sized in. */
    private val cacheUnit: Int = (Runtime.getRuntime().maxMemory() / 16).coerceAtMost(32L * 1024 * 1024).toInt()

    var screen by mutableStateOf<Screen>(Screen.Library)
        private set
    private val backStack = ArrayDeque<Screen>()

    /** Number of screens under the current one; Compose reads it to enable the back gesture. */
    private var stackDepth by mutableIntStateOf(0)
    val canGoBack: Boolean get() = stackDepth > 0
    val previousScreen: Screen? get() = if (stackDepth > 0) backStack.lastOrNull() else null

    /** The current screen and those under it. */
    val openScreens: List<Screen> get() = backStack + screen

    /** Set by a screen that handles back itself (e.g. to leave selection mode). */
    var consumesBack by mutableStateOf(false)

    var document = newDocument()
        private set

    /** Bumped after every change to [document], so Compose redraws. */
    var revision by mutableIntStateOf(0)
        private set

    val selection = mutableStateListOf<String>()

    /** Saved PDFs, newest first. */
    var documents by mutableStateOf<List<Doc>>(emptyList())
        private set

    /** False until the library and any unfinished scan have been read at start. */
    var ready by mutableStateOf(false)
        private set

    /** The long job in progress, if any. Only one runs at a time. */
    var work by mutableStateOf<Work?>(null)
        private set
    private var workJob: Job? = null

    /** Photos taken but not yet pages: their outline is still being found. */
    var pendingAdds by mutableIntStateOf(0)
        private set

    private val messageQueue = Channel<String>(Channel.BUFFERED)

    /** Short notes for the user, shown once by whichever screen is up. */
    val messages = messageQueue.receiveAsFlow()

    fun say(id: Int, vararg args: Any) {
        messageQueue.trySend(getApplication<Application>().getString(id, *args))
    }

    var lastExport by mutableStateOf<File?>(null)

    /** A document just saved, until the library has brought it into view. */
    var toShow by mutableStateOf<File?>(null)

    /** A document just saved, announced once on the library screen. */
    var exportNotice by mutableStateOf<File?>(null)

    // Rendered thumbnails keyed by page id + edit.
    private val thumbs = object : LruCache<String, Bitmap>(minOf(cacheUnit * 2, 24 * 1024 * 1024)) {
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

    fun resetSettings() {
        settings.resetAll()
        ocrLanguage = ocrLanguages.firstOrNull() ?: OcrLanguage.ENGLISH
        prefs.edit().remove("ocr_language").apply()
    }

    /** Text read from the pages last sent to the Text screen, one entry per page; the user may edit it. */
    val recognizedPages = mutableStateListOf<String>()
    /** The pages and language [recognizedPages] was read from: opening it again needs no second reading. */
    private var readFrom by mutableStateOf<Pair<List<Page>, OcrLanguage>?>(null)
    /** The language of that text. The chosen one can be another by now. */
    val textLanguage: OcrLanguage get() = readFrom?.second ?: ocrLanguage
    /** Pages of [readFrom] whose text the user changed, which reading them again would replace. */
    private var corrected by mutableStateOf<Set<Page>>(emptySet())
    val textEdited: Boolean get() = corrected.isNotEmpty()
    /** A reading that would replace the user's changes, until they agree to it. */
    var rereading by mutableStateOf<Reading?>(null)
        private set

    fun editText(index: Int, text: String) {
        recognizedPages[index] = text
        readFrom?.first?.getOrNull(index)?.let { corrected += it }
    }

    /** The user's answer when they were asked about [rereading]. */
    fun answerRereading(yes: Boolean) {
        val r = rereading ?: return
        rereading = null
        if (yes) readText(r.lang, r.pages, replaceChanges = true)
    }

    /** Another answer: shows the text as the user left it, though pages have changed since. */
    fun openTextAsItIs() {
        rereading = null
        if (recognizedPages.isNotEmpty()) go(Screen.Text)
    }

    /** Reads the pages whose text is open once more, in another language. When they are all gone, the ones there are. */
    fun readAgain(lang: OcrLanguage) {
        val open = readFrom?.first.orEmpty().map { it.id }.toSet()
        readText(lang, if (document.pages.any { it.id in open }) open else targets())
    }

    /** The text is open on screen: keeps it, with the user's changes, in case the system closes the app meanwhile. */
    fun keepText() {
        val (pages, lang) = readFrom ?: return
        store(OpenText(recognizedPages.toList(), pages, lang, corrected))
    }

    private fun store(text: OpenText?) {
        newText.set(NewText(text?.encode()))
        saveDraft()
    }

    val recognizedText: String get() = recognizedPages.filter { it.isNotBlank() }.joinToString("\n\n") { it.trim() }

    // Unfinished scan ----------------------------------------------------------

    // Writes outlive the screen: the last edit must reach the disk even while the app closes.
    private val disk = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val drafts = Channel<String?>(Channel.CONFLATED)
    /** Text for the disk, written together with the next draft. */
    private class NewText(val text: String?)
    private val newText = AtomicReference<NewText?>()
    /** What the scan on screen was joined from. */
    @Volatile private var joinedFrom = emptyList<File>()
    private val loaded = CompletableDeferred<Unit>()

    /**
     * Photos taken for this scan that are not pages yet, in the order they
     * came. The draft names them too, so none is lost when the app is closed
     * while their outline is still being found.
     */
    private val arriving = LinkedHashSet<String>()

    /** Keeps the scan in progress on disk, so it is still there if the system closes the app. */
    private fun saveDraft() {
        drafts.trySend(if (document.size == 0 && arriving.isEmpty()) null else Draft.encode(document, arriving))
    }

    /**
     * Writes one draft after the other. While that fails, most likely because
     * the phone is full, the user knows about it and the newest one is tried
     * again: closing the app now would lose what changed since the last one.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun writeDrafts() {
        for (first in drafts) {
            var draft = first
            var told = false
            while (!write(draft)) {
                if (!told) say(R.string.draft_not_kept)
                told = true
                val newer = select<ChannelResult<String?>?> {
                    drafts.onReceiveCatching { it }
                    onTimeout(DRAFT_RETRY_MS) { null }
                } ?: continue
                if (newer.isClosed) break
                draft = newer.getOrNull()
            }
        }
    }

    /** Writes the draft and any new text. Only when both are safe, what they were joined from is deleted. */
    private fun write(draft: String?): Boolean {
        val old = joinedFrom  // read first: it is set after the text
        val new = newText.get()
        val textKept = new == null || storage.writeOpenText(new.text)
        if (textKept) newText.compareAndSet(new, null)
        if (!storage.writeDraft(draft) || !textKept) return false
        old.forEach { it.delete() }
        if (old.isNotEmpty()) joinedFrom = emptyList()
        return true
    }

    /** Every photo of this scan, those of removed pages included: they are kept for Undo. */
    private val photos = HashSet<String>()

    /** The scan was saved or discarded. */
    private fun dropPhotos() {
        val names = photos.toList()
        photos.clear()
        disk.launch { storage.dropOriginals(names) }
    }

    private val memoryCallbacks = object : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) = Unit
        @Deprecated("Deprecated in Java") override fun onLowMemory() = clearCaches()
        override fun onTrimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) releaseLargePictures()
            if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) clearCaches()
        }
    }

    init {
        app.registerComponentCallbacks(memoryCallbacks)
        // Not the scope's own dispatcher, which can run all of this before the fields below are set.
        viewModelScope.launch(Dispatchers.Main) {
            val (docs, found) = withContext(Dispatchers.IO) { loadDocuments() to loadDrafts() }
            documents = docs
            found.scan?.let { scan ->
                document = scan
                scan.pages.mapTo(photos) { it.sourceKey }
            }
            found.text?.let { open ->
                recognizedPages.addAll(open.texts)
                readFrom = open.pages to open.lang
                corrected = open.corrected
            }
            restoreScreens()
            storage.inUse = true
            ready = true
            loaded.complete(Unit)
            arriving += found.arriving  // so that the first draft written names all of them
            found.arriving.forEach { addOriginal(storage.original(it)) }
            if (found.old.isNotEmpty()) {
                found.text?.let { newText.set(NewText(it.encode())) }
                joinedFrom = found.old
                saveDraft()
            }
            when {
                found.damaged && found.arriving.isNotEmpty() -> say(R.string.draft_damaged)
                found.putAside -> say(R.string.draft_put_aside)
                found.joined -> say(R.string.draft_joined)
            }
            // Whatever was stored while the secure storage did not work.
            val kept = photos + arriving
            if (kept.isNotEmpty()) disk.launch {
                storage.protectDrafts()
                for (name in kept) {
                    storage.protectOriginal(name)
                    yield()  // to a draft that waits to be written
                }
            }
        }
        disk.launch { writeDrafts() }
    }

    private class Found(
        val scan: ScanDocument?,
        val arriving: List<String>,
        val text: OpenText?,
        val old: List<File>,
        val putAside: Boolean,
        /** A draft was damaged; the photos left over from it are among [arriving]. */
        val damaged: Boolean,
        /** [scan] holds the pages of more than one unfinished scan. */
        val joined: Boolean,
    )

    /** The unfinished scan as it was left, with the pages of any older one that could not be opened until now. */
    private fun loadDrafts(): Found {
        val drafts = storage.readDrafts()
        val exists = { key: String -> storage.original(key).isFile }
        val scans = drafts.scans.mapNotNull { Draft.decode(it.draft, exists) }
        val scan = scans.lastOrNull()?.let { newest ->
            ScanDocument(newest.title, scans.map { it.pages }.reduce(::joinPages))
        }
        val known = scan?.pages.orEmpty().map { it.sourceKey }.toSet()
        var arriving = drafts.scans.flatMap { Draft.arriving(it.draft) }.distinct().filter { it !in known && exists(it) }
        if (!drafts.waiting) {
            val left = storage.leftovers(known + arriving)
            // Without its draft nobody can tell a page from a removed one, so all photos come back.
            if (drafts.damaged) arriving += left.map { it.name } else left.forEach { it.delete() }
        }
        val text = if (scan == null) null else OpenText.join(drafts.scans.mapNotNull { s -> s.text?.let { OpenText.decode(it) } })
        return Found(scan, arriving, text, drafts.old, drafts.putAside, drafts.damaged, scans.size > 1)
    }

    // Navigation -------------------------------------------------------------

    fun go(next: Screen) {
        if (next == screen) return  // a double tap
        backStack.addLast(screen)
        stackDepth = backStack.size
        screen = next
        rememberScreens()
    }

    // The way here is kept as short text in the saved state, so returning after
    // the system closed the app lands on the same page.
    private fun rememberScreens() {
        saved["screens"] = ArrayList((backStack + screen).map { it.route() })
    }

    private fun restoreScreens() {
        val routes = saved.get<ArrayList<String>>("screens") ?: return
        val pages = document.pages.map { it.id }.toSet()
        val restored = routes.mapNotNull { screenOf(it, pages) }
        if (restored.isEmpty() || restored.first() != Screen.Library) return
        backStack.clear()
        backStack.addAll(restored.dropLast(1))
        stackDepth = backStack.size
        screen = restored.last()
    }

    private fun Screen.route(): String = when (this) {
        Screen.Library -> "library"
        Screen.Camera -> "camera"
        Screen.Review -> "review"
        Screen.Settings -> "settings"
        Screen.Text -> "text"
        is Screen.Crop -> "crop:$pageId"
        is Screen.Page -> "page:$pageId"
    }

    /** Screens that cannot be rebuilt (text that was not kept, a page that is gone) are skipped. */
    private fun screenOf(route: String, pages: Set<String>): Screen? {
        val id = route.substringAfter(':', "")
        return when (route.substringBefore(':')) {
            "library" -> Screen.Library
            "camera" -> Screen.Camera
            "review" -> Screen.Review.takeIf { pages.isNotEmpty() }
            "settings" -> Screen.Settings
            "text" -> Screen.Text.takeIf { recognizedPages.isNotEmpty() }
            "crop" -> Screen.Crop(id).takeIf { id in pages }
            "page" -> Screen.Page(id).takeIf { id in pages }
            else -> null
        }
    }

    /** Returns false when there is nowhere to go back to (the activity should close). */
    fun back(): Boolean {
        val prev = backStack.removeLastOrNull() ?: return false
        stackDepth = backStack.size
        consumesBack = false
        screen = prev
        rememberScreens()
        return true
    }

    private fun resetTo(s: Screen) {
        backStack.clear()
        stackDepth = 0
        consumesBack = false
        screen = s
        rememberScreens()
    }

    /** Leaves the camera for the page review, without stacking a second review screen. */
    fun finishCamera() {
        if (screen != Screen.Camera) return  // a double tap
        if (backStack.lastOrNull() == Screen.Review) back() else {
            screen = Screen.Review
            rememberScreens()
        }
    }

    /** Pages of a scan that has not been saved yet. */
    val unfinishedPages: Int
        get() {
            revision  // read, so Compose follows changes to the document
            return document.size
        }

    /** Opens the camera on a new scan, or adds to the unfinished one. */
    fun startScan() {
        if (isUntouched()) document = newDocument()
        go(Screen.Camera)
    }

    /** Nothing is in the scan or on its way to it, so it can be replaced by one with a fresh name. */
    private fun isUntouched() = document.size == 0 && pendingAdds == 0

    /** Back to the unfinished scan. */
    fun continueScan() {
        if (document.size > 0) go(Screen.Review)
    }

    /** Throws the unfinished scan away, so the next pages start a new one. */
    fun startOver() = discard()

    // Library ----------------------------------------------------------------

    private fun loadDocuments(): List<Doc> =
        storage.listDocuments().map { Doc(it, it.lastModified(), it.length()) }

    fun refreshLibrary() {
        viewModelScope.launch { documents = withContext(Dispatchers.IO) { loadDocuments() } }
    }

    /** [docs] whose name matches [query], in the chosen order. */
    fun arrange(docs: List<Doc>, query: String, order: SortOrder): List<Doc> {
        val q = query.trim()
        val list = if (q.isEmpty()) docs else docs.filter { it.name.contains(q, ignoreCase = true) }
        return when (order) {
            SortOrder.NEWEST -> list.sortedByDescending { it.modified }
            SortOrder.OLDEST -> list.sortedBy { it.modified }
            SortOrder.NAME -> list.sortedBy { it.name.lowercase(Locale.getDefault()) }
            SortOrder.SIZE -> list.sortedByDescending { it.size }
        }
    }

    /** Hands a document to [use] if it can be opened; another app would fail without saying why. */
    fun withDocument(f: File, use: (File) -> Unit) {
        viewModelScope.launch {
            if (withContext(Dispatchers.IO) { storage.canOpen(f) }) use(f) else say(R.string.doc_locked)
        }
    }

    fun deleteDocument(f: File) {
        documents = documents.filter { it.file != f }
        if (lastExport == f) lastExport = null
        viewModelScope.launch {
            withContext(Dispatchers.IO) { storage.deleteDocument(f) }
            cloud?.forget(f)
            refreshLibrary()
        }
    }

    /** Renames a saved PDF. A taken name gets a number added. */
    fun renameDocument(f: File, title: String) {
        if (Storage.safeName(title) == f.nameWithoutExtension) return
        viewModelScope.launch {
            val renamed = withContext(Dispatchers.IO) { storage.renameDocument(f, title) }
            if (renamed == null) say(R.string.rename_failed) else {
                if (lastExport == f) lastExport = renamed
                cloud?.renamed(f, renamed)
            }
            refreshLibrary()
        }
    }

    // First-page previews of saved PDFs, rendered with the platform's PdfRenderer.
    private val pdfThumbs = object : LruCache<String, Bitmap>(minOf(cacheUnit, 12 * 1024 * 1024)) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pageCounts = LruCache<String, Int>(2000)

    // One file at a time, so documents scrolled past drop out of the queue
    // instead of holding up the ones on screen.
    private val pdfSlot = Semaphore(1)

    fun cachedPdfInfo(d: Doc): PdfInfo? = pageCounts.get(d.key)?.let { PdfInfo(it, pdfThumbs.get(d.key)) }

    /** Page count and first page of a saved PDF, read with one look at the file. */
    suspend fun pdfInfo(d: Doc, widthPx: Int = 360): PdfInfo {
        cachedPdfInfo(d)?.takeIf { it.thumb != null }?.let { return it }
        return pdfSlot.withPermit {
            withContext(Dispatchers.IO) {
                val info = runCatching {
                    storage.openPlain(d.file).use { fd ->
                        PdfRenderer(fd).use { r ->
                            if (r.pageCount == 0) PdfInfo(0, null) else r.openPage(0).use { page ->
                                val h = (widthPx.toFloat() * page.height / page.width).toInt().coerceIn(1, widthPx * 3)
                                val bmp = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
                                bmp.eraseColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                PdfInfo(r.pageCount, bmp)
                            }
                        }
                    }
                }.getOrElse { PdfInfo(0, null) }
                // A failure is not remembered: the phone may just be full, or its key store busy.
                if (info.pages > 0) pageCounts.put(d.key, info.pages)
                info.thumb?.let { pdfThumbs.put(d.key, it) }
                info
            }
        }
    }

    /** Copies a saved PDF to a place the user picked, and says how it went. */
    fun copyToUri(f: File, uri: Uri) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { writeToUri(uri) { storage.vault.input(f) } }.isSuccess }
            say(if (ok) R.string.saved_to_device else R.string.save_failed)
        }
    }

    /**
     * Replaces what is at [uri]. When it fails half way, a file made for this
     * is deleted again, and an older one gets its content back.
     */
    private fun writeToUri(uri: Uri, content: () -> InputStream) {
        val resolver = getApplication<Application>().contentResolver
        val size = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
        }.getOrNull()
        val before = storage.vault.scratchFile()
        try {
            // An old file that can be read but not kept, because the phone is full for example, is not replaced.
            val old = runCatching { resolver.openInputStream(uri) }.getOrNull()
            val kept = old?.use { copyUnlessEmpty(it, before) } ?: false
            var replacing = false
            try {
                // All of it is read once before anything is replaced: a document can be damaged further in.
                content().use { it.copyTo(NOWHERE) }
                replacing = true
                content().use { replaceAt(uri, it) }
            } catch (t: Throwable) {
                runCatching {
                    if (kept) { if (replacing) storage.vault.input(before).use { replaceAt(uri, it) } }
                    else if (size == 0L) DocumentsContract.deleteDocument(resolver, uri)
                }
                throw t
            }
        } finally {
            before.delete()
        }
    }

    /** Encrypted, into [file]. Needs no room on the phone for an empty one: that is a new file, maybe on a memory card. */
    private fun copyUnlessEmpty(from: InputStream, file: File): Boolean {
        val first = from.read()
        if (first < 0) return false
        storage.vault.output(file).use {
            it.write(first)
            from.copyTo(it)
        }
        return true
    }

    private fun replaceAt(uri: Uri, content: InputStream) {
        val resolver = getApplication<Application>().contentResolver
        // "wt" empties a file that is replaced; plain "w" may keep the end of
        // a longer old one. A few providers only know "w".
        val out = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: resolver.openFileDescriptor(uri, "w")?.let {
                runCatching { Os.ftruncate(it.fileDescriptor, 0) }  // impossible, and not needed, for a pipe
                ParcelFileDescriptor.AutoCloseOutputStream(it)
            } ?: throw IOException("cannot open the file")
        out.use {
            content.copyTo(it)
            // In shared storage Android first accepts more than fits, and drops it later. Only this tells.
            if (it is FileOutputStream) try {
                Os.fsync(it.fd)
            } catch (e: ErrnoException) {
                if (e.errno != OsConstants.EINVAL) throw e  // that one means a pipe to another app
            }
        }
    }

    // Building a scan ----------------------------------------------------------

    fun mutate(block: ScanDocument.() -> Unit) {
        document.block()
        // Undo and redo can take selected pages away.
        if (selection.isNotEmpty()) {
            val ids = document.pages.map { it.id }.toSet()
            selection.retainAll { it in ids }
        }
        revision++
        saveDraft()
    }

    /** Held while pages join the scan and while it is saved, so they keep their order and none slips in between. */
    private val addLock = Mutex()

    /** Goes up when a scan is discarded: photos still on their way to it go with it. */
    private var discards = 0

    /**
     * Adds a captured original. The page outline is found first (on a small
     * copy, off the main thread), so the auto crop is part of the page from the
     * start rather than an undoable step. Pages keep capture order. A photo
     * that comes in while the scan is being saved starts the next one.
     */
    fun addOriginal(file: File) {
        val before = discards
        pendingAdds++
        arriving += file.name
        saveDraft()
        viewModelScope.launch {
            try {
                addLock.withLock {
                    val page = if (before == discards) toPage(file, taken = true) else null
                    arriving -= file.name
                    if (page != null && before == discards) {
                        photos += file.name
                        mutate { append(page) }
                        storage.settled(file)
                    } else {
                        disk.launch { storage.dropOriginal(file) }
                        saveDraft()
                        if (before == discards) sayCaptureFailed()
                    }
                }
            } finally {
                pendingAdds--
            }
        }
    }

    fun sayCaptureFailed() = say(if (storage.isAlmostFull()) R.string.storage_full else R.string.capture_failed)

    /**
     * The page a stored photo makes; null when it cannot be read. A photo that
     * was [taken] here is kept even if looking at it failed, which may just be
     * a lack of memory.
     */
    private suspend fun toPage(file: File, taken: Boolean): Page? {
        loadFinder.join()  // a photo can be faster than the page finder right after a start
        val edit = withContext(Dispatchers.Default) {
            runCatching { autoEdit(file) }.getOrElse { if (taken) PageEdit(filter = settings.defaultFilter) else null }
        } ?: return null
        val encrypted = withContext(Dispatchers.IO) {
            storage.sync(file)
            storage.isEncrypted(file)
        }
        if (!encrypted && !toldPlain) {
            toldPlain = true
            say(R.string.photos_plain)
        }
        return Page(UUID.randomUUID().toString(), file.name, edit)
    }

    /** The user knows that the secure storage does not work right now. */
    private var toldPlain = false

    /** The page in an original, in relative coordinates, or null when none is visible. */
    suspend fun findPage(p: Page): Detection? = withContext(Dispatchers.Default) {
        runCatching {
            Images.decode(storage.original(p.sourceKey), 1_000_000L, engine)?.image?.let { engine.detect(it)?.toCrop(it.width, it.height) }
        }.getOrNull()
    }

    /** The whole photo behind a page, turned the way the page is, for adjusting the corners. */
    suspend fun cropPhoto(p: Page): Bitmap? = withContext(Dispatchers.Default) {
        orNull(p) {
            val img = Images.decode(storage.original(p.sourceKey), VIEW_PIXELS, engine)?.image ?: return@orNull null
            (if (p.edit.rotation == 0) img else engine.rotate(img, p.edit.rotation)).toBitmap()
        }
    }

    /**
     * The automatic edit for a new photo: page outline, and the quarter turns
     * that make the page upright (sideways or upside-down shots). Null when
     * the file is not a photo that can be read.
     */
    private fun autoEdit(file: File): PageEdit? {
        val filter = settings.defaultFilter
        val d = Images.decode(file, 1_000_000L, engine) ?: return null
        rememberSize(file.name, d)
        val img = d.image
        val found = runCatching { engine.detect(img)?.toCrop(img.width, img.height)?.takeUnless { it.fillsPhoto } }.getOrNull()
        val turns = if (!settings.autoRotate) 0 else runCatching {
            val page = found?.let { engine.warp(img, it.quad.toPixels(img.width, img.height)) } ?: img
            ocr.turnsToUpright(page)
        }.getOrDefault(0)
        return PageEdit(crop = found?.quad, rotation = turns, filter = filter, shape = found?.shape)
    }

    override fun onCleared() {
        getApplication<Application>().unregisterComponentCallbacks(memoryCallbacks)
        drafts.close()  // the last one is still written
        disk.launch { ocr.releaseOrientation() }
        engine.finder?.close()
        super.onCleared()
    }

    // Long jobs ------------------------------------------------------------------

    private fun startWork(kind: Work.Kind, total: Int, block: suspend CoroutineScope.() -> Unit) {
        if (work != null) return
        work = Work(kind, 0, total)
        workJob = viewModelScope.launch {
            try {
                loaded.await()
                block()
            } catch (e: CancellationException) {
                if (kind != Work.Kind.IMPORT) say(R.string.work_stopped)
                throw e
            } finally {
                work = null
            }
        }
    }

    private fun advance(done: Int) {
        work = work?.copy(done = done)
    }

    /** Stops the running job at the next page. Nothing half-done is kept, and the scan stays as it was. */
    fun cancelWork() {
        work = work?.copy(cancelling = true)
        workJob?.cancel()
    }

    /**
     * Adds photos picked by the user, all of them in one step at the end. Ones
     * that cannot be opened are skipped, and counted for the user.
     */
    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        startWork(Work.Kind.IMPORT, uris.size) {
            val files = ArrayList<File>()
            val pages = ArrayList<Page>()
            try {
                for ((i, uri) in uris.withIndex()) {
                    val file = storage.newOriginal().also { files += it }
                    if (copyPhoto(uri, file)) toPage(file, taken = false)?.let { pages += it }
                    advance(i + 1)
                }
                addLock.withLock {
                    if (pages.isEmpty()) return@withLock
                    if (screen == Screen.Library && isUntouched()) document = newDocument()
                    pages.mapTo(photos) { it.sourceKey }
                    // The first pages of a scan are its start, not a change to undo.
                    mutate { if (size == 0) pages.forEach { append(it) } else addAll(pages) }
                }
            } finally {
                val kept = pages.map { it.sourceKey }.filter { it in photos }.toSet()
                val (settled, unwanted) = files.partition { it.name in kept }
                settled.forEach { storage.settled(it) }
                if (unwanted.isNotEmpty()) disk.launch { unwanted.forEach { storage.dropOriginal(it) } }
            }
            val failed = uris.size - pages.size
            when {
                failed == 0 -> Unit
                storage.isAlmostFull() -> say(R.string.storage_full)
                failed == uris.size -> say(R.string.import_none)
                else -> say(R.string.import_some, failed, uris.size)
            }
            if (failed < uris.size) if (screen == Screen.Camera) finishCamera() else go(Screen.Review)
        }
    }

    // Another app hands over the photos, and may take as long as it likes, for instance to download one.
    private val copies = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Copies a picked photo. A cancel does not wait for the app it comes from: the copy ends, and is deleted, whenever that one answers. */
    private suspend fun copyPhoto(uri: Uri, to: File): Boolean {
        val copy = copies.async {
            runCatching {
                val input = getApplication<Application>().contentResolver.openInputStream(uri) ?: throw IOException("cannot open the photo")
                input.use { src ->
                    ensureActive()
                    storage.vault.output(to).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var size = 0L
                        while (true) {
                            val n = src.read(buffer)
                            if (n < 0) break
                            ensureActive()
                            size += n
                            if (size > MAX_PHOTO_BYTES) throw IOException("too large for a photo")
                            out.write(buffer, 0, n)
                        }
                    }
                }
            }.isSuccess
        }
        try {
            return copy.await()
        } catch (e: CancellationException) {
            copy.cancel()
            copy.invokeOnCompletion { storage.dropOriginal(to) }
            throw e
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
        val ids = selection.toSet()
        mutate { duplicateAll(ids) { UUID.randomUUID().toString() } }
    }

    fun discardScan() {
        discard()
        resetTo(Screen.Library)
    }

    /** Forgets the scan in progress, photos still on their way to it included. */
    private fun discard() {
        discards++
        arriving.clear()
        closeScan()
    }

    /** Ends the scan in progress and deletes its photos, including those of pages removed earlier. */
    private fun closeScan() {
        document = newDocument()
        selection.clear()
        unreadable.clear()
        recognizedPages.clear()
        readFrom = null
        corrected = emptySet()
        rereading = null
        clearCaches()
        revision++
        store(null)
        dropPhotos()
    }

    // Rendering --------------------------------------------------------------

    private fun clearCaches() {
        thumbs.evictAll()
        releaseLargePictures()
        synchronized(lastShown) { lastShown.clear() }
    }

    /** Frees what only makes viewing faster, before memory-hungry work or in the background. */
    private fun releaseLargePictures() {
        bases.evictAll()
        previews.evictAll()
    }

    /** Pages whose photo cannot be decoded, e.g. a damaged file. Shown as such instead of loading forever. */
    val unreadable = mutableStateListOf<String>()

    /** Runs a decode or render; a failure marks the page as unreadable instead of ending the app. */
    private suspend fun orNull(p: Page, block: suspend () -> Bitmap?): Bitmap? {
        val bmp = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        if (bmp == null) withContext(Dispatchers.Main) { markUnreadable(p) }
        return bmp
    }

    private fun markUnreadable(p: Page) {
        if (p.id !in unreadable) unreadable.add(p.id)
    }

    fun thumbKey(p: Page) = "${p.id}:${p.sourceKey}:${p.edit.hashCode()}"

    fun cachedThumb(p: Page): Bitmap? = thumbs.get(thumbKey(p))

    /**
     * Which picture each page showed last, so a tile keeps it while a new edit
     * renders. Only the key: the cache alone owns the pictures.
     */
    private val lastShown = HashMap<String, String>()

    fun lastThumb(pageId: String): Bitmap? = synchronized(lastShown) { lastShown[pageId] }?.let { thumbs.get(it) }

    // Decoded, upright small originals by source: a filter or rotation change
    // re-runs only the cheap native steps, not the JPEG decode.
    private val bases = object : LruCache<String, ScanImage>(minOf(cacheUnit * 2, 40 * 1024 * 1024)) {
        override fun sizeOf(key: String, value: ScanImage) = value.pixels.size
    }

    private suspend fun base(key: String, maxPixels: Long): ScanImage? {
        val k = "$key@$maxPixels"
        bases.get(k)?.let { return it }
        return withContext(Dispatchers.IO) {
            Images.decode(storage.original(key), maxPixels, engine)?.also { rememberSize(key, it) }?.image
        }?.also { bases.put(k, it) }
    }


    suspend fun thumbnail(p: Page): Bitmap? = withContext(Dispatchers.Default) {
        thumbs.get(thumbKey(p))?.let { return@withContext it }
        renderSlots.withPermit {
            orNull(p) {
                base(p.sourceKey, 600_000L)?.let { engine.render(it, p.edit).toBitmap() }?.also {
                    thumbs.put(thumbKey(p), it)
                    synchronized(lastShown) { lastShown[p.id] = thumbKey(p) }
                }
            }
        }
    }

    // Large pictures for the page viewer; only a few are kept.
    private val previews = object : LruCache<String, Bitmap>(minOf(cacheUnit * 3, 48 * 1024 * 1024)) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun cachedPreview(p: Page): Bitmap? = previews.get(thumbKey(p))

    suspend fun preview(p: Page): Bitmap? = withContext(Dispatchers.Default) {
        previews.get(thumbKey(p))?.let { return@withContext it }
        renderSlots.withPermit {
            orNull(p) {
                base(p.sourceKey, VIEW_PIXELS)?.let { engine.render(it, p.edit).toBitmap() }?.also { previews.put(thumbKey(p), it) }
            }
        }
    }

    /** A filtered look of one page, small, for the filter picker. */
    suspend fun filterSample(p: Page, filter: ScanFilter): Bitmap? = withContext(Dispatchers.Default) {
        val edit = p.edit.copy(filter = filter)
        val key = "sample:${p.sourceKey}:${edit.hashCode()}"
        thumbs.get(key)?.let { return@withContext it }
        renderSlots.withPermit {
            orNull(p) {
                base(p.sourceKey, 160_000L)?.let { engine.render(it, edit).toBitmap() }?.also { thumbs.put(key, it) }
            }
        }
    }

    /** Moves one page to [to] (drag and drop in the review grid). */
    fun movePage(from: Int, to: Int) {
        if (from == to || from !in 0 until document.size || to !in 0 until document.size) return
        mutate { move(from, to) }
    }

    /** Pixels in each photo, noted whenever one is opened. */
    private val photoPixels = ConcurrentHashMap<String, Long>()

    private fun rememberSize(key: String, d: Decoded) {
        photoPixels[key] = d.fullWidth.toLong() * d.fullHeight
    }

    /** Roughly how large the PDF will be, from the pixels that go into it. */
    fun estimatedBytes(quality: Quality): Long = document.pages.sumOf { p ->
        var pixels = photoPixels[p.sourceKey] ?: 12_000_000L
        while (pixels > maxPixels) pixels /= 4  // halved in width and height, see Images.decode
        val each = if (p.edit.filter == ScanFilter.BLACK_WHITE) BLACK_WHITE_BYTES_PER_PIXEL else quality.bytesPerPixel
        (pixels * (p.edit.crop?.area() ?: 1f) * each).toLong()
    }

    /** A page's photo at working quality, capped for memory. */
    private fun fullSize(page: Page): ScanImage =
        runCatching { Images.decode(storage.original(page.sourceKey), maxPixels, engine)?.image }
            .getOrElse { if (it is OutOfMemoryError) throw it else null } ?: throw UnreadablePage(page)

    /** Names the page that stopped a job, if a damaged photo did. */
    private fun explainUnreadable(e: Throwable): Boolean {
        val page = (e as? UnreadablePage)?.page ?: return false
        markUnreadable(page)
        say(R.string.page_unreadable, document.pages.indexOfFirst { it.id == page.id } + 1)
        return true
    }

    /**
     * Reads the text of the selected pages (or all pages) in page order and
     * opens the Text screen. Runs entirely on the phone. Pages that were just
     * read open at once, with the user's changes to the text. When some of
     * those changes would be lost, the user is asked first (see [rereading]).
     */
    fun readText(lang: OcrLanguage = ocrLanguage, ids: Set<String> = targets(), replaceChanges: Boolean = false) {
        val pages = document.pages.filter { it.id in ids }
        if (pages.isEmpty() || ocrLanguages.isEmpty()) return
        val (oldPages, oldLang) = readFrom ?: (emptyList<Page>() to lang)
        if (oldPages == pages && oldLang == lang) {
            go(Screen.Text)
            return
        }
        // Pages that are as they were keep their text, with the user's changes to it.
        val known = if (oldLang == lang) oldPages.zip(recognizedPages).toMap() else emptyMap()
        val kept = corrected.filter { it in known && it in pages }.toSet()
        if (kept.size < corrected.size && !replaceChanges) {
            rereading = Reading(lang, ids)
            return
        }
        startWork(Work.Kind.READ_TEXT, pages.size) {
            releaseLargePictures()
            val texts = try {
                withContext(Dispatchers.Default) {
                    ocr.open(lang).use { session ->
                        pages.mapIndexed { i, page ->
                            ensureActive()
                            (known[page] ?: session.read(engine.render(fullSize(page), page.edit)).text.trim()).also { advance(i + 1) }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!explainUnreadable(e)) say(R.string.read_text_failed)
                return@startWork
            }
            recognizedPages.clear()
            recognizedPages.addAll(texts)
            readFrom = pages to lang
            corrected = kept
            // Only now: after a cancel the choice still matches the text on screen.
            if (lang != ocrLanguage) chooseOcrLanguage(lang)
            if (screen != Screen.Text) go(Screen.Text)
        }
    }

    fun saveTextToUri(text: String, uri: Uri, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { writeToUri(uri) { text.byteInputStream() } }.isSuccess
            }
            onDone(ok)
        }
    }

    // Export -----------------------------------------------------------------

    /**
     * Saves the scan as a PDF. Exactly the pages present now go into it, and
     * only once the file is complete are the photos behind them deleted.
     */
    fun export(title: String, size: PageSize, quality: Quality, searchable: Boolean) {
        if (document.size == 0 || pendingAdds > 0 || work != null) return
        // Kept with the scan, so it does not have to be typed again if saving fails.
        if (title.isNotBlank() && title != document.title) mutate { rename(title) }
        val pages = document.pages
        startWork(Work.Kind.EXPORT, pages.size) {
            addLock.withLock {
                val saved = writePdf(title, pages, size, quality, searchable) ?: return@withLock
                withContext(NonCancellable) {
                    val docs = withContext(Dispatchers.IO) { loadDocuments() }
                    closeScan()
                    resetTo(Screen.Library)
                    documents = docs
                    lastExport = saved
                    toShow = saved
                    exportNotice = saved
                    cloud?.documentSaved(saved)
                }
            }
        }
    }

    /** The finished document, or null when it could not be saved (the user has been told why). */
    private suspend fun writePdf(title: String, pages: List<Page>, size: PageSize, quality: Quality, searchable: Boolean): File? {
        releaseLargePictures()
        // Cancelling is checked between steps, by hand: once the document
        // has its name it counts as saved, and a late cancel changes nothing.
        val job = currentCoroutineContext().job
        var saved: File? = null
        try {
            withContext(Dispatchers.Default + NonCancellable) {
                val session = if (searchable && ocrLanguages.isNotEmpty()) ocr.open(ocrLanguage) else null
                session.use {
                    saved = storage.saveDocument(title, ensureWanted = { job.ensureActive() }) { fd ->
                        engine.exportPages(
                            pages,
                            // No title inside the PDF: it would keep the old name after a rename.
                            engine.openPdf(fd, jpegQuality = quality.jpeg),
                            loadOriginal = { key ->
                                job.ensureActive()
                                fullSize(pages.first { it.sourceKey == key })
                            },
                            pageSize = size,
                            pageText = session?.let { s ->
                                { image: ScanImage ->
                                    job.ensureActive()
                                    s.read(image).toTextBoxes()
                                }
                            },
                            onProgress = { done, _ ->
                                advance(done)
                                job.ensureActive()
                            },
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            if (saved == null) throw e
        } catch (e: Throwable) {
            if (!explainUnreadable(e)) say(if (storage.isAlmostFull()) R.string.storage_full else R.string.export_failed)
        }
        return saved
    }

    private fun newDocument(): ScanDocument {
        val day = SimpleDateFormat("d MMM HH.mm", Locale.getDefault()).format(Date())
        return ScanDocument(getApplication<Application>().getString(R.string.scan_name, day))
    }

    private companion object {
        /**
         * Largest picture for viewing a page and moving its corners. Photos
         * are halved until they fit, so this is a little more than half the
         * width and height of a 13 million pixel one.
         */
        const val VIEW_PIXELS = 3_300_000L

        /** More than any photo takes up; whatever is larger would only fill the phone. */
        const val MAX_PHOTO_BYTES = 200L * 1024 * 1024

        const val DRAFT_RETRY_MS = 5_000L

        /** Takes everything and keeps nothing. */
        val NOWHERE = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) = Unit
        }
    }
}
