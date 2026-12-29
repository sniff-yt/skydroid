package com.skydroid.agent

import org.junit.Assert.assertEquals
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
    fun settleDelay_isFastestInGameMode() {
        assertTrue(Prefs.settleDelayMs("fast", true) < Prefs.settleDelayMs("fast", false))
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
