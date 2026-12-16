package io.github.gaboron.amllspw.ui

/** Background slots follow their reveal animation; interludes reserve a real slot. */
internal class LyricGeometry(count: Int) {
    val tops = FloatArray(count)
    // Exclude the interlude slot when carrying animated lyric-height changes into springs.
    val lyricTops = FloatArray(count)
    val heights = FloatArray(count)
    val mainHeights = FloatArray(count)
    val backgroundOffsets = FloatArray(count)
    var interludeTop: Float? = null; private set
    var footerTop = 0f; private set
    var lyricHeight = 0f; private set
    var totalHeight = 0f; private set

    fun measure(groups: List<GroupLayout>, rows: List<ViewportMotion.RowMotion>, interludeBefore: Int?,
        slotHeight: Float, footerHeight: Float, overflow: List<LyricOverflowCollapse.Row>) {
        interludeTop = null
        var top = 0f
        var lyricTop = 0f
        groups.forEachIndexed { index, group ->
            if (index == interludeBefore) {
                interludeTop = top
                top += slotHeight
            }
            tops[index] = top
            lyricTops[index] = lyricTop
            val background = group.backgroundHeight
            mainHeights[index] = group.height - background
            val revealed = (1f + rows[index].backgroundSlide.value / 80f).coerceIn(0f, 1f)
            backgroundOffsets[index] = -.8f * background * (1f - revealed)
            heights[index] = (mainHeights[index] + background * revealed) *
                overflow[index].expansion.coerceIn(0f, 1f)
            top += heights[index]
            lyricTop += heights[index]
        }
        footerTop = top
        lyricHeight = lyricTop
        totalHeight = top + footerHeight
    }
}
