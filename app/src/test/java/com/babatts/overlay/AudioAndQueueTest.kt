package com.babatts.overlay

import android.media.AudioAttributes
import com.babatts.overlay.model.ChatMessage
import com.babatts.overlay.model.WordBoundary
import com.babatts.overlay.service.FloatingOverlayService
import com.babatts.overlay.tts.AzureTtsClient
import com.babatts.overlay.tts.BabaSpeechEngine
import com.babatts.overlay.ui.DualKawaseGlassDrawable
import com.babatts.overlay.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioAndQueueTest {

    @Test
    fun testChatMessageCreation() {
        val msg = ChatMessage(
            author = "BabaStreamer",
            platform = "YouTube",
            text = "Clutch the match!"
        )
        assertNotNull(msg.id)
        assertEquals("BabaStreamer", msg.author)
        assertEquals("YouTube", msg.platform)
        assertEquals("Clutch the match!", msg.text)
        assertTrue(msg.timestamp > 0)
    }

    @Test
    fun testStreamlabsAudioConstants() {
        assertEquals(1, AudioAttributes.USAGE_MEDIA)
        assertEquals(1, AudioAttributes.CONTENT_TYPE_SPEECH)
        assertEquals(1, AudioAttributes.ALLOW_CAPTURE_BY_ALL)
    }

    @Test
    fun testBannedAuthorFilteringLogic() {
        val bannedSet = mutableSetOf("spammer", "troll123")
        val messages = listOf(
            ChatMessage(author = "LegitUser", text = "Good luck!"),
            ChatMessage(author = "spammer", text = "Buy followers!"),
            ChatMessage(author = "Troll123", text = "Spam spam")
        )

        val filtered = messages.filter {
            !bannedSet.contains(it.author.lowercase())
        }

        assertEquals(1, filtered.size)
        assertEquals("LegitUser", filtered[0].author)
    }

    @Test
    fun testQueueFifoOrdering() {
        val queue = java.util.concurrent.ConcurrentLinkedQueue<ChatMessage>()
        val msg1 = ChatMessage(author = "First", text = "First message")
        val msg2 = ChatMessage(author = "Second", text = "Second message")

        queue.offer(msg1)
        queue.offer(msg2)

        assertEquals("First", queue.poll()?.author)
        assertEquals("Second", queue.poll()?.author)
        assertTrue(queue.isEmpty())
    }

    @Test
    fun testSaysIndexAndSubtitleWordSplitting() {
        val boundaries = listOf(
            WordBoundary(text = "BabaFan99", offsetMs = 0, durationMs = 300),
            WordBoundary(text = "says:", offsetMs = 300, durationMs = 250),
            WordBoundary(text = "Hello", offsetMs = 600, durationMs = 200),
            WordBoundary(text = "there!", offsetMs = 800, durationMs = 250)
        )

        val saysIndex = FloatingOverlayService.findSaysIndex(boundaries, "BabaFan99")
        assertEquals(1, saysIndex)

        val startIdx = FloatingOverlayService.findMessageStartIndex(boundaries, saysIndex)
        val messageWords = boundaries.subList(startIdx, boundaries.size)
        assertEquals(2, messageWords.size)
        assertEquals("Hello", messageWords[0].text)
        assertEquals("there!", messageWords[1].text)
    }

    @Test
    fun testMultiWordAndHyphenatedSaysAuthorEdgeCases() {
        val multiWord = listOf(
            WordBoundary(text = "Tactical", offsetMs = 0, durationMs = 200),
            WordBoundary(text = "Sniper", offsetMs = 200, durationMs = 250),
            WordBoundary(text = "says", offsetMs = 450, durationMs = 200),
            WordBoundary(text = ":", offsetMs = 650, durationMs = 20),
            WordBoundary(text = "Watch", offsetMs = 700, durationMs = 200),
            WordBoundary(text = "out", offsetMs = 900, durationMs = 150)
        )
        val saysIdx = FloatingOverlayService.findSaysIndex(multiWord, "Tactical Sniper")
        assertEquals(2, saysIdx)
        assertEquals(4, FloatingOverlayService.findMessageStartIndex(multiWord, saysIdx))

        // Hyphenated author containing "Says" must not match early
        val hyphenated = listOf(
            WordBoundary("Simon", 0, 200),
            WordBoundary("-", 200, 20),
            WordBoundary("Says", 220, 200),
            WordBoundary("says", 420, 200),
            WordBoundary(":", 620, 20),
            WordBoundary("Hello", 650, 200)
        )
        val hyphenSaysIdx = FloatingOverlayService.findSaysIndex(hyphenated, "Simon-Says")
        assertEquals(3, hyphenSaysIdx)
        assertEquals(5, FloatingOverlayService.findMessageStartIndex(hyphenated, hyphenSaysIdx))

        // Emoji-only author still locates "says" at index 0
        val emojiAuthor = listOf(
            WordBoundary("says", 0, 200),
            WordBoundary("He", 200, 150),
            WordBoundary("says", 350, 150),
            WordBoundary("hi", 500, 150)
        )
        assertEquals(0, FloatingOverlayService.findSaysIndex(emojiAuthor, "🔥 🔥"))
    }

    @Test
    fun testFontSizeConstants() {
        assertEquals("small", FloatingOverlayService.FONT_SIZE_SMALL)
        assertEquals("medium", FloatingOverlayService.FONT_SIZE_MEDIUM)
        assertEquals("large", FloatingOverlayService.FONT_SIZE_LARGE)
    }

    @Test
    fun testFontStyleConstants() {
        assertEquals("plus_jakarta", FloatingOverlayService.FONT_STYLE_PLUS_JAKARTA)
        assertEquals("inter", FloatingOverlayService.FONT_STYLE_INTER)
        assertEquals("nunito", FloatingOverlayService.FONT_STYLE_NUNITO)
        assertEquals("jetbrains_mono", FloatingOverlayService.FONT_STYLE_MONO)
    }

    @Test
    fun testOverlayTextIsFullOpacityWhiteAndDualKawaseBlurDiffuses() {
        assertEquals(0xFFFFFFFF.toInt(), FloatingOverlayService.COLOR_TEXT_WHITE)

        val width = 33
        val height = 17
        val input = IntArray(width * height) { idx ->
            val x = idx % width
            val y = idx / width
            if ((x + y) % 2 == 0) 0xFF1D4ED8.toInt() else 0xFF071229.toInt()
        }
        val output = DualKawaseGlassDrawable.dualKawaseBlur(input, width, height, passes = 3)
        assertEquals(input.size, output.size)
        for (pixel in output) {
            assertEquals(0xFF, (pixel ushr 24) and 0xFF)
        }
        // High-frequency checkerboard blue channel contrast must smooth down after blur
        val inBlueDiff = kotlin.math.abs((input[0] and 0xFF) - (input[1] and 0xFF))
        val outBlueDiff = kotlin.math.abs((output[0] and 0xFF) - (output[1] and 0xFF))
        assertTrue(outBlueDiff < inBlueDiff)

        // Degenerate dimensions and 0-pass return an unchanged copy
        val tiny = intArrayOf(0xFF112233.toInt(), 0xFF445566.toInt())
        assertEquals(tiny.toList(), DualKawaseGlassDrawable.dualKawaseBlur(tiny, 2, 1, passes = 3).toList())
        assertEquals(input.toList(), DualKawaseGlassDrawable.dualKawaseBlur(input, width, height, passes = 0).toList())
    }

    @Test
    fun testDeterministicChatGlassThemesAndFallback() {
        assertEquals(DualKawaseGlassDrawable.DEFAULT_THEME, DualKawaseGlassDrawable.themeForAuthor(null))
        assertEquals(DualKawaseGlassDrawable.DEFAULT_THEME, DualKawaseGlassDrawable.themeForAuthor(""))
        assertEquals(DualKawaseGlassDrawable.DEFAULT_THEME, DualKawaseGlassDrawable.themeForAuthor("   "))

        val t1 = DualKawaseGlassDrawable.themeForAuthor("BabaFan99")
        val t2 = DualKawaseGlassDrawable.themeForAuthor("BabaFan99")
        assertEquals(t1, t2)

        val distinctThemes = listOf("BabaFan99", "TacticalSniper", "Viewer1", "LiveGamer", "ProStreamer", "ModAlex", "NightOwl", "PixelQueen")
            .map { DualKawaseGlassDrawable.themeForAuthor(it).name }
            .toSet()
        assertTrue(distinctThemes.size >= 4)
        for (theme in DualKawaseGlassDrawable.CHAT_THEMES) {
            assertEquals(0xFF, (theme.baseTop ushr 24) and 0xFF)
            assertEquals(0xFF, (theme.baseBottom ushr 24) and 0xFF)
        }
    }

    @Test
    fun testComputeActiveHighlightRangeAndSharedPrefKeys() {
        val tokens = FloatingOverlayService.alignBoundariesToText(
            "isn't it awesome",
            listOf(
                WordBoundary("isn", 0, 100),
                WordBoundary("'", 100, 20),
                WordBoundary("t", 120, 80),
                WordBoundary("it", 200, 100),
                WordBoundary("awesome", 300, 200)
            )
        )
        assertEquals(Pair(0, 5), FloatingOverlayService.computeActiveHighlightRange(tokens, 0))
        assertEquals(Pair(6, 8), FloatingOverlayService.computeActiveHighlightRange(tokens, 3))
        assertEquals(Pair(9, 16), FloatingOverlayService.computeActiveHighlightRange(tokens, 4))
        assertEquals(null, FloatingOverlayService.computeActiveHighlightRange(tokens, -1))
        assertEquals(null, FloatingOverlayService.computeActiveHighlightRange(tokens, 99))

        assertTrue(FloatingOverlayService.alignBoundariesToText("", emptyList()).isEmpty())
        assertEquals("baba_overlay_prefs", FloatingOverlayService.PREFS_NAME)
        assertEquals("overlay_engine", FloatingOverlayService.PREF_ENGINE)
        assertEquals("overlay_font_style", FloatingOverlayService.PREF_FONT_STYLE)
        assertTrue(FloatingOverlayService.shouldCollapseToIdle(null))
        assertFalse(FloatingOverlayService.shouldCollapseToIdle("active-msg-1"))

        val drawable = DualKawaseGlassDrawable(cornerRadiusPx = 24f)
        drawable.setAlpha(184)
        assertEquals(184, drawable.alpha)
        drawable.setAlpha(255)
        assertEquals(255, drawable.alpha)
    }

    @Test
    fun testAzureWebSocketHeaderDetectionAndSsmlLocale() {
        val metadataFrame = "X-RequestId:ABC\r\nContent-Type:application/json; charset=utf-8\r\nPath:audio.metadata\r\n\r\n{\"Metadata\":[]}"
        val metadataFrameSpaced = "Path: audio.metadata\r\n\r\n{\"Metadata\":[]}"
        val turnEndFrame = "X-RequestId:ABC\r\nPath:turn.end\r\n\r\n"
        val bodySpoof = "Path:none\r\n\r\nPath:turn.end"

        assertTrue(AzureTtsClient.isAudioMetadataFrame(metadataFrame))
        assertTrue(AzureTtsClient.isAudioMetadataFrame(metadataFrameSpaced))
        assertTrue(AzureTtsClient.isTurnEndFrame(turnEndFrame))
        assertFalse(AzureTtsClient.isTurnEndFrame(bodySpoof))

        assertEquals("hi-IN", AzureTtsClient.extractSsmlLocale("hi-IN-MadhurNeural"))
        assertEquals("en-GB", AzureTtsClient.extractSsmlLocale("en-GB-SoniaNeural"))
        assertEquals("ja-JP", AzureTtsClient.extractSsmlLocale("ja-JP-NanamiNeural"))
        assertEquals("en-US", AzureTtsClient.extractSsmlLocale("invalid"))
    }

    @Test
    fun testProportionalBoundariesFitWithinAudioDurationWithoutDrift() {
        val text = "BabaFan99 says: One two three four five six seven eight nine ten eleven twelve!"
        val totalMs = 4000L
        val boundaries = AzureTtsClient.generateProportionalBoundaries(text, totalMs)

        assertEquals(14, boundaries.size)
        for (i in 1 until boundaries.size) {
            assertTrue(boundaries[i].offsetMs > boundaries[i - 1].offsetMs)
        }
        val last = boundaries.last()
        assertTrue(last.offsetMs + last.durationMs <= totalMs)
    }

    @Test
    fun testActiveBoundaryIndexSwitchesExactlyAtOnset() {
        val boundaries = listOf(
            WordBoundary(text = "Baba", offsetMs = 50, durationMs = 150),
            WordBoundary(text = "says:", offsetMs = 250, durationMs = 200),
            WordBoundary(text = "Hello", offsetMs = 460, durationMs = 300)
        )

        assertEquals(-1, BabaSpeechEngine.findActiveBoundaryIndex(boundaries, 10))
        assertEquals(0, BabaSpeechEngine.findActiveBoundaryIndex(boundaries, 50))
        assertEquals(0, BabaSpeechEngine.findActiveBoundaryIndex(boundaries, 249))
        assertEquals(1, BabaSpeechEngine.findActiveBoundaryIndex(boundaries, 250))
        assertEquals(2, BabaSpeechEngine.findActiveBoundaryIndex(boundaries, 460))
    }

    @Test
    fun testSystemTtsCharOffsetMapsRepeatedWordsAndPunctuation() {
        val speechText = "BabaFan99 says: Hello there! Hello!"
        val boundaries = BabaSpeechEngine.buildSystemSpeechBoundaries(speechText)

        assertEquals(5, boundaries.size)
        assertEquals(0, BabaSpeechEngine.findBoundaryIndexForCharOffset(boundaries, speechText.indexOf("BabaFan99")))
        assertEquals(1, BabaSpeechEngine.findBoundaryIndexForCharOffset(boundaries, speechText.indexOf("says:")))
        assertEquals(2, BabaSpeechEngine.findBoundaryIndexForCharOffset(boundaries, speechText.indexOf("Hello")))
        assertEquals(3, BabaSpeechEngine.findBoundaryIndexForCharOffset(boundaries, speechText.indexOf("there")))
        assertEquals(4, BabaSpeechEngine.findBoundaryIndexForCharOffset(boundaries, speechText.lastIndexOf("Hello")))
    }

    @Test
    fun testAlignBoundariesToTextHandlesEdgeCases() {
        // 1. Contractions, punctuation, trailing emoji
        val englishText = "isn't it awesome? 🔥"
        val englishBoundaries = listOf(
            WordBoundary("isn", 0, 100),
            WordBoundary("'", 100, 20),
            WordBoundary("t", 120, 80),
            WordBoundary("it", 200, 100),
            WordBoundary("awesome", 300, 200),
            WordBoundary("?", 500, 20)
        )
        val aligned = FloatingOverlayService.alignBoundariesToText(englishText, englishBoundaries)
        assertEquals(4, aligned.size)
        assertEquals(0, aligned[0].startBoundaryIndex)
        assertEquals(2, aligned[0].endBoundaryIndex)
        assertEquals(3, aligned[1].startBoundaryIndex)
        assertEquals(4, aligned[2].startBoundaryIndex)
        assertEquals(4, aligned[3].startBoundaryIndex)

        // 2. Short-word ("a") must NOT steal unconsumed "and" via substring match
        val symbolText = "I & a cat"
        val symbolBoundaries = listOf(
            WordBoundary("I", 0, 100),
            WordBoundary("and", 100, 100),
            WordBoundary("a", 200, 100),
            WordBoundary("cat", 300, 150)
        )
        val symbolAligned = FloatingOverlayService.alignBoundariesToText(symbolText, symbolBoundaries)
        assertEquals(0, symbolAligned[0].startBoundaryIndex) // I
        assertEquals(0, symbolAligned[1].startBoundaryIndex) // &
        assertEquals(2, symbolAligned[2].startBoundaryIndex) // a -> boundary 2, NOT "and"
        assertEquals(3, symbolAligned[3].startBoundaryIndex) // cat -> boundary 3

        // 3. Punctuation burst >6 tokens must not break lookahead for next word
        val burstText = "wait?!?!?! what"
        val burstBoundaries = listOf(
            WordBoundary("wait", 0, 150),
            WordBoundary("?", 150, 10),
            WordBoundary("!", 160, 10),
            WordBoundary("?", 170, 10),
            WordBoundary("!", 180, 10),
            WordBoundary("?", 190, 10),
            WordBoundary("!", 200, 10),
            WordBoundary("what", 250, 150)
        )
        val burstAligned = FloatingOverlayService.alignBoundariesToText(burstText, burstBoundaries)
        assertEquals(0, burstAligned[0].startBoundaryIndex)
        assertEquals(7, burstAligned[1].startBoundaryIndex)

        // 4. Consecutive unmatched expanded tokens advance monotonically
        val numericText = "$50 $60"
        val numericBoundaries = listOf(
            WordBoundary("fifty", 0, 150),
            WordBoundary("dollars", 150, 150),
            WordBoundary("sixty", 300, 150),
            WordBoundary("dollars", 450, 150)
        )
        val numericAligned = FloatingOverlayService.alignBoundariesToText(numericText, numericBoundaries)
        assertTrue(numericAligned[1].startBoundaryIndex > numericAligned[0].startBoundaryIndex)

        // 5. Short split contraction ("I'm" -> ["I", "'", "m"]) merges cleanly
        val shortContractionText = "I'm ready"
        val shortContractionBoundaries = listOf(
            WordBoundary("I", 0, 80),
            WordBoundary("'", 80, 10),
            WordBoundary("m", 90, 60),
            WordBoundary("ready", 160, 200)
        )
        val shortContractionAligned = FloatingOverlayService.alignBoundariesToText(
            shortContractionText,
            shortContractionBoundaries
        )
        assertEquals(0, shortContractionAligned[0].startBoundaryIndex)
        assertEquals(2, shortContractionAligned[0].endBoundaryIndex)
        assertEquals(3, shortContractionAligned[1].startBoundaryIndex)

        // 6. Devanagari combining marks stay intact
        assertEquals("नमस्ते", FloatingOverlayService.normalizeWordToken("नमस्ते!"))
    }

    @Test
    fun testYouTubeChannelIdAndVideoUrlParsing() {
        val sampleChannelId = "UC1234567890abcdefghijkl"
        assertTrue(com.babatts.overlay.youtube.YouTubeMessageParser.isCanonicalChannelId(sampleChannelId))
        assertFalse(com.babatts.overlay.youtube.YouTubeMessageParser.isCanonicalChannelId("UCshort"))
        assertFalse(com.babatts.overlay.youtube.YouTubeMessageParser.isCanonicalChannelId("@BabaIsLive"))
        assertFalse(com.babatts.overlay.youtube.YouTubeMessageParser.isCanonicalChannelId("BabaIsLive"))
        assertTrue(com.babatts.overlay.youtube.YouTubeMessageParser.looksLikeUrlInput("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(com.babatts.overlay.youtube.YouTubeMessageParser.looksLikeUrlInput("youtu.be/dQw4w9WgXcQ"))
        assertTrue(com.babatts.overlay.youtube.YouTubeMessageParser.looksLikeUrlInput("youtube.com/@BabaIsLive"))
        assertFalse(com.babatts.overlay.youtube.YouTubeMessageParser.looksLikeUrlInput("BabaIsLive"))

        assertEquals(
            "dQw4w9WgXcQ",
            com.babatts.overlay.youtube.YouTubeMessageParser.extractVideoIdFromUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        )
        assertEquals(
            "dQw4w9WgXcQ",
            com.babatts.overlay.youtube.YouTubeMessageParser.extractVideoIdFromUrl("youtu.be/dQw4w9WgXcQ?si=123")
        )
        assertEquals(
            "abcDEF12345",
            com.babatts.overlay.youtube.YouTubeMessageParser.extractVideoIdFromUrl("https://youtube.com/live/abcDEF12345")
        )
        assertEquals(
            null,
            com.babatts.overlay.youtube.YouTubeMessageParser.extractVideoIdFromUrl("https://www.youtube.com/@BabaIsLive")
        )
        assertEquals(
            null,
            com.babatts.overlay.youtube.YouTubeMessageParser.extractVideoIdFromUrl("https://example.com/watch?v=dQw4w9WgXcQ")
        )
    }

    @Test
    fun testYouTubeDataApiMessageParsingAndColdStartClassification() {
        val textItem = org.json.JSONObject(
            """
            {
              "id": "msg-1",
              "snippet": {
                "type": "textMessageEvent",
                "publishedAt": "1970-01-01T00:08:20Z",
                "hasDisplayContent": true,
                "displayMessage": "Clutch play :fire:",
                "textMessageDetails": { "messageText": "Clutch play :fire:" }
              },
              "authorDetails": {
                "channelId": "UCauthor1",
                "displayName": "BabaFan"
              }
            }
            """.trimIndent()
        )
        val parsedText = com.babatts.overlay.youtube.YouTubeMessageParser.parseLiveChatMessage(textItem)
        assertTrue(parsedText != null)
        assertEquals("msg-1", parsedText!!.msgId)
        assertEquals("BabaFan", parsedText.authorName)
        assertEquals("UCauthor1", parsedText.authorId)
        assertEquals("Clutch play 🔥", parsedText.text)
        assertFalse(parsedText.isSuperchat)
        assertEquals(500_000_000L, parsedText.timestampUsec)

        val superChatItem = org.json.JSONObject(
            """
            {
              "id": "sc-1",
              "snippet": {
                "type": "superChatEvent",
                "publishedAt": "1970-01-01T00:07:50Z",
                "hasDisplayContent": true,
                "superChatDetails": {
                  "amountDisplayString": "$5.00",
                  "userComment": ""
                }
              },
              "authorDetails": {}
            }
            """.trimIndent()
        )
        val parsedSuper = com.babatts.overlay.youtube.YouTubeMessageParser.parseLiveChatMessage(superChatItem)
        assertTrue(parsedSuper != null)
        assertTrue(parsedSuper!!.isSuperchat)
        assertEquals("Anonymous", parsedSuper.authorName)
        assertEquals(null, parsedSuper.authorId)
        assertEquals("Super Chat: $5.00", parsedSuper.text)

        val stickerItem = org.json.JSONObject(
            """
            {
              "id": "st-1",
              "snippet": {
                "type": "superStickerEvent",
                "publishedAt": "1970-01-01T00:08:21Z",
                "hasDisplayContent": true,
                "superStickerDetails": {
                  "amountDisplayString": "₹40.00",
                  "superStickerMetadata": { "altText": "GG!" }
                }
              },
              "authorDetails": { "displayName": "Donor" }
            }
            """.trimIndent()
        )
        val parsedSticker = com.babatts.overlay.youtube.YouTubeMessageParser.parseLiveChatMessage(stickerItem)
        assertEquals("Super Sticker (₹40.00): GG!", parsedSticker?.text)
        assertTrue(parsedSticker!!.isSuperchat)

        val giftDropItem = org.json.JSONObject(
            """
            {
              "id": "gm-1",
              "snippet": { "type": "giftMembershipReceivedEvent", "displayMessage": "Received gift" },
              "authorDetails": { "displayName": "User" }
            }
            """.trimIndent()
        )
        assertEquals(null, com.babatts.overlay.youtube.YouTubeMessageParser.parseLiveChatMessage(giftDropItem))

        val sponsorItem = org.json.JSONObject(
            """
            {
              "id": "ns-1",
              "snippet": {
                "type": "newSponsorEvent",
                "publishedAt": "1970-01-01T00:08:22Z",
                "displayMessage": "Welcome new member!"
              },
              "authorDetails": { "displayName": "Supporter" }
            }
            """.trimIndent()
        )
        val parsedSponsor = com.babatts.overlay.youtube.YouTubeMessageParser.parseLiveChatMessage(sponsorItem)
        assertEquals("Welcome new member!", parsedSponsor?.text)
        assertTrue(parsedSponsor!!.isSuperchat)

        val milestoneItem = org.json.JSONObject(
            """
            {
              "id": "mm-1",
              "snippet": {
                "type": "memberMilestoneChatEvent",
                "publishedAt": "1970-01-01T00:08:23Z",
                "displayMessage": "Member for 6 months",
                "memberMilestoneChatDetails": { "userComment": "Keep grinding!" }
              },
              "authorDetails": { "displayName": "Veteran" }
            }
            """.trimIndent()
        )
        assertEquals("Member for 6 months", com.babatts.overlay.youtube.YouTubeMessageParser.parseLiveChatMessage(milestoneItem)?.text)

        val giftingItem = org.json.JSONObject(
            """
            {
              "id": "mg-1",
              "snippet": {
                "type": "membershipGiftingEvent",
                "publishedAt": "1970-01-01T00:08:24Z",
                "displayMessage": "Gifted 5 memberships"
              },
              "authorDetails": { "displayName": "Whale" }
            }
            """.trimIndent()
        )
        assertEquals("Gifted 5 memberships", com.babatts.overlay.youtube.YouTubeMessageParser.parseLiveChatMessage(giftingItem)?.text)

        val chatEndedItem = org.json.JSONObject("""{"id":"end1","snippet":{"type":"chatEndedEvent"}}""")
        assertTrue(com.babatts.overlay.youtube.YouTubeMessageParser.isChatEndedEvent(chatEndedItem))
        assertEquals(null, com.babatts.overlay.youtube.YouTubeMessageParser.parseLiveChatMessage(chatEndedItem))

        val watermark = 500_000_000L
        assertEquals(
            com.babatts.overlay.youtube.YouTubeMessageParser.Classification.HISTORICAL,
            com.babatts.overlay.youtube.YouTubeMessageParser.classifyMessage(
                timestampUsec = 499_000_000L,
                isSuperchat = false,
                isInitialPoll = true,
                isColdStart = true,
                watermarkUsec = watermark
            )
        )
        assertEquals(
            com.babatts.overlay.youtube.YouTubeMessageParser.Classification.QUEUED,
            com.babatts.overlay.youtube.YouTubeMessageParser.classifyMessage(
                timestampUsec = 470_000_000L,
                isSuperchat = true,
                isInitialPoll = true,
                isColdStart = true,
                watermarkUsec = watermark
            )
        )
        assertEquals(
            com.babatts.overlay.youtube.YouTubeMessageParser.Classification.HISTORICAL,
            com.babatts.overlay.youtube.YouTubeMessageParser.classifyMessage(
                timestampUsec = 420_000_000L,
                isSuperchat = true,
                isInitialPoll = true,
                isColdStart = true,
                watermarkUsec = watermark
            )
        )
        // Reconnect without cold start skips older messages even for Super Chats
        assertEquals(
            com.babatts.overlay.youtube.YouTubeMessageParser.Classification.HISTORICAL,
            com.babatts.overlay.youtube.YouTubeMessageParser.classifyMessage(
                timestampUsec = 490_000_000L,
                isSuperchat = true,
                isInitialPoll = true,
                isColdStart = false,
                watermarkUsec = watermark
            )
        )
        // Subsequent live poll always queues
        assertEquals(
            com.babatts.overlay.youtube.YouTubeMessageParser.Classification.QUEUED,
            com.babatts.overlay.youtube.YouTubeMessageParser.classifyMessage(
                timestampUsec = 490_000_000L,
                isSuperchat = false,
                isInitialPoll = false,
                isColdStart = false,
                watermarkUsec = watermark
            )
        )
    }

    @Test
    fun testYouTubeSeenCacheAndSpamFilter() {
        val cache = com.babatts.overlay.youtube.YouTubeMessageParser.SeenMessageCache(capacity = 3)
        assertTrue(cache.insert("m1"))
        assertFalse(cache.insert("m1"))
        assertTrue(cache.insert("m2"))
        assertTrue(cache.insert("m3"))
        assertTrue(cache.insert("m4")) // evicts m1
        assertFalse(cache.contains("m1"))
        assertTrue(cache.contains("m4"))

        var nowMs = 1_000L
        val spamFilter = com.babatts.overlay.youtube.YouTubeMessageParser.SpamFilter { nowMs }
        assertFalse(spamFilter.isSpam("u1", "Nice aim!"))
        assertTrue(spamFilter.isSpam("u1", "Nice aim!")) // 30s duplicate blocked
        nowMs += 31_000L
        assertFalse(spamFilter.isSpam("u1", "Nice aim!")) // allowed after window

        assertTrue(spamFilter.isSpam("u2", "🔥🔥🔥🔥")) // >3 emojis
        assertTrue(spamFilter.isSpam("u2", "goooooood")) // >=5 repeated chars
        assertTrue(spamFilter.isSpam("u2", "spam, spam! spam? spam")) // >=4 repeated words
        assertTrue(spamFilter.isSpam("u2", "hahaha")) // >=3 repeated patterns
        assertTrue(spamFilter.isSpam("u2", "sdfghjklmnbv")) // zero-vowel keyboard mash
        assertTrue(spamFilter.isSpam("u2", "!!!!!!!!!")) // >8 ASCII punctuation
        assertFalse(spamFilter.isSpam("u2", "❤️❤️❤️ hello!")) // BMP hearts must not count as punctuation
        assertFalse(spamFilter.isSpam("u2", "नमस्ते भाई क्या हाल है ❤️")) // Indic combining marks allowed
    }

    @Test
    fun testYouTubeDataApiPollerResolvesChannelAndPollsMessagesWithMockServer() {
        val expectedChannelId = "UC1234567890abcdefghijkl"
        val server = okhttp3.mockwebserver.MockWebServer()
        server.enqueue(
            okhttp3.mockwebserver.MockResponse().setBody(
                """{"items":[{"id":"$expectedChannelId","snippet":{"title":"Baba Live"},"contentDetails":{"relatedPlaylists":{"uploads":"UU1234567890abcdefghijkl"}}}]}"""
            )
        )
        server.enqueue(
            okhttp3.mockwebserver.MockResponse().setBody(
                """{"items":[{"contentDetails":{"videoId":"dQw4w9WgXcQ"}}]}"""
            )
        )
        server.enqueue(
            okhttp3.mockwebserver.MockResponse().setBody(
                """{"items":[{"id":"dQw4w9WgXcQ","snippet":{"title":"Live","liveBroadcastContent":"live"},"liveStreamingDetails":{"activeLiveChatId":"chat-live-1"}}]}"""
            )
        )
        server.enqueue(
            okhttp3.mockwebserver.MockResponse().setBody(
                """
                {
                  "nextPageToken": "page-2",
                  "pollingIntervalMillis": 100,
                  "items": [
                    {
                      "id": "old1",
                      "snippet": {
                        "type": "textMessageEvent",
                        "publishedAt": "1970-01-01T00:08:20Z",
                        "hasDisplayContent": true,
                        "displayMessage": "Old backlog"
                      },
                      "authorDetails": { "channelId": "UCold", "displayName": "OldUser" }
                    },
                    {
                      "id": "sc1",
                      "snippet": {
                        "type": "superChatEvent",
                        "publishedAt": "1970-01-01T00:08:00Z",
                        "hasDisplayContent": true,
                        "superChatDetails": { "amountDisplayString": "$10", "userComment": "Hype!" }
                      },
                      "authorDetails": { "channelId": "UCdonor", "displayName": "Donor" }
                    }
                  ]
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            okhttp3.mockwebserver.MockResponse().setBody(
                """
                {
                  "nextPageToken": "page-3",
                  "pollingIntervalMillis": 100,
                  "items": [
                    {
                      "id": "live2",
                      "snippet": {
                        "type": "textMessageEvent",
                        "publishedAt": "1970-01-01T00:08:21Z",
                        "hasDisplayContent": true,
                        "displayMessage": "Should be banned"
                      },
                      "authorDetails": { "channelId": "UCbanned", "displayName": "Troll" }
                    },
                    {
                      "id": "live3",
                      "snippet": {
                        "type": "textMessageEvent",
                        "publishedAt": "1970-01-01T00:08:22Z",
                        "hasDisplayContent": true,
                        "displayMessage": "Hello stream!"
                      },
                      "authorDetails": { "channelId": "UClive", "displayName": "LiveChatter" }
                    }
                  ]
                }
                """.trimIndent()
            )
        )
        server.start()

        val api = com.babatts.overlay.capture.youtube.YouTubeLiveApi(
            baseUrl = server.url("/").toString().trimEnd('/')
        )
        val received = java.util.Collections.synchronizedList(mutableListOf<Pair<com.babatts.overlay.model.ChatMessage, Boolean>>())
        val resolvedIds = java.util.Collections.synchronizedList(mutableListOf<String>())
        val latch = java.util.concurrent.CountDownLatch(2)
        val poller = com.babatts.overlay.youtube.YouTubeChatPoller(
            listener = object : com.babatts.overlay.youtube.YouTubeChatPoller.Listener {
                override fun onMessageReceived(message: com.babatts.overlay.model.ChatMessage, isPriority: Boolean) {
                    received.add(message to isPriority)
                    latch.countDown()
                }
                override fun onStatusChanged(status: com.babatts.overlay.youtube.YouTubeChatPoller.Status) {
                    status.resolvedChannelId?.let { resolvedIds.add(it) }
                }
                override fun isAuthorBanned(authorName: String, authorId: String?): Boolean {
                    return authorId == "UCbanned"
                }
            },
            api = api,
            tokenProvider = { com.babatts.overlay.capture.youtube.YouTubeAuthHelper.Silent.Token("tok-test") },
            minPollIntervalMs = 50L
        )

        try {
            poller.configure(enabled = true, channelId = "@BabaIsLive")
            assertTrue(latch.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(resolvedIds.contains(expectedChannelId))
            assertEquals(2, received.size)
            assertEquals("Donor", received[0].first.author)
            assertEquals("UCdonor", received[0].first.authorId)
            assertTrue(received[0].second)
            assertEquals("LiveChatter", received[1].first.author)
            assertFalse(received[1].second)
        } finally {
            poller.shutdown()
            server.shutdown()
        }
    }

    @Test
    fun testYouTubeDataApiPollerHandlesErrorsQuotaAuthAndOffline() {
        val server = okhttp3.mockwebserver.MockWebServer()
        // 1. Not found channel -> ERROR
        server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("""{"items":[]}"""))
        server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("""{"items":[]}"""))
        // 2. Quota exceeded -> ERROR (stops immediately)
        server.enqueue(
            okhttp3.mockwebserver.MockResponse()
                .setResponseCode(403)
                .setBody("""{"error":{"errors":[{"reason":"quotaExceeded"}]}}""")
        )
        server.start()

        val api = com.babatts.overlay.capture.youtube.YouTubeLiveApi(
            baseUrl = server.url("/").toString().trimEnd('/')
        )

        val notFoundLatch = java.util.concurrent.CountDownLatch(1)
        val statuses = java.util.Collections.synchronizedList(mutableListOf<com.babatts.overlay.youtube.YouTubeChatPoller.Status>())
        val poller = com.babatts.overlay.youtube.YouTubeChatPoller(
            listener = object : com.babatts.overlay.youtube.YouTubeChatPoller.Listener {
                override fun onMessageReceived(message: com.babatts.overlay.model.ChatMessage, isPriority: Boolean) {}
                override fun onStatusChanged(status: com.babatts.overlay.youtube.YouTubeChatPoller.Status) {
                    statuses.add(status)
                    if (status.state == com.babatts.overlay.youtube.YouTubeChatPoller.State.ERROR &&
                        status.channelInput == "MissingUser404"
                    ) {
                        notFoundLatch.countDown()
                    }
                }
                override fun isAuthorBanned(authorName: String, authorId: String?) = false
            },
            api = api,
            tokenProvider = { com.babatts.overlay.capture.youtube.YouTubeAuthHelper.Silent.Token("tok-1") },
            minPollIntervalMs = 50L
        )
        try {
            poller.configure(true, "https://example.com/not-youtube")
            assertTrue(statuses.any { it.state == com.babatts.overlay.youtube.YouTubeChatPoller.State.ERROR })

            poller.configure(true, "MissingUser404")
            assertTrue(notFoundLatch.await(5, java.util.concurrent.TimeUnit.SECONDS))

            val quotaLatch = java.util.concurrent.CountDownLatch(1)
            val quotaPoller = com.babatts.overlay.youtube.YouTubeChatPoller(
                listener = object : com.babatts.overlay.youtube.YouTubeChatPoller.Listener {
                    override fun onMessageReceived(message: com.babatts.overlay.model.ChatMessage, isPriority: Boolean) {}
                    override fun onStatusChanged(status: com.babatts.overlay.youtube.YouTubeChatPoller.Status) {
                        if (status.state == com.babatts.overlay.youtube.YouTubeChatPoller.State.ERROR &&
                            status.summary.contains("quota", ignoreCase = true)
                        ) {
                            quotaLatch.countDown()
                        }
                    }
                    override fun isAuthorBanned(authorName: String, authorId: String?) = false
                },
                api = api,
                tokenProvider = { com.babatts.overlay.capture.youtube.YouTubeAuthHelper.Silent.Token("tok-1") },
                minPollIntervalMs = 50L
            )
            try {
                quotaPoller.configure(true, "", isOwnChannel = true)
                assertTrue(quotaLatch.await(5, java.util.concurrent.TimeUnit.SECONDS))
            } finally {
                quotaPoller.shutdown()
            }
        } finally {
            poller.shutdown()
            server.shutdown()
        }

        // NeedsSignIn -> ERROR immediately
        val authLatch = java.util.concurrent.CountDownLatch(1)
        val authPoller = com.babatts.overlay.youtube.YouTubeChatPoller(
            listener = object : com.babatts.overlay.youtube.YouTubeChatPoller.Listener {
                override fun onMessageReceived(message: com.babatts.overlay.model.ChatMessage, isPriority: Boolean) {}
                override fun onStatusChanged(status: com.babatts.overlay.youtube.YouTubeChatPoller.Status) {
                    if (status.state == com.babatts.overlay.youtube.YouTubeChatPoller.State.ERROR) {
                        authLatch.countDown()
                    }
                }
                override fun isAuthorBanned(authorName: String, authorId: String?) = false
            },
            api = com.babatts.overlay.capture.youtube.YouTubeLiveApi(baseUrl = "http://127.0.0.1:1"),
            tokenProvider = { com.babatts.overlay.capture.youtube.YouTubeAuthHelper.Silent.NeedsSignIn }
        )
        try {
            authPoller.configure(true, "@SomeStream")
            assertTrue(authLatch.await(5, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            authPoller.shutdown()
        }
    }

    @Test
    fun testSystemTtsHinglishDetectionAndLocaleSelection() {
        val hiIn = BabaSpeechEngine.LOCALE_HI_IN
        val enIn = BabaSpeechEngine.LOCALE_EN_IN

        // Devanagari and Romanized Hinglish detected cleanly
        assertTrue(BabaSpeechEngine.isHindiOrHinglishText("नमस्ते भाई"))
        assertTrue(BabaSpeechEngine.isHindiOrHinglishText("bhai kya haal hai stream mast hai"))
        assertTrue(BabaSpeechEngine.isHindiOrHinglishText("nhi yaar aaj clutch kr"))

        // Pure English sentences stay English (avoiding false positives on "hi", "the", "main")
        assertFalse(BabaSpeechEngine.isHindiOrHinglishText("Hi chat! Welcome to the main stream!"))
        assertFalse(BabaSpeechEngine.isHindiOrHinglishText("What a clutch play in the tournament!"))

        // Hinglish Auto switches per utterance between hi-IN and en-IN when both packs are available
        assertEquals(
            hiIn,
            BabaSpeechEngine.chooseSystemTtsLocale(
                mode = BabaSpeechEngine.SYSTEM_LANG_HINGLISH,
                utteranceText = "bhai clutch kr de!",
                hasHiIn = true,
                hasEnIn = true,
                hasEnUs = true,
                defaultLocale = java.util.Locale.US
            )
        )
        assertEquals(
            enIn,
            BabaSpeechEngine.chooseSystemTtsLocale(
                mode = BabaSpeechEngine.SYSTEM_LANG_HINGLISH,
                utteranceText = "Clean headshot, nice shot!",
                hasHiIn = true,
                hasEnIn = true,
                hasEnUs = true,
                defaultLocale = java.util.Locale.US
            )
        )

        // Graceful fallback when hi-IN is missing -> en-IN -> en-US
        assertEquals(
            enIn,
            BabaSpeechEngine.chooseSystemTtsLocale(
                mode = BabaSpeechEngine.SYSTEM_LANG_HINGLISH,
                utteranceText = "kya scene hai bhai",
                hasHiIn = false,
                hasEnIn = true,
                hasEnUs = true,
                defaultLocale = java.util.Locale.US
            )
        )
        assertEquals(
            java.util.Locale.US,
            BabaSpeechEngine.chooseSystemTtsLocale(
                mode = BabaSpeechEngine.SYSTEM_LANG_EN_IN,
                utteranceText = "Hello",
                hasHiIn = false,
                hasEnIn = false,
                hasEnUs = true,
                defaultLocale = java.util.Locale.US
            )
        )
    }

    @Test
    fun testOverlayHorizontalSwipeIntentAndThresholds() {
        val touchSlop = 24
        assertTrue(FloatingOverlayService.LONG_PRESS_DRAG_MS in 200L..350L)

        // Small jitter stays non-swipe
        assertFalse(FloatingOverlayService.isHorizontalSwipeIntent(10f, 2f, touchSlop))
        // Vertical movement must not trigger horizontal swipe
        assertFalse(FloatingOverlayService.isHorizontalSwipeIntent(12f, 80f, touchSlop))
        // Mostly vertical diagonal must not trigger swipe
        assertFalse(FloatingOverlayService.isHorizontalSwipeIntent(30f, 35f, touchSlop))
        // Clear left or right swipe triggers horizontal intent
        assertTrue(FloatingOverlayService.isHorizontalSwipeIntent(45f, 10f, touchSlop))
        assertTrue(FloatingOverlayService.isHorizontalSwipeIntent(-45f, -12f, touchSlop))

        // Distance threshold scales cleanly with wide vs compact overlay cards
        assertEquals(132, FloatingOverlayService.swipeDistanceThresholdPx(containerWidthPx = 200, minDistancePx = 132))
        assertEquals(210, FloatingOverlayService.swipeDistanceThresholdPx(containerWidthPx = 840, minDistancePx = 132))

        // Commit via distance (both directions)
        assertTrue(
            FloatingOverlayService.shouldCommitHorizontalSwipe(
                deltaX = 220f,
                velocityXPxPerSec = 50f,
                containerWidthPx = 840,
                minDistancePx = 132,
                minFlingDistancePx = 72,
                minFlingVelocityPxPerSec = 1200f
            )
        )
        assertTrue(
            FloatingOverlayService.shouldCommitHorizontalSwipe(
                deltaX = -220f,
                velocityXPxPerSec = -50f,
                containerWidthPx = 840,
                minDistancePx = 132,
                minFlingDistancePx = 72,
                minFlingVelocityPxPerSec = 1200f
            )
        )

        // Commit via fast same-direction fling above minFlingDistancePx (left and right)
        assertTrue(
            FloatingOverlayService.shouldCommitHorizontalSwipe(
                deltaX = -90f,
                velocityXPxPerSec = -1600f,
                containerWidthPx = 840,
                minDistancePx = 132,
                minFlingDistancePx = 72,
                minFlingVelocityPxPerSec = 1200f
            )
        )
        assertTrue(
            FloatingOverlayService.shouldCommitHorizontalSwipe(
                deltaX = 90f,
                velocityXPxPerSec = 1600f,
                containerWidthPx = 840,
                minDistancePx = 132,
                minFlingDistancePx = 72,
                minFlingVelocityPxPerSec = 1200f
            )
        )

        // Fast fling shorter than minFlingDistancePx must NOT commit
        assertFalse(
            FloatingOverlayService.shouldCommitHorizontalSwipe(
                deltaX = 50f,
                velocityXPxPerSec = 2400f,
                containerWidthPx = 840,
                minDistancePx = 132,
                minFlingDistancePx = 72,
                minFlingVelocityPxPerSec = 1200f
            )
        )

        // Reversed velocity (user pulled finger back) cancels fling commit
        assertFalse(
            FloatingOverlayService.shouldCommitHorizontalSwipe(
                deltaX = 90f,
                velocityXPxPerSec = -1600f,
                containerWidthPx = 840,
                minDistancePx = 132,
                minFlingDistancePx = 72,
                minFlingVelocityPxPerSec = 1200f
            )
        )
        // Too short & slow cancels commit
        assertFalse(
            FloatingOverlayService.shouldCommitHorizontalSwipe(
                deltaX = 60f,
                velocityXPxPerSec = 500f,
                containerWidthPx = 840,
                minDistancePx = 132,
                minFlingDistancePx = 72,
                minFlingVelocityPxPerSec = 1200f
            )
        )
    }

    @Test
    fun testOverlaySwipeReleaseActionGuardsAgainstMessageRace() {
        // Active speaking message matches touchDownMessageId -> skip current speech
        assertEquals(
            FloatingOverlayService.SwipeReleaseAction.SKIP_ACTIVE,
            FloatingOverlayService.resolveSwipeReleaseAction(
                touchDownMessageId = "msg-1",
                activeMessageId = "msg-1",
                areControlsVisible = false,
                areSubtitlesVisible = true
            )
        )

        // Next message started mid-swipe (ID mismatch) -> must NOT skip or dismiss the new speaking message
        assertEquals(
            FloatingOverlayService.SwipeReleaseAction.NONE,
            FloatingOverlayService.resolveSwipeReleaseAction(
                touchDownMessageId = "msg-1",
                activeMessageId = "msg-2",
                areControlsVisible = false,
                areSubtitlesVisible = true
            )
        )

        // Touched idle badge right before speech started -> must NOT skip newly arrived speech
        assertEquals(
            FloatingOverlayService.SwipeReleaseAction.NONE,
            FloatingOverlayService.resolveSwipeReleaseAction(
                touchDownMessageId = null,
                activeMessageId = "msg-1",
                areControlsVisible = false,
                areSubtitlesVisible = true
            )
        )

        // Message finished mid-swipe with empty queue -> dismiss expanded subtitle linger card
        assertEquals(
            FloatingOverlayService.SwipeReleaseAction.DISMISS_EXPANDED,
            FloatingOverlayService.resolveSwipeReleaseAction(
                touchDownMessageId = "msg-1",
                activeMessageId = null,
                areControlsVisible = false,
                areSubtitlesVisible = true
            )
        )

        // Open controls or active Skipped flash -> dismiss cleanly back to idle
        assertEquals(
            FloatingOverlayService.SwipeReleaseAction.DISMISS_EXPANDED,
            FloatingOverlayService.resolveSwipeReleaseAction(
                touchDownMessageId = null,
                activeMessageId = null,
                areControlsVisible = true,
                areSubtitlesVisible = false
            )
        )
        assertEquals(
            FloatingOverlayService.SwipeReleaseAction.DISMISS_EXPANDED,
            FloatingOverlayService.resolveSwipeReleaseAction(
                touchDownMessageId = null,
                activeMessageId = null,
                areControlsVisible = false,
                areSubtitlesVisible = false,
                isSkipFeedbackActive = true
            )
        )

        // Compact idle badge (nothing speaking, no controls, no subtitles, no flash) -> no-op
        assertEquals(
            FloatingOverlayService.SwipeReleaseAction.NONE,
            FloatingOverlayService.resolveSwipeReleaseAction(
                touchDownMessageId = null,
                activeMessageId = null,
                areControlsVisible = false,
                areSubtitlesVisible = false
            )
        )
    }

    @Test
    fun testOverlayIdleCollapseDelayRescheduling() {
        // Actively speaking never schedules idle collapse
        assertEquals(
            null,
            FloatingOverlayService.resolveIdleCollapseDelayMs(
                activeMessageId = "msg-1",
                areControlsVisible = true,
                areSubtitlesVisible = true,
                isSkipFeedbackActive = false
            )
        )

        // Skipped flash collapses after 850ms
        assertEquals(
            850L,
            FloatingOverlayService.resolveIdleCollapseDelayMs(
                activeMessageId = null,
                areControlsVisible = false,
                areSubtitlesVisible = false,
                isSkipFeedbackActive = true
            )
        )

        // Idle controls drawer collapses after 4000ms
        assertEquals(
            4000L,
            FloatingOverlayService.resolveIdleCollapseDelayMs(
                activeMessageId = null,
                areControlsVisible = true,
                areSubtitlesVisible = true,
                isSkipFeedbackActive = false
            )
        )

        // Lingering post-speech subtitles stay resumable at 2500ms after cancelled touch
        assertEquals(
            2500L,
            FloatingOverlayService.resolveIdleCollapseDelayMs(
                activeMessageId = null,
                areControlsVisible = false,
                areSubtitlesVisible = true,
                isSkipFeedbackActive = false
            )
        )

        // Compact idle badge needs no timer
        assertEquals(
            null,
            FloatingOverlayService.resolveIdleCollapseDelayMs(
                activeMessageId = null,
                areControlsVisible = false,
                areSubtitlesVisible = false,
                isSkipFeedbackActive = false
            )
        )
    }

    @Test
    fun testFiveVoicePoolSerializationAndSsmlEscaping() {
        assertEquals(
            listOf(
                "hi-IN-MadhurNeural",
                "hi-IN-AnanyaNeural",
                "hi-IN-SwaraNeural",
                "en-IN-PrabhatNeural",
                "en-IN-NeerjaNeural"
            ),
            AzureTtsClient.DEFAULT_VOICE_POOL
        )
        assertEquals("hi-IN", AzureTtsClient.extractSsmlLocale("hi-IN-MadhurNeural"))
        assertEquals("hi-IN", AzureTtsClient.extractSsmlLocale("hi-IN-AnanyaNeural"))
        assertEquals("hi-IN", AzureTtsClient.extractSsmlLocale("hi-IN-SwaraNeural"))
        assertEquals("en-IN", AzureTtsClient.extractSsmlLocale("en-IN-PrabhatNeural"))
        assertEquals("en-IN", AzureTtsClient.extractSsmlLocale("en-IN-NeerjaNeural"))

        // null -> default 5-voice pool; empty -> empty list (fallback handles runtime)
        assertEquals(AzureTtsClient.DEFAULT_VOICE_POOL, AzureTtsClient.parseVoicePool(null))
        assertTrue(AzureTtsClient.parseVoicePool("").isEmpty())
        assertTrue(AzureTtsClient.parseVoicePool("[]").isEmpty())

        // Parses desktop JSON array and CSV cleanly with trimming & deduplication
        val jsonParsed = AzureTtsClient.parseVoicePool(
            """["hi-IN-MadhurNeural","en-IN-NeerjaNeural","hi-IN-MadhurNeural","default"," "]"""
        )
        assertEquals(listOf("hi-IN-MadhurNeural", "en-IN-NeerjaNeural"), jsonParsed)
        val csv = AzureTtsClient.serializeVoicePool(listOf("hi-IN-SwaraNeural", " en-IN-PrabhatNeural "))
        assertEquals("hi-IN-SwaraNeural,en-IN-PrabhatNeural", csv)
        assertEquals(listOf("hi-IN-SwaraNeural", "en-IN-PrabhatNeural"), AzureTtsClient.parseVoicePool(csv))

        // Build SSML trims voice and escapes &, <, >, ", ' safely while stripping XML 1.0 control chars
        val ssml = AzureTtsClient(android.app.Application()).let {
            it.buildSsml("Baba's \"OP\" & <clutch>\u0000\u0007\u001F", " en-IN-NeerjaNeural ")
        }
        assertTrue(ssml.contains("xml:lang='en-IN'"))
        assertTrue(ssml.contains("<voice name='en-IN-NeerjaNeural'>"))
        assertTrue(ssml.contains("Baba&apos;s &quot;OP&quot; &amp; &lt;clutch&gt;"))
        assertFalse(ssml.contains("\u0000"))
        assertFalse(ssml.contains("\u0007"))
        assertFalse(ssml.contains("\u001F"))
    }

    @Test
    fun testShuffleBagRandomAzureVoiceSelectionAndDevanagariGuard() {
        val pool = AzureTtsClient.DEFAULT_VOICE_POOL
        val bag = mutableListOf<String>()
        val rng = kotlin.random.Random(42)
        val seen = mutableListOf<String>()
        var last: String? = null

        repeat(10) {
            val chosen = BabaSpeechEngine.pickNextAzureVoice(
                pool = pool,
                defaultVoice = AzureTtsClient.DEFAULT_VOICE,
                randomEnabled = true,
                utteranceText = "bhai clutch kardo!",
                shuffleBag = bag,
                lastVoice = last,
                random = rng
            )
            if (last != null) {
                assertFalse("Back-to-back repeat occurred: $chosen", chosen == last)
            }
            seen.add(chosen)
            last = chosen
        }
        // Within 10 draws (2 full cycles of 5), all 5 preset voices must appear twice cleanly
        assertEquals(pool.toSet(), seen.take(5).toSet())
        assertEquals(pool.toSet(), seen.drop(5).toSet())

        // Devanagari text prefers Hindi-capable voices when present in the pool
        val devBag = mutableListOf<String>()
        repeat(6) {
            val chosenDev = BabaSpeechEngine.pickNextAzureVoice(
                pool = pool,
                defaultVoice = AzureTtsClient.DEFAULT_VOICE,
                randomEnabled = true,
                utteranceText = "नमस्ते भाई कैसा है",
                shuffleBag = devBag,
                lastVoice = null,
                random = kotlin.random.Random(it)
            )
            assertTrue("Expected hi-IN voice for Devanagari, got $chosenDev", BabaSpeechEngine.isHindiCapableAzureVoice(chosenDev))
        }

        // Multilingual voices count as Hindi-capable; pure en-IN pool still works gracefully for Devanagari
        assertTrue(BabaSpeechEngine.isHindiCapableAzureVoice("en-US-AndrewMultilingualNeural"))
        assertEquals(
            "en-IN-NeerjaNeural",
            BabaSpeechEngine.pickNextAzureVoice(
                pool = listOf("en-IN-NeerjaNeural"),
                defaultVoice = AzureTtsClient.DEFAULT_VOICE,
                randomEnabled = true,
                utteranceText = "नमस्ते",
                shuffleBag = mutableListOf(),
                lastVoice = null
            )
        )
        assertEquals("", BabaSpeechEngine.drawFromShuffleBag(emptyList(), mutableListOf(), null))

        // Duplicate System TTS Voice names are deduplicated so randomization never repeats the same name
        val dupVoices = listOf(
            BabaSpeechEngine.SystemTtsVoiceCandidate("same-voice", "hi", "IN", false, true),
            BabaSpeechEngine.SystemTtsVoiceCandidate("same-voice", "hi", "IN", false, true)
        )
        assertEquals(
            "same-voice",
            BabaSpeechEngine.chooseSystemTtsVoiceCandidate(
                candidates = dupVoices,
                targetLocale = BabaSpeechEngine.LOCALE_HI_IN,
                randomEnabled = true,
                shuffleBag = mutableListOf(),
                lastVoiceName = null
            )?.name
        )

        // Fallback when pool empty or random disabled
        assertEquals(
            "en-IN-PrabhatNeural",
            BabaSpeechEngine.pickNextAzureVoice(
                pool = emptyList(),
                defaultVoice = "en-IN-PrabhatNeural",
                randomEnabled = true,
                utteranceText = "hi",
                shuffleBag = mutableListOf(),
                lastVoice = null
            )
        )
        assertEquals(
            "hi-IN-SwaraNeural",
            BabaSpeechEngine.pickNextAzureVoice(
                pool = pool,
                defaultVoice = "hi-IN-SwaraNeural",
                randomEnabled = false,
                utteranceText = "hi",
                shuffleBag = mutableListOf(),
                lastVoice = null
            )
        )
    }

    @Test
    fun testSystemTtsRandomVoiceCandidateSelectionAndSummaryFormatter() {
        val candidates = listOf(
            BabaSpeechEngine.SystemTtsVoiceCandidate("hi-in-x-local-a", "hi", "IN", isNetworkConnectionRequired = false, isInstalled = true),
            BabaSpeechEngine.SystemTtsVoiceCandidate("hi-in-x-local-b", "hi", "IN", isNetworkConnectionRequired = false, isInstalled = true),
            BabaSpeechEngine.SystemTtsVoiceCandidate("hi-in-x-net", "hi", "IN", isNetworkConnectionRequired = true, isInstalled = true),
            BabaSpeechEngine.SystemTtsVoiceCandidate("hi-in-x-missing", "hi", "IN", isNetworkConnectionRequired = false, isInstalled = false),
            BabaSpeechEngine.SystemTtsVoiceCandidate("en-in-x-local-a", "en", "IN", isNetworkConnectionRequired = false, isInstalled = true)
        )
        val bag = mutableListOf<String>()
        val first = BabaSpeechEngine.chooseSystemTtsVoiceCandidate(
            candidates = candidates,
            targetLocale = BabaSpeechEngine.LOCALE_HI_IN,
            randomEnabled = true,
            shuffleBag = bag,
            lastVoiceName = null,
            random = kotlin.random.Random(7)
        )
        val second = BabaSpeechEngine.chooseSystemTtsVoiceCandidate(
            candidates = candidates,
            targetLocale = BabaSpeechEngine.LOCALE_HI_IN,
            randomEnabled = true,
            shuffleBag = bag,
            lastVoiceName = first?.name,
            random = kotlin.random.Random(7)
        )
        assertNotNull(first)
        assertNotNull(second)
        assertFalse(first!!.name == second!!.name)
        assertFalse(first.isNetworkConnectionRequired)
        assertFalse(second.isNetworkConnectionRequired)

        assertEquals("centralindia · No key", MainActivity.formatAzureSummary("centralindia", ""))
        assertEquals("centralindia · Key saved", MainActivity.formatAzureSummary("centralindia", "abc"))
    }

    @Test
    fun wordTrackerWakesAtNextWordWithinBounds() {
        val b = listOf(
            WordBoundary("a", 0L, 100L),
            WordBoundary("b", 300L, 100L),
            WordBoundary("c", 2000L, 100L)
        )
        assertEquals(200L, BabaSpeechEngine.nextTrackerDelayMs(b, 0, 100L))
        // Next word already due -> minimum delay, not zero.
        assertEquals(16L, BabaSpeechEngine.nextTrackerDelayMs(b, 0, 300L))
        // Long gap is capped so pauses/seeks are still noticed.
        assertEquals(250L, BabaSpeechEngine.nextTrackerDelayMs(b, 1, 400L))
        // Last word -> max delay.
        assertEquals(250L, BabaSpeechEngine.nextTrackerDelayMs(b, 2, 2050L))
        // Before the first word (index -1).
        assertEquals(50L, BabaSpeechEngine.nextTrackerDelayMs(b.drop(1), -1, 250L))
    }

    @Test
    fun azureRestBackoffOnlyForFailuresThatHitEveryMessage() {
        for (code in listOf(401, 403, 429, 500, 503)) assertTrue(AzureTtsClient.isGlobalRestFailure(code))
        for (code in listOf(400, 404, 415)) assertFalse(AzureTtsClient.isGlobalRestFailure(code))
    }

    @Test
    fun youtubeHandleAuthorsDropLeadingAt() {
        fun author(type: String, raw: String): String? {
            val item = org.json.JSONObject(
                """{"id":"m1","snippet":{"type":"$type","publishedAt":"2026-12-07T08:00:00Z",
                "hasDisplayContent":true,"displayMessage":"hi",
                "superChatDetails":{"amountDisplayString":"5","userComment":"hi"}},
                "authorDetails":{"displayName":"$raw"}}"""
            )
            return com.babatts.overlay.youtube.YouTubeMessageParser.parseLiveChatMessage(item)?.authorName
        }
        for (type in listOf("textMessageEvent", "superChatEvent")) {
            assertEquals("babaonpc", author(type, "@babaonpc"))
            assertEquals("babaonpc", author(type, " @@babaonpc "))
            assertEquals("a@b", author(type, "a@b"))
            assertEquals("Anonymous", author(type, "@"))
        }
    }

    @Test
    fun ownVideoChatOpensDirectlyViaBroadcastEndpointAndKeepsRetryingWhenNotReady() {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(404))
        server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(404))
        server.start()
        val api = com.babatts.overlay.capture.youtube.YouTubeLiveApi(
            baseUrl = server.url("/").toString().trimEnd('/')
        )
        val states = java.util.Collections.synchronizedList(
            mutableListOf<com.babatts.overlay.youtube.YouTubeChatPoller.State>()
        )
        val waiting = java.util.concurrent.CountDownLatch(1)
        val poller = com.babatts.overlay.youtube.YouTubeChatPoller(
            listener = object : com.babatts.overlay.youtube.YouTubeChatPoller.Listener {
                override fun onMessageReceived(message: com.babatts.overlay.model.ChatMessage, isPriority: Boolean) = Unit
                override fun onStatusChanged(status: com.babatts.overlay.youtube.YouTubeChatPoller.Status) {
                    states.add(status.state)
                    if (status.state == com.babatts.overlay.youtube.YouTubeChatPoller.State.OFFLINE) waiting.countDown()
                }
                override fun isAuthorBanned(authorName: String, authorId: String?) = false
            },
            api = api,
            tokenProvider = { com.babatts.overlay.capture.youtube.YouTubeAuthHelper.Silent.Token("tok-1") },
            minPollIntervalMs = 50L
        )
        try {
            poller.configure(enabled = true, channelId = "", videoId = "vid12345678", isOwnChannel = true)
            assertTrue(waiting.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val req1 = server.takeRequest()
            assertTrue(req1.path.orEmpty().startsWith("/liveBroadcasts?part=snippet%2Cstatus&id=vid12345678"))
            assertFalse(states.contains(com.babatts.overlay.youtube.YouTubeChatPoller.State.ERROR))
        } finally {
            poller.shutdown()
            server.shutdown()
        }
    }

    @Test
    fun pollerRefreshesOn401RecoversPageTokenInvalidAndStopsOnAuthGenerationChange() {
        val server = okhttp3.mockwebserver.MockWebServer()
        // 1. Direct video lookup succeeds after 401 -> refresh -> 200
        server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(401))
        server.enqueue(
            okhttp3.mockwebserver.MockResponse().setBody(
                """{"items":[{"id":"vid12345678","snippet":{"title":"Live","liveBroadcastContent":"live"},"liveStreamingDetails":{"activeLiveChatId":"chat-1"}}]}"""
            )
        )
        // 2. Initial chat poll (backlog message "DuplicateText" must not pollute SpamFilter)
        server.enqueue(
            okhttp3.mockwebserver.MockResponse().setBody(
                """
                {
                  "nextPageToken": "tok-old",
                  "pollingIntervalMillis": 50,
                  "items": [
                    {
                      "id": "hist-1",
                      "snippet": { "type": "textMessageEvent", "publishedAt": "1970-01-01T00:08:20Z", "displayMessage": "DuplicateText" },
                      "authorDetails": { "channelId": "UCu1", "displayName": "User1" }
                    }
                  ]
                }
                """.trimIndent()
            )
        )
        // 3. Second poll hits pageTokenInvalid -> poller clears token & retries
        server.enqueue(
            okhttp3.mockwebserver.MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":{"errors":[{"reason":"pageTokenInvalid"}]}}""")
        )
        // 4. Recovered poll returns hist-1 again (blocked by watermark) + live DuplicateText (allowed!) + chatEndedEvent
        server.enqueue(
            okhttp3.mockwebserver.MockResponse().setBody(
                """
                {
                  "nextPageToken": "tok-new",
                  "pollingIntervalMillis": 50,
                  "items": [
                    {
                      "id": "hist-again",
                      "snippet": { "type": "textMessageEvent", "publishedAt": "1970-01-01T00:08:20Z", "displayMessage": "Old message" },
                      "authorDetails": { "channelId": "UCu2", "displayName": "User2" }
                    },
                    {
                      "id": "live-1",
                      "snippet": { "type": "textMessageEvent", "publishedAt": "1970-01-01T00:08:25Z", "displayMessage": "DuplicateText" },
                      "authorDetails": { "channelId": "UCu1", "displayName": "User1" }
                    },
                    {
                      "id": "end-1",
                      "snippet": { "type": "chatEndedEvent" }
                    }
                  ]
                }
                """.trimIndent()
            )
        )
        server.start()

        val api = com.babatts.overlay.capture.youtube.YouTubeLiveApi(
            baseUrl = server.url("/").toString().trimEnd('/')
        )
        val received = java.util.Collections.synchronizedList(mutableListOf<String>())
        val offlineLatch = java.util.concurrent.CountDownLatch(1)
        val authErrorLatch = java.util.concurrent.CountDownLatch(1)
        val tokenCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val signedIn = java.util.concurrent.atomic.AtomicBoolean(true)

        val poller = com.babatts.overlay.youtube.YouTubeChatPoller(
            listener = object : com.babatts.overlay.youtube.YouTubeChatPoller.Listener {
                override fun onMessageReceived(message: com.babatts.overlay.model.ChatMessage, isPriority: Boolean) {
                    received.add(message.text)
                }
                override fun onStatusChanged(status: com.babatts.overlay.youtube.YouTubeChatPoller.Status) {
                    if (status.state == com.babatts.overlay.youtube.YouTubeChatPoller.State.OFFLINE) {
                        offlineLatch.countDown()
                    } else if (status.state == com.babatts.overlay.youtube.YouTubeChatPoller.State.ERROR && !signedIn.get()) {
                        authErrorLatch.countDown()
                    }
                }
                override fun isAuthorBanned(authorName: String, authorId: String?) = false
            },
            api = api,
            tokenProvider = { failed ->
                if (!signedIn.get()) {
                    com.babatts.overlay.capture.youtube.YouTubeAuthHelper.Silent.NeedsSignIn
                } else if (failed == null && tokenCalls.getAndIncrement() == 0) {
                    com.babatts.overlay.capture.youtube.YouTubeAuthHelper.Silent.Token("expired-tok")
                } else {
                    com.babatts.overlay.capture.youtube.YouTubeAuthHelper.Silent.Token("fresh-tok")
                }
            },
            minPollIntervalMs = 50L
        )
        try {
            poller.configure(enabled = true, channelId = "https://youtu.be/vid12345678", authGeneration = 1L)
            assertTrue(offlineLatch.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(listOf("DuplicateText"), received)

            // Sign out bumps authGeneration to -1L -> must immediately transition to ERROR even for same channelId
            signedIn.set(false)
            poller.configure(enabled = true, channelId = "https://youtu.be/vid12345678", authGeneration = -1L)
            assertTrue(authErrorLatch.await(5, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            poller.shutdown()
            server.shutdown()
        }
    }

    @Test
    fun categoryDefaultsToScienceAndTechnology() {
        val category = com.babatts.overlay.capture.BroadcastCategory.fromPref(null)
        assertEquals("28", category.id)
        assertEquals("Science & Technology", category.label)
    }

    @Test
    fun bannedAuthorsExpireAfterThirtyDaysAndMigrateLegacyEntries() {
        val now = 1_700_000_000_000L
        val ttl = com.babatts.overlay.tts.BabaSpeechEngine.BAN_RETENTION_MS
        assertEquals(30L * 24L * 60L * 60L * 1000L, ttl)

        val raw = setOf(
            "@LegacyUser",
            "activeuser\t${now + 10_000L}",
            "expireduser\t${now - 1L}"
        )
        val (decoded, needsPersist) = com.babatts.overlay.tts.BabaSpeechEngine.decodeBannedEntries(
            rawEntries = raw,
            normalize = { it.trim().removePrefix("@").lowercase() },
            nowMs = now
        )
        assertTrue(needsPersist)
        assertEquals(setOf("legacyuser", "activeuser"), decoded.keys)
        assertEquals(now + ttl, decoded["legacyuser"])

        val prunedEarly = com.babatts.overlay.tts.BabaSpeechEngine.pruneExpiredBans(decoded, now + 10_000L)
        assertTrue(prunedEarly)
        assertEquals(setOf("legacyuser"), decoded.keys)

        val prunedAtTtl = com.babatts.overlay.tts.BabaSpeechEngine.pruneExpiredBans(decoded, now + ttl)
        assertTrue(prunedAtTtl)
        assertTrue(decoded.isEmpty())
    }
}
