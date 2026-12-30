package com.skydroid.agent

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * On-device multimodal Vision LLM inference running directly on the user's phone
 * via Google LiteRT-LM Android (0.19.1, CPU + vision backend).
 * Zero VPS, zero API key, zero internet required after downloading the .litertlm file.
 */
object LocalPhoneEngine {
    private const val MIN_MODEL_BYTES = 50_000_000L
    private const val MAX_NUM_TOKENS = 2048
    private const val MAX_OUTPUT_TOKENS = 192
    private const val MAX_PROMPT_CHARS = 2400
    private const val GENERATE_TIMEOUT_SEC = 90L

    private val THINK_BLOCK = Regex("(?is)<think>.*?</think>")

    @Volatile
    private var execThread: Thread? = null

    private val exec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SkyDroid-LocalVision").apply {
            isDaemon = true
            execThread = this
        }
    }

    private val dlClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.MINUTES)
        .followRedirects(true)
        .build()

    @Volatile
    private var loadedPath: String? = null

    @Volatile
    private var engine: Engine? = null

    @Volatile
    private var activeConversation: Conversation? = null

    fun modelFile(ctx: Context, preset: PhoneModelPreset): File {
        val dir = File(ctx.filesDir, "local_models").apply { mkdirs() }
        return File(dir, preset.fileName)
    }

    fun isDownloaded(ctx: Context, preset: PhoneModelPreset): Boolean {
        val f = modelFile(ctx, preset)
        return f.exists() && f.length() > MIN_MODEL_BYTES
    }

    fun deleteModel(ctx: Context, preset: PhoneModelPreset) {
        val f = modelFile(ctx, preset)
        if (loadedPath == f.absolutePath) close()
        runCatching { f.delete() }
        runCatching { File(f.parentFile, "${f.name}.part").delete() }
    }

    fun download(
        ctx: Context,
        preset: PhoneModelPreset,
        onProgress: (percent: Int, mbDone: Int, mbTotal: Int) -> Unit
    ): File {
        val target = modelFile(ctx, preset)
        val tmp = File(target.parentFile, "${target.name}.part")
        val req = Request.Builder()
            .url(preset.downloadUrl)
            .header("User-Agent", "SkyDroid/3.9")
            .build()
        try {
            dlClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw RuntimeException("Download failed: HTTP ${resp.code}")
                }
                val body = resp.body ?: throw RuntimeException("Empty download body")
                val total = body.contentLength()
                var done = 0L
                var lastPct = -1
                body.byteStream().use { input ->
                    FileOutputStream(tmp).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val r = input.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            done += r
                            val pct = if (total > 0L) {
                                ((done * 100L) / total).toInt().coerceIn(0, 100)
                            } else {
                                0
                            }
                            if (pct != lastPct || total <= 0L) {
                                lastPct = pct
                                val mbTotal = if (total > 0L) (total / (1024 * 1024)).toInt() else 0
                                onProgress(pct, (done / (1024 * 1024)).toInt(), mbTotal)
                            }
                        }
                        out.flush()
                    }
                }
                if (total > 0L && done < total) {
                    throw RuntimeException("Download incomplete (${done / (1024 * 1024)}/${total / (1024 * 1024)} MB)")
                }
            }
            if (tmp.length() <= MIN_MODEL_BYTES) {
                throw RuntimeException("Downloaded file is too small or invalid")
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                throw RuntimeException("Could not save model file")
            }
            return target
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            throw e
        }
    }

    private fun closeInternal() {
        runCatching { activeConversation?.cancelProcess() }
        activeConversation = null
        val cur = engine
        engine = null
        loadedPath = null
        if (cur != null) {
            runCatching { cur.close() }
        }
    }

    private fun ensureLoaded(ctx: Context, preset: PhoneModelPreset): Engine {
        val f = modelFile(ctx, preset)
        if (!isDownloaded(ctx, preset)) {
            throw RuntimeException("Vision model ${preset.label} not downloaded yet. Open Models tab → Download.")
        }
        val cur = engine
        if (cur != null && loadedPath == f.absolutePath) return cur
        closeInternal()

        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
        val cacheDir = File(ctx.cacheDir, "litertlm_cache").apply { mkdirs() }
        val config = EngineConfig(
            modelPath = f.absolutePath,
            backend = Backend.CPU(threadCount = threads),
            visionBackend = Backend.CPU(threadCount = threads),
            maxNumTokens = MAX_NUM_TOKENS,
            maxNumImages = 1,
            cacheDir = cacheDir.absolutePath
        )
        val created = Engine(config)
        // Store reference only after initialize() succeeds; never close a failed engine.
        created.initialize()
        engine = created
        loadedPath = f.absolutePath
        return created
    }

    private fun runInference(
        eng: Engine,
        systemPrompt: String,
        prompt: String,
        jpegBytes: ByteArray?,
        deterministic: Boolean
    ): String {
        val trimmed = if (prompt.length > MAX_PROMPT_CHARS) prompt.take(MAX_PROMPT_CHARS) else prompt
        val convConfig = ConversationConfig(
            systemInstruction = if (systemPrompt.isNotBlank()) Contents.of(systemPrompt) else null,
            samplerConfig = SamplerConfig(
                topK = if (deterministic) 1 else 16,
                topP = if (deterministic) 1.0 else 0.9,
                temperature = if (deterministic) 0.0 else 0.4
            ),
            maxOutputToken = MAX_OUTPUT_TOKENS,
            thinkingConfig = ThinkingConfig(enableThinking = false)
        )
        return eng.createConversation(convConfig).use { conv ->
            activeConversation = conv
            try {
                val inputContents = if (jpegBytes != null && jpegBytes.isNotEmpty()) {
                    Contents.of(listOf(Content.ImageBytes(jpegBytes), Content.Text(trimmed)))
                } else {
                    Contents.of(trimmed)
                }
                val reply = conv.sendMessage(inputContents)
                val text = reply.contents.contents
                    .filterIsInstance<Content.Text>()
                    .joinToString("") { it.text }
                    .ifBlank { reply.toString() }
                text.replace(THINK_BLOCK, "").trim()
            } finally {
                if (activeConversation === conv) activeConversation = null
            }
        }
    }

    fun generate(
        ctx: Context,
        preset: PhoneModelPreset,
        prompt: String,
        jpegBytes: ByteArray? = null,
        systemPrompt: String = "",
        deterministic: Boolean = false
    ): Pair<String, Long> {
        val appCtx = ctx.applicationContext
        val future = exec.submit<Pair<String, Long>> {
            val t0 = System.currentTimeMillis()
            val eng = ensureLoaded(appCtx, preset)
            val reply = runInference(eng, systemPrompt, prompt, jpegBytes, deterministic)
            reply to (System.currentTimeMillis() - t0)
        }
        return try {
            future.get(GENERATE_TIMEOUT_SEC, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            runCatching { activeConversation?.cancelProcess() }
            future.cancel(true)
            throw RuntimeException("Local Vision AI timed out after ${GENERATE_TIMEOUT_SEC}s")
        } catch (e: InterruptedException) {
            runCatching { activeConversation?.cancelProcess() }
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw e
        } catch (e: java.util.concurrent.ExecutionException) {
            throw (e.cause as? RuntimeException) ?: RuntimeException(e.cause?.message ?: "Local Vision AI error", e.cause)
        }
    }

    fun close() {
        if (Thread.currentThread() === execThread) {
            closeInternal()
            return
        }
        val future = runCatching { exec.submit { closeInternal() } }.getOrNull() ?: return
        runCatching { future.get(5, TimeUnit.SECONDS) }
    }
}
