package com.dhivalabs.aquascan.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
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

    // A page whose top and bottom sag by `bow`.
    private fun bentShape(bow: Float): PageShape {
        fun side(a: Point, b: Point, bow: Float) = List(PageShape.POINTS) {
            val t = it / (PageShape.POINTS - 1f)
            Point(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t + 4 * bow * t * (1 - t))
        }
        val c = listOf(Point(0.1f, 0.2f), Point(0.9f, 0.2f), Point(0.9f, 0.8f), Point(0.1f, 0.8f))
        return PageShape(side(c[0], c[1], bow) + side(c[1], c[2], 0f) + side(c[3], c[2], bow) + side(c[0], c[3], 0f))
    }

    @Test
    fun shapeBelongsToItsCrop() {
        val d = doc(1)
        val shape = bentShape(0.05f)
        d.setCrop("p1", shape.quad, shape)
        assertEquals(bentShape(0.05f), d.page("p1").edit.shape)  // compared by value
        assertFalse(d.page("p1").edit == PageEdit(crop = shape.quad))
        d.setCrop("p1", shape.quad, null)
        assertEquals(null, d.page("p1").edit.shape)
        assertTrue(d.undo())
        assertEquals(shape, d.page("p1").edit.shape)
    }

    @Test
    fun tighteningKeepsTheShapeOnItsCorners() {
        val shape = bentShape(0.05f)
        val d = Detection(shape.quad, 1f, shape).tightened()
        assertEquals(d.quad, assertNotNull(d.shape).quad)
        assertEquals(0.102f, d.quad.topLeft.x, 1e-5f)
        assertEquals(0.2015f, d.quad.topLeft.y, 1e-5f)
        assertEquals(0.898f, d.quad.bottomRight.x, 1e-5f)
    }

    @Test
    fun draggingACornerOfABentPageKeepsItsBend() {
        val shape = bentShape(0.05f)
        for (i in 0 until 4) {
            val p = Point(0.5f, 0.45f)
            val moved = shape.withCorner(i, p)
            assertEquals(shape.quad.withCorner(i, p), moved.quad)
            // The sides still meet at the corners.
            val n = PageShape.POINTS
            val s = moved.points
            assertEquals(s[0], s[3 * n])
            assertEquals(s[n - 1], s[n])
            assertEquals(s[2 * n - 1], s[3 * n - 1])
            assertEquals(s[2 * n], s[4 * n - 1])
            // The middle of a side that ends there moves half as far as the corner.
            val from = shape.quad.corners[i]
            val side = if (i < 2) 0 else 2
            val mid = shape.points[side * n + n / 2]
            assertEquals(mid.x + (p.x - from.x) / 2, s[side * n + n / 2].x, 1e-5f)
            assertEquals(mid.y + (p.y - from.y) / 2, s[side * n + n / 2].y, 1e-5f)
        }
        assertEquals(4 * PageShape.POINTS, shape.outline.size)
        assertEquals(shape.quad.bottomRight, shape.outline[2 * PageShape.POINTS])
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
    fun arrivingPagesAreNoUndoStep() {
        val d = doc(2)
        d.setFilter(setOf("p1", "p2"), ScanFilter.GRAYSCALE)
        d.remove(setOf("p1"))
        d.undo()
        d.append(Page("new", "photo"))
        assertEquals("p1,p2,new", d.ids())
        assertTrue(d.canRedo)
        d.redo()
        assertEquals("p2,new", d.ids())
        d.undo()
        d.undo()
        assertEquals("p1,p2,new", d.ids())
        assertEquals(ScanFilter.ENHANCE, d.page("p1").edit.filter)
        assertFalse(d.canUndo)
        assertFailsWith<IllegalArgumentException> { d.append(Page("new", "photo")) }
    }

    @Test
    fun duplicatingSeveralPagesIsOneStep() {
        val d = doc(3)
        var n = 0
        d.duplicateAll(setOf("p1", "p3")) { "c${++n}" }
        assertEquals("p1,c1,p2,p3,c2", d.ids())
        d.undo()
        assertEquals("p1,p2,p3", d.ids())
        assertFalse(d.canUndo)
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
        assertEquals(12f, Quad.fullFrame(4, 3).area())
        assertEquals(0.5f, Quad(Point(0.5f, 0f), Point(1f, 0.5f), Point(0.5f, 1f), Point(0f, 0.5f)).area())
        val q = Quad.fullFrame(100, 50).scaled(2f)
        assertEquals(Point(200f, 100f), q.bottomRight)
        assertEquals(Point(5f, 5f), q.withCorner(0, Point(5f, 5f)).topLeft)
        assertEquals(q, Quad.fromArray(q.toArray()))
        assertEquals(Point(1f, 1f), Quad.fullFrame(400, 300).toRelative(400, 300).bottomRight)
        assertEquals(Point(400f, 300f), Quad.fullFrame(1, 1).toPixels(400, 300).bottomRight)
    }
}
