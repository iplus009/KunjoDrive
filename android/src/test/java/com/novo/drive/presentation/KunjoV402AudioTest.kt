package com.novo.drive.presentation

import com.novo.drive.core.bridge.AudioPlaybackState
import com.novo.drive.core.bridge.AudioQueueCursor
import com.novo.drive.core.bridge.AudioTrackItem
import com.novo.drive.core.bridge.KunjoBridgeImpl
import com.novo.drive.domain.model.AppLanguage
import com.novo.drive.presentation.gallery.GalleryTab
import com.novo.drive.presentation.music.formatAudioTime
import com.novo.drive.presentation.music.formatSpeedLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * KunjoV402AudioTest: Comprehensive Unit Verification for Kunjo Audio Studio & Bridge.
 * Verifies audio queue progression, streamUri/sizeBytes preservation, shuffle+repeat-off cursor,
 * speed labels, repeat cycling, audio boost, and language resolution integrity.
 */
class KunjoV402AudioTest {

    @Test
    fun testAudioBridgeQueueProgression() {
        val bridge = KunjoBridgeImpl()
        val tracks = listOf(
            AudioTrackItem(fileId = "track_1", title = "Song A", artist = "Artist A", sizeBytes = 5_000_000L, streamUri = "file:///a.mp3"),
            AudioTrackItem(fileId = "track_2", title = "Song B", artist = "Artist B", sizeBytes = 6_000_000L, streamUri = "file:///b.mp3"),
            AudioTrackItem(fileId = "track_3", title = "Song C", artist = "Artist C", sizeBytes = 7_000_000L, streamUri = "file:///c.mp3")
        )

        bridge.media.playQueue(tracks, 0)
        val initial = bridge.media.currentAudio.value
        assertNotNull(initial)
        assertEquals("track_1", initial?.fileId)
        assertEquals("Song A", initial?.title)
        assertEquals(5_000_000L, initial?.sizeBytes)
        assertEquals("file:///a.mp3", initial?.streamUri)
        assertTrue(initial?.isPlaying == true)

        // Advance to next
        bridge.media.skipNext()
        assertEquals("track_2", bridge.media.currentAudio.value?.fileId)
        assertEquals(6_000_000L, bridge.media.currentAudio.value?.sizeBytes)
        assertEquals("file:///b.mp3", bridge.media.currentAudio.value?.streamUri)

        // Advance to next again
        bridge.media.skipNext()
        assertEquals("track_3", bridge.media.currentAudio.value?.fileId)

        // Loop around
        bridge.media.skipNext()
        assertEquals("track_1", bridge.media.currentAudio.value?.fileId)

        // Go back
        bridge.media.skipPrevious()
        assertEquals("track_3", bridge.media.currentAudio.value?.fileId)
    }

    @Test
    fun testShuffleAndRepeatModes() {
        val bridge = KunjoBridgeImpl()
        assertFalse(bridge.media.isShuffleEnabled.value)
        assertEquals(0, bridge.media.repeatMode.value)

        bridge.media.toggleShuffle()
        assertTrue(bridge.media.isShuffleEnabled.value)

        bridge.media.toggleShuffle()
        assertFalse(bridge.media.isShuffleEnabled.value)

        // Cycle repeat: 0 -> 1 -> 2 -> 0
        bridge.media.cycleRepeatMode()
        assertEquals(1, bridge.media.repeatMode.value) // Repeat All
        bridge.media.cycleRepeatMode()
        assertEquals(2, bridge.media.repeatMode.value) // Repeat One
        bridge.media.cycleRepeatMode()
        assertEquals(0, bridge.media.repeatMode.value) // Off
    }

    @Test
    fun testAudioBoostClamping() {
        val bridge = KunjoBridgeImpl()
        assertEquals(1.0f, bridge.media.audioBoostMultiplier.value, 0.001f)

        bridge.media.setAudioBoost(1.5f)
        assertEquals(1.5f, bridge.media.audioBoostMultiplier.value, 0.001f)

        // Above max 2.0x
        bridge.media.setAudioBoost(2.8f)
        assertEquals(2.0f, bridge.media.audioBoostMultiplier.value, 0.001f)

        // Below min 1.0x
        bridge.media.setAudioBoost(0.5f)
        assertEquals(1.0f, bridge.media.audioBoostMultiplier.value, 0.001f)
    }

    @Test
    fun testAudioTimeAndSpeedFormatting() {
        assertEquals("0:00", formatAudioTime(0L))
        assertEquals("0:42", formatAudioTime(42_000L))
        assertEquals("3:42", formatAudioTime(222_000L))
        assertEquals("10:05", formatAudioTime(605_000L))

        assertEquals("0.5x", formatSpeedLabel(0.5f))
        assertEquals("0.75x", formatSpeedLabel(0.75f))
        assertEquals("1x", formatSpeedLabel(1.0f))
        assertEquals("1.25x", formatSpeedLabel(1.25f))
        assertEquals("1.5x", formatSpeedLabel(1.5f))
        assertEquals("2x", formatSpeedLabel(2.0f))
    }

    @Test
    fun testAudioPlaybackStateEqualityWithArtwork() {
        val art1 = byteArrayOf(1, 2, 3)
        val art2 = byteArrayOf(1, 2, 3)
        val art3 = byteArrayOf(9, 8, 7)

        val a = AudioPlaybackState("1", "Track", "Artist", 1000L, 0L, true, album = "Album", artworkBytes = art1)
        val b = AudioPlaybackState("1", "Track", "Artist", 1000L, 0L, true, album = "Album", artworkBytes = art2)
        val c = AudioPlaybackState("1", "Track", "Artist", 1000L, 0L, true, album = "Album", artworkBytes = art3)

        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
    }

    @Test
    fun testAudioQueueCursorShuffleRepeatOffTerminates() {
        val tracks = listOf(
            AudioTrackItem("a", "A"),
            AudioTrackItem("b", "B"),
            AudioTrackItem("c", "C")
        )
        val cursor = AudioQueueCursor(random = Random(99), wrapManualSkip = false)
        cursor.setQueue(tracks, 0)
        cursor.setShuffle(true, "a")
        cursor.setRepeatMode(0)

        val first = cursor.next("a", fromTrackEnd = true) as AudioQueueCursor.NextOutcome.PlayTrack
        val second = cursor.next(tracks[first.index].fileId, fromTrackEnd = true) as AudioQueueCursor.NextOutcome.PlayTrack
        assertNotEquals(first.index, second.index)

        val end = cursor.next(tracks[second.index].fileId, fromTrackEnd = true)
        assertEquals(AudioQueueCursor.NextOutcome.StopAtEnd, end)
    }

    @Test
    fun testGalleryTabsEnumeration() {
        val tabs = GalleryTab.entries
        assertEquals(4, tabs.size)
        assertEquals(GalleryTab.ALL, tabs[0])
        assertEquals(GalleryTab.PHOTOS, tabs[1])
        assertEquals(GalleryTab.VIDEOS, tabs[2])
        assertEquals(GalleryTab.ALBUMS, tabs[3])
    }

    @Test
    fun testAppLanguageCodeMapping() {
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromCode("en"))
        assertEquals(AppLanguage.BENGALI, AppLanguage.fromCode("bn"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromCode("system"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromCode(null))
    }
}
