package io.github.gaboron.amllspw.verify

object RegressionChecks {
    @JvmStatic
    fun main(args: Array<String>) {
        verifySpectrumEnvelope()
        verifyFooterProtocol()
        verifyConcurrentFooterUpdate()
        verifyHostLyricsAvailability()
        verifyPlayerExtensions()
        verifyGlassSubmenuMotion()
        verifyPlayerMoreMenu()
        verifyPlayerQueue()
        verifyPlayerFirstRender()
        verifyLyricLoop()
        verifyLyricScrolling()
        verifyPlayerSeekPreview()
        verifyLyricTimeHint()
        verifyArtworkFlow()
        verifyAnimatedCover()
        verifyImmersiveCover()
        verifyPlayerFeedback()
        verifyPlayerMix()
    }
}
