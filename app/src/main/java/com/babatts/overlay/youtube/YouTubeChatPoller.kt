package com.babatts.overlay.youtube

import android.util.Log
import com.babatts.overlay.capture.youtube.YouTubeApiException
import com.babatts.overlay.capture.youtube.YouTubeAuthHelper
import com.babatts.overlay.capture.youtube.YouTubeErrorReason
import com.babatts.overlay.capture.youtube.YouTubeLiveApi
import com.babatts.overlay.capture.youtube.YouTubeResolvedChannel
import com.babatts.overlay.model.ChatMessage
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Background YouTube Live Chat poller using the official YouTube Data API v3
 * (`liveBroadcasts`, `channels`, `playlistItems`, `videos`, and `liveChatMessages.list`)
 * authenticated via the user's OAuth 2.0 session.
 */
class YouTubeChatPoller(
    private val listener: Listener,
    private val api: YouTubeLiveApi = YouTubeLiveApi(),
    private val tokenProvider: (failedTokenToClear: String?) -> YouTubeAuthHelper.Silent = {
        YouTubeAuthHelper.Silent.NeedsSignIn
    },
    private val minPollIntervalMs: Long = MIN_POLL_INTERVAL_MS,
    private val searchCooldownMs: Long = SEARCH_FALLBACK_COOLDOWN_MS,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() }
) {

    interface Listener {
        fun onMessageReceived(message: ChatMessage, isPriority: Boolean)
        fun onStatusChanged(status: Status)
        fun isAuthorBanned(authorName: String, authorId: String?): Boolean
    }

    data class Status(
        val state: State,
        val summary: String,
        val videoId: String? = null,
        val resolvedChannelId: String? = null,
        val channelInput: String? = null
    )

    enum class State {
        DISABLED,
        CONNECTING,
        CONNECTED,
        OFFLINE,
        ERROR
    }

    data class Config(
        val enabled: Boolean,
        val channelId: String,
        /** Read this broadcast's chat directly (needed for unlisted/private own streams). */
        val videoId: String? = null,
        val isOwnChannel: Boolean = false,
        val authGeneration: Long = 0L
    )

    sealed class ChannelLookupResult {
        data class Success(val channelId: String) : ChannelLookupResult()
        data class NotFound(val message: String) : ChannelLookupResult()
        data class AuthRequired(val message: String) : ChannelLookupResult()
        data class NetworkError(val message: String) : ChannelLookupResult()
    }

    companion object {
        private const val TAG = "YouTubeChatPoller"
        private const val OWN_CHAT_RETRY_MS = 10_000L
        private const val MIN_POLL_INTERVAL_MS = 5_000L
        private const val SEARCH_FALLBACK_COOLDOWN_MS = 15L * 60_000L
        private const val OWN_CHAT_WAITING = "Waiting for your stream's chat…"

        fun lookupChannelId(
            api: YouTubeLiveApi,
            tokenProvider: (failedTokenToClear: String?) -> YouTubeAuthHelper.Silent,
            input: String
        ): ChannelLookupResult {
            val rawInput = input.trim()
            if (rawInput.isEmpty() || YouTubeMessageParser.looksLikeUrlInput(rawInput)) {
                return ChannelLookupResult.NotFound("Enter a @handle, Channel ID, or YouTube video URL")
            }
            if (YouTubeMessageParser.isCanonicalChannelId(rawInput)) {
                return ChannelLookupResult.Success(rawInput)
            }

            val initialToken = when (val silent = tokenProvider(null)) {
                is YouTubeAuthHelper.Silent.Token -> silent.accessToken
                YouTubeAuthHelper.Silent.NeedsSignIn -> {
                    return ChannelLookupResult.AuthRequired("Sign in with YouTube to look up channels")
                }
                YouTubeAuthHelper.Silent.NetworkError -> {
                    return ChannelLookupResult.NetworkError(YouTubeAuthHelper.MSG_NETWORK)
                }
                is YouTubeAuthHelper.Silent.Failed -> {
                    return ChannelLookupResult.AuthRequired(silent.message)
                }
            }

            return try {
                val (resolved, _) = api.executeWithAuthRetry(
                    initialToken = initialToken,
                    refreshTokenSilently = { failed ->
                        (tokenProvider(failed) as? YouTubeAuthHelper.Silent.Token)?.accessToken
                    }
                ) { token ->
                    api.resolveChannel(token, rawInput)
                }
                if (resolved != null) {
                    ChannelLookupResult.Success(resolved.id)
                } else {
                    ChannelLookupResult.NotFound("Channel not found for \"$rawInput\" — check @handle or Channel ID")
                }
            } catch (e: YouTubeApiException) {
                when (e.reason) {
                    YouTubeErrorReason.UNAUTHORIZED,
                    YouTubeErrorReason.INSUFFICIENT_PERMISSIONS -> {
                        ChannelLookupResult.AuthRequired(e.message)
                    }
                    YouTubeErrorReason.NOT_FOUND -> {
                        ChannelLookupResult.NotFound("Channel not found for \"$rawInput\" — check @handle or Channel ID")
                    }
                    else -> ChannelLookupResult.NetworkError(e.message)
                }
            }
        }
    }

    private class ChannelNotFoundException(message: String) : IllegalStateException(message)
    private class ChannelOfflineException(message: String) : IllegalStateException(message)
    private class AuthRequiredException(message: String) : IllegalStateException(message)
    private class QuotaExceededException(message: String) : IllegalStateException(message)
    private class FatalApiException(message: String) : IllegalStateException(message)

    private val lifecycleLock = Any()
    private val statusLock = Any()
    private val sleepMonitor = Object()
    private val running = AtomicBoolean(false)
    private val configVersion = AtomicLong(0L)
    private val workerGeneration = AtomicLong(0L)
    private val currentConfig = AtomicReference(
        Config(enabled = false, channelId = "")
    )
    private val resolvedCache = AtomicReference<Pair<String, YouTubeResolvedChannel>?>(null)

    private val seenCache = YouTubeMessageParser.SeenMessageCache()
    private val spamFilter = YouTubeMessageParser.SpamFilter()
    private val activeWatermarkUsec = AtomicLong(0L)
    @Volatile
    private var activeVideoId: String? = null
    @Volatile
    private var workerThread: Thread? = null
    @Volatile
    private var lastSearchChannel: String? = null
    @Volatile
    private var lastSearchAtMs: Long = 0L

    fun configure(
        enabled: Boolean,
        channelId: String,
        videoId: String? = null,
        isOwnChannel: Boolean = false,
        authGeneration: Long = 0L
    ) {
        val next = Config(
            enabled = enabled,
            channelId = channelId.trim(),
            videoId = videoId?.trim()?.takeIf { it.isNotEmpty() },
            isOwnChannel = isOwnChannel,
            authGeneration = authGeneration
        )

        if (!next.enabled) {
            synchronized(lifecycleLock) {
                if (currentConfig.getAndSet(next) != next) {
                    configVersion.incrementAndGet()
                }
            }
            stop()
            emitGlobalStatus(State.DISABLED, "YouTube Live Chat is off")
            return
        }

        if (!next.isOwnChannel && next.channelId.isEmpty() && next.videoId == null) {
            synchronized(lifecycleLock) {
                currentConfig.set(next)
                configVersion.incrementAndGet()
            }
            stop()
            emitGlobalStatus(State.ERROR, "Sign in with YouTube to read live chat")
            return
        }

        if (next.channelId.isNotEmpty() &&
            YouTubeMessageParser.looksLikeUrlInput(next.channelId) &&
            YouTubeMessageParser.extractVideoIdFromUrl(next.channelId) == null
        ) {
            synchronized(lifecycleLock) {
                currentConfig.set(next)
                configVersion.incrementAndGet()
            }
            stop()
            emitGlobalStatus(
                State.ERROR,
                "Enter a @handle, Channel ID, or YouTube video URL",
                channelInput = next.channelId
            )
            return
        }

        val configChanged: Boolean
        synchronized(lifecycleLock) {
            val prev = currentConfig.getAndSet(next)
            configChanged = prev != next
            if (configChanged) {
                configVersion.incrementAndGet()
                if (prev.channelId != next.channelId) {
                    resolvedCache.set(null)
                    lastSearchChannel = null
                    lastSearchAtMs = 0L
                }
            }
            if (running.compareAndSet(false, true) || workerThread == null || workerThread?.isAlive != true) {
                running.set(true)
                val gen = workerGeneration.incrementAndGet()
                startWorkerLocked(gen)
            }
        }
        if (configChanged) {
            synchronized(sleepMonitor) {
                sleepMonitor.notifyAll()
            }
        }
    }

    fun stop() {
        val prevThread: Thread?
        synchronized(lifecycleLock) {
            running.set(false)
            configVersion.incrementAndGet()
            workerGeneration.incrementAndGet()
            prevThread = workerThread
            workerThread = null
            activeVideoId = null
            activeWatermarkUsec.set(0L)
            resolvedCache.set(null)
            lastSearchChannel = null
            lastSearchAtMs = 0L
            seenCache.clear()
            spamFilter.clear()
        }
        synchronized(sleepMonitor) {
            sleepMonitor.notifyAll()
        }
        // Barrier: ensure any in-flight emitSessionStatus finishes before returning
        synchronized(statusLock) {
        }
        if (prevThread != null && prevThread !== Thread.currentThread()) {
            try {
                prevThread.join(350)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    fun shutdown() {
        stop()
    }

    private fun startWorkerLocked(workerGen: Long) {
        val thread = Thread({
            runLoop(workerGen)
        }, "BabaYouTubePoller-$workerGen")
        thread.isDaemon = true
        workerThread = thread
        thread.start()
    }

    private fun isSessionActive(expectedVersion: Long, expectedWorkerGen: Long): Boolean {
        return running.get() &&
            workerGeneration.get() == expectedWorkerGen &&
            configVersion.get() == expectedVersion
    }

    private fun getCachedChannelFor(channelInput: String): YouTubeResolvedChannel? {
        if (YouTubeMessageParser.isCanonicalChannelId(channelInput)) {
            return YouTubeResolvedChannel(
                id = channelInput,
                title = channelInput,
                uploadsPlaylistId = "UU" + channelInput.drop(2)
            )
        }
        val pair = resolvedCache.get() ?: return null
        return pair.second.takeIf { pair.first == channelInput }
    }

    private fun emitGlobalStatus(
        state: State,
        summary: String,
        videoId: String? = null,
        resolvedChannelId: String? = null,
        channelInput: String? = null
    ) {
        synchronized(statusLock) {
            listener.onStatusChanged(
                Status(
                    state = state,
                    summary = summary,
                    videoId = videoId,
                    resolvedChannelId = resolvedChannelId,
                    channelInput = channelInput
                )
            )
        }
    }

    private fun emitSessionStatus(
        expectedVersion: Long,
        expectedWorkerGen: Long,
        state: State,
        summary: String,
        videoId: String? = null,
        resolvedChannelId: String? = null,
        channelInput: String? = null
    ) {
        synchronized(statusLock) {
            if (!isSessionActive(expectedVersion, expectedWorkerGen)) return
            listener.onStatusChanged(
                Status(
                    state = state,
                    summary = summary,
                    videoId = videoId,
                    resolvedChannelId = resolvedChannelId,
                    channelInput = channelInput
                )
            )
        }
    }

    private fun sleepInterruptibly(ms: Long, expectedVersion: Long, expectedWorkerGen: Long): Boolean {
        if (ms <= 0L) return isSessionActive(expectedVersion, expectedWorkerGen)
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ms)
        synchronized(sleepMonitor) {
            while (isSessionActive(expectedVersion, expectedWorkerGen)) {
                val remainingNs = deadlineNs - System.nanoTime()
                if (remainingNs <= 0L) break
                val waitMs = (remainingNs / 1_000_000L).coerceAtLeast(1L)
                try {
                    sleepMonitor.wait(waitMs)
                } catch (_: InterruptedException) {
                    return false
                }
            }
        }
        return isSessionActive(expectedVersion, expectedWorkerGen)
    }

    private fun waitForOwnChat(cfg: Config, ver: Long, workerGen: Long) {
        emitSessionStatus(
            ver,
            workerGen,
            State.OFFLINE,
            OWN_CHAT_WAITING,
            videoId = cfg.videoId,
            channelInput = cfg.channelId
        )
        sleepInterruptibly(OWN_CHAT_RETRY_MS, ver, workerGen)
    }

    private fun obtainToken(failedTokenToClear: String? = null): String {
        return when (val silent = tokenProvider(failedTokenToClear)) {
            is YouTubeAuthHelper.Silent.Token -> silent.accessToken
            YouTubeAuthHelper.Silent.NeedsSignIn -> {
                throw AuthRequiredException("Sign in with YouTube to read live chat")
            }
            YouTubeAuthHelper.Silent.NetworkError -> {
                throw IOException(YouTubeAuthHelper.MSG_NETWORK)
            }
            is YouTubeAuthHelper.Silent.Failed -> {
                throw AuthRequiredException(silent.message)
            }
        }
    }

    private fun <T> callWithAuth(
        fatalNonRetryableClientErrors: Boolean = true,
        block: (token: String) -> T
    ): T {
        val token = obtainToken()
        return try {
            val (result, _) = api.executeWithAuthRetry(
                initialToken = token,
                refreshTokenSilently = { failed ->
                    when (val refreshed = tokenProvider(failed)) {
                        is YouTubeAuthHelper.Silent.Token -> refreshed.accessToken
                        YouTubeAuthHelper.Silent.NetworkError -> {
                            throw IOException(YouTubeAuthHelper.MSG_NETWORK)
                        }
                        YouTubeAuthHelper.Silent.NeedsSignIn -> null
                        is YouTubeAuthHelper.Silent.Failed -> null
                    }
                },
                block = block
            )
            result
        } catch (e: YouTubeApiException) {
            when (e.reason) {
                YouTubeErrorReason.UNAUTHORIZED,
                YouTubeErrorReason.INSUFFICIENT_PERMISSIONS -> {
                    throw AuthRequiredException(e.message)
                }
                YouTubeErrorReason.QUOTA_EXCEEDED -> {
                    throw QuotaExceededException(e.message)
                }
                YouTubeErrorReason.NETWORK -> {
                    throw IOException(e.message, e)
                }
                YouTubeErrorReason.LIVE_STREAMING_NOT_ENABLED -> {
                    throw FatalApiException(e.message)
                }
                YouTubeErrorReason.API_ERROR -> {
                    if (fatalNonRetryableClientErrors && e.httpCode in 400..499) {
                        throw FatalApiException(e.message)
                    }
                    throw e
                }
                else -> throw e
            }
        }
    }

    private fun runLoop(workerGen: Long) {
        var offlineAttempts = 0
        try {
            while (running.get() && workerGeneration.get() == workerGen) {
                Thread.interrupted()
                val (cfg, ver) = synchronized(lifecycleLock) {
                    currentConfig.get() to configVersion.get()
                }
                if (!cfg.enabled) {
                    if (workerGeneration.get() == workerGen) {
                        emitGlobalStatus(State.DISABLED, "YouTube Live Chat is off")
                    }
                    break
                }

                val initialResolved = getCachedChannelFor(cfg.channelId)?.id
                emitSessionStatus(
                    ver,
                    workerGen,
                    State.CONNECTING,
                    when {
                        cfg.videoId != null -> "Opening your stream's chat…"
                        cfg.isOwnChannel -> "Checking your active YouTube stream…"
                        YouTubeMessageParser.extractVideoIdFromUrl(cfg.channelId) != null -> "Opening stream chat…"
                        initialResolved != null -> "Checking active YouTube stream…"
                        else -> "Finding channel ${cfg.channelId}…"
                    },
                    resolvedChannelId = initialResolved,
                    channelInput = cfg.channelId
                )

                val delaySec = try {
                    pollStreamSession(cfg, ver, workerGen)
                    offlineAttempts = 0
                    val chId = getCachedChannelFor(cfg.channelId)?.id
                    emitSessionStatus(
                        ver,
                        workerGen,
                        State.OFFLINE,
                        "Stream ended — rechecking in 30s",
                        resolvedChannelId = chId,
                        channelInput = cfg.channelId
                    )
                    30L
                } catch (e: AuthRequiredException) {
                    emitSessionStatus(
                        ver,
                        workerGen,
                        State.ERROR,
                        e.message ?: "Sign in with YouTube to read live chat",
                        channelInput = cfg.channelId
                    )
                    break
                } catch (e: QuotaExceededException) {
                    emitSessionStatus(
                        ver,
                        workerGen,
                        State.ERROR,
                        e.message ?: "YouTube API daily quota exceeded.",
                        resolvedChannelId = getCachedChannelFor(cfg.channelId)?.id,
                        channelInput = cfg.channelId
                    )
                    break
                } catch (e: ChannelNotFoundException) {
                    emitSessionStatus(
                        ver,
                        workerGen,
                        State.ERROR,
                        e.message ?: "Channel not found — check @handle or Channel ID",
                        channelInput = cfg.channelId
                    )
                    break
                } catch (e: FatalApiException) {
                    emitSessionStatus(
                        ver,
                        workerGen,
                        State.ERROR,
                        e.message ?: "YouTube API request failed",
                        resolvedChannelId = getCachedChannelFor(cfg.channelId)?.id,
                        channelInput = cfg.channelId
                    )
                    break
                } catch (e: ChannelOfflineException) {
                    if (cfg.videoId != null) {
                        waitForOwnChat(cfg, ver, workerGen)
                        continue
                    }
                    offlineAttempts++
                    val backoff = when (offlineAttempts) {
                        1 -> 15L
                        2 -> 30L
                        else -> 60L
                    }
                    val msg = e.message ?: "Channel is not live right now"
                    emitSessionStatus(
                        ver,
                        workerGen,
                        State.OFFLINE,
                        "$msg · retry in ${backoff}s",
                        resolvedChannelId = getCachedChannelFor(cfg.channelId)?.id,
                        channelInput = cfg.channelId
                    )
                    backoff
                } catch (e: IOException) {
                    if (!isSessionActive(ver, workerGen)) continue
                    offlineAttempts++
                    val backoff = when (offlineAttempts) {
                        1 -> 15L
                        2 -> 30L
                        else -> 60L
                    }
                    val msg = e.message ?: "Network error"
                    Log.w(TAG, "YouTube network error ($msg); retrying in ${backoff}s")
                    emitSessionStatus(
                        ver,
                        workerGen,
                        State.OFFLINE,
                        "$msg · retry in ${backoff}s",
                        resolvedChannelId = getCachedChannelFor(cfg.channelId)?.id,
                        channelInput = cfg.channelId
                    )
                    backoff
                } catch (e: Exception) {
                    if (!isSessionActive(ver, workerGen)) continue
                    if (cfg.videoId != null) {
                        waitForOwnChat(cfg, ver, workerGen)
                        continue
                    }
                    offlineAttempts++
                    val backoff = when (offlineAttempts) {
                        1 -> 15L
                        2 -> 30L
                        else -> 60L
                    }
                    val msg = e.message ?: "Unable to connect"
                    Log.w(TAG, "YouTube polling error ($msg); retrying in ${backoff}s")
                    emitSessionStatus(
                        ver,
                        workerGen,
                        State.OFFLINE,
                        "$msg · retry in ${backoff}s",
                        resolvedChannelId = getCachedChannelFor(cfg.channelId)?.id,
                        channelInput = cfg.channelId
                    )
                    backoff
                }

                if (isSessionActive(ver, workerGen)) {
                    sleepInterruptibly(delaySec * 1000L, ver, workerGen)
                }
            }
        } finally {
            synchronized(lifecycleLock) {
                if (workerGeneration.get() == workerGen) {
                    running.set(false)
                    if (workerThread === Thread.currentThread()) {
                        workerThread = null
                    }
                }
            }
        }
    }

    private fun resolveChannel(cfg: Config, expectedVersion: Long, expectedWorkerGen: Long): YouTubeResolvedChannel {
        val rawInput = cfg.channelId.trim()
        getCachedChannelFor(rawInput)?.let { cached ->
            synchronized(lifecycleLock) {
                if (isSessionActive(expectedVersion, expectedWorkerGen)) {
                    resolvedCache.compareAndSet(null, rawInput to cached)
                }
            }
            return cached
        }
        val resolved = callWithAuth { token ->
            api.resolveChannel(token, rawInput)
        } ?: throw ChannelNotFoundException("Channel not found for \"$rawInput\" — check @handle or Channel ID")
        synchronized(lifecycleLock) {
            if (isSessionActive(expectedVersion, expectedWorkerGen)) {
                resolvedCache.set(rawInput to resolved)
            }
        }
        return resolved
    }

    private fun pollStreamSession(cfg: Config, expectedVersion: Long, expectedWorkerGen: Long) {
        val resolvedChannelId: String?
        val liveInfo = when {
            cfg.videoId != null -> {
                resolvedChannelId = null
                callWithAuth { token ->
                    api.getBroadcastLiveChat(token, cfg.videoId)
                        ?: api.getVideoLiveChat(token, cfg.videoId)
                } ?: throw ChannelOfflineException(OWN_CHAT_WAITING)
            }
            cfg.isOwnChannel -> {
                resolvedChannelId = null
                callWithAuth { token ->
                    api.findOwnActiveBroadcastChat(token)
                } ?: throw ChannelOfflineException("Channel is not live right now")
            }
            else -> {
                val directVideoId = YouTubeMessageParser.extractVideoIdFromUrl(cfg.channelId)
                if (directVideoId != null) {
                    resolvedChannelId = null
                    callWithAuth { token ->
                        api.getVideoLiveChat(token, directVideoId)
                    } ?: throw ChannelOfflineException("Stream is not live right now")
                } else {
                    val channel = resolveChannel(cfg, expectedVersion, expectedWorkerGen)
                    resolvedChannelId = channel.id
                    if (!isSessionActive(expectedVersion, expectedWorkerGen)) return

                    emitSessionStatus(
                        expectedVersion,
                        expectedWorkerGen,
                        State.CONNECTING,
                        "Channel ${channel.id} · checking live stream…",
                        resolvedChannelId = resolvedChannelId,
                        channelInput = cfg.channelId
                    )
                    val nowMs = nowMsProvider()
                    val allowSearch = lastSearchChannel != channel.id ||
                        lastSearchAtMs == 0L ||
                        (nowMs - lastSearchAtMs) >= searchCooldownMs
                    callWithAuth { token ->
                        api.findChannelActiveLiveChat(
                            accessToken = token,
                            channelId = channel.id,
                            uploadsPlaylistId = channel.uploadsPlaylistId,
                            allowSearchFallback = allowSearch,
                            onSearchExecuted = {
                                if (isSessionActive(expectedVersion, expectedWorkerGen)) {
                                    lastSearchChannel = channel.id
                                    lastSearchAtMs = nowMsProvider()
                                }
                            }
                        )
                    } ?: throw ChannelOfflineException("Channel is not live right now")
                }
            }
        }

        val videoId = liveInfo.videoId
        val liveChatId = liveInfo.activeLiveChatId
        synchronized(lifecycleLock) {
            if (!isSessionActive(expectedVersion, expectedWorkerGen)) return
            if (activeVideoId != videoId) {
                activeVideoId = videoId
                activeWatermarkUsec.set(0L)
                seenCache.clear()
                spamFilter.clear()
            }
        }

        var deliveredCount = 0
        emitSessionStatus(
            expectedVersion,
            expectedWorkerGen,
            State.CONNECTED,
            "Connected ($videoId)",
            videoId = videoId,
            resolvedChannelId = resolvedChannelId,
            channelInput = cfg.channelId
        )

        var nextPageToken: String? = null
        var consecutivePollErrors = 0
        var isInitialPoll = true

        while (isSessionActive(expectedVersion, expectedWorkerGen)) {
            val page = try {
                val res = callWithAuth(fatalNonRetryableClientErrors = false) { token ->
                    api.listLiveChatMessages(token, liveChatId, nextPageToken)
                }
                consecutivePollErrors = 0
                res
            } catch (e: AuthRequiredException) {
                throw e
            } catch (e: QuotaExceededException) {
                throw e
            } catch (e: IOException) {
                if (!isSessionActive(expectedVersion, expectedWorkerGen)) return
                consecutivePollErrors++
                Log.w(TAG, "YouTube poll failed ($consecutivePollErrors/3): ${e.message}")
                if (consecutivePollErrors >= 3) throw e
                if (!sleepInterruptibly(5000L, expectedVersion, expectedWorkerGen)) break
                continue
            } catch (e: YouTubeApiException) {
                when {
                    e.apiReason == "pageTokenInvalid" -> {
                        nextPageToken = null
                        isInitialPoll = true
                        if (!sleepInterruptibly(minPollIntervalMs, expectedVersion, expectedWorkerGen)) break
                        continue
                    }
                    e.reason == YouTubeErrorReason.NOT_FOUND ||
                        e.apiReason in setOf("liveChatEnded", "liveChatDisabled", "liveChatNotFound") -> {
                        break
                    }
                    e.httpCode >= 500 || e.httpCode == 0 -> {
                        if (!isSessionActive(expectedVersion, expectedWorkerGen)) return
                        consecutivePollErrors++
                        if (consecutivePollErrors >= 3) throw IOException(e.message, e)
                        if (!sleepInterruptibly(5000L, expectedVersion, expectedWorkerGen)) break
                        continue
                    }
                    else -> throw FatalApiException(e.message)
                }
            }

            if (!isSessionActive(expectedVersion, expectedWorkerGen)) return

            var chatEnded = false
            val items = page.items
            if (items.length() > 0) {
                val currentWatermark = activeWatermarkUsec.get()
                val isColdStart = isInitialPoll && currentWatermark == 0L

                if (isColdStart) {
                    var maxBatchTime = 0L
                    for (i in 0 until items.length()) {
                        val item = items.optJSONObject(i) ?: continue
                        val ts = YouTubeMessageParser.parsePublishedAtUsec(
                            item.optJSONObject("snippet")?.optString("publishedAt", "")
                        )
                        if (ts > maxBatchTime) maxBatchTime = ts
                    }
                    val fallbackNowUsec = System.currentTimeMillis() * 1000L
                    val initialWatermark = if (maxBatchTime > 0L) maxBatchTime else fallbackNowUsec
                    activeWatermarkUsec.set(initialWatermark)
                }

                val watermark = activeWatermarkUsec.get()
                val deliveredBeforeBatch = deliveredCount
                for (i in 0 until items.length()) {
                    if (!isSessionActive(expectedVersion, expectedWorkerGen)) return
                    val item = items.optJSONObject(i) ?: continue
                    if (YouTubeMessageParser.isChatEndedEvent(item)) {
                        chatEnded = true
                        continue
                    }
                    val parsed = YouTubeMessageParser.parseLiveChatMessage(item) ?: continue

                    if (!seenCache.insert(parsed.msgId)) continue
                    if (listener.isAuthorBanned(parsed.authorName, parsed.authorId)) continue

                    val classification = YouTubeMessageParser.classifyMessage(
                        timestampUsec = parsed.timestampUsec,
                        isSuperchat = parsed.isSuperchat,
                        isInitialPoll = isInitialPoll,
                        isColdStart = isColdStart,
                        watermarkUsec = watermark
                    )

                    if (parsed.timestampUsec > watermark) {
                        var prev = activeWatermarkUsec.get()
                        while (parsed.timestampUsec > prev &&
                            !activeWatermarkUsec.compareAndSet(prev, parsed.timestampUsec)
                        ) {
                            prev = activeWatermarkUsec.get()
                        }
                    }

                    if (classification == YouTubeMessageParser.Classification.QUEUED) {
                        if (!parsed.isSuperchat) {
                            val userKey = parsed.authorId ?: parsed.authorName
                            if (spamFilter.isSpam(userKey, parsed.text)) continue
                        }
                        if (!isSessionActive(expectedVersion, expectedWorkerGen)) return
                        val msgId = parsed.msgId.ifEmpty { "yt-${UUID.randomUUID()}" }
                        val chatMsg = ChatMessage(
                            id = msgId,
                            author = parsed.authorName,
                            platform = "YouTube",
                            text = parsed.text,
                            authorId = parsed.authorId
                        )
                        listener.onMessageReceived(chatMsg, parsed.isSuperchat)
                        deliveredCount++
                    }
                }
                if (deliveredCount != deliveredBeforeBatch &&
                    isSessionActive(expectedVersion, expectedWorkerGen)
                ) {
                    emitSessionStatus(
                        expectedVersion,
                        expectedWorkerGen,
                        State.CONNECTED,
                        "Live ($videoId • $deliveredCount spoken)",
                        videoId = videoId,
                        resolvedChannelId = resolvedChannelId,
                        channelInput = cfg.channelId
                    )
                }
                isInitialPoll = false
            } else if (isInitialPoll) {
                activeWatermarkUsec.compareAndSet(0L, System.currentTimeMillis() * 1000L)
                isInitialPoll = false
            }

            if (chatEnded || !page.offlineAt.isNullOrEmpty()) {
                break
            }

            if (!page.nextPageToken.isNullOrEmpty()) {
                nextPageToken = page.nextPageToken
            }

            val delayMs = maxOf(page.pollingIntervalMillis, minPollIntervalMs)
            if (!sleepInterruptibly(delayMs, expectedVersion, expectedWorkerGen)) break
        }
    }
}
