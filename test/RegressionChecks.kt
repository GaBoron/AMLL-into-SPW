package io.github.gaboron.amllspw.verify

import io.github.gaboron.amllspw.host.decodeQueue
import io.github.gaboron.amllspw.host.decodeSpectrum
import io.github.gaboron.amllspw.host.externalModes

private fun verifyExternalSources() {
    val row = arrayOf("17", "Title", "Artist")
    check(decodeQueue(arrayOf(row))?.single()?.id == "17")
    check(decodeQueue(arrayOf(row, row)) == null && decodeQueue(arrayOf(arrayOf("0"))) == null)
    check(decodeSpectrum(arrayOf<Any>(44100, FloatArray(64)))?.sampleRate == 44100)
    check(decodeSpectrum(arrayOf<Any>(48000, FloatArray(64) { Float.NaN })) == null)
    check(externalModes.values.toList() == listOf("CircleEnd", "Circle", "RepeatOne", "Random"))
}

object RegressionChecks {
    @JvmStatic
    fun main(args: Array<String>) {
        verifyPluginPackage(args.single())
        verifyDiagnostics()
        verifyMotionPreferences()
        verifyExternalSources()
        verifyOriginalPlayer()
        verifySpectrumEnvelope()
        verifyDynamicVolume()
        verifyFooterProtocol()
        verifyConcurrentFooterUpdate()
        verifyHostLyricsAvailability()
        verifyTogetherPlayback()
        verifyPlayerExtensions()
        verifyGlassSubmenuMotion()
        verifyPlayerMoreMenu()
        verifyPlayerQueue()
        verifyPlayerFirstRender()
        verifyPlayerStages()
        verifyBadApple()
        verifySungSweep()
        verifyLyricOrbit()
        verifyHdrLyrics()
        verifyLyricLoop()
        verifyLyricShare()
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
