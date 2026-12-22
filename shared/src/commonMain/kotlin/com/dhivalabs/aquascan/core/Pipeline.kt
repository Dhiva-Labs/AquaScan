// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core

/**
 * Applies a page's edit recipe to its original capture: crop, rotate, filter.
 * The crop is relative (0..1), so any decoded size of the original works.
 */
fun ScanEngine.render(original: ScanImage, edit: PageEdit): ScanImage {
    var img = edit.crop?.let { warp(original, it.toPixels(original.width, original.height)) } ?: original
    if (edit.rotation != 0) img = rotate(img, edit.rotation)
    if (edit.filter != ScanFilter.ORIGINAL) img = filter(img, edit.filter)
    return img
}

/**
 * Live preview detection: runs on a small copy of the frame (fast, little
 * memory) and maps the result back to full-size coordinates.
 */
fun ScanEngine.detectOnPreview(frame: ScanImage, previewSize: Int = 480): Detection? {
    val small = if (maxOf(frame.width, frame.height) > previewSize) resizeToMax(frame, previewSize) else frame
    val d = detect(small) ?: return null
    if (small === frame) return d
    val sx = frame.width.toFloat() / small.width
    val sy = frame.height.toFloat() / small.height
    return d.copy(quad = d.quad.scaled(sx, sy))
}

/**
 * Writes [pages] to [pdf] one at a time and closes it: each original is
 * loaded, rendered, written and released before the next, so memory stays at
 * about one page however long the document is.
 */
fun ScanEngine.exportPages(
    pages: List<Page>,
    pdf: PdfSink,
    loadOriginal: (sourceKey: String) -> ScanImage,
    pageSize: PageSize = PageSize.A4,
    /** When set, reads each rendered page (OCR) and adds a searchable text layer. */
    pageText: ((ScanImage) -> List<TextBox>)? = null,
    onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
) {
    pdf.use {
        require(pages.isNotEmpty()) { "document has no pages" }
        pages.forEachIndexed { i, page ->
            val image = render(loadOriginal(page.sourceKey), page.edit)
            pdf.addPage(image, pageSize, pageText?.invoke(image) ?: emptyList())
            onProgress(i + 1, pages.size)
        }
    }
}

/** Exports [document] to a PDF at [path]; see [exportPages]. */
fun ScanEngine.exportPdf(
    document: ScanDocument,
    path: String,
    loadOriginal: (sourceKey: String) -> ScanImage,
    pageSize: PageSize = PageSize.A4,
    jpegQuality: Int = 80,
    pageText: ((ScanImage) -> List<TextBox>)? = null,
    onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
) {
    val pages = document.pages
    require(pages.isNotEmpty()) { "document has no pages" }
    exportPages(pages, openPdf(path, document.title, jpegQuality), loadOriginal, pageSize, pageText, onProgress)
}
