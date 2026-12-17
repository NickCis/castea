package ar.wss.castea.cast

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaPlaybackRulesTest {
    @Test
    fun transitioningIsNotSuccess() {
        assertFalse(DlnaPlaybackRules.isConfirmed("TRANSITIONING", advanced = false))
        assertTrue(DlnaPlaybackRules.isAmbiguous(true, "TRANSITIONING", advanced = false))
    }

    @Test
    fun playingIsConfirmed() {
        assertTrue(DlnaPlaybackRules.isConfirmed("PLAYING", advanced = false))
        assertFalse(DlnaPlaybackRules.isAmbiguous(true, "PLAYING", advanced = false))
    }

    @Test
    fun advancingPositionIsConfirmed() {
        assertTrue(DlnaPlaybackRules.isConfirmed("TRANSITIONING", advanced = true))
        assertFalse(DlnaPlaybackRules.isAmbiguous(true, "TRANSITIONING", advanced = true))
    }

    @Test
    fun stoppedIsFailure() {
        assertTrue(DlnaPlaybackRules.isFailure("STOPPED"))
        assertTrue(DlnaPlaybackRules.isFailure("NO_MEDIA_PRESENT"))
        assertFalse(DlnaPlaybackRules.isAmbiguous(true, "STOPPED", advanced = false))
    }

    @Test
    fun missingStateIsAmbiguousWhenVerifying() {
        assertTrue(DlnaPlaybackRules.isAmbiguous(true, null, advanced = false))
        assertFalse(DlnaPlaybackRules.isAmbiguous(false, null, advanced = false))
    }
}
