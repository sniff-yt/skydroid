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
    fun keylessModels_hasTenUniqueEntriesAndCorrectVisionFlags() {
        assertEquals(10, KeylessModels.ALL.size)
        assertEquals(10, KeylessModels.ALL.map { it.id }.toSet().size)
        assertTrue(KeylessModels.supportsVision("qwen3-vl:2b-instruct-q4_K_M"))
        assertTrue(KeylessModels.supportsVision("qwen3.5:0.8b"))
        assertTrue(KeylessModels.supportsVision("moondream:latest"))
        assertTrue(KeylessModels.supportsVision("glm-ocr:latest"))
        assertFalse(KeylessModels.supportsVision("lfm3:1.7b"))
        assertFalse(KeylessModels.supportsVision("gemma3:1b"))
        assertFalse(KeylessModels.supportsVision("llama3.2:1b"))
        assertFalse(KeylessModels.supportsVision("llama3.2:3b"))
        assertFalse(KeylessModels.supportsVision("qwen3:1.7b"))
        assertFalse(KeylessModels.supportsVision("phi4-mini:latest"))
        // Custom vision tags still default cleanly
        assertTrue(KeylessModels.supportsVision("qwen3-vl:4b"))
    }

    @Test
    fun providerCatalog_validatesKiloKeylessAndPhoneModels() {
        assertEquals(10, ProviderCatalog.KEYLESS_CLOUD_MODELS.size)
        assertEquals(10, ProviderCatalog.KEYLESS_CLOUD_MODELS.map { it.id }.toSet().size)
        assertTrue(ProviderCatalog.KEYLESS_CLOUD_MODELS.all { it.endpoint.startsWith("https://") })
        assertTrue(ProviderCatalog.KILO_MODELS.isNotEmpty())
        assertTrue(ProviderCatalog.KILO_MODELS.all { it.endpoint == ProviderCatalog.KILO_BASE })
        assertEquals(3, ProviderCatalog.PHONE_LOCAL_MODELS.size)
        assertTrue(ProviderCatalog.PHONE_LOCAL_MODELS.all { it.downloadUrl.endsWith(".task") })
        assertEquals(ProviderType.KILO, ProviderType.fromName("kilo"))
        assertEquals(ProviderType.PHONE_LOCAL, ProviderType.fromName("phone_local"))
        assertEquals(ProviderType.KEYLESS, ProviderType.fromName("unknown"))
        assertTrue(ProviderCatalog.findKeyless("particle-ai/particle-1:free").supportsVision)
        assertTrue(ProviderCatalog.findKeyless("gemma4:31b").supportsVision)
        assertFalse(ProviderCatalog.findKilo("upstage/solar-mini-4-5-free").supportsVision)
        val chain = ProviderCatalog.failoverChain(ProviderCatalog.findKeyless("gemma4:31b"), requireVision = true)
        assertEquals("gemma4:31b", chain.first().id)
        assertTrue(chain.size >= 8)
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
}
