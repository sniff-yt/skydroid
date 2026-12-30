package com.skydroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class SkyDroidUnitTest {
    private val client = OllamaClient()

    @Test
    fun normalizeUrl_handlesAltareHttpsAndSpaces() {
        assertEquals("http://nl-ams05.altare.global:31142", Prefs.normalizeUrl("nl-ams05.altare.global:31142"))
        assertEquals("http://nl-ams05.altare.global:31142", Prefs.normalizeUrl(" http://nl-ams05.altare.global:31142/api/tags "))
        assertEquals("https://foo.trycloudflare.com", Prefs.normalizeUrl("https://foo.try cloudflare.com/"))
        assertEquals("http://10.0.0.2:11434", Prefs.normalizeUrl("10.0.0.2"))
        assertEquals("", Prefs.normalizeUrl("   "))
    }

    @Test
    fun parseAction_handlesCleanMarkdownThinkAndAliases() {
        val a1 = client.parseAction("""{"action":"tap","x":123,"y":456}""")
        assertEquals("tap", a1.action)
        assertEquals(123f, a1.x, 0.01f)
        assertEquals(456f, a1.y, 0.01f)

        val a2 = client.parseAction("```json\n{\"action\":\"open\",\"name\":\"settings\"}\n```")
        assertEquals("open", a2.action)
        assertEquals("settings", a2.app)

        val a3 = client.parseAction("<think>hmm</think>\n{\"cmd\":\"rapid_tap\",\"x\":\"1500\",\"y\":\"-5\",\"count\":99,\"ms\":10}")
        assertEquals("rapid_tap", a3.action)
        assertEquals(1000f, a3.x, 0.01f)
        assertEquals(0f, a3.y, 0.01f)
        assertEquals(12, a3.count)
        assertEquals(40L, a3.ms)

        val a4 = client.parseAction("Sure! {\"action\":\"done\",\"note\":\"opened\"}")
        assertEquals("done", a4.action)
        assertEquals("opened", a4.note)
    }

    @Test(expected = RuntimeException::class)
    fun parseAction_rejectsNonJson() {
        client.parseAction("Sorry, I cannot do that.")
    }

    @Test
    fun targetPolicy_neverTargetsOrOpensSelfOrSystemBlockers() {
        assertFalse(TargetPolicy.isAllowedTargetPackage("com.skydroid.agent"))
        assertFalse(TargetPolicy.isAllowedTargetPackage("com.android.systemui"))
        assertFalse(TargetPolicy.isAllowedTargetPackage("com.android.permissioncontroller"))
        assertFalse(TargetPolicy.isAllowedTargetPackage("com.google.android.packageinstaller"))
        assertFalse(TargetPolicy.isAllowedTargetPackage(""))
        assertFalse(TargetPolicy.isAllowedTargetPackage(null))

        assertTrue(TargetPolicy.isAllowedTargetPackage("com.android.settings"))
        assertTrue(TargetPolicy.isAllowedTargetPackage("com.google.android.youtube"))
        assertTrue(TargetPolicy.isAllowedTargetPackage("com.bbk.launcher2"))

        val installed = listOf(
            "SkyDroid" to "com.skydroid.agent",
            "Settings" to "com.android.settings",
            "Gallery" to "com.vivo.gallery",
            "Play Store" to "com.android.vending",
            "YouTube" to "com.google.android.youtube",
            "WhatsApp" to "com.whatsapp"
        )
        // Must NEVER match SkyDroid itself!
        assertNull(TargetPolicy.matchInstalledPackage("", installed))
        assertNull(TargetPolicy.matchInstalledPackage("a", installed))
        assertNull(TargetPolicy.matchInstalledPackage("app", installed))
        assertNull(TargetPolicy.matchInstalledPackage("agent", installed))
        assertNull(TargetPolicy.matchInstalledPackage("skydroid", installed))
        assertNull(TargetPolicy.matchInstalledPackage("android", installed))

        // Real apps + OEM Vivo Gallery fallback work cleanly!
        assertEquals("com.android.settings", TargetPolicy.matchInstalledPackage("Settings", installed))
        assertEquals("com.vivo.gallery", TargetPolicy.matchInstalledPackage("gallery", installed))
        assertEquals("com.android.vending", TargetPolicy.matchInstalledPackage("play store", installed))
        assertEquals("com.google.android.youtube", TargetPolicy.matchInstalledPackage("youtube", installed))
        assertEquals("com.whatsapp", TargetPolicy.matchInstalledPackage("whatsapp", installed))
    }

    @Test
    fun settleDelay_isFastestInGameMode() {
        assertTrue(Prefs.settleDelayMs("fast", true) < Prefs.settleDelayMs("fast", false))
    }

    @Test
    fun keylessModels_hasTenUniqueVisionOnlyEntries() {
        assertEquals(10, KeylessModels.ALL.size)
        assertEquals(10, KeylessModels.ALL.map { it.id }.toSet().size)
        assertTrue(KeylessModels.ALL.all { it.supportsVision })
        assertTrue(KeylessModels.supportsVision("qwen3-vl:2b-instruct-q4_K_M"))
        assertTrue(KeylessModels.supportsVision("qwen3.5:0.8b"))
        assertTrue(KeylessModels.supportsVision("qwen3.5:2b"))
        assertTrue(KeylessModels.supportsVision("qwen2.5vl:3b"))
        assertTrue(KeylessModels.supportsVision("moondream:latest"))
        assertTrue(KeylessModels.supportsVision("granite3.2-vision:2b"))
        assertTrue(KeylessModels.supportsVision("llava-phi3:latest"))
        assertTrue(KeylessModels.supportsVision("glm-ocr:latest"))
        // Custom text-only tags are still detected as non-vision if manually typed
        assertFalse(KeylessModels.supportsVision("llama3.2:1b"))
        assertFalse(KeylessModels.supportsVision("gemma3:1b"))
        // Custom vision tags still default cleanly
        assertTrue(KeylessModels.supportsVision("qwen3-vl:4b"))
    }

    @Test
    fun providerCatalog_allModelsAreVisionOnlyAndLocalUsesLiteRtLm() {
        assertTrue(ProviderCatalog.KEYLESS_CLOUD_MODELS.size >= 4)
        assertEquals(
            ProviderCatalog.KEYLESS_CLOUD_MODELS.size,
            ProviderCatalog.KEYLESS_CLOUD_MODELS.map { it.id }.toSet().size
        )
        assertTrue(ProviderCatalog.KEYLESS_CLOUD_MODELS.all { it.endpoint.startsWith("https://") })
        assertTrue(ProviderCatalog.KEYLESS_CLOUD_MODELS.all { it.supportsVision })
        assertTrue(ProviderCatalog.KILO_MODELS.isNotEmpty())
        assertTrue(ProviderCatalog.KILO_MODELS.all { it.endpoint == ProviderCatalog.KILO_BASE })
        assertTrue(ProviderCatalog.KILO_MODELS.all { it.supportsVision })
        assertEquals(6, ProviderCatalog.PHONE_LOCAL_MODELS.size)
        assertTrue(ProviderCatalog.PHONE_LOCAL_MODELS.all { it.supportsVision })
        assertTrue(ProviderCatalog.PHONE_LOCAL_MODELS.all { it.downloadUrl.endsWith(".litertlm") })
        assertTrue(ProviderCatalog.PHONE_LOCAL_MODELS.all { it.downloadUrl.startsWith("https://huggingface.co/litert-community/") })
        assertEquals(ProviderType.KILO, ProviderType.fromName("kilo"))
        assertEquals(ProviderType.PHONE_LOCAL, ProviderType.fromName("phone_local"))
        assertEquals(ProviderType.KEYLESS, ProviderType.fromName("unknown"))
        assertTrue(ProviderCatalog.findKeyless("particle-ai/particle-1:free").supportsVision)
        assertTrue(ProviderCatalog.findKeyless("gemma4:31b").supportsVision)
        assertTrue(ProviderCatalog.findKilo("openrouter/free").supportsVision)
        // Legacy removed text-only ID falls back to Vision default
        assertEquals("particle-ai/particle-1:free", ProviderCatalog.findKeyless("openai-fast").id)
        assertEquals("lfm2.5-vl-450m-int4", ProviderCatalog.findPhoneModel("qwen2.5-0.5b").id)
        val visionChain = ProviderCatalog.failoverChain(ProviderCatalog.findKeyless("gemma4:31b"), requireVision = true)
        assertEquals("gemma4:31b", visionChain.first().id)
        assertTrue(visionChain.isNotEmpty() && visionChain.all { it.supportsVision })
        val fallbackChain = ProviderCatalog.failoverChain(ProviderCatalog.findKeyless("openrouter/free"), requireVision = false)
        assertTrue(fallbackChain.isNotEmpty() && fallbackChain.all { it.supportsVision })
    }

    @Test
    fun parseActions_supportsSingleAndBurstArrays() {
        val single = client.parseActions("""{"action":"tap","x":750,"y":297}""")
        assertEquals(1, single.size)
        assertEquals(750f, single[0].x, 0.01f)

        val burst = client.parseActions(
            """Here you go: {"actions":[{"action":"tap","x":200,"y":760},{"action":"tap","x":820,"y":760},{"action":"swipe","x":500,"y":700,"x2":500,"y2":250}]}"""
        )
        assertEquals(3, burst.size)
        assertEquals("tap", burst[0].action)
        assertEquals("tap", burst[1].action)
        assertEquals("swipe", burst[2].action)
        assertEquals(250f, burst[2].y2, 0.01f)
    }

    @Test
    fun autoFailover_rotatesPast429And503ToLiveModel() {
        val ai = AiClient(client)
        val candidates = listOf(
            CloudPreset("dead-429", "Dead 429", "https://example.invalid", null, true, "test"),
            CloudPreset("dead-503", "Dead 503", "https://example.invalid", null, true, "test"),
            CloudPreset("live-ok", "Live OK", "https://example.invalid", null, true, "test")
        )
        val tried = mutableListOf<String>()
        val (result, used) = ai.executeWithFailover(candidates) { c ->
            tried.add(c.id)
            when (c.id) {
                "dead-429" -> throw RuntimeException("HTTP 429 rate limited")
                "dead-503" -> throw RuntimeException("HTTP 503 unavailable")
                else -> "OK"
            }
        }
        assertEquals("OK", result)
        assertEquals("live-ok", used.id)
        assertEquals(listOf("dead-429", "dead-503", "live-ok"), tried)
    }

    @Test
    fun gameKnowledge_detectsPoppy5RobloxMinecraftAndOverride() {
        assertEquals(27, GameKnowledge.ALL.size)
        assertEquals(27, GameKnowledge.ALL.map { it.id }.toSet().size)
        assertEquals("poppy5", GameKnowledge.resolve("auto", "", "Help me beat Poppy Playtime chapter 5 GrabPack")?.id)
        assertEquals("roblox", GameKnowledge.resolve("auto", "com.roblox.client", "play obby")?.id)
        assertEquals("minecraft", GameKnowledge.resolve("auto", "com.mojang.minecraftpe", "")?.id)
        assertEquals("freefire", GameKnowledge.resolve("auto", "com.dts.freefiremax", "")?.id)
        assertEquals("geometrydash", GameKnowledge.resolve("auto", "", "geometry dash jump")?.id)
        // Manual selection overrides auto-detection
        assertEquals("minecraft", GameKnowledge.resolve("minecraft", "com.roblox.client", "poppy")?.id)
    }

    @Test
    fun screenGridMapper_andBoxParsing_workInPortraitAndLandscape() {
        val portrait = ScreenGridMapper.buildGrid(1080, 2400)
        assertEquals(24, portrait.size)
        assertEquals(4 to 6, ScreenGridMapper.gridDims(1080, 2400))
        assertEquals(125f, portrait.first().centerX, 0.1f)
        assertEquals(83.3f, portrait.first().centerY, 0.5f)

        val landscape = ScreenGridMapper.buildGrid(2400, 1080)
        assertEquals(24, landscape.size)
        assertEquals(6 to 4, ScreenGridMapper.gridDims(2400, 1080))
        assertEquals(ScreenGridMapper.resolveCenter(landscape, 24)!!.first, 916.7f, 0.5f)

        val tapBox = client.parseActions("""{"action":"tap","box":14}""")
        assertEquals("tap", tapBox[0].action)
        assertEquals(14, tapBox[0].box)

        val shortBox = client.parseActions("""{"action":"box","id":7}""")
        assertEquals("tap", shortBox[0].action)
        assertEquals(7, shortBox[0].box)

        val swipeBox = client.parseActions("""{"action":"swipe","from_box":18,"to_box":6}""")
        assertEquals(18, swipeBox[0].fromBox)
        assertEquals(6, swipeBox[0].toBox)

        val shellAct = client.parseActions("""{"action":"shell","cmd":"battery"}""")
        assertEquals("shell", shellAct[0].action)
        assertEquals("battery", shellAct[0].text)
    }

    @Test
    fun deviceTerminal_blocksUnsafeCommandsAndAllowsReadOnly() {
        assertTrue(DeviceTerminal.isCommandSafe("getprop ro.product.model"))
        assertTrue(DeviceTerminal.isCommandSafe("wm size"))
        assertTrue(DeviceTerminal.isCommandSafe("dumpsys battery"))
        assertTrue(DeviceTerminal.isCommandSafe("pm list packages"))
        assertTrue(DeviceTerminal.isCommandSafe("uname -a"))

        assertFalse(DeviceTerminal.isCommandSafe("rm -rf /"))
        assertFalse(DeviceTerminal.isCommandSafe("su -c id"))
        assertFalse(DeviceTerminal.isCommandSafe("reboot"))
        assertFalse(DeviceTerminal.isCommandSafe("pm uninstall com.roblox.client"))
        assertFalse(DeviceTerminal.isCommandSafe("getprop ro.model; rm -rf /"))
        assertFalse(DeviceTerminal.isCommandSafe("curl https://evil.com"))
    }

    @Test
    fun mockRetry_recoversFromTransient500() {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val calls = AtomicInteger(0)
        val worker = thread(isDaemon = true) {
            repeat(2) {
                server.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    var contentLen = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                        }
                    }
                    if (contentLen > 0) {
                        val buf = CharArray(contentLen)
                        var read = 0
                        while (read < contentLen) {
                            val r = reader.read(buf, read, contentLen - read)
                            if (r <= 0) break
                            read += r
                        }
                    }
                    val n = calls.incrementAndGet()
                    val (status, body) = if (n == 1) {
                        "500 Internal Server Error" to """{"error":"loading"}"""
                    } else {
                        "200 OK" to """{"message":{"role":"assistant","content":"{\"action\":\"tap\",\"x\":500,\"y\":260}"}}"""
                    }
                    val bodyBytes = body.toByteArray(Charsets.UTF_8)
                    val resp = "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                    sock.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                    sock.getOutputStream().write(bodyBytes)
                    sock.getOutputStream().flush()
                }
            }
        }
        try {
            val url = "http://127.0.0.1:${server.localPort}"
            val (act, _, _) = client.nextAction(
                vpsUrl = url,
                model = "test",
                numThreads = 2,
                gameMode = false,
                goal = "Turn on Wi-Fi",
                jpegBytes = null,
                history = emptyList(),
                uiHints = "Network & internet@(500,260), Display@(500,400), Battery@(500,540)",
                extraNote = "ALREADY in com.android.settings"
            )
            worker.join(3000)
            assertEquals("Expected automatic retry after HTTP 500", 2, calls.get())
            assertEquals("tap", act.action)
            assertEquals(500f, act.x, 0.01f)
            assertEquals(260f, act.y, 0.01f)
        } finally {
            server.close()
        }
    }

    @Test
    fun parseActions_salvagesTruncatedMidKeyDuplicateKeysAndTrailingCommas() {
        // Exact real-world truncated output from SmolLM 135M / Qwen2.5 0.5B
        val salvaged = client.parseActions("""{"box":1,"action":"rapid_tap","box":1,"count":10,"ms""")
        assertEquals(1, salvaged.size)
        assertEquals("rapid_tap", salvaged[0].action)
        assertEquals(1, salvaged[0].box)
        assertEquals(10, salvaged[0].count)

        // Duplicate keys keep last valid value without throwing JSONException
        val dup = client.parseAction("""{"box":1,"action":"tap","box":7,"ms":120}""")
        assertEquals("tap", dup.action)
        assertEquals(7, dup.box)
        assertEquals(120L, dup.ms)

        // Trailing comma + single quotes + smart quotes
        val trailing = client.parseAction("""{'action':'tap','box':4,}""")
        assertEquals("tap", trailing.action)
        assertEquals(4, trailing.box)

        // Smart quotes with leading brace
        val smart = client.parseAction("{“action”:“swipe”,“from_box”:18,“to_box”:6,}")
        assertEquals("swipe", smart.action)
        assertEquals(18, smart.fromBox)
        assertEquals(6, smart.toBox)

        // Truncated burst array recovers complete objects + truncated trailing object
        val burst = client.parseActions("""{"actions":[{"action":"tap","box":2},{"action":"rapid_tap","box":5,"count":4,"ms""")
        assertEquals(2, burst.size)
        assertEquals("tap", burst[0].action)
        assertEquals(2, burst[0].box)
        assertEquals("rapid_tap", burst[1].action)
        assertEquals(5, burst[1].box)
        assertEquals(4, burst[1].count)
    }

    @Test
    fun parseActions_stillRejectsPlainProseAndNonActionJson() {
        val badInputs = listOf(
            "Sorry, I cannot do that.",
            "I don't see any button to tap on this screen.",
            """{"error":{"code":"PROMOTION_MODEL_LIMIT_REACHED","message":"Sign up"}}""",
            """{"foo":"bar","baz":123}""",
            ""
        )
        for (input in badInputs) {
            var threw = false
            try {
                client.parseActions(input)
            } catch (e: RuntimeException) {
                threw = e.message?.startsWith("Non-JSON:") == true
            }
            assertTrue("Expected Non-JSON exception for: $input", threw)
        }
    }

    @Test
    fun promotionLimit_skipsRemainingKiloModelsAndFailsOverToNonKilo() {
        AiClient.clearCooldowns()
        try {
            var now = 1_000_000L
            val ai = AiClient(client, nowMs = { now })
            val candidates = listOf(
                CloudPreset("kilo-1", "Kilo 1", ProviderCatalog.KILO_BASE, null, false, "t"),
                CloudPreset("kilo-2", "Kilo 2", ProviderCatalog.KILO_BASE, null, false, "t"),
                CloudPreset("kilo-3", "Kilo 3", ProviderCatalog.KILO_BASE, null, false, "t"),
                CloudPreset("gemma4:31b", "LLM7 Gemma", ProviderCatalog.LLM7_BASE, "unused", true, "t")
            )
            val triedTurn1 = mutableListOf<String>()
            val (res1, used1) = ai.executeWithFailover(candidates, maxAttempts = 6) { c ->
                triedTurn1.add(c.id)
                if (c.endpoint == ProviderCatalog.KILO_BASE) {
                    throw HttpProviderException(
                        429,
                        c.id,
                        c.endpoint,
                        """{"error":{"code":"PROMOTION_MODEL_LIMIT_REACHED","message":"Sign up for free to continue and explore 500 other models."}}"""
                    )
                }
                "OK_LLM7"
            }
            assertEquals("OK_LLM7", res1)
            assertEquals("gemma4:31b", used1.id)
            // Must NOT waste round-trips on kilo-2 or kilo-3!
            assertEquals(listOf("kilo-1", "gemma4:31b"), triedTurn1)
            assertTrue(ai.isEndpointOnCooldown(ProviderCatalog.KILO_BASE, hasApiKey = false))
            assertFalse(ai.isEndpointOnCooldown(ProviderCatalog.KILO_BASE, hasApiKey = true))

            // Subsequent turn skips ALL anonymous Kilo models (0 Kilo calls)!
            val triedTurn2 = mutableListOf<String>()
            val (_, used2) = ai.executeWithFailover(candidates, maxAttempts = 6) { c ->
                triedTurn2.add(c.id)
                "OK_AGAIN"
            }
            assertEquals("gemma4:31b", used2.id)
            assertEquals(listOf("gemma4:31b"), triedTurn2)

            // Authenticated Kilo key immediately bypasses anonymous cooldown!
            val triedAuth = mutableListOf<String>()
            val (_, usedAuth) = ai.executeWithFailover(
                candidates,
                hasApiKeyFor = { it.endpoint == ProviderCatalog.KILO_BASE }
            ) { c ->
                triedAuth.add(c.id)
                "OK_AUTH"
            }
            assertEquals("kilo-1", usedAuth.id)
            assertEquals(listOf("kilo-1"), triedAuth)

            // After 10 minutes, anonymous Kilo cooldown expires cleanly
            now += AiClient.PROMOTION_COOLDOWN_MS + 1L
            assertFalse(ai.isEndpointOnCooldown(ProviderCatalog.KILO_BASE, hasApiKey = false))
        } finally {
            AiClient.clearCooldowns()
        }
    }

    @Test
    fun allCloudModelsRateLimited_throwsCleanActionableMessageWithoutRawJson() {
        AiClient.clearCooldowns()
        try {
            val ai = AiClient(client)
            val candidates = listOf(
                CloudPreset("kilo-1", "Kilo 1", ProviderCatalog.KILO_BASE, null, true, "t"),
                CloudPreset("kilo-2", "Kilo 2", ProviderCatalog.KILO_BASE, null, true, "t"),
                CloudPreset("gemma4:31b", "LLM7", ProviderCatalog.LLM7_BASE, "unused", true, "t")
            )
            var thrown: RuntimeException? = null
            try {
                ai.executeWithFailover(candidates, maxAttempts = 6) { c ->
                    if (c.endpoint == ProviderCatalog.KILO_BASE) {
                        throw HttpProviderException(
                            429,
                            c.id,
                            c.endpoint,
                            """{"error":{"code":"PROMOTION_MODEL_LIMIT_REACHED","message":"Sign up for free"}}"""
                        )
                    } else {
                        throw HttpProviderException(
                            402,
                            c.id,
                            c.endpoint,
                            """{"status":402,"error":{"code":"FREE_LIMIT","message":"Free limit reached: 1 reply every 45 seconds"}}"""
                        )
                    }
                }
            } catch (e: RuntimeException) {
                thrown = e
            }
            assertEquals(AiClient.FRIENDLY_KILO_LIMIT_MSG, thrown?.message)
            assertFalse(thrown?.message.orEmpty().contains("{"))
            assertTrue(AiClient.isNonRetryableError(thrown?.message.orEmpty()))
            assertTrue(ai.isEndpointOnCooldown(ProviderCatalog.LLM7_BASE, hasApiKey = false))
        } finally {
            AiClient.clearCooldowns()
        }
    }

    @Test
    fun modelCooldown_skips504ModelWithoutBlockingHealthySibling() {
        AiClient.clearCooldowns()
        try {
            var now = 2_000_000L
            val ai = AiClient(client, nowMs = { now })
            val candidates = listOf(
                CloudPreset("openrouter/free", "OR Free", ProviderCatalog.KILO_BASE, null, true, "t"),
                CloudPreset("particle-ai/particle-1:free", "Particle 1", ProviderCatalog.KILO_BASE, null, true, "t")
            )

            // Turn 1: openrouter/free throws HTTP 504 -> must cool down ONLY openrouter/free and succeed on particle-1
            val tried1 = mutableListOf<String>()
            val (res1, used1) = ai.executeWithFailover(candidates, maxAttempts = 4) { c ->
                tried1.add(c.id)
                if (c.id == "openrouter/free") {
                    throw HttpProviderException(504, c.id, c.endpoint, """{"error":"Gateway Timeout"}""")
                }
                "OK_PARTICLE"
            }
            assertEquals("OK_PARTICLE", res1)
            assertEquals("particle-ai/particle-1:free", used1.id)
            assertEquals(listOf("openrouter/free", "particle-ai/particle-1:free"), tried1)
            assertTrue(AiClient.isModelOnCooldown(ProviderCatalog.KILO_BASE, "openrouter/free", now))
            assertFalse(AiClient.isModelOnCooldown(ProviderCatalog.KILO_BASE, "particle-ai/particle-1:free", now))
            assertFalse(ai.isEndpointOnCooldown(ProviderCatalog.KILO_BASE, hasApiKey = false))

            // Turn 2: openrouter/free is skipped immediately (0 wasted 504 wait!)
            val tried2 = mutableListOf<String>()
            val (_, used2) = ai.executeWithFailover(candidates, maxAttempts = 4) { c ->
                tried2.add(c.id)
                "OK_FAST"
            }
            assertEquals("particle-ai/particle-1:free", used2.id)
            assertEquals(listOf("particle-ai/particle-1:free"), tried2)

            // After 90s cooldown expires, openrouter/free is eligible again
            now += AiClient.MODEL_ERROR_COOLDOWN_MS + 1L
            assertFalse(AiClient.isModelOnCooldown(ProviderCatalog.KILO_BASE, "openrouter/free", now))
        } finally {
            AiClient.clearCooldowns()
        }
    }

    @Test
    fun frameDiffVerifier_detectsIdenticalAndChangedFramesAndEmptySafe() {
        FrameDiffVerifier.reset()
        try {
            assertEquals(0f, FrameDiffVerifier.computeMad(IntArray(0), IntArray(0)), 0.001f)
            assertFalse(FrameDiffVerifier.didScreenChange(IntArray(0), IntArray(0)))

            val a = IntArray(16) { 0xFF102030.toInt() }
            val aSame = a.copyOf()
            val aTinyNoise = IntArray(16) { 0xFF112131.toInt() } // diff = 1 per channel
            val bBright = IntArray(16) { 0xFFE0E0E0.toInt() }

            assertEquals(0f, FrameDiffVerifier.computeMad(a, aSame), 0.001f)
            assertFalse(FrameDiffVerifier.didScreenChange(a, aSame))
            assertEquals(1f, FrameDiffVerifier.computeMad(a, aTinyNoise), 0.01f)
            assertFalse(FrameDiffVerifier.didScreenChange(a, aTinyNoise))
            assertTrue(FrameDiffVerifier.computeMad(a, bBright) > 150f)
            assertTrue(FrameDiffVerifier.didScreenChange(a, bBright))

            val noChg = FrameDiffVerifier.compareAndRecord(a, aSame)
            assertFalse(noChg.changed)
            assertEquals("NO_CHG", noChg.badge)
            assertTrue(noChg.note.startsWith("NO_CHANGE"))
            assertEquals(1, FrameDiffVerifier.noChangeStreak)

            val chg = FrameDiffVerifier.compareAndRecord(a, bBright)
            assertTrue(chg.changed)
            assertEquals("OK", chg.badge)
            assertTrue(chg.note.startsWith("CHANGED"))
            assertEquals(0, FrameDiffVerifier.noChangeStreak)

            FrameDiffVerifier.reset()
            assertNull(FrameDiffVerifier.recordFrame(a))
            val second = FrameDiffVerifier.recordFrame(aSame)
            assertFalse(second!!.changed)
            assertEquals("NO_CHG", second.badge)
        } finally {
            FrameDiffVerifier.reset()
        }
    }

    @Test
    fun macroRecorder_roundTripsJsonAndFormatsPromptSummary() {
        val macro = SavedMacro(
            name = "Obby Skip",
            gameId = "roblox",
            steps = listOf(
                MacroStep("tap", 500f, 720f, 500f, 720f, holdMs = 95L, delayAfterMs = 150L),
                MacroStep("swipe", 170f, 760f, 170f, 600f, holdMs = 240L, delayAfterMs = 120L)
            )
        )
        val json = MacroRecorder.toJson(macro)
        val decoded = MacroRecorder.fromJson(json)
        assertEquals("Obby Skip", decoded!!.name)
        assertEquals("roblox", decoded.gameId)
        assertEquals(2, decoded.steps.size)
        assertEquals("tap", decoded.steps[0].action)
        assertEquals(95L, decoded.steps[0].holdMs)
        assertEquals("swipe", decoded.steps[1].action)
        assertEquals(600f, decoded.steps[1].y2, 0.01f)

        val listDecoded = MacroRecorder.listFromJson(MacroRecorder.listToJson(listOf(macro)))
        assertEquals(1, listDecoded.size)
        assertEquals("Obby Skip", listDecoded[0].name)

        // Clamps out-of-range coordinates and rejects corrupt input
        val clamped = MacroRecorder.fromJson(
            MacroRecorder.toJson(SavedMacro("Clamp", "test", listOf(MacroStep("tap", -20f, 1500f, holdMs = 5L))))
        )!!
        assertEquals(0f, clamped.steps[0].x, 0.01f)
        assertEquals(1000f, clamped.steps[0].y, 0.01f)
        assertEquals(30L, clamped.steps[0].holdMs)
        assertNull(MacroRecorder.fromJson(""))
        assertNull(MacroRecorder.fromJson("not-json"))

        val prompt = MacroRecorder.formatForPrompt(macro)
        assertTrue(prompt.contains("Obby Skip"))
        assertTrue(prompt.contains("[roblox]"))
        assertTrue(prompt.contains("tap(500,720,95ms)"))
        assertTrue(prompt.contains("swipe(170,760->170,600,240ms)"))

        val longMacro = SavedMacro("Long", "roblox", List(15) { MacroStep("tap", 100f, 100f) })
        assertTrue(MacroRecorder.formatForPrompt(longMacro).contains("...(+3)"))

        MacroRecorder.startRecording("Temp", "roblox")
        assertTrue(MacroRecorder.isRecording())
        MacroRecorder.recordStep(MacroStep("tap", 250f, 500f))
        assertEquals(1, MacroRecorder.activeStepCount())
        MacroRecorder.cancelRecording()
        assertFalse(MacroRecorder.isRecording())
        assertEquals(0, MacroRecorder.activeStepCount())
    }

    @Test
    fun gameWebGuide_sanitizeStripsHtmlCollapsesWhitespaceAndTruncates() {
        val clean = GameWebGuide.sanitize("<b>Doors</b>  <a href=\"https://x\">Guide</a>:\n\tRun\t  fast!")
        assertEquals("Doors Guide : Run fast!", clean)
        assertEquals("", GameWebGuide.sanitize("   <div>  </div>   "))

        val longText = "a".repeat(50)
        val truncated = GameWebGuide.sanitize(longText, maxChars = 20)
        assertEquals(20, truncated.length)
        assertTrue(truncated.endsWith("…"))
    }

    @Test
    fun robloxMenuPlayLabel_matchesPlayJoinStartOnly() {
        assertTrue(SkyDroidAccessibilityService.isMenuPlayLabel("Play"))
        assertTrue(SkyDroidAccessibilityService.isMenuPlayLabel("  PLAY  "))
        assertTrue(SkyDroidAccessibilityService.isMenuPlayLabel("join"))
        assertTrue(SkyDroidAccessibilityService.isMenuPlayLabel("START"))
        assertTrue(SkyDroidAccessibilityService.isMenuPlayLabel("\tStart\n"))

        assertFalse(SkyDroidAccessibilityService.isMenuPlayLabel(null))
        assertFalse(SkyDroidAccessibilityService.isMenuPlayLabel(""))
        assertFalse(SkyDroidAccessibilityService.isMenuPlayLabel("Play Store"))
        assertFalse(SkyDroidAccessibilityService.isMenuPlayLabel("Player"))
        assertFalse(SkyDroidAccessibilityService.isMenuPlayLabel("How to play"))
        assertFalse(SkyDroidAccessibilityService.isMenuPlayLabel("Settings"))
    }

    @Test
    fun parseMoveVector_supportsCardinalsDiagonalsAndAliases() {
        assertEquals(0f to -1f, SkyDroidAccessibilityService.parseMoveVector("w"))
        assertEquals(0f to -1f, SkyDroidAccessibilityService.parseMoveVector("  Forward "))
        assertEquals(0f to 1f, SkyDroidAccessibilityService.parseMoveVector("S"))
        assertEquals(-1f to 0f, SkyDroidAccessibilityService.parseMoveVector("left"))
        assertEquals(1f to 0f, SkyDroidAccessibilityService.parseMoveVector("d"))
        val upRight = SkyDroidAccessibilityService.parseMoveVector("up-right")!!
        assertTrue(upRight.first > 0.7f && upRight.second < -0.7f)
        val wd = SkyDroidAccessibilityService.parseMoveVector("w+d")!!
        assertTrue(wd.first > 0.7f && wd.second < -0.7f)
        val downLeft = SkyDroidAccessibilityService.parseMoveVector("sa")!!
        assertTrue(downLeft.first < -0.7f && downLeft.second > 0.7f)
        assertNull(SkyDroidAccessibilityService.parseMoveVector("space"))
        assertNull(SkyDroidAccessibilityService.parseMoveVector("jump"))
        assertNull(SkyDroidAccessibilityService.parseMoveVector("enter"))
    }

    @Test
    fun isStickDragInGame_detectsLeftThumbstickOnly() {
        // Typical Roblox / Minecraft / Poppy left thumbstick drags
        assertTrue(SkyDroidAccessibilityService.isStickDragInGame(170f, 760f, 170f, 600f))
        assertTrue(SkyDroidAccessibilityService.isStickDragInGame(180f, 740f, 300f, 740f))
        assertTrue(SkyDroidAccessibilityService.isStickDragInGame(200f, 760f, 200f, 640f))

        // Camera look drag on right half must stay a normal swipe
        assertFalse(SkyDroidAccessibilityService.isStickDragInGame(650f, 450f, 820f, 450f))
        // Tiny accidental jitter < 18 units
        assertFalse(SkyDroidAccessibilityService.isStickDragInGame(180f, 750f, 185f, 752f))
        // Full-screen scroll/swipe > 320 units
        assertFalse(SkyDroidAccessibilityService.isStickDragInGame(180f, 900f, 180f, 250f))
        // Top-left menu area
        assertFalse(SkyDroidAccessibilityService.isStickDragInGame(150f, 180f, 150f, 300f))
    }

    @Test
    fun parseActions_supportsMoveDirMoveJumpAndWalkAliases() {
        val m1 = client.parseAction("""{"action":"move","dir":"up"}""")
        assertEquals("move", m1.action)
        assertEquals("up", m1.key)
        assertEquals(1400L, m1.ms)

        val m2 = client.parseAction("""{"action":"walk","direction":"forward_right","ms":950}""")
        assertEquals("move", m2.action)
        assertEquals("forward_right", m2.key)
        assertEquals(950L, m2.ms)

        val m3 = client.parseAction("""{"action":"move_jump","dir":"up","ms":1100}""")
        assertEquals("move_jump", m3.action)
        assertEquals("up", m3.key)
        assertEquals(1100L, m3.ms)

        // Truncated move JSON with only dir
        val m4 = client.parseAction("""{"dir":"left","ms":600""")
        assertEquals("move", m4.action)
        assertEquals("left", m4.key)
        assertEquals(600L, m4.ms)

        // Key default hold stays 750ms for keys
        val k1 = client.parseAction("""{"action":"key","key":"w"}""")
        assertEquals("key", k1.action)
        assertEquals("w", k1.key)
        assertEquals(750L, k1.ms)
    }

    @Test
    fun sleepGuard_blocksBlindModelStatusBarAndEmptyLauncher() {
        // Blind (text-only) model must ALWAYS be guarded from double/rapid-tapping
        assertTrue(SkyDroidAccessibilityService.shouldGuardDoubleTap(false, "com.roblox.client", 800f, 2400, true))
        // Status bar strip (top 6%) must ALWAYS be guarded
        assertTrue(SkyDroidAccessibilityService.shouldGuardDoubleTap(true, "com.roblox.client", 60f, 2400, true))
        // Vivo OriginOS empty launcher wallpaper must be guarded
        assertTrue(SkyDroidAccessibilityService.shouldGuardDoubleTap(true, "com.bbk.launcher2", 1200f, 2400, false))
        // Real clickable icon on launcher or in-game Vision target is allowed
        assertFalse(SkyDroidAccessibilityService.shouldGuardDoubleTap(true, "com.bbk.launcher2", 1200f, 2400, true))
        assertFalse(SkyDroidAccessibilityService.shouldGuardDoubleTap(true, "com.roblox.client", 1200f, 2400, false))
    }

    @Test
    fun sanitizeLocalActions_blocksBlindDoubleRapidTapAndRawCoords() {
        val blockedRapid = AiClient.sanitizeLocalActions(
            listOf(AgentAction("rapid_tap", x = 500f, y = 500f, box = -1, count = 8)),
            gameMode = false
        )
        assertEquals("wait", blockedRapid.first().action)

        val downgradedBox = AiClient.sanitizeLocalActions(
            listOf(AgentAction("double_tap", box = 4, count = 2)),
            gameMode = false
        )
        assertEquals("tap", downgradedBox.first().action)
        assertEquals(4, downgradedBox.first().box)

        val blockedRawTap = AiClient.sanitizeLocalActions(
            listOf(AgentAction("tap", x = 500f, y = 500f, box = -1)),
            gameMode = false
        )
        assertEquals("wait", blockedRawTap.first().action)
    }

    @Test
    fun cooldownSummary_formatsMinutesAndSecondsCleanly() {
        AiClient.clearCooldowns()
        try {
            assertNull(AiClient.activeCooldownSummary(1_000L))
            val ai = AiClient(client, nowMs = { 1_000L })
            val kilo = CloudPreset("particle-ai/particle-1:free", "Particle", ProviderCatalog.KILO_BASE, null, true, "t")
            runCatching {
                ai.executeWithFailover(listOf(kilo)) {
                    throw HttpProviderException(
                        429, kilo.id, kilo.endpoint,
                        """{"error":{"code":"PROMOTION_MODEL_LIMIT_REACHED","message":"Sign up"}}"""
                    )
                }
            }
            val summary = AiClient.activeCooldownSummary(1_000L)
            assertTrue(summary != null && summary.startsWith("Kilo limit ·"))
            assertTrue(AiClient.shortestCooldownRemainingMs(1_000L) > 0L)
            // Authenticated Kilo key bypasses anonymous host cooldown!
            assertFalse(AiClient.isModelOnCooldown(ProviderCatalog.KILO_BASE, kilo.id, 1_000L, hasApiKey = true))
        } finally {
            AiClient.clearCooldowns()
        }
    }

    @Test
    fun chatStore_supportsBuddyRole() {
        ChatStore.clear()
        ChatStore.add(ChatRole.USER_BUDDY, "Open Roblox", tag = "Buddy")
        val last = ChatStore.snapshot().last()
        assertEquals(ChatRole.USER_BUDDY, last.role)
        assertEquals("Open Roblox", last.text)
        ChatStore.clear()
    }
}
