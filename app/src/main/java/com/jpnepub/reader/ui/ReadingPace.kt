package com.jpnepub.reader.ui

import kotlin.math.ceil
import kotlin.math.floor

/**
 * Estimate silent reading in body characters, not layout-dependent pages.
 * See Miyata et al. (2012), doi:10.1371/journal.pone.0036091, and
 * Liang et al. (2024), doi:10.5265/jcogpsy.22.41, for the measure and individual variation.
 * Timing cutoffs and smoothing below are app heuristics, not results from those studies.
 */
internal class ReadingPace(initialRate: Float = DEFAULT_RATE) {
    var rate: Float = initialRate.takeIf { it in MIN_RATE..MAX_RATE } ?: DEFAULT_RATE
        private set
    var frontier: Int? = null
        private set
    private data class Visit(val offset: Int, val sinceMs: Long)
    private var visit: Visit? = null
    private val observations = ArrayDeque<Float>()

    fun interrupt() { visit = null }

    fun show(offset: Int, nowMs: Long, reposition: Boolean = false) {
        if (frontier == null || reposition) frontier = offset
        if (visit?.offset != offset || reposition) visit = Visit(offset, nowMs)
    }

    /** Feed only an intentional forward page turn, using its tap time, not load/render time. */
    fun advance(from: Int, to: Int, tappedAtMs: Long) {
        val sample = visit ?: return
        val alreadyRead = frontier ?: return
        if (sample.offset != from || to <= alreadyRead || to <= from) return
        val elapsed = tappedAtMs - sample.sinceMs
        val chars = to - from
        val raw = chars * 60_000f / elapsed.coerceAtLeast(1L)
        // Very fast turns are browsing. Long dwells can move the estimate's
        // position but never slow down the learned reading rate.
        if (elapsed < 2500 || raw > MAX_RATE) return
        frontier = to
        if (elapsed > 150_000 || chars < 40 || raw < MIN_RATE) return
        // If a page overlaps previously read text, its dwell isn't a fresh sample.
        if (from < alreadyRead) return
        observations.addLast(raw)
        if (observations.size > 11) observations.removeFirst()
        if (observations.size < 3) return
        val median = observations.sorted()[observations.size / 2]
        rate += ((median - rate) * .16f).coerceIn(-rate * .015f, rate * .015f)
    }

    fun minutesLeft(total: Int): Int? {
        val offset = frontier ?: return null
        if (total <= 0) return null
        val exact = (total - offset).coerceAtLeast(0) / rate
        return if (exact >= 60f) (5 * ceil(exact / 5f)).toInt() else ceil(exact).toInt()
    }

    companion object {
        const val DEFAULT_RATE = 600f
        private const val MIN_RATE = 100f
        private const val MAX_RATE = 2000f
    }
}

/** Counts do not depend on font size, page packing, or renderer. */
internal class BookTextIndex(private val offsets: IntArray) {
    val total: Int get() = offsets.last()
    fun at(chapter: Int, textOffset: Int): Int =
        offsets[chapter] + textOffset.coerceIn(0, offsets[chapter + 1] - offsets[chapter])
}

internal fun readingPercent(fraction: Double, endVisible: Boolean): Int =
    if (endVisible) 100 else floor(fraction.coerceIn(0.0, 1.0) * 100).toInt().coerceAtMost(99)
