package com.babatts.overlay.capture.youtube

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.babatts.overlay.capture.ScreenCaptureManager
import com.babatts.overlay.capture.ScreenCaptureService
import com.babatts.overlay.service.FloatingOverlayService
import com.babatts.overlay.ui.YouTubeChannelSheet

/**
 * YouTube's Developer Policies (III.E.4) require stored API data to be refreshed or deleted within
 * 30 days. Refreshes the saved channel details weekly, and deletes them when that keeps failing.
 * Runs when the app opens and once a day in the background ([YouTubeDataRetentionJob]).
 */
object YouTubeDataRetention {
    private const val TAG = "YouTubeDataRetention"
    private const val JOB_ID = 3001
    private const val PREF_RESOLVED_SEEN_AT = "overlay_yt_resolved_seen_at"

    internal const val DAY_MS = 24L * 60 * 60 * 1000
    internal const val REFRESH_AFTER_MS = 7 * DAY_MS

    /** Two days short of 30: the daily job can run up to a day or so late. */
    internal const val DELETE_AFTER_MS = 28 * DAY_MS

    internal enum class Action { KEEP, REFRESH, REFRESH_OR_DELETE }

    internal fun actionFor(savedAtMs: Long, nowMs: Long): Action {
        val age = nowMs - savedAtMs
        return when {
            age >= DELETE_AFTER_MS -> Action.REFRESH_OR_DELETE
            age >= REFRESH_AFTER_MS -> Action.REFRESH
            else -> Action.KEEP
        }
    }

    /**
     * When the data counts as saved. Data from before this was tracked, or stamped in the future by
     * a wrong clock, is due for a refresh now but isn't deleted on the first failed attempt.
     */
    internal fun effectiveSavedAt(storedMs: Long, nowMs: Long): Long =
        if (storedMs in 1..nowMs) storedMs else nowMs - REFRESH_AFTER_MS

    fun schedule(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (scheduler.getPendingJob(JOB_ID) != null) return
        scheduler.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(context, YouTubeDataRetentionJob::class.java))
                .setPeriodic(DAY_MS)
                .setPersisted(true)
                .build()
        )
    }

    /** Makes network calls. Returns true when stored details were refreshed or deleted. */
    @Synchronized
    fun runBlocking(
        context: Context,
        api: YouTubeLiveApi = YouTubeLiveApi(),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val lookupDeleted = deleteOldChannelLookup(context, nowMs)
        return refreshOrDeleteChannel(context, api, nowMs) || lookupDeleted
    }

    private fun refreshOrDeleteChannel(context: Context, api: YouTubeLiveApi, nowMs: Long): Boolean {
        val gen = YouTubeAuthHelper.currentGeneration()
        val channelId = ScreenCaptureManager.loadYouTubeChannelId(context)
        if (channelId.isBlank()) return false

        val stored = ScreenCaptureManager.loadYouTubeChannelCheckedAt(context)
        val savedAt = effectiveSavedAt(stored, nowMs)
        if (savedAt != stored) {
            YouTubeAuthHelper.ifCurrent(gen) {
                ScreenCaptureManager.saveYouTubeChannelCheckedAt(context, savedAt)
            }
        }
        val action = actionFor(savedAt, nowMs)
        if (action == Action.KEEP) return false

        if (refreshChannel(context, api, channelId, gen, nowMs)) return true
        // A rejected token already deleted everything.
        if (ScreenCaptureManager.loadYouTubeChannelId(context).isBlank()) return true
        if (action != Action.REFRESH_OR_DELETE || ScreenCaptureService.isRunning) return false
        Log.i(TAG, "Saved YouTube channel details couldn't be refreshed in time; deleting them")
        return YouTubeAuthHelper.forgetSignIn(context, gen)
    }

    private fun refreshChannel(
        context: Context,
        api: YouTubeLiveApi,
        channelId: String,
        gen: Long,
        nowMs: Long
    ): Boolean {
        val token = YouTubeAuthHelper.authorizeSilentlyBlocking(context) ?: return false
        return try {
            val (channel, verifiedToken) = api.executeWithAuthRetry(
                initialToken = token,
                refreshTokenSilently = { YouTubeAuthHelper.authorizeSilentlyBlocking(context, it) }
            ) { api.fetchOwnChannel(it) }
            if (channel.id != channelId) return false
            val streamId = ScreenCaptureManager.loadYouTubeLiveStreamId(context)
            val streamGone = streamId != null && api.getLiveStream(verifiedToken, streamId) == null

            YouTubeAuthHelper.ifCurrent(gen) {
                ScreenCaptureManager.saveYouTubeSignIn(
                    context = context,
                    channelId = channel.id,
                    channelTitle = channel.title,
                    channelHandle = channel.handle,
                    channelThumbnailUrl = channel.thumbnailUrl
                )
                if (streamGone) ScreenCaptureManager.removeYouTubeLiveStreamId(context, streamId)
                ScreenCaptureManager.saveYouTubeChannelCheckedAt(context, nowMs)
                YouTubeChannelSheet.clearAvatarCache(context)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't refresh YouTube channel details: ${e.javaClass.simpleName}")
            false
        }
    }

    /** The channel ID looked up for a custom chat channel; the app looks it up again when needed. */
    private fun deleteOldChannelLookup(context: Context, nowMs: Long): Boolean {
        val prefs = context.getSharedPreferences(FloatingOverlayService.PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(FloatingOverlayService.PREF_YT_RESOLVED_CHANNEL_ID, "").isNullOrEmpty()) {
            if (prefs.contains(PREF_RESOLVED_SEEN_AT)) prefs.edit { remove(PREF_RESOLVED_SEEN_AT) }
            return false
        }
        val seenAt = prefs.getLong(PREF_RESOLVED_SEEN_AT, 0L)
        if (seenAt !in 1..nowMs) {
            prefs.edit { putLong(PREF_RESOLVED_SEEN_AT, nowMs) }
            return false
        }
        if (nowMs - seenAt < DELETE_AFTER_MS) return false
        prefs.edit {
            remove(FloatingOverlayService.PREF_YT_RESOLVED_INPUT)
            remove(FloatingOverlayService.PREF_YT_RESOLVED_CHANNEL_ID)
            remove(PREF_RESOLVED_SEEN_AT)
        }
        return true
    }
}

/** Daily background run of [YouTubeDataRetention], for when the app isn't opened for weeks. */
class YouTubeDataRetentionJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread({
            try {
                YouTubeDataRetention.runBlocking(applicationContext)
            } finally {
                jobFinished(params, false)
            }
        }, "yt-data-retention").start()
        return true
    }

    /** Tomorrow's run picks up whatever this one didn't finish. */
    override fun onStopJob(params: JobParameters): Boolean = false
}
