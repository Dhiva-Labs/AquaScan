package com.dhivalabs.aquascan.core

import com.dhivalabs.aquascan.core.CaptureGuide.Status
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CaptureGuideTest {
    private val w = 1080f
    private val h = 1440f
    private val random = Random(5)
    private val guide = CaptureGuide(holdMs = 1000)
    private var now = 10_000L

    private fun cells(page: Int, noise: Float = 0.02f): FloatArray {
        // Patches of two by two cells, about as large as words.
        val r = Random(page)
        val n = PageLook.SIDE / 2
        val patches = FloatArray(n * n) { r.nextFloat() }
        return FloatArray(PageLook.SIDE * PageLook.SIDE) {
            0.5f + 0.4f * patches[it / PageLook.SIDE / 2 * n + it % PageLook.SIDE / 2] + noise * (random.nextFloat() - 0.5f)
        }
    }

    private fun look(page: Int, noise: Float = 0.02f) = PageLook(cells(page, noise))

    /** The page with a hand over its lower right quarter, or with other handwriting in that place. */
    private fun covered(page: Int, share: Int = PageLook.SIDE / 2, by: (Int) -> Float = { 0.3f }): PageLook {
        val c = cells(page)
        for (y in PageLook.SIDE - share until PageLook.SIDE) for (x in PageLook.SIDE - share until PageLook.SIDE) c[y * PageLook.SIDE + x] = by(y * PageLook.SIDE + x)
        return PageLook(c)
    }

    private fun page(dx: Float = 0f, dy: Float = 0f, id: Int = 1, confidence: Float = 0.9f, cut: Int = 0, jitter: Float = 3f): Detection {
        fun p(x: Float, y: Float) = Point(x + dx + jitter * (random.nextFloat() - 0.5f), y + dy + jitter * (random.nextFloat() - 0.5f))
        return Detection(Quad(p(200f, 220f), p(880f, 240f), p(860f, 1200f), p(180f, 1180f)), confidence, cut = cut, look = look(id))
    }

    /** Runs frames 70 ms apart; returns the time of the first automatic capture, or null. */
    private fun run(ms: Long, frame: (Long) -> Detection?): Long? {
        val start = now
        var fired: Long? = null
        while (now - start < ms) {
            now += 70
            if (guide.onFrame(now, frame(now - start), w, h) && fired == null) {
                fired = now - start
                guide.captureStarted()
                now += 70
                guide.onFrame(now, frame(now - start), w, h)
                guide.captureFinished(true)
            }
        }
        return fired
    }

    @Test
    fun aStillPageIsCapturedOnceAfterTheHoldTime() {
        val at = assertNotNull(run(1500) { page() })
        assertTrue(at in 1000..1200, "captured after $at ms")
        assertEquals(Status.CAPTURED, guide.status)
        assertNull(run(5000) { page() }, "the same page again")
    }

    @Test
    fun nothingIsCapturedWithoutAPage() {
        assertNull(run(5000) { null })
        assertEquals(Status.SEARCHING, guide.status)
        assertNull(guide.outline)
        assertNull(run(5000) { page(confidence = 0.4f) }, "not sure enough")
        // Something page-like that shows up in single frames only.
        assertNull(run(5000) { t -> if (t % 700 < 70) page() else null })
    }

    @Test
    fun aPageThatIsNotWhollyInViewWaits() {
        assertNull(run(3000) { page(dx = -200f) })
        assertEquals(Status.PARTLY_VISIBLE, guide.status)
        assertEquals(0f, guide.progress)
        assertNull(run(3000) { page(cut = 4) })
        assertEquals(Status.PARTLY_VISIBLE, guide.status)
        assertNotNull(run(1500) { page() })
    }

    @Test
    fun aMovingPageWaitsUntilItRests() {
        assertNull(run(2500) { t -> page(dx = -100f + 0.12f * t) }, "moving at 120 pixels a second")
        assertNotNull(run(1500) { page(dx = 200f) })
    }

    @Test
    fun aTremblingHandStillCaptures() {
        val at = assertNotNull(run(3000) { t -> page(dx = 8 * sin(t / 260f), dy = 6 * sin(t / 310f), jitter = 5f) })
        assertTrue(at < 1700, "captured after $at ms")
    }

    @Test
    fun aSwayingHandStillCaptures() {
        for (sway in listOf(0.0075f, 0.01f, 0.015f)) for (hertz in listOf(0.5f, 1f, 2f)) {
            run(2500) { null }
            val at = assertNotNull(run(6000) { t -> page(dx = sway * 1800 * sin(6.283f * hertz * t / 1000)) }, "swaying by $sway at $hertz Hz")
            assertTrue(at < 3000, "swaying by $sway at $hertz Hz: $at ms")
        }
    }

    @Test
    fun shortGapsDoNotStartOver() {
        val at = assertNotNull(run(2000) { t -> if (t in 400..600) null else page() })
        assertTrue(at < 1300, "captured after $at ms")
        assertNotNull(guide.outline)
        run(300) { null }
        assertNotNull(guide.outline)
        run(400) { null }
        assertNull(guide.outline)
    }

    @Test
    fun oneWrongFrameIsIgnored() {
        run(500) { page() }
        val before = assertNotNull(guide.outline).copyOf()
        guide.onFrame(now + 70, page(dx = 400f), w, h)
        val after = assertNotNull(guide.outline)
        assertTrue(before.contentEquals(after))
        assertEquals(Status.FOUND, guide.status)
    }

    @Test
    fun theNextPageIsCapturedAndTheSameOneIsNot() {
        assertNotNull(run(1500) { page(id = 1) })
        // Slid away and back: still the same page.
        assertNull(run(2500) { t -> page(id = 1, dx = 200 * sin(t / 800f)) })
        assertNull(run(3000) { page(id = 1) })
        assertEquals(Status.CAPTURED, guide.status)
        // A hand lays the next sheet on top, in nearly the same place.
        assertNull(run(300) { null })
        assertNotNull(run(1800) { page(id = 2, dx = 20f) })
        // A page turned without the outline ever getting lost.
        assertNotNull(run(1800) { page(id = 3, dx = 20f) })
        // Taken away for a while: may be captured again.
        run(2500) { null }
        assertNotNull(run(1800) { page(id = 3) })
    }

    @Test
    fun theNextCopyOfTheSameFormIsCaptured() {
        assertNotNull(run(1500) { page(id = 1) })
        // Lifted off the stack, out of sight for a moment, then a copy that looks the same.
        assertNull(run(900) { null })
        assertNotNull(run(3500) { page(id = 1, dx = 8f) })
        // The top sheet slides away until the one below it is what is seen.
        assertNull(run(300) { t -> page(id = 1, dx = 8f + 0.5f * t) })
        assertNotNull(run(3500) { page(id = 1, dx = 8f) })
        // Exchanged in place, only some of the entries are different.
        val other = Random(77)
        val entries = FloatArray(PageLook.SIDE * PageLook.SIDE) { 0.5f + 0.4f * other.nextFloat() }
        assertNotNull(run(3500) { page(dx = 8f).copy(look = covered(1) { entries[it] }) })
    }

    @Test
    fun aPageThatWasFoundOnlyAfterItsPhotoIsNotTakenAgain() {
        run(500) { null }
        guide.captureStarted()  // by hand
        run(400) { null }
        guide.captureFinished(true)
        run(600) { null }
        assertNull(run(5000) { page() }, "the page of that photo")
        assertEquals(Status.CAPTURED, guide.status)
        assertNotNull(run(2500) { page(id = 2) }, "the next page")
        // Nothing was found for a while: this is a new page.
        run(2500) { null }
        guide.captureStarted()
        guide.captureFinished(true)
        run(2500) { null }
        assertNotNull(run(1500) { page(id = 3) })
    }

    @Test
    fun aPageThatSlidesOutOfThePictureIsNotTakenAgain() {
        for (speed in listOf(0.3f, 0.6f, 1.2f, 2.5f)) for (id in 1..3) {
            assertNotNull(run(2000) { page(id = id) }, "page $id")
            // Once part of it is outside, only the rest is found, and that looks like another page.
            val out = run((900 / speed).toLong()) { t ->
                val dx = -speed * t
                if (dx > -180) page(dx = dx, id = id) else if (dx > -650) page(dx = dx, id = 100 + id, cut = 8) else null
            }
            assertNull(out, "page $id, sliding away at $speed pixels a millisecond")
        }
    }

    @Test
    fun aHandOverTheCapturedPageDoesNotCaptureItAgain() {
        assertNotNull(run(1500) { page() })
        assertNull(run(600) { page().copy(look = covered(1)) })
        assertNull(run(3000) { page() })
        assertNull(run(600) { page().copy(look = covered(1, PageLook.SIDE * 7 / 8)) }, "nearly all of it")
        assertNull(run(5000) { page() })
        assertEquals(Status.CAPTURED, guide.status)
    }

    @Test
    fun turningTheCapturedPageDoesNotCaptureItAgain() {
        assertNotNull(run(1500) { page() })
        val n = PageLook.SIDE
        assertNull(run(5000) { t ->
            val a = (t / 1500f).coerceAtMost(1f) * 1.4f
            val d = page()
            val c = d.quad.corners.map { Point(540 + (it.x - 540) * cos(a) - (it.y - 720) * sin(a), 720 + (it.x - 540) * sin(a) + (it.y - 720) * cos(a)) }
            // From 45 degrees on, another corner is the top left one.
            if (a < 0.785f) d.copy(quad = Quad(c[0], c[1], c[2], c[3]))
            else cells(1).let { v -> d.copy(quad = Quad(c[3], c[0], c[1], c[2]), look = PageLook(FloatArray(n * n) { v[(n - 1 - it % n) * n + it / n] })) }
        })
        assertEquals(Status.CAPTURED, guide.status)
    }

    @Test
    fun aPauseStartsTheHoldAgainAndKeepsWhatWasCaptured() {
        run(600) { page() }
        now += 20_000
        val at = assertNotNull(run(2000) { page(dx = 40f) })
        assertTrue(at >= 1000, "captured $at ms after the app came back")
        now += 20_000
        assertNull(run(140) { null })
        assertNull(run(4000) { page(dx = 40f) }, "the page captured before the pause")
    }

    @Test
    fun switchingAutoOnStartsAHold() {
        guide.auto = false
        assertNull(run(3000) { page() })
        guide.auto = true
        val at = assertNotNull(run(2000) { page() })
        assertTrue(at >= 950, "captured after $at ms")
    }

    @Test
    fun switchingAutoOffEmptiesTheRing() {
        run(700) { page() }
        assertTrue(guide.progress > 0.3f)
        guide.auto = false
        run(200) { page() }
        assertEquals(0f, guide.progress)
        assertEquals(Status.FOUND, guide.status)
    }

    @Test
    fun aSmallPageIsAskedToComeCloser() {
        // A card that covers [share] of the picture.
        fun card(share: Float): Detection {
            val x = w * sqrt(share) / 2
            val y = h * sqrt(share) / 2
            fun p(dx: Float, dy: Float) = Point(w / 2 + dx + 2 * random.nextFloat(), h / 2 + dy + 2 * random.nextFloat())
            return Detection(Quad(p(-x, -y), p(x, -y), p(x, y), p(-x, y)), 0.9f, look = look(4))
        }
        assertNull(run(4000) { card(0.02f) })
        assertEquals(Status.TOO_FAR, guide.status)
        assertNotNull(run(2000) { card(0.04f) })
    }

    @Test
    fun aDoubtfulPageIsNotCapturedButShortDoubtsDoNotMatter() {
        run(300) { page() }
        assertNull(run(4000) { page(confidence = 0.35f) })
        assertEquals(Status.TOO_FAR, guide.status)
        val at = assertNotNull(run(2500) { t -> page(confidence = if (t % 350 < 70) 0.35f else 0.8f) })
        assertTrue(at < 1700, "captured after $at ms")
    }

    @Test
    fun aCapturedPageThatMovesWhileItIsMissedIsNotANewOne() {
        assertNotNull(run(1500) { page() })
        // Slides on slowly; the finder misses it for a third of a second.
        assertNull(run(6000) { t -> if (t in 200..520) null else page(dx = -0.3f * minOf(t, 600L)) })
    }

    @Test
    fun aHandBeforeAGapDoesNotMakeTheCapturedPageNew() {
        assertNotNull(run(1500) { page() })
        run(700) { page(id = 9) }  // a hand over all of it
        run(560) { null }
        val at = run(5000) { page() }
        assertTrue(at == null || at > 2300, "captured again after $at ms")
    }

    @Test
    fun withoutALookThePageMustMove() {
        fun plain(dx: Float = 0f) = page(dx = dx).copy(look = null)
        assertNotNull(run(1500) { plain() })
        assertNull(run(3000) { plain() })
        assertNotNull(run(2500) { plain(dx = 190f) })
    }

    @Test
    fun aFailedCaptureTriesAgain() {
        run(500) { page() }
        guide.captureStarted()
        assertFalse(guide.onFrame(now + 2000, page(), w, h))
        guide.captureFinished(false)
        now += 2000
        assertNotNull(run(1500) { page() })
    }

    @Test
    fun captureWaitsForTheFocusButNotForever() {
        run(700) { page() }
        guide.focusStarted(now)
        assertNull(run(700) { page() })
        guide.focusFinished()
        assertNotNull(run(200) { page() })
        run(2000) { null }
        run(700) { page(id = 2) }
        guide.focusStarted(now)
        val at = assertNotNull(run(1500) { page(id = 2) })
        assertTrue(at in 850..1100, "waited $at ms")
    }

    @Test
    fun theCameraIsToldToFocusOncePerPage() {
        val asked = mutableListOf<Long>()
        fun frames(ms: Long, frame: (Long) -> Detection?) = run(ms) { t -> if (guide.wantsFocus) asked += now - 70; frame(t) }
        frames(1500) { page() }  // held still, then captured
        frames(1000) { page() }
        assertEquals(1, asked.size)
        frames(700) { t -> page(dx = -0.15f * t, id = 2) }  // the next page slides in
        assertTrue(asked.size <= 2)
        frames(1500) { page(dx = -105f, id = 2) }
        assertTrue(asked.size in 2..3, "focused at $asked")
        val before = asked.size
        frames(5000) { page(dx = -105f, id = 2) }
        assertEquals(before, asked.size)
    }

    @Test
    fun manualModeOnlyShowsThePage() {
        guide.auto = false
        assertNull(run(3000) { page() })
        assertEquals(Status.FOUND, guide.status)
        assertEquals(0f, guide.progress)
    }

    @Test
    fun theOutlineIsCalmButKeepsUp() {
        run(1000) { page(jitter = 12f) }
        var shake = 0f
        repeat(20) {
            val a = assertNotNull(guide.outline).copyOf()
            run(70) { page(jitter = 12f) }
            val b = assertNotNull(guide.outline)
            for (i in a.indices) shake = maxOf(shake, abs(a[i] - b[i]))
        }
        assertTrue(shake < 6f, "trembles by $shake pixels")
        // Moving at 500 pixels a second it stays close behind.
        run(700) { t -> page(dx = 0.5f * t - 100, jitter = 0f) }
        val o = assertNotNull(guide.outline)
        val lag = hypot(o[0] - (200f + 0.5f * 700 - 100), o[1] - 220f)
        assertTrue(lag < 40f, "$lag pixels behind")
    }

    @Test
    fun aPageTurnedByAQuarterKeepsItsOutline() {
        run(500) { page(jitter = 0f) }
        val a = assertNotNull(guide.outline).copyOf()
        val d = page(jitter = 0f)
        val q = d.quad
        guide.onFrame(now + 70, d.copy(quad = Quad(q.topRight, q.bottomRight, q.bottomLeft, q.topLeft)), w, h)
        val b = assertNotNull(guide.outline)
        for (i in a.indices) assertEquals(a[i], b[i], 1f)
    }

    /** Lines in the same places on every page, with the words of page [id] on them; [blur] evens out neighbours. */
    private fun written(id: Int, blur: Int = 0, turned: Boolean = false): PageLook {
        val n = PageLook.SIDE
        val r = Random(id)
        var c = FloatArray(n * n) { 0.9f }
        for (line in 4 until n - 4 step 3) {
            if (line % 8 == 0) continue  // between two paragraphs
            var x = 4
            while (x < n - 6) {
                val end = minOf(n - 5, x + r.nextInt(2, 7))
                for (i in x until end) for (y in 0..1) c[(line + y) * n + i] = 0.55f + 0.1f * r.nextFloat()
                x = end + 1
            }
        }
        repeat(blur) {
            val o = c
            c = FloatArray(n * n) { i ->
                val at = { dx: Int, dy: Int -> o[(i / n + dy).coerceIn(0, n - 1) * n + (i % n + dx).coerceIn(0, n - 1)] }
                (at(0, 0) + at(-1, 0) + at(1, 0) + at(0, -1) + at(0, 1)) / 5
            }
        }
        val upright = c
        return PageLook(FloatArray(n * n) { (if (turned) upright[(n - 1 - it % n) * n + it / n] else upright[it]) + 0.01f * (random.nextFloat() - 0.5f) })
    }

    @Test
    fun pagesWithTheSameLinesDifferInTheirWords() {
        for (id in 1..20) {
            assertTrue(written(id).similarity(written(id + 50)) > 0.55f, "the lines of page $id are in the same places")
            assertEquals(PageLook.Likeness.OTHER, written(id).compare(written(id + 50)), "page $id")
            assertEquals(PageLook.Likeness.OTHER, written(id).compare(written(id + 50, turned = true)), "page $id, turned")
            assertEquals(PageLook.Likeness.SAME, written(id).compare(written(id)), "page $id")
            assertEquals(PageLook.Likeness.SAME, written(id).compare(written(id, turned = true)), "page $id, turned")
            assertEquals(PageLook.Likeness.SAME, written(id).compare(written(id, blur = 1)), "page $id, out of focus")
            assertEquals(PageLook.Likeness.SAME, written(id).compare(written(id, blur = 4)), "page $id, far out of focus")
        }
    }

    @Test
    fun theNextPageOfNotesInTheSamePlaceIsCaptured() {
        assertNotNull(run(1500) { page().copy(look = written(1)) })
        assertNull(run(3000) { page().copy(look = written(1)) })
        assertNotNull(run(2500) { page().copy(look = written(2)) }, "the sheet on top was pulled off")
        assertNull(run(4000) { page().copy(look = written(2)) })
    }

    @Test
    fun looksTellPagesApart() {
        assertTrue(look(1).similarity(look(1)) > 0.95f)
        assertTrue(look(1).similarity(look(2)) < 0.4f)
        assertEquals(PageLook.Likeness.SAME, look(1).compare(look(1)))
        assertEquals(PageLook.Likeness.OTHER, look(1).compare(look(2)))
        assertEquals(PageLook.Likeness.IN_PART, look(1).compare(covered(1)))
        // Weaker light and a shadow over one half do not matter.
        val c = cells(9)
        assertTrue(PageLook(c).similarity(PageLook(FloatArray(c.size) { 0.6f * c[it] })) > 0.99f)
        assertEquals(PageLook.Likeness.SAME, PageLook(c).compare(PageLook(FloatArray(c.size) { if (it % PageLook.SIDE >= PageLook.SIDE / 2) 0.5f * c[it] else c[it] })))
        // Found a little further to the side.
        assertTrue(PageLook(c).similarity(PageLook(FloatArray(c.size) { c[if (it % PageLook.SIDE < 2) it else it - 2] })) > 0.9f)
        for (by in 1..3) assertEquals(PageLook.Likeness.SAME, PageLook(c).compare(PageLook(FloatArray(c.size) { c[if (it % PageLook.SIDE < by) it else it - by] })), "$by cells")
        // Blank pages.
        val blank = { PageLook(FloatArray(c.size) { 0.8f + 0.02f * random.nextFloat() }) }
        assertTrue(blank().similarity(blank()) > 0.9f)
        assertTrue(blank().similarity(look(1)) < 0.5f)
    }
}
