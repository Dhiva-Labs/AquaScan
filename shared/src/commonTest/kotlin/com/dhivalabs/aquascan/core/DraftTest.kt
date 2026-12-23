// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DraftTest {
    private val crop = Quad(Point(0.1f, 0.05f), Point(0.9f, 0.06f), Point(0.95f, 1f), Point(0f, 0.93f))
    private val doc = ScanDocument(
        "இயற்பியல் notes: part 1",
        listOf(
            Page("a", "one.jpg", PageEdit(crop, 1, ScanFilter.BLACK_WHITE)),
            Page("b", "two.jpg", PageEdit(null, 0, ScanFilter.ENHANCE)),
        ),
    )

    @Test
    fun roundTripKeepsTitleOrderAndEdits() {
        val back = assertNotNull(Draft.decode(Draft.encode(doc)))
        assertEquals(doc.title, back.title)
        assertEquals(doc.pages, back.pages)
        assertEquals(false, back.canUndo)
    }

    @Test
    fun titleCannotBreakTheFormat() {
        val d = ScanDocument("x\npage evil evil.jpg 0 ENHANCE -", listOf(Page("a", "one.jpg")))
        val back = assertNotNull(Draft.decode(Draft.encode(d)))
        assertEquals(listOf("a"), back.pages.map { it.id })
    }

    @Test
    fun pagesWithoutTheirPhotoAreLeftOut() {
        val back = assertNotNull(Draft.decode(Draft.encode(doc)) { it == "two.jpg" })
        assertEquals(listOf("b"), back.pages.map { it.id })
        assertNull(Draft.decode(Draft.encode(doc)) { false })
    }

    @Test
    fun damagedTextNeverThrows() {
        assertNull(Draft.decode(""))
        assertNull(Draft.decode("something else"))
        val good = Draft.encode(doc)
        // Cut off anywhere, as after a power loss.
        for (n in good.indices) Draft.decode(good.substring(0, n))
        val back = assertNotNull(Draft.decode(good + "page c three.jpg 9 ENHANCE -\npage d four.jpg 0 SEPIA -\npage"))
        assertEquals(listOf("a", "b"), back.pages.map { it.id })
    }

    @Test
    fun anEmptyDraftIsNotADamagedOne() {
        val empty = Draft.encode(ScanDocument("t"))
        assertNull(Draft.decode(empty))
        assertTrue(Draft.isDraft(empty))
        assertTrue(Draft.isDraft(Draft.encode(doc)))
        for (text in listOf("", "something else", "aquascan-draft 2\ntitle t")) assertFalse(Draft.isDraft(text), text)
    }

    @Test
    fun bentPagesAndCutOffPagesKeepTheirOutline() {
        // A corner outside the photo, where the page is cut off, must not cost the page.
        val shape = PageShape(List(4 * PageShape.POINTS) { Point(it / 68f - 0.12f, 1.07f - it / 90f) })
        val d = ScanDocument("t", listOf(Page("a", "one.jpg", PageEdit(shape.quad, 3, ScanFilter.ENHANCE, shape))))
        assertEquals(d.pages, assertNotNull(Draft.decode(Draft.encode(d))).pages)
    }

    @Test
    fun aDamagedOutlineShowsTheWholePhoto() {
        val head = "aquascan-draft 1\ntitle t\npage a one.jpg 0 ENHANCE "
        for (outline in listOf("1,2,NaN", "0,0,1,0,1,1,0", "0,0,1,0,1,1,0,x", "0,0,1,0,1,1,0,99")) {
            assertEquals(PageEdit(), assertNotNull(Draft.decode(head + outline)).pages.single().edit)
        }
        val flat = assertNotNull(Draft.decode(head + "0,0,1,0,1,1,0,1 0.5,0.5")).pages.single().edit
        assertEquals(PageEdit(crop = Quad.fullFrame(1, 1)), flat)
    }

    @Test
    fun readsPagesFromBeforeBentSheets() {
        val page = assertNotNull(Draft.decode("aquascan-draft 1\ntitle t\npage a one.jpg 2 GRAYSCALE 0,0,1,0,1,1,0,1")).pages.single()
        assertEquals(PageEdit(Quad.fullFrame(1, 1), 2, ScanFilter.GRAYSCALE), page.edit)
    }

    @Test
    fun photosThatAreNotPagesYetAreRemembered() {
        val text = Draft.encode(doc, listOf("three.jpg", "four.jpg"))
        assertEquals(listOf("three.jpg", "four.jpg"), Draft.arriving(text))
        assertEquals(doc.pages, assertNotNull(Draft.decode(text)).pages)
        val onlyPhotos = Draft.encode(ScanDocument("t"), listOf("three.jpg"))
        assertNull(Draft.decode(onlyPhotos))
        assertEquals(listOf("three.jpg"), Draft.arriving(onlyPhotos))
        assertEquals(emptyList(), Draft.arriving(""))
        assertEquals(emptyList(), Draft.arriving(Draft.encode(doc)))
    }

    @Test
    fun repeatedPageIdsAreMerged() {
        val text = "aquascan-draft 1\ntitle t\npage a one.jpg 0 ENHANCE -\npage a two.jpg 0 ENHANCE -\n"
        assertEquals(1, assertNotNull(Draft.decode(text)).size)
    }
}
