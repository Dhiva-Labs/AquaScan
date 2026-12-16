package com.dhivalabs.aquascan.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScanDocumentTest {
    private fun doc(n: Int) = ScanDocument("Notes", (1..n).map { Page("p$it", "src$it") })
    private fun ScanDocument.ids() = pages.joinToString(",") { it.id }

    @Test
    fun reorderDeleteDuplicate() {
        val d = doc(4)
        d.move(0, 3)
        assertEquals("p2,p3,p4,p1", d.ids())
        d.remove(setOf("p3"))
        assertEquals("p2,p4,p1", d.ids())
        d.duplicate("p4", "p4b")
        assertEquals("p2,p4,p4b,p1", d.ids())
        assertEquals("src4", d.page("p4b").sourceKey)
    }

    @Test
    fun moveSelectionKeepsOrder() {
        val d = doc(6)
        d.moveAll(setOf("p5", "p2"), 0)
        assertEquals("p2,p5,p1,p3,p4,p6", d.ids())
        d.moveAll(setOf("p2", "p5"), 4)
        assertEquals("p1,p3,p4,p6,p2,p5", d.ids())
    }

    @Test
    fun batchEditIsOneUndoStep() {
        val d = doc(3)
        d.setFilter(setOf("p1", "p3"), ScanFilter.BLACK_WHITE)
        d.rotate(setOf("p1", "p2", "p3"), -1)
        assertEquals(ScanFilter.BLACK_WHITE, d.page("p3").edit.filter)
        assertEquals(ScanFilter.ENHANCE, d.page("p2").edit.filter)
        assertEquals(3, d.page("p2").edit.rotation)

        assertTrue(d.undo())  // rotation of all three pages undone at once
        assertEquals(0, d.page("p2").edit.rotation)
        assertEquals(ScanFilter.BLACK_WHITE, d.page("p1").edit.filter)
        assertTrue(d.undo())
        assertEquals(ScanFilter.ENHANCE, d.page("p1").edit.filter)
        assertFalse(d.undo())

        assertTrue(d.redo())
        assertTrue(d.redo())
        assertEquals(3, d.page("p1").edit.rotation)
        assertFalse(d.redo())
    }

    @Test
    fun newChangeClearsRedo() {
        val d = doc(2)
        d.reverse()
        d.undo()
        assertTrue(d.canRedo)
        d.rename("Physics")
        assertFalse(d.canRedo)
        assertEquals("Physics", d.title)
    }

    @Test
    fun noOpChangesAreNotRecorded() {
        val d = doc(2)
        d.setFilter(setOf("p1"), ScanFilter.ENHANCE)  // already the default
        d.move(1, 1)
        d.remove(setOf("missing"))
        assertFalse(d.canUndo)
    }

    @Test
    fun undoHistoryIsBounded() {
        val d = ScanDocument("t", listOf(Page("a", "s")), maxUndo = 5)
        repeat(20) { d.rotate(setOf("a"), 1) }
        var steps = 0
        while (d.undo()) steps++
        assertEquals(5, steps)
    }

    @Test
    fun rejectsDuplicateIds() {
        assertFailsWith<IllegalArgumentException> { ScanDocument("t", listOf(Page("a", "s"), Page("a", "t"))) }
        val d = doc(1)
        assertFailsWith<IllegalArgumentException> { d.add(Page("p1", "x")) }
    }

    @Test
    fun quadHelpers() {
        val q = Quad.fullFrame(100, 50).scaled(2f)
        assertEquals(Point(200f, 100f), q.bottomRight)
        assertEquals(Point(5f, 5f), q.withCorner(0, Point(5f, 5f)).topLeft)
        assertEquals(q, Quad.fromArray(q.toArray()))
        assertEquals(Point(1f, 1f), Quad.fullFrame(400, 300).toRelative(400, 300).bottomRight)
        assertEquals(Point(400f, 300f), Quad.fullFrame(1, 1).toPixels(400, 300).bottomRight)
    }
}
