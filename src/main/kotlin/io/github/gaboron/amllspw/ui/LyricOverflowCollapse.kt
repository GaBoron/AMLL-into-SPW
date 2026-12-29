package io.github.gaboron.amllspw.ui

import io.github.gaboron.amllspw.timeline.SpringMotion

/** Fade and fold completed paragraphs in a continuous cascade between retained voices. */
internal class LyricOverflowCollapse {
    class Row {
        // Critical progress gives a roughly 400 ms fade followed by a softer height close.
        private val fold = SpringMotion(0f, 20f, 8.944272f)
        var hidden = false
            private set
        private var deadline: Long? = null

        fun reveal() {
            hidden = false
            deadline = null
        }

        fun collapse(onset: Long?) {
            hidden = true
            if (onset != null && onset < (deadline ?: Long.MAX_VALUE)) deadline = onset
        }

        private val progress: Float get() = fold.value.coerceIn(0f, 1f)
        val opacity: Float get() = 1f - ease(progress / .55f)
        val scale: Float get() = .97f + .03f * opacity
        val expansion: Float get() = 1f - ease((progress - .48f) / .52f)
        val collapsing: Boolean get() = hidden && expansion > .001f

        fun update(dt: Float, immediate: Boolean, timeMs: Long, rate: Float) {
            val target = if (hidden) 1f else 0f
            if (fold.value == target && fold.velocity == 0f) return
            val onset = deadline
            if (immediate) fold.snap(target)
            else if (onset != null) {
                // Leave a few frames for settling. Recompute the remaining travel on
                // rate changes, keeping both eased phases continuous on short cues.
                val remaining = (onset - timeMs) / (1000f * rate) - .1f
                if (remaining <= dt) fold.snap(1f)
                else fold.snap(progress + (1f - progress) * dt / remaining)
            } else fold.update(target, dt)
        }

        private fun ease(value: Float): Float {
            val t = value.coerceIn(0f, 1f)
            // Zero speed and acceleration at each phase boundary avoid a visible handoff.
            return (t * t * t * (t * (t * 6f - 15f) + 10f)).coerceIn(0f, 1f)
        }
    }

    var rows = emptyList<Row>(); private set
    var latestOnly = false; private set
    var previewBottom = 0f; private set
    private var cooldown = 0f
    private var nextOverlap = Long.MAX_VALUE

    fun due(timeMs: Long, rate: Float) = nextOverlap != Long.MAX_VALUE &&
        nextOverlap - timeMs <= LOOKAHEAD_MS * rate.coerceIn(.1f, 8f)

    fun prepare(count: Int, seek: Boolean) {
        val changed = rows.size != count
        if (changed) {
            rows = List(count) { Row() }
        }
        if (changed || seek) {
            // Re-evaluate which rows fit after a jump, while unfolding from their current
            // spring progress instead of replacing a partly hidden row with a visible one.
            rows.forEach { it.reveal() }
            cooldown = 0f
            latestOnly = false
        }
    }

    fun update(groups: List<GroupLayout>, geometry: LyricGeometry, timeMs: Long, viewportHeight: Float,
        dt: Float, enabled: Boolean, immediate: Boolean, playbackRate: Float, focus: Int? = null): Boolean {
        val step = dt.coerceIn(0f, .064f)
        val rate = playbackRate.coerceIn(.1f, 8f)
        previewBottom = 0f
        nextOverlap = Long.MAX_VALUE
        cooldown = (cooldown - step).coerceAtLeast(0f)
        rows.forEachIndexed { index, row ->
            if (!enabled || index == focus || groups[index].endMs > timeMs) {
                row.reveal()
            }
        }
        val span = lyricVisibleSpan(groups, geometry, timeMs, focus)
        val available = viewportHeight - lyricViewportTopMargin(viewportHeight) - lyricViewportBottomMargin(viewportHeight)
        latestOnly = false
        if (enabled && viewportHeight > 0f && span != null) {
            latestOnly = !plan(groups, geometry, timeMs, rate, available, span, focus, null)
            anticipate(groups, geometry, timeMs, rate, available, span, focus)
        }
        var changed = false
        for (row in rows) {
            val before = row.expansion
            row.update(step, immediate, timeMs, rate)
            if (before != row.expansion) changed = true
        }
        return changed
    }

    private fun anticipate(groups: List<GroupLayout>, geometry: LyricGeometry, timeMs: Long, rate: Float,
        available: Float, current: LyricVisibleSpan, focus: Int?) {
        // Only a voice surviving the next onset can require a gap to close.
        val retainedUntil = (current.firstGroup..current.lastGroup).maxOf { groups[it].endMs }
        var previousStart = timeMs
        for (next in current.lastGroup + 1 until groups.size) {
            val onset = groups[next].startMs
            if (onset >= retainedUntil) break
            if (onset <= previousStart) continue
            if (onset - timeMs > LOOKAHEAD_MS * rate) {
                nextOverlap = onset
                break
            }
            previousStart = onset
            val future = lyricVisibleSpan(groups, geometry, onset) ?: continue
            plan(groups, geometry, timeMs, rate, available, future, focus, onset)
        }
    }

    // Count all recoverable space for framing, even when the cascade starts only one fade.
    private fun plan(groups: List<GroupLayout>, geometry: LyricGeometry, timeMs: Long, rate: Float,
        available: Float, span: LyricVisibleSpan, focus: Int?, onset: Long?): Boolean {
        val middle = span.firstGroup + 1 until span.lastGroup
        var required = span.bottom - span.top
        for (index in middle) {
            val row = rows[index]
            if (!row.hidden) continue
            required -= geometry.heights[index]
            if (onset != null && row.collapsing) row.collapse(onset)
        }
        for (index in middle) {
            if (required <= available) break
            val row = rows[index]
            if (index == focus || row.hidden || groups[index].endMs > timeMs) continue
            required -= geometry.heights[index]
            // Stagger when possible, then overlap fades for a short cue.
            val canStart = when {
                onset == null -> cooldown == 0f && rows.none { it.hidden && it.opacity > .15f }
                else -> cooldown == 0f || onset - timeMs <= 950f * rate
            }
            if (canStart) {
                row.collapse(onset)
                cooldown = .18f
            }
        }
        if (onset != null && middle.any { rows[it].hidden }) {
            previewBottom = maxOf(previewBottom, span.bottom)
        }
        return required <= available
    }

    companion object {
        const val LOOKAHEAD_MS = 1300L
    }
}
