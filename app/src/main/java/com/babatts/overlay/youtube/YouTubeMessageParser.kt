package com.babatts.overlay.youtube

import com.babatts.overlay.model.ChatMessage
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.time.Instant
import java.util.Locale

/**
 * Pure YouTube Data API v3 Live Chat JSON parser, backlog classifier, deduplication cache,
 * and lightweight spam filter matching the desktop Rust implementation (`src/spam_filter.rs`).
 */
object YouTubeMessageParser {

    const val SUPERCHAT_GRACE_WINDOW_USEC: Long = 60_000_000L
    const val DEFAULT_SEEN_CACHE_CAPACITY: Int = 2000
    private const val ASCII_PUNCTUATION = "!\"#\$%&'()*+,-./:;<=>?@[\\]^_`{|}~"
    private const val GIBBERISH_MIN_LEN = 12

    private val CHANNEL_ID_REGEX = Regex("""^UC[a-zA-Z0-9_-]{22}$""")
    private val VIDEO_ID_REGEX = Regex("""^[a-zA-Z0-9_-]{11}$""")
    private val SHORTCODE_REGEX = Regex(""":[a-z0-9_+-]+:""")

    data class ParsedChatAction(
        val msgId: String,
        val authorName: String,
        val authorId: String?,
        val text: String,
        val isSuperchat: Boolean,
        val timestampUsec: Long
    )

    enum class Classification {
        QUEUED,
        HISTORICAL
    }

    /**
     * Bounded FIFO deduplication cache matching `SeenMessageCache`.
     */
    class SeenMessageCache(private val capacity: Int = DEFAULT_SEEN_CACHE_CAPACITY) {
        private val map = object : LinkedHashMap<String, Boolean>(capacity, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean {
                return size > capacity
            }
        }

        @Synchronized
        fun insert(id: String): Boolean {
            if (id.isEmpty()) return true
            if (map.containsKey(id)) return false
            map[id] = true
            return true
        }

        @Synchronized
        fun contains(id: String): Boolean = map.containsKey(id)

        @Synchronized
        fun clear() {
            map.clear()
        }
    }

    /**
     * Lightweight spam filter matching `src/spam_filter.rs` rules:
     * - Blocks >3 emojis, >8 ASCII punctuation chars, >=5 repeated chars, >=4 repeated words,
     *   >=3 repeated patterns, single-token gibberish runs, and 30s per-user duplicates.
     */
    class SpamFilter(
        private val nowMsProvider: () -> Long = { System.currentTimeMillis() }
    ) {
        private val recentMessages = HashMap<String, Pair<String, Long>>()

        @Synchronized
        fun isSpam(userKey: String, message: String): Boolean {
            val msg = message.trim()
            if (msg.isEmpty()) return false

            if (countEmojis(msg) > 3) return true
            if (countPunctuation(msg) > 8) return true

            val compact = msg.filter { it.isLetterOrDigit() }.lowercase(Locale.ROOT)
            if (compact.isNotEmpty()) {
                if (hasRepeatedCharacters(msg, 4)) return true
                if (hasRepeatedWords(msg, 4)) return true
                if (hasRepeatedPattern(compact, 3)) return true
                if (looksLikeGibberish(msg)) return true
            }

            val dedupeKey = compact.ifEmpty { msg.lowercase(Locale.ROOT) }
            val now = nowMsProvider()
            val prev = recentMessages[userKey]
            if (prev != null && prev.first == dedupeKey && (now - prev.second) < 30_000L) {
                return true
            }

            if (recentMessages.size > 1000) {
                recentMessages.entries.removeAll { (_, v) -> (now - v.second) >= 30_000L }
            }
            recentMessages[userKey] = dedupeKey to now
            return false
        }

        @Synchronized
        fun clear() {
            recentMessages.clear()
        }

        private fun countEmojis(text: String): Int {
            var count = 0
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                i += Character.charCount(cp)
                if (cp in 0x1F300..0x1F9FF ||
                    cp in 0x2600..0x26FF ||
                    cp in 0x2700..0x27BF ||
                    cp in 0x1F1E6..0x1F1FF ||
                    cp in 0x1FA70..0x1FAFF ||
                    cp in 0x1F600..0x1F64F ||
                    cp in 0x1F680..0x1F6FF ||
                    cp == 0x2B50 ||
                    cp == 0x2B55
                ) {
                    count++
                }
            }

            // Custom YouTube emoji shortcodes like [:xyz:]
            var pos = 0
            while (pos < text.length) {
                val start = text.indexOf("[:", pos)
                if (start < 0) break
                val end = text.indexOf(":]", start + 2)
                if (end < 0) break
                count++
                pos = end + 2
            }
            return count
        }

        private fun countPunctuation(text: String): Int {
            return text.count { it in ASCII_PUNCTUATION }
        }

        private fun hasRepeatedCharacters(text: String, maxAllowed: Int): Boolean {
            var run = 1
            var prev: Char? = null
            for (ch in text.lowercase(Locale.ROOT)) {
                if (ch.isWhitespace()) {
                    run = 1
                    prev = null
                    continue
                }
                if (ch == prev) {
                    run++
                    if (run > maxAllowed) return true
                } else {
                    run = 1
                    prev = ch
                }
            }
            return false
        }

        private fun hasRepeatedWords(text: String, maxAllowed: Int): Boolean {
            val words = text.trim()
                .split(Regex("\\s+"))
                .map { w -> w.filter { it.isLetterOrDigit() }.lowercase(Locale.ROOT) }
                .filter { it.isNotEmpty() }

            if (words.size < maxAllowed) return false

            var run = 1
            var prev = words[0]
            for (i in 1 until words.size) {
                val cur = words[i]
                if (cur == prev) {
                    run++
                    if (run >= maxAllowed) return true
                } else {
                    run = 1
                    prev = cur
                }
            }
            return false
        }

        private fun hasRepeatedPattern(compact: String, maxRepeats: Int): Boolean {
            if (compact.length < 6) return false
            for (patLen in 2..3) {
                if (compact.length < patLen * maxRepeats) continue
                for (start in 0..(compact.length - patLen * maxRepeats)) {
                    val pat = compact.substring(start, start + patLen)
                    var repeats = 1
                    var pos = start + patLen
                    while (pos + patLen <= compact.length && compact.substring(pos, pos + patLen) == pat) {
                        repeats++
                        if (repeats >= maxRepeats) return true
                        pos += patLen
                    }
                }
            }
            return false
        }

        private fun looksLikeGibberish(text: String): Boolean {
            val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.size != 1) return false

            val word = words[0].filter { it.isLetterOrDigit() }.lowercase(Locale.ROOT)
            if (word.length < GIBBERISH_MIN_LEN) return false

            var letterCount = 0
            var digitCount = 0
            var vowelCount = 0
            for (ch in word) {
                if (ch in 'a'..'z') {
                    letterCount++
                    if (ch == 'a' || ch == 'e' || ch == 'i' || ch == 'o' || ch == 'u') {
                        vowelCount++
                    }
                } else if (ch in '0'..'9') {
                    digitCount++
                }
            }
            if (letterCount == 0) return false

            val collapsed = StringBuilder()
            for (ch in word) {
                if (collapsed.isEmpty() || collapsed[collapsed.length - 1] != ch) {
                    collapsed.append(ch)
                }
            }

            val uniqueCount = word.toSet().size
            val uniqueRatio = uniqueCount.toDouble() / word.length.toDouble()
            val collapsedUniqueRatio = uniqueCount.toDouble() / collapsed.length.toDouble()

            if (uniqueRatio < 0.25 || (uniqueRatio < 0.45 && collapsedUniqueRatio < 0.55 && uniqueCount < 4)) {
                return true
            }
            if (letterCount >= 12 && vowelCount == 0) return true
            if (letterCount >= 14 && digitCount == 0 && (vowelCount.toDouble() / letterCount.toDouble()) < 0.08) {
                return true
            }
            return false
        }
    }

    fun isCanonicalChannelId(input: String?): Boolean {
        val trimmed = input?.trim().orEmpty()
        return CHANNEL_ID_REGEX.matches(trimmed)
    }

    fun looksLikeUrlInput(input: String?): Boolean {
        val trimmed = input?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        return trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.contains("youtube.com", ignoreCase = true) ||
            trimmed.contains("youtu.be", ignoreCase = true) ||
            trimmed.contains('/')
    }

    /**
     * Extracts an 11-character YouTube video ID from a `watch?v=`, `youtu.be/`, or `/live/` URL,
     * or returns null if [input] is not a recognized YouTube video URL.
     */
    fun extractVideoIdFromUrl(input: String?): String? {
        val trimmed = input?.trim().orEmpty()
        if (trimmed.isEmpty() || !looksLikeUrlInput(trimmed)) return null
        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
        val url = withScheme.toHttpUrlOrNull() ?: return null
        val host = url.host.lowercase(Locale.ROOT).removePrefix("www.").removePrefix("m.")
        val candidate = when {
            host == "youtu.be" -> url.pathSegments.firstOrNull()
            host == "youtube.com" || host == "music.youtube.com" -> {
                url.queryParameter("v")
                    ?: url.pathSegments.takeIf { it.size >= 2 && it[0] in setOf("live", "shorts", "embed") }?.get(1)
            }
            else -> null
        }?.trim()
        return candidate?.takeIf { VIDEO_ID_REGEX.matches(it) }
    }

    private fun JSONObject.optNonNullString(key: String): String {
        return if (isNull(key)) "" else optString(key, "")
    }

    fun shortcodeToUnicode(shortcut: String): String {
        return when (shortcut) {
            ":smile:", ":-)", ":)" -> "😄"
            ":grinning:", ":D", ":-D" -> "😀"
            ":joy:" -> "😂"
            ":rofl:" -> "🤣"
            ":heart:", "<3" -> "❤️"
            ":fire:" -> "🔥"
            ":thumbsup:", ":+1:" -> "👍"
            ":thumbsdown:", ":-1:" -> "👎"
            ":clap:" -> "👏"
            ":pray:" -> "🙏"
            ":eyes:" -> "👀"
            ":thinking:" -> "🤔"
            ":sob:", ":'(" -> "😭"
            ":skull:" -> "💀"
            ":100:" -> "💯"
            ":tada:", ":party:" -> "🎉"
            ":partying_face:" -> "🥳"
            ":sparkles:" -> "✨"
            ":star:" -> "⭐"
            ":wave:" -> "👋"
            ":wink:", ";)", ";-)" -> "😉"
            ":sunglasses:", "B)", "B-)" -> "😎"
            ":heart_eyes:" -> "😍"
            ":kissing_heart:", ":*" -> "😘"
            ":neutral_face:", ":|" -> "😐"
            ":rolling_eyes:" -> "🙄"
            ":sweat_smile:" -> "😅"
            ":cry:" -> "😢"
            ":angry:", ">:(" -> "😠"
            ":rage:" -> "😡"
            ":scream:" -> "😱"
            ":flushed:" -> "😳"
            ":raised_hands:" -> "🙌"
            ":muscle:" -> "💪"
            ":ok_hand:" -> "👌"
            ":peace:", ":v:" -> "✌️"
            ":salute:" -> "🫡"
            ":point_up:" -> "☝️"
            ":cat:", ":cat_face:" -> "🐱"
            ":dog:", ":dog_face:" -> "🐶"
            ":check:", ":heavy_check_mark:" -> "✅"
            ":x:", ":cross_mark:" -> "❌"
            else -> shortcut
        }
    }

    fun expandShortcodes(text: String): String {
        if (!text.contains(':')) return text
        return SHORTCODE_REGEX.replace(text) { match -> shortcodeToUnicode(match.value) }
    }

    fun parsePublishedAtUsec(publishedAt: String?): Long {
        val clean = publishedAt?.trim().orEmpty()
        if (clean.isEmpty()) return 0L
        return try {
            val instant = Instant.parse(clean)
            instant.epochSecond * 1_000_000L + (instant.nano / 1_000L)
        } catch (_: Exception) {
            0L
        }
    }

    fun isChatEndedEvent(item: JSONObject): Boolean =
        item.optJSONObject("snippet")?.optNonNullString("type") == "chatEndedEvent"

    fun parseLiveChatMessage(item: JSONObject): ParsedChatAction? {
        val snippet = item.optJSONObject("snippet") ?: return null
        if (!snippet.optBoolean("hasDisplayContent", true)) return null

        val type = snippet.optNonNullString("type")
        val msgId = item.optNonNullString("id").trim()
        val timestampUsec = parsePublishedAtUsec(snippet.optNonNullString("publishedAt"))
        val authorDetails = item.optJSONObject("authorDetails")
        val authorName = authorDetails?.optNonNullString("displayName")
            ?.let(ChatMessage::normalizeAuthor)
            ?.takeIf { it.isNotBlank() }
            ?: "Anonymous"
        val authorId = authorDetails?.optNonNullString("channelId")?.trim()?.takeIf { it.isNotEmpty() }

        val (rawText, isPriority) = when (type) {
            "textMessageEvent" -> {
                val text = snippet.optJSONObject("textMessageDetails")?.optNonNullString("messageText")
                    ?.trim()
                    ?.ifEmpty { snippet.optNonNullString("displayMessage").trim() }
                    ?: snippet.optNonNullString("displayMessage").trim()
                text to false
            }
            "superChatEvent" -> {
                val details = snippet.optJSONObject("superChatDetails")
                val amount = details?.optNonNullString("amountDisplayString")?.trim().orEmpty()
                val userComment = details?.optNonNullString("userComment")?.trim().orEmpty()
                val formatted = when {
                    amount.isNotEmpty() && userComment.isNotEmpty() -> "Super Chat ($amount): $userComment"
                    amount.isNotEmpty() -> "Super Chat: $amount"
                    userComment.isNotEmpty() -> userComment
                    else -> snippet.optNonNullString("displayMessage").trim()
                }
                formatted to true
            }
            "superStickerEvent" -> {
                val details = snippet.optJSONObject("superStickerDetails")
                val amount = details?.optNonNullString("amountDisplayString")?.trim().orEmpty()
                val altText = details?.optJSONObject("superStickerMetadata")
                    ?.optNonNullString("altText")
                    ?.trim()
                    .orEmpty()
                val formatted = when {
                    amount.isNotEmpty() && altText.isNotEmpty() -> "Super Sticker ($amount): $altText"
                    amount.isNotEmpty() -> "Super Sticker: $amount"
                    else -> snippet.optNonNullString("displayMessage").trim()
                }
                formatted to true
            }
            "newSponsorEvent" -> {
                val details = snippet.optJSONObject("newSponsorDetails")
                val level = details?.optNonNullString("memberLevelName")?.trim().orEmpty()
                val display = snippet.optNonNullString("displayMessage").trim()
                    .ifEmpty { if (level.isNotEmpty()) "New member ($level)" else "New member" }
                display to true
            }
            "memberMilestoneChatEvent" -> {
                val details = snippet.optJSONObject("memberMilestoneChatDetails")
                val comment = details?.optNonNullString("userComment")?.trim().orEmpty()
                val display = snippet.optNonNullString("displayMessage").trim()
                val text = when {
                    display.isNotEmpty() -> display
                    comment.isNotEmpty() -> comment
                    else -> ""
                }
                text to true
            }
            "membershipGiftingEvent" -> {
                snippet.optNonNullString("displayMessage").trim() to true
            }
            // Skip giftMembershipReceivedEvent (avoids TTS flood on bulk gift drops) and system tombstones.
            else -> return null
        }

        val finalText = expandShortcodes(rawText.trim())
        if (finalText.isEmpty()) return null

        return ParsedChatAction(
            msgId = msgId,
            authorName = authorName,
            authorId = authorId,
            text = finalText,
            isSuperchat = isPriority,
            timestampUsec = timestampUsec
        )
    }

    /**
     * Classifies whether a parsed message should be queued for TTS speech or skipped as backlog.
     */
    fun classifyMessage(
        timestampUsec: Long,
        isSuperchat: Boolean,
        isInitialPoll: Boolean,
        isColdStart: Boolean,
        watermarkUsec: Long
    ): Classification {
        return if (isInitialPoll) {
            if (isColdStart) {
                when {
                    isSuperchat && timestampUsec > 0L &&
                        timestampUsec + SUPERCHAT_GRACE_WINDOW_USEC >= watermarkUsec -> Classification.QUEUED
                    timestampUsec in 1L..watermarkUsec -> Classification.HISTORICAL
                    timestampUsec > watermarkUsec -> Classification.QUEUED
                    else -> Classification.HISTORICAL
                }
            } else {
                if (timestampUsec in 1L..watermarkUsec) Classification.HISTORICAL else Classification.QUEUED
            }
        } else {
            Classification.QUEUED
        }
    }
}
