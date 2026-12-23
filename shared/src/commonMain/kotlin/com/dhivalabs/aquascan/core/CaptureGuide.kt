// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * A small picture of a page, [SIDE] x [SIDE] brightness values from 0 to 1, to
 * tell whether the camera still sees the page it has captured. Compares the
 * pattern of print and gaps, not the light: one page under another lamp looks
 * the same. Two pages with lines in the same places differ in the words on
 * them; two copies of a printed form with few entries can look the same.
 */
class PageLook(cells: FloatArray) {
    // Where there is print and where there is none, in cells of double size.
    private val layout: FloatArray

    // The words: what is left without the pattern of lines and columns, which pages of one kind share.
    private val words: FloatArray
    private val wordiness: Float

    init {
        require(cells.size == SIDE * SIDE)
        layout = relief(
            FloatArray(HALF * HALF) {
                val i = it / HALF * 2 * SIDE + it % HALF * 2
                (cells[i] + cells[i + 1] + cells[i + SIDE] + cells[i + SIDE + 1]) / 4
            },
            HALF,
        )
        val fine = relief(cells, SIDE)
        val rows = means(fine, SIDE, REACH, 1)
        val columns = means(fine, SIDE, REACH, SIDE)
        val both = means(rows, SIDE, REACH, SIDE)
        words = FloatArray(fine.size) { fine[it] - rows[it] - columns[it] + both[it] }
        var sum = 0f
        for (x in words) sum += x * x
        wordiness = sum
    }

    /**
     * How well the layouts match: near 1 for the same page, near 0 for unrelated ones, whichever
     * way up the page is and with a hand over part of it. Two blank pages count as the same.
     */
    fun similarity(o: PageLook): Float = (0 until 4).maxOf { layoutMatch(o, it).middle }

    /** From the most to the least alike. */
    enum class Likeness {
        /** The same page, or another copy of it. */
        SAME,

        /** Alike, but not everywhere: other words in the same places, or a hand over the page. */
        IN_PART,

        /** Another page. */
        OTHER,
    }

    fun compare(o: PageLook): Likeness {
        var best = Likeness.OTHER
        for (turns in 0 until 4) {
            best = minOf(best, compare(o, turns))
            if (best == Likeness.SAME) break
        }
        return best
    }

    private fun compare(o: PageLook, turns: Int): Likeness {
        val l = layoutMatch(o, turns)
        // Out of focus, or on a page with little print, there are no words to compare.
        val w = if (minOf(wordiness, o.wordiness) < BLURRED * max(wordiness, o.wordiness)) null else wordMatch(o, turns, 2 * l.dx, 2 * l.dy)
        return when {
            w == null || w.blocks < 2 -> if (l.middle < SAME_LAYOUT) Likeness.OTHER else if (l.low < SAME_PART) Likeness.IN_PART else Likeness.SAME
            w.middle < OTHER_WORDS -> Likeness.OTHER
            w.middle < SAME_WORDS || w.low < SAME_IN_BLOCK -> Likeness.IN_PART
            else -> Likeness.SAME
        }
    }

    /** How well the blocks match: the middle one, and the worst (of many, the second worst). */
    private class Match(val middle: Float, val low: Float, val blocks: Int, val dx: Int, val dy: Int)

    /** At the best of a few positions, as the page is never found in exactly the same place. */
    private fun layoutMatch(o: PageLook, turns: Int): Match {
        var best: Match? = null
        for (dy in -1..1) for (dx in -1..1) {
            val m = match(blocks(layout, o.layout, HALF, turns, dx, dy, 2 * NOISE), dx, dy)
            if (best == null || m.middle > best.middle) best = m
        }
        return best!!
    }

    /** Around [atX], [atY]. Each block may lie one more cell aside, as paper bends. */
    private fun wordMatch(o: PageLook, turns: Int, atX: Int, atY: Int): Match {
        val around = List(25) { blocks(words, o.words, SIDE, turns, atX + it % 5 - 2, atY + it / 5 - 2, NOISE) }
        var best: Match? = null
        for (dy in 1..3) for (dx in 1..3) {
            val scores = FloatArray(around[0].size) { b ->
                val near = List(9) { around[(dy + it / 3 - 1) * 5 + dx + it % 3 - 1][b] }
                // A block with so little print that it counts only at some positions says nothing.
                if (Float.NEGATIVE_INFINITY in near) Float.NEGATIVE_INFINITY else near.max()
            }
            val m = match(scores, dx, dy)
            if (best == null || m.middle > best.middle) best = m
        }
        return best!!
    }

    private fun match(scores: FloatArray, dx: Int, dy: Int): Match {
        scores.sort()
        val empty = scores.count { it == Float.NEGATIVE_INFINITY }
        val n = scores.size - empty
        if (n < 2) return Match(1f, 1f, n, dx, dy)
        return Match((scores[empty + (n - 1) / 2] + scores[empty + n / 2]) / 2, scores[empty + if (n > 6) 1 else 0], n, dx, dy)
    }

    /** How well each of 4 x 4 blocks matches; negative infinity where nothing is printed, that is, nothing stronger than [faint]. */
    private fun blocks(p: FloatArray, q: FloatArray, side: Int, turns: Int, dx: Int, dy: Int, faint: Float): FloatArray {
        val size = side / 4
        return FloatArray(16) { block ->
            var aa = 0f
            var bb = 0f
            var ab = 0f
            var count = 0
            for (y in block / 4 * size until (block / 4 + 1) * size) for (x in block % 4 * size until (block % 4 + 1) * size) {
                val u = x + dx
                val w = y + dy
                if (u < 0 || w < 0 || u >= side || w >= side) continue
                val a = p[y * side + x]
                val b = q[
                    when (turns) {
                        0 -> w * side + u
                        1 -> (side - 1 - u) * side + w
                        2 -> (side - 1 - w) * side + side - 1 - u
                        else -> u * side + side - 1 - w
                    },
                ]
                aa += a * a
                bb += b * b
                ab += a * b
                count++
            }
            val noise = NOISE * NOISE * count
            if (max(aa, bb) > faint * faint * count) ab / sqrt((aa + noise) * (bb + noise)) else Float.NEGATIVE_INFINITY
        }
    }

    override fun equals(other: Any?) = other is PageLook && words.contentEquals(other.words) && layout.contentEquals(other.layout)

    override fun hashCode() = 31 * layout.contentHashCode() + words.contentHashCode()

    companion object {
        const val SIDE = 64
        private const val HALF = SIDE / 2
        private const val AROUND = 2
        private const val REACH = 5

        /** Differences up to this are grain, not print. */
        private const val NOISE = 0.012f

        /** With less than this share of the other's detail, a picture is out of focus or the page blank. */
        private const val BLURRED = 0.15f

        // Measured on 240 rendered pages, each photographed again from the same place, from another
        // one, under a hand, and next to a page with lines in the same places but other words.
        // The words match by 0.5 to 1 on the same page, from 0.38 when the phone has moved much,
        // and by 0.1 to 0.2 on other pages; forms with other entries by 0.2 to 0.45.
        private const val SAME_WORDS = 0.42f
        private const val OTHER_WORDS = 0.3f
        private const val SAME_IN_BLOCK = 0.2f

        // The layout matches by 0.57 to 1 on the same page, also out of focus.
        private const val SAME_LAYOUT = 0.55f
        private const val SAME_PART = 0.35f

        /** How much each cell differs from its surroundings. */
        private fun relief(cells: FloatArray, side: Int): FloatArray {
            val mean = means(means(cells, side, AROUND, 1), side, AROUND, side)
            return FloatArray(cells.size) { cells[it] / max(mean[it], 0.05f) - 1 }
        }

        /** Means over [reach] cells to both sides, along the rows ([step] 1) or the columns ([step] is the side). */
        private fun means(v: FloatArray, side: Int, reach: Int, step: Int): FloatArray {
            val other = if (step == 1) side else 1
            val out = FloatArray(v.size)
            for (line in 0 until side) for (i in 0 until side) {
                var sum = 0f
                for (k in i - reach..i + reach) sum += v[line * other + k.coerceIn(0, side - 1) * step]
                out[line * other + i * step] = sum / (2 * reach + 1)
            }
            return out
        }
    }
}

/**
 * Follows the page through the camera's frames: a calm outline to draw, what
 * to tell the user, and when to take the photo by itself. Has no clock and no
 * camera of its own, so every rule can be tested.
 *
 * All coordinates are those of the visible preview; [Detection.quad] and
 * [Detection.shape] must already be mapped to it.
 */
class CaptureGuide(var holdMs: Long) {
    enum class Status {
        /** No page in view. */
        SEARCHING,

        /** A page, but part of it is outside the picture. */
        PARTLY_VISIBLE,

        /** A page too far away to be captured well, or not clearly a page yet. */
        TOO_FAR,

        /** A whole page, near enough. With auto capture on, [progress] runs to 1 while it is held still. */
        FOUND,

        /** This page has been captured; waiting for another one. */
        CAPTURED,
    }

    /** Automatic capture on or off. */
    var auto = true
        set(value) {
            // The tap that switches it on shakes the phone: hold from there. Off, nothing fills up any more.
            if (value != field) restartHold()
            field = value
        }

    var status = Status.SEARCHING
        private set
    var progress = 0f
        private set

    /** The outline to draw: x, y of [POINTS] points clockwise, corners at every quarter. Null when no page is in view. */
    var outline: FloatArray? = null
        private set

    /** True once for each page that has come to rest: now is the time to focus on it. */
    var wantsFocus = false
        private set

    private var velocity = FloatArray(2 * POINTS)
    private var lastSeen = 0L
    private var lastFrame = 0L

    // A page somewhere else, shown only once a second frame agrees.
    private var elsewhere: FloatArray? = null

    // Recent outlines as found, to tell how fast the page moves.
    private val track = ArrayDeque<Pair<Long, FloatArray>>()

    // How long the page has been held still, and where.
    private var held = 0f
    private var heldFrames = 0
    private var heldAt: FloatArray? = null
    private var waitingSince = 0L

    private var armed = true
    private var capturing = false
    private var look: PageLook? = null
    private var sureness = 0f  // confidence of the last frames, evened out

    // The page of the last photo, until another one has clearly taken its place.
    private var capturedOutline: FloatArray? = null
    private var capturedLook: PageLook? = null
    private var replaced = false  // it was lost from sight, or the outline jumped to another place
    private var replacedSince = 0L
    private var otherSince = 0L
    private var provisional = false  // armed only because the page looks different, which a hand over it does too

    // A photo taken by hand before the page was found: one that shows up until then is the page of that photo.
    private var unseen = false
    private var unseenUntil = 0L

    private var focusSince = 0L
    private var focusedOn: FloatArray? = null

    /**
     * The camera is focusing on the page: capture waits for [focusFinished],
     * but not for long.
     */
    fun focusStarted(now: Long) {
        focusSince = now
    }

    fun focusFinished() {
        focusSince = 0
    }

    /** Takes in the next frame. Returns true when the photo should be taken now. */
    fun onFrame(now: Long, found: Detection?, width: Float, height: Float): Boolean {
        val diagonal = hypot(width, height).coerceAtLeast(1f)
        val since = lastFrame
        lastFrame = now
        wantsFocus = false
        if (since != 0L && now - since > PAUSE_MS) resumed(now - since)
        if (unseen && unseenUntil == 0L) unseenUntil = now + SAME_PAGE_MS
        // An unsure result may continue an outline but not start one.
        val wanted = if (outline == null) START_CONFIDENCE else KEEP_CONFIDENCE
        if (found == null || found.confidence < wanted) return miss(now)

        var ring = ringOf(found)
        val shown = outline
        if (shown != null) {
            ring = alignTo(ring, shown)
            val before = track.lastOrNull()?.second ?: shown
            if (farthest(before, ring) > JUMP * diagonal) {
                // Another page, or one bad frame: wait for a second one like it.
                val e = elsewhere
                elsewhere = ring
                if (e == null || farthest(alignTo(e, ring), ring) > JUMP / 2 * diagonal) return miss(now)
                track.clear()
                outline = null
                gone()
            } else if (!armed && farthest(before, ring) > HOP * max(1f, (now - lastSeen) / 100f) * diagonal) {
                // Too sudden for a page being moved: perhaps the next sheet of the stack.
                gone()
            }
        }
        elsewhere = null
        if (outline == null) {
            outline = ring
            velocity.fill(0f)
            sureness = found.confidence
            restartHold()
        } else {
            smooth(ring, (now - since).coerceIn(5, 500) / 1000f, diagonal)
        }
        val seenFor = if (heldFrames == 0) 0 else (now - lastSeen).coerceAtMost(300)
        lastSeen = now
        sureness += SURENESS_SHARE * (found.confidence - sureness)
        look = found.look
        if (unseen && now < unseenUntil) {
            capturedOutline = ring
            capturedLook = look
        }
        unseen = false
        rearm(now, ring, diagonal)

        val whole = found.cut == 0 && (0 until 4).all { c ->
            val x = ring[2 * c * SIDE]
            val y = ring[2 * c * SIDE + 1]
            x > -EDGE_SLACK * diagonal && y > -EDGE_SLACK * diagonal && x < width + EDGE_SLACK * diagonal && y < height + EDGE_SLACK * diagonal
        }
        status = when {
            !armed -> Status.CAPTURED
            !whole -> Status.PARTLY_VISIBLE
            sureness < CAPTURE_CONFIDENCE || area(ring) < MIN_AREA * width * height -> Status.TOO_FAR
            else -> Status.FOUND
        }
        val speed = speed(now, ring, diagonal)
        if (status != Status.FOUND || capturing) {
            restartHold()
            waitingSince = 0
            return false
        }

        // The longer it takes to hold the page still, the more movement is accepted.
        if (waitingSince == 0L) waitingSince = now
        val patience = ((now - waitingSince) / PATIENCE_MS).coerceAtMost(1f)
        val from = heldAt
        if (from == null || farthest(from, ring) > (STAY + patience * (STAY_AT_LAST - STAY)) * diagonal) {
            restartHold()
            heldAt = ring
        } else {
            held += seenFor * ((FAST - speed) / (FAST - CALM)).coerceIn(0f, 1f)
        }
        heldFrames++
        if (heldFrames >= 3) {
            val at = focusedOn
            wantsFocus = at == null || farthest(alignTo(ring, at), at) > MOVED * diagonal
            if (wantsFocus) focusedOn = ring
        }
        if (!auto) return false
        progress = (held / holdMs).coerceAtMost(1f)
        val focusing = wantsFocus || focusSince != 0L && now - focusSince < FOCUS_MS
        val still = speed <= CALM + patience * (CALM_AT_LAST - CALM)
        return progress >= 1f && still && heldFrames >= MIN_FRAMES && !focusing
    }

    /** The photo is being taken, by itself or by hand. */
    fun captureStarted() {
        capturing = true
        armed = false
        provisional = false
        capturedOutline = outline?.copyOf()
        capturedLook = if (outline == null) null else look
        unseen = outline == null
        unseenUntil = 0
        replaced = false
        replacedSince = 0
        otherSince = 0
        restartHold()
        if (outline != null) status = Status.CAPTURED
    }

    fun captureFinished(ok: Boolean) {
        capturing = false
        if (!ok) arm()
        restartHold()
    }

    private fun miss(now: Long): Boolean {
        if (outline != null && now - lastSeen <= MISSING_MS) return false  // a short gap: keep the outline
        if (outline != null) gone()
        outline = null
        track.clear()
        restartHold()
        waitingSince = 0
        status = Status.SEARCHING
        if (unseen) {
            if (now >= unseenUntil) arm()
        } else if (now - lastSeen > FORGET_MS || capturedLook == null) {
            arm()
        }
        return false
    }

    /** The page that was followed is no longer there. */
    private fun gone() {
        focusedOn = null
        if (provisional) armed = false  // so the next page is compared with the last photo again
        provisional = false
        replaced = true
        replacedSince = 0
    }

    /** No frames came for a while, because the app was in the background: nothing is known about that time. */
    private fun resumed(gap: Long) {
        outline = null
        elsewhere = null
        track.clear()
        restartHold()
        waitingSince = 0
        otherSince = 0
        replacedSince = 0
        focusedOn = null
        focusSince = 0
        lastSeen += gap
        if (unseenUntil != 0L) unseenUntil += gap
        status = Status.SEARCHING
    }

    private fun restartHold() {
        held = 0f
        heldFrames = 0
        heldAt = null
        progress = 0f
    }

    /** How fast the page moves, in shares of the diagonal per second, from the older to the newer half of the last frames. */
    private fun speed(now: Long, ring: FloatArray, diagonal: Float): Float {
        track.addLast(now to ring)
        while (track.size > 2 && now - track[1].first >= MOTION_MS) track.removeFirst()
        val half = track.size / 2
        if (half == 0) return Float.MAX_VALUE
        var time = 0f
        var far = 0f
        for (k in 0 until half) time += (track[track.size - 1 - k].first - track[k].first) / 1000f / half
        for (c in 0 until 4) {
            var x = 0f
            var y = 0f
            for (k in 0 until half) {
                x += (track[track.size - 1 - k].second[2 * SIDE * c] - track[k].second[2 * SIDE * c]) / half
                y += (track[track.size - 1 - k].second[2 * SIDE * c + 1] - track[k].second[2 * SIDE * c + 1]) / half
            }
            far = max(far, hypot(x, y) / diagonal)
        }
        // The found corners tremble a little even when nothing moves.
        return max(0f, far - JITTER) / max(time, 0.02f)
    }

    /** After a capture, waits for the next page rather than taking the same one again. */
    private fun rearm(now: Long, ring: FloatArray, diagonal: Float) {
        if (capturing || armed && !provisional) return
        val a = capturedLook
        val b = look
        if (a == null || b == null) {
            val from = capturedOutline
            if (replaced || from == null || farthest(alignTo(ring, from), from) > MOVED * diagonal) arm()
            return
        }
        val likeness = a.compare(b)
        if (provisional) {
            // The hand or the shadow is gone, and it is still the page of the last photo.
            if (likeness == PageLook.Likeness.SAME) { armed = false; provisional = false; otherSince = 0; replacedSince = 0 }
            return
        }
        if (likeness == PageLook.Likeness.OTHER) {
            replacedSince = 0
            if (otherSince == 0L) otherSince = now
            if (now - otherSince >= OTHER_PAGE_MS) {
                if (replaced) arm() else { armed = true; provisional = true; focusedOn = null }
            }
            return
        }
        otherSince = 0
        // Moving a page about does not make it a new one. But when it was out of sight or looks
        // different in parts, this may be the next copy of the same form: capture it if it stays.
        if (!replaced && likeness == PageLook.Likeness.SAME) {
            replacedSince = 0
            return
        }
        if (replacedSince == 0L) replacedSince = now
        if (now - replacedSince >= SAME_AGAIN_MS) {
            if (replaced) arm() else { armed = true; provisional = true; focusedOn = null }
        }
    }

    private fun arm() {
        if (!armed || provisional) focusedOn = null
        armed = true
        provisional = false
        unseen = false
        capturedLook = null
        capturedOutline = null
    }

    // "One euro" filter: calm when the page rests, without lag when it moves.
    private fun smooth(ring: FloatArray, dt: Float, diagonal: Float) {
        val o = outline ?: return
        val next = FloatArray(o.size)
        val av = alpha(1f, dt)
        for (i in o.indices) velocity[i] += av * ((ring[i] - o[i]) / dt - velocity[i])
        for (c in 0 until POINTS) {
            val speed = hypot(velocity[2 * c], velocity[2 * c + 1]) / diagonal
            val a = alpha(1.6f + 28f * speed, dt)
            next[2 * c] = o[2 * c] + a * (ring[2 * c] - o[2 * c])
            next[2 * c + 1] = o[2 * c + 1] + a * (ring[2 * c + 1] - o[2 * c + 1])
        }
        outline = next
    }

    private fun alpha(cutoff: Float, dt: Float): Float = 1f / (1f + 1f / (2f * PI.toFloat() * cutoff * dt))

    companion object {
        private const val SIDE = PageShape.POINTS - 1

        /** Points in [outline]. */
        const val POINTS = 4 * SIDE

        private const val START_CONFIDENCE = 0.5f
        private const val KEEP_CONFIDENCE = 0.3f
        private const val CAPTURE_CONFIDENCE = 0.45f
        private const val SURENESS_SHARE = 0.3f
        private const val MISSING_MS = 450L
        private const val FORGET_MS = 1500L
        private const val SAME_PAGE_MS = 2000L
        private const val PAUSE_MS = 1000L
        private const val MIN_FRAMES = 4
        private const val FOCUS_MS = 900L
        private const val MOTION_MS = 350L
        private const val PATIENCE_MS = 3000f
        private const val OTHER_PAGE_MS = 250L
        private const val SAME_AGAIN_MS = 1500L
        private const val MIN_AREA = 0.03f  // a card at 230 dots per inch in a photo of 12 million pixels

        // Shares of the preview's diagonal.
        private const val JUMP = 0.12f
        private const val HOP = 0.05f  // in a tenth of a second
        private const val MOVED = 0.10f
        private const val EDGE_SLACK = 0.004f
        private const val JITTER = 0.004f
        private const val STAY = 0.035f
        private const val STAY_AT_LAST = 0.065f

        // Shares of the diagonal per second.
        private const val CALM = 0.025f
        private const val CALM_AT_LAST = 0.07f
        private const val FAST = 0.08f

        /** The outline as evenly spaced points, clockwise from the top left corner. */
        private fun ringOf(d: Detection): FloatArray {
            val shape = d.shape
            val out = FloatArray(2 * POINTS)
            val c = d.quad.corners
            for (s in 0 until 4) for (i in 0 until SIDE) {
                val p = if (shape != null) {
                    // Bottom and left are stored the other way round.
                    shape.points[s * PageShape.POINTS + if (s < 2) i else SIDE - i]
                } else {
                    val t = i / SIDE.toFloat()
                    val a = c[s]
                    val b = c[(s + 1) % 4]
                    Point(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
                }
                out[2 * (s * SIDE + i)] = p.x
                out[2 * (s * SIDE + i) + 1] = p.y
            }
            return out
        }

        /** Which corner is "top left" can change while a page turns; keeps the numbering of [like]. */
        private fun alignTo(ring: FloatArray, like: FloatArray): FloatArray {
            var best = 0
            var least = Float.MAX_VALUE
            for (k in 0 until 4) {
                var sum = 0f
                for (c in 0 until 4) {
                    val a = 2 * SIDE * ((c + k) % 4)
                    val b = 2 * SIDE * c
                    sum += hypot(ring[a] - like[b], ring[a + 1] - like[b + 1])
                }
                if (sum < least) { least = sum; best = k }
            }
            return if (best == 0) ring else FloatArray(ring.size) { ring[(it + 2 * SIDE * best) % ring.size] }
        }

        /** Largest distance between the corners of two outlines. */
        private fun farthest(a: FloatArray, b: FloatArray): Float {
            var m = 0f
            for (c in 0 until 4) {
                val i = 2 * SIDE * c
                m = max(m, hypot(a[i] - b[i], a[i + 1] - b[i + 1]))
            }
            return m
        }

        private fun area(r: FloatArray): Float {
            var s = 0f
            for (i in 0 until POINTS) {
                val j = (i + 1) % POINTS
                s += r[2 * i] * r[2 * j + 1] - r[2 * j] * r[2 * i + 1]
            }
            return abs(s) / 2
        }
    }
}
