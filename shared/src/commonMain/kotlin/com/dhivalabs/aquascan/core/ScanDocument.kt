// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core

/**
 * How to turn an original capture into the finished page. Edits are a recipe,
 * never baked into the original, so any page can be re-cropped or re-filtered
 * later without quality loss.
 */
data class PageEdit(
    /** Page corners relative to the original (0..1), or null for the whole photo. */
    val crop: Quad? = null,
    /** Clockwise quarter turns, normalised to 0..3. */
    val rotation: Int = 0,
    val filter: ScanFilter = ScanFilter.ENHANCE,
    /**
     * Curved sides of a bent page, relative like [crop], whose corners they
     * share. Null for a flat page.
     */
    val shape: PageShape? = null,
) {
    fun rotatedBy(quarterTurns: Int) = copy(rotation = ((rotation + quarterTurns) % 4 + 4) % 4)
}

/** One page: [sourceKey] names the stored original capture (e.g. an encrypted file id). */
data class Page(val id: String, val sourceKey: String, val edit: PageEdit = PageEdit())

/**
 * An ordered set of pages with undo and redo. Pages hold only keys and
 * small edit recipes, so a 500-page document costs kilobytes, not images.
 */
class ScanDocument(
    title: String,
    pages: List<Page> = emptyList(),
    private val maxUndo: Int = 100,
) {
    private data class State(val title: String, val pages: List<Page>)

    private var state = State(title, pages.toList())
    private val undoStack = ArrayDeque<State>()
    private val redoStack = ArrayDeque<State>()

    init {
        requireUniqueIds(state.pages)
    }

    val title: String get() = state.title
    val pages: List<Page> get() = state.pages
    val size: Int get() = state.pages.size
    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun page(id: String): Page = state.pages.firstOrNull { it.id == id } ?: throw NoSuchElementException("page $id")

    fun rename(newTitle: String) = commit(state.copy(title = newTitle))

    fun add(page: Page) = insert(state.pages.size, page)

    fun insert(index: Int, page: Page) {
        require(index in 0..state.pages.size) { "index $index out of range" }
        require(state.pages.none { it.id == page.id }) { "duplicate page id ${page.id}" }
        commit(state.copy(pages = state.pages.toMutableList().apply { add(index, page) }))
    }

    /**
     * Adds a page that has just arrived from the camera. This is no undo step: the
     * page joins every remembered state, so neither Undo nor Redo takes away a
     * page that nobody removed.
     */
    fun append(page: Page) {
        val states = undoStack + redoStack + state
        require(states.none { s -> s.pages.any { it.id == page.id } }) { "duplicate page id ${page.id}" }
        fun State.withPage() = copy(pages = pages + page)
        state = state.withPage()
        for (stack in listOf(undoStack, redoStack)) for (i in stack.indices) stack[i] = stack[i].withPage()
    }

    /** Adds several pages at the end as one undo step. */
    fun addAll(pages: List<Page>) {
        val list = state.pages + pages
        requireUniqueIds(list)
        commit(state.copy(pages = list))
    }

    /** Moves the page at [from] so that it ends up at index [to] (drag to reorder). */
    fun move(from: Int, to: Int) {
        val n = state.pages.size
        require(from in 0 until n && to in 0 until n) { "move $from -> $to out of range" }
        if (from == to) return
        val list = state.pages.toMutableList()
        val p = list.removeAt(from)
        list.add(to, p)
        commit(state.copy(pages = list))
    }

    /** Moves several pages, keeping their relative order, to start at [to] (multi-select drag). */
    fun moveAll(ids: Set<String>, to: Int) {
        val moving = state.pages.filter { it.id in ids }
        if (moving.isEmpty()) return
        val rest = state.pages.filter { it.id !in ids }
        require(to in 0..rest.size) { "target $to out of range" }
        commit(state.copy(pages = rest.subList(0, to) + moving + rest.subList(to, rest.size)))
    }

    fun remove(ids: Set<String>) {
        if (state.pages.none { it.id in ids }) return
        commit(state.copy(pages = state.pages.filter { it.id !in ids }))
    }

    /** Inserts a copy of page [id] right after it, sharing the same original. */
    fun duplicate(id: String, newId: String) {
        val index = state.pages.indexOfFirst { it.id == id }
        require(index >= 0) { "no page $id" }
        insert(index + 1, state.pages[index].copy(id = newId))
    }

    /** Copies every page in [ids], each copy right after its original, as one undo step. */
    fun duplicateAll(ids: Set<String>, newId: () -> String) {
        val list = state.pages.flatMap { if (it.id in ids) listOf(it, it.copy(id = newId())) else listOf(it) }
        requireUniqueIds(list)
        commit(state.copy(pages = list))
    }

    /** Batch edit: applies [transform] to every selected page as one undo step. */
    fun edit(ids: Set<String>, transform: (PageEdit) -> PageEdit) {
        var changed = false
        val list = state.pages.map { p ->
            if (p.id in ids) {
                val e = transform(p.edit)
                if (e != p.edit) changed = true
                p.copy(edit = e)
            } else {
                p
            }
        }
        if (changed) commit(state.copy(pages = list))
    }

    fun rotate(ids: Set<String>, quarterTurns: Int) = edit(ids) { it.rotatedBy(quarterTurns) }

    fun setFilter(ids: Set<String>, filter: ScanFilter) = edit(ids) { it.copy(filter = filter) }

    /** Sets the page outline. Corners placed by hand make a flat page unless [shape] goes with them. */
    fun setCrop(id: String, crop: Quad?, shape: PageShape? = null) = edit(setOf(id)) { it.copy(crop = crop, shape = shape) }

    /** Reverses page order (useful after scanning a stack back to front). */
    fun reverse() {
        if (state.pages.size > 1) commit(state.copy(pages = state.pages.reversed()))
    }

    fun undo(): Boolean {
        val prev = undoStack.removeLastOrNull() ?: return false
        redoStack.addLast(state)
        state = prev
        return true
    }

    fun redo(): Boolean {
        val next = redoStack.removeLastOrNull() ?: return false
        undoStack.addLast(state)
        state = next
        return true
    }

    private fun commit(next: State) {
        if (next == state) return
        undoStack.addLast(state)
        while (undoStack.size > maxUndo) undoStack.removeFirst()
        redoStack.clear()
        state = next
    }

    private fun requireUniqueIds(list: List<Page>) {
        val ids = HashSet<String>()
        for (p in list) require(ids.add(p.id)) { "duplicate page id ${p.id}" }
    }
}
