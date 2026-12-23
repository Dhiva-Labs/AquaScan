// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core

/**
 * Text form of a scan in progress, so it survives the app being closed by the
 * system. Only the recipe is written (names of the originals and the edits);
 * undo history is not. One line per page:
 *
 *     aquascan-draft 1
 *     title Physics notes
 *     page <id> <sourceKey> <rotation> <filter> <crop> <shape>
 *     photo <sourceKey>    a photo that is stored but not a page yet
 *
 * The crop is 8 numbers with commas between them, the shape of a bent page 136;
 * "-" stands for none.
 */
object Draft {
    private const val HEADER = "aquascan-draft 1"

    fun encode(document: ScanDocument, arriving: Collection<String> = emptyList()): String = buildString {
        append(HEADER).append('\n')
        append("title ").append(document.title.map { if (it.isISOControl()) ' ' else it }.joinToString("")).append('\n')
        for (p in document.pages) {
            append("page ").append(p.id).append(' ').append(p.sourceKey).append(' ')
            append(p.edit.rotation).append(' ').append(p.edit.filter.name).append(' ')
            append(p.edit.crop?.toArray()?.joinToString(",") ?: "-").append(' ')
            append(p.edit.shape?.toArray()?.joinToString(",") ?: "-").append('\n')
        }
        for (key in arriving) append("photo ").append(key).append('\n')
    }

    /** Whether [text] is a draft at all, in the form this version writes. */
    fun isDraft(text: String): Boolean = text.lineSequence().first() == HEADER

    /**
     * Reads what [encode] wrote. Pages whose line is damaged or whose original
     * [exists] no longer are left out, so one bad page never costs the rest. A
     * page whose outline is damaged shows the whole photo.
     * Null when this is not a draft or no page is left.
     */
    fun decode(text: String, exists: (sourceKey: String) -> Boolean = { true }): ScanDocument? {
        if (!isDraft(text)) return null
        var title = ""
        val pages = LinkedHashMap<String, Page>()
        for (line in text.lineSequence()) {
            if (line.startsWith("title ")) title = line.removePrefix("title ")
            else if (line.startsWith("page ")) readPage(line)?.takeIf { exists(it.sourceKey) }?.let { pages[it.id] = it }
        }
        return if (pages.isEmpty()) null else ScanDocument(title, pages.values.toList())
    }

    /** The photos that were stored but had not become pages when the draft was written. */
    fun arriving(text: String): List<String> =
        if (!isDraft(text)) emptyList()
        else text.lineSequence().filter { it.startsWith("photo ") }.map { it.removePrefix("photo ") }.filter { it.isNotEmpty() }.distinct().toList()

    private fun readPage(line: String): Page? {
        val f = line.split(' ')
        if (f.size !in 6..7 || f[1].isEmpty() || f[2].isEmpty()) return null
        val rotation = f[3].toIntOrNull()?.takeIf { it in 0..3 } ?: return null
        val filter = ScanFilter.entries.firstOrNull { it.name == f[4] } ?: return null
        val crop = numbers(f[5], 8)?.let { Quad.fromArray(it) }
        val shape = if (crop == null) null else numbers(f.getOrElse(6) { "-" }, 8 * PageShape.POINTS)?.let { v ->
            PageShape(List(v.size / 2) { Point(v[2 * it], v[2 * it + 1]) })
        }
        return Page(f[1], f[2], PageEdit(crop, rotation, filter, shape))
    }

    /** [count] positions in a photo. They may lie outside it, where a page is cut off. */
    private fun numbers(text: String, count: Int): FloatArray? {
        val v = text.split(',').map { it.toFloatOrNull()?.takeIf { x -> x in -4f..5f } ?: return null }
        return if (v.size == count) v.toFloatArray() else null
    }
}
