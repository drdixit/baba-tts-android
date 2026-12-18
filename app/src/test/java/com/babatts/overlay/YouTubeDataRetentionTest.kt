package com.babatts.overlay

import com.babatts.overlay.capture.youtube.YouTubeDataRetention
import com.babatts.overlay.capture.youtube.YouTubeDataRetention.Action
import com.babatts.overlay.capture.youtube.YouTubeDataRetention.DAY_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeDataRetentionTest {
    private val now = 1_800_000_000_000L

    private fun actionAtAge(days: Long) = YouTubeDataRetention.actionFor(now - days * DAY_MS, now)

    @Test
    fun refreshesWeeklyAndDeletesBeforeThirtyDays() {
        assertEquals(Action.KEEP, actionAtAge(0))
        assertEquals(Action.KEEP, actionAtAge(6))
        assertEquals(Action.REFRESH, actionAtAge(7))
        assertEquals(Action.REFRESH, actionAtAge(27))
        assertEquals(Action.REFRESH_OR_DELETE, actionAtAge(28))
        assertEquals(Action.REFRESH_OR_DELETE, actionAtAge(400))
        assertTrue(YouTubeDataRetention.DELETE_AFTER_MS <= 29 * DAY_MS)
    }

    @Test
    fun unknownOrFutureSaveTimeIsDueForRefreshButNotDeleted() {
        for (stored in listOf(0L, -1L, now + DAY_MS)) {
            val savedAt = YouTubeDataRetention.effectiveSavedAt(stored, now)
            assertEquals(Action.REFRESH, YouTubeDataRetention.actionFor(savedAt, now))
        }
    }

    @Test
    fun knownSaveTimeIsKept() {
        val stored = now - 3 * DAY_MS
        assertEquals(stored, YouTubeDataRetention.effectiveSavedAt(stored, now))
        assertEquals(now, YouTubeDataRetention.effectiveSavedAt(now, now))
    }
}
