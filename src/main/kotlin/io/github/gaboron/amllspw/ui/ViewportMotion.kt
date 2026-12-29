package io.github.gaboron.amllspw.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import io.github.gaboron.amllspw.timeline.LyricTimeline
import io.github.gaboron.amllspw.timeline.SpringMotion
import io.github.gaboron.amllspw.timeline.ActivationEnvelope
import io.github.gaboron.amllspw.timeline.CubicBezier
import kotlin.math.abs
import kotlin.math.sqrt

internal const val BACKGROUND_VOICE_OPACITY = .4f

internal class ViewportMotion(private val wake: () -> Unit = {}, private val original: Boolean = false) {
    data class VoiceMotion(val scale: SpringMotion = SpringMotion(1f), val opacity: SpringMotion = SpringMotion(1f),
        val highlight: ActivationEnvelope = ActivationEnvelope(),
        val blur: LyricBlurMotion = LyricBlurMotion(),
        val visibility: ActivationEnvelope = ActivationEnvelope(1f, .4f, .4f, CubicBezier(.25f, .1f, .25f, 1f)),
        val hover: ActivationEnvelope = ActivationEnvelope(0f, .25f, .25f, CubicBezier(.25f, .1f, .25f, 1f)))
    data class RowMotion(val y: SpringMotion, val voices: List<VoiceMotion>, val scale: SpringMotion = SpringMotion(.97f, 90f, 18f),
        val backgroundSlide: SpringMotion = SpringMotion(-80f), var expanded: Boolean = false,
        var overflowOpacity: Float = 1f, var overflowScale: Float = 1f)
    data class Hit(val bounds: Rect, val positionMs: Long, val documentIndex: Int, val marker: Rect? = null,
        val projection: LyricProjection? = null) {
        fun contains(point: Offset) = projection?.contains(point) ?: bounds.contains(point)
    }
    var hits: List<Hit> = emptyList()
    var height = 0f
    var interludeY: Float? = null; private set
    val footer = LyricFooterMotion()
    private var rows = emptyList<RowMotion>()
    private class Buffers(rows: List<RowMotion>) {
        val constraints by lazy(LazyThreadSafetyMode.NONE) { LyricRowConstraints(rows.size) }
        val positions = rows.map { it.y }
        val active = BooleanArray(rows.size)
        val free = BooleanArray(rows.size)
        val minimumY = FloatArray(rows.size)
        val targets = FloatArray(rows.size)
        val shifts = FloatArray(rows.size)
        val extents = MutableList<LyricRowExtent?>(rows.size) { null }
        var current = LyricGeometry(rows.size)
        var spare = LyricGeometry(rows.size)
    }
    private lateinit var buffers: Buffers
    private var focus = -1
    private var focusStamp = 0L
    private var manualUntil = 0L
    private val browse = LyricManualScroll()
    private var currentOffset = 0f
    private var lastNow = System.nanoTime()
    private var seekUntil = 0L
    private val seekFollow = LyricSeekFollow()
    private val overflow = LyricOverflowCollapse()
    private var readingStep = 0
    private val staggerSpacing = LyricStaggerSpacing()
    private var originalStagger: OriginalStagger? = null

    // A settled solo phrase still paints word timing, but its rows need no further integration
    // until the next voice boundary, reading step, or anticipatory scroll.
    private data class Framing(val height: Float, val position: Float, val anchor: Float, val hidePassed: Boolean,
        val immediate: Boolean, val footerHeight: Float, val footerBlur: Boolean, val playing: Boolean?)
    private var lastFraming: Framing? = null
    private var lastGroups: List<GroupLayout>? = null
    private var lastFrame: LyricTimeline.Frame? = null
    private var stableSeconds = 0f
    private var followAnchor = 0f
    private var settledRange: IntRange? = null
    val drawRange: IntRange get() = settledRange ?: rows.indices

    private var pendingScroll = false
    private var pendingSeek: Long? = null

    fun scroll(delta: Float, now: Long = lastNow) {
        wake()
        pendingScroll = true
        pendingSeek = null
        seekFollow.cancel()
        if (now >= manualUntil) browse.start(currentOffset)
        manualUntil = now + 3_000_000_000
        browse.move(-delta)
    }
    fun follow() {
        wake()
        pendingScroll = false
        pendingSeek = null
        manualUntil = 0
        seekFollow.cancel()
    }
    fun followAfterSeek(positionMs: Long) {
        wake()
        pendingScroll = false
        pendingSeek = positionMs
        browse.start(currentOffset)
        manualUntil = 0
        seekFollow.request(positionMs, lastNow)
    }
    fun isManual(now: Long) = now < manualUntil || seekFollow.isWaiting(now)

    fun update(groups: List<GroupLayout>, activeGroup: Int, timeMs: Long, dt: Float, now: Long, seek: Boolean,
        interludeBefore: Int? = null, slotHeight: Float = 0f, playing: Boolean? = null, hidePassed: Boolean = false, immediate: Boolean = false,
        playbackRate: Float = 1f,
        footerHeight: Float = 0f, endOfLyrics: Boolean = false, footerBlurEnabled: Boolean = true,
        alignPosition: Float = .35f, alignAnchor: Float = .35f, frame: LyricTimeline.Frame? = null,
        spring: Boolean = true, scrolling: Boolean = false): List<RowMotion> {
        // A paused viewport may have spent seconds without receiving a frame.
        if (pendingScroll || scrolling && manualUntil != 0L) manualUntil = now + 3_000_000_000L
        browse.advance(now, pendingScroll, scrolling)
        pendingSeek?.let { seekFollow.request(it, now) }
        pendingScroll = false
        pendingSeek = null
        lastNow = now
        seekFollow.update(timeMs, now)
        val manual = isManual(now)
        val framing = Framing(height, alignPosition, alignAnchor, hidePassed, immediate, footerHeight,
            footerBlurEnabled, playing)
        val eligible = frame != null && frame.active.size == 1 && !manual && !seek && now >= seekUntil &&
            !endOfLyrics && interludeBefore == null && activeGroup in groups.indices
        if (eligible && lastFrame === frame && lastGroups === groups && lastFraming == framing) {
            stableSeconds += dt
            if (stableSeconds >= 2.5f && !overflow.due(timeMs, playbackRate)) {
                val lead = if (immediate || original) LyricScrollLead(followAnchor) else
                    lyricScrollLead(groups, buffers.current, activeGroup, timeMs, height, followAnchor, playbackRate)
                if (lead.offset == currentOffset && lead.step == readingStep) {
                    if (settledRange == null) {
                        val first = rows.indices.firstOrNull { rows[it].y.value + groups[it].height >= -height } ?: rows.size
                        val last = rows.indexOfLast { it.y.value <= height * 2 }
                        settledRange = first..last
                    }
                    return rows
                }
                stableSeconds = 0f
            }
        } else stableSeconds = 0f
        lastFrame = if (eligible) frame else null
        lastGroups = groups
        lastFraming = framing
        settledRange = null
        // Signed footer travel remains part of the framing until its compression has recovered.
        val footerPresent = footerHeight != 0f
        val stretchLimit = if (immediate || !spring) 0f else height * .12f
        if (groups.isEmpty()) {
            interludeY = null
            browse.bounds(-height * .3f, maxOf(0f, footerHeight - height * .38f), stretchLimit)
            val offset = if (manual) browse.target else 0f
            currentOffset = offset
            footer.update(height * .52f - offset, footerPresent, true, 0f, height, dt, immediate, 170f, 28f)
            return emptyList()
        }
        val first = rows.size != groups.size
        if (first) {
            rows = groups.map { RowMotion(SpringMotion(it.top), it.rows.map { VoiceMotion() }) }
            buffers = Buffers(rows)
            if (original) originalStagger = OriginalStagger(rows.size)
        }
        // A seek changes the targets, not the current animation samples. Only the first
        // layout or explicitly disabled motion bypasses the reveal/fade/scale transitions.
        val snap = first || immediate
        val active = buffers.active
        rows.forEachIndexed { index, row ->
            active[index] = frame?.highlightedGroups?.contains(index) ?: groups[index].activeAt(timeMs)
            row.expanded = active[index] || manual || playing == false
            val slide = if (row.expanded) 0f else -80f
            row.backgroundSlide.configure(225f, 30f)
            if (snap) row.backgroundSlide.snap(slide) else row.backgroundSlide.updateBounded(slide, dt)
        }
        val timelineFocus = activeGroup.coerceIn(groups.indices)
        overflow.prepare(groups.size, seek)
        // Keep the last frame intact until the anchor shift has been applied.
        val geometry = buffers.spare
        geometry.measure(groups, rows, interludeBefore, slotHeight, footerHeight, overflow.rows)
        val changed = !original && overflow.update(groups, geometry, timeMs, height, dt,
            !manual && playing != false && interludeBefore == null, immediate, playbackRate,
            focus = timelineFocus.takeIf { interludeBefore == null })
        if (changed) geometry.measure(groups, rows, interludeBefore, slotHeight, footerHeight, overflow.rows)
        val focusIndex = (if (overflow.latestOnly) groups.indexOfLast { group -> group.startMs <= timeMs }
            else timelineFocus).coerceIn(groups.indices)
        // Like upstream, manual browsing freezes the previous footer focus. The bottom is a
        // separate target, never a synthetic timed lyric or a focus inferred from the last row.
        val footerFocused = footerPresent && (if (manual) footer.focused else endOfLyrics)
        val motionFocus = if (footerFocused) groups.size else focusIndex
        if (seek) seekUntil = now + 650_000_000
        val focal = if (footerFocused) geometry.footerTop + footerHeight * .5f else
            geometry.interludeTop?.let { it + slotHeight / 2 } ?: (geometry.tops[focusIndex] + geometry.mainHeights[focusIndex] * alignAnchor)
        val aligned = focal - height * alignPosition
        val maxOffset = if (footerPresent) maxOf(0f, geometry.totalHeight - height * alignPosition) else maxOf(0f, geometry.tops.last())
        val solo = !immediate && !manual && !footerFocused && interludeBefore == null && active.indices.none { it != focusIndex && active[it] }
        val anchor = if (original || overflow.latestOnly && !solo) aligned else lyricScrollAnchor(groups, geometry, timeMs, height, aligned,
            focus = focusIndex.takeIf { !footerFocused && interludeBefore == null },
            previewBottom = overflow.previewBottom)
        val lead = if (solo && !original && overflow.previewBottom == 0f)
            lyricScrollLead(groups, geometry, focusIndex, timeMs, height, anchor, playbackRate)
        else LyricScrollLead(anchor)
        if ((!solo && !immediate) || overflow.latestOnly || overflow.rows.any { it.hidden }) lastFrame = null
        followAnchor = anchor
        if (lead.offset != currentOffset || lead.step != readingStep) stableSeconds = 0f
        val followOffset = lead.offset
        val newStep = readingStep != lead.step
        if (motionFocus != focus || newStep) {
            focus = motionFocus
            readingStep = lead.step
            focusStamp = now
        }
        browse.bounds(-height * .65f, maxOffset, stretchLimit)
        val offset = if (manual) browse.target else followOffset
        // Lyric reveal/collapse already animates its height and carries its displacement.
        // Interlude insertion/removal is a new scroll target: keep screen positions and
        // momentum intact so the outgoing lead completes its exit animation.
        val previous = buffers.current
        val layoutShifts = buffers.shifts
        if (!first && !seek && !immediate) {
            fun lyricOffset(layout: LyricGeometry): Float {
                val preferred = layout.lyricTops[focusIndex] + layout.mainHeights[focusIndex] * alignAnchor - height * alignPosition
                return if (original || overflow.latestOnly && !solo) preferred else
                    lyricScrollAnchor(groups, layout, timeMs, height, preferred, focusIndex, includeInterlude = false,
                        previewBottom = overflow.previewBottom)
            }
            val anchorShift = when {
                manual -> 0f
                footerFocused -> geometry.lyricHeight - previous.lyricHeight
                interludeBefore != null -> geometry.lyricTops[focusIndex] - previous.lyricTops[focusIndex]
                // Carry layout changes around the actual framing anchor, which can be a
                // retained upper voice rather than the newest lead during a crowded passage.
                else -> lyricOffset(geometry) - lyricOffset(previous)
            }
            rows.forEachIndexed { index, row ->
                layoutShifts[index] = geometry.lyricTops[index] - previous.lyricTops[index] - anchorShift
                row.y.value += layoutShifts[index]
            }
        } else layoutShifts.fill(0f)
        buffers.current = geometry
        buffers.spare = previous
        val seeking = now < seekUntil
        // Retained voices may rebound through the viewport margin; only the actual edge
        // is a stop, rather than the voice's final resting position.
        val minimumY = buffers.minimumY
        val targets = buffers.targets
        val free = buffers.free
        for (index in rows.indices) {
            minimumY[index] = if (rows[index].y.value >= -.01f && active[index] && index < focusIndex &&
                !overflow.latestOnly && !seeking && !manual && geometry.tops[index] >= followOffset) 0f
                else Float.NEGATIVE_INFINITY
            targets[index] = geometry.tops[index] - offset
            free[index] = seeking || active[index] || manual
        }
        val policy = if (manual && browse.atEdge) OriginalSpring(400f, 40f)
        else if (original) originalSpring(
            groups.getOrNull(focusIndex - 1)?.let { groups[focusIndex].startMs - it.startMs },
            seeking || interludeBefore != null, endOfLyrics) else null
        val motionStiffness = policy?.stiffness ?: if (seeking) 90f else 76f
        // A damping ratio of .72 gives one restrained rebound (about 4%) per line change.
        val motionDamping = policy?.damping ?: if (seeking) 15f else sqrt(motionStiffness) * 1.44f
        rows.forEach { it.y.configure(motionStiffness, motionDamping) }
        // Collision bounds must match the text painted on this frame, including voices
        // restored by a seek and the first visible frame of a backing-voice fade.
        rows.forEachIndexed { index, row ->
            row.overflowOpacity = overflow.rows[index].opacity
            row.overflowScale = overflow.rows[index].scale
            val scale = if (active[index]) 1f else .97f
            if (original) row.scale.configure(100f, 25f)
            if (snap) row.scale.snap(scale)
            else row.scale.update(scale, dt)
            row.voices.forEachIndexed { voiceIndex, voice ->
                val line = groups[index].rows[voiceIndex].line
                val voiceScale = if (line.background && !active[index]) .75f else 1f
                val opacity = if (!line.background) 1f else if (row.expanded) BACKGROUND_VOICE_OPACITY else 0f
                voice.highlight.update(active[index], dt, snap)
                voice.visibility.update(!hidePassed || active[index] || timeMs < groups[index].endMs, dt, snap)
                if (snap) { voice.scale.snap(voiceScale); voice.opacity.snap(opacity) }
                else { voice.scale.update(voiceScale, dt); voice.opacity.update(opacity, dt) }
            }
        }
        val extents = buffers.extents
        if (!original && !snap && !manual && !footerFocused) {
            groups.forEachIndexed { index, group ->
                val row = rows[index]
                extents[index] = lyricRowExtent(group, row.backgroundSlide.value, extents[index]) { voice ->
                    val state = row.voices[voice]
                    state.opacity.value * state.visibility.value * row.overflowOpacity > .01f
                }
            }
        }
        val elapsed = (now - focusStamp) / 1e9f
        val positions = buffers.positions
        val constrain = !snap && !manual && !footerFocused
        currentOffset = offset
        if (original) {
            originalStagger?.update(rows, groups, targets, motionFocus, elapsed, dt, snap, seeking || manual, spring)
        } else {
            staggerSpacing.update(positions, targets, extents, motionFocus, elapsed, dt, height, free,
                constrain, layoutShifts, newStep)
            positions.forEachIndexed { index, spring ->
                val target = staggerSpacing.target(index, targets[index], elapsed, free[index])
                if (snap) spring.snap(target) else spring.update(target, dt)
            }
            if (constrain) buffers.constraints.constrainLyricSprings(positions, extents, focusIndex, minimumY, motionStiffness)
        }
        val footerStagger = (abs(groups.size - motionFocus) * 45L).coerceAtMost(270) * 1_000_000
        // Seeks retarget the current footer animation; only disabling motion skips transitions.
        footer.update(geometry.footerTop - offset, footerPresent, footerFocused,
            if (!footerBlurEnabled || footerFocused || manual) 0f else (1 + groups.size - focusIndex).coerceAtMost(5).toFloat(),
            height, dt, immediate, motionStiffness, motionDamping,
            first || seeking || manual || now - focusStamp >= footerStagger)
        // The slot moves with the following row, including manual scroll and follow return.
        // A separate spring can arrive first and paint the dots over lyrics still in transit.
        interludeY = interludeBefore?.takeIf { it in rows.indices }?.let { index ->
            rows[index].y.value - slotHeight / 2
        }
        return rows
    }
}
