package com.skydroid.agent

import android.content.Context
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Real on-device LLM inference running directly on the user's phone via MediaPipe tasks-genai.
 * Zero VPS, zero API key, zero internet required after downloading the .task file!
 */
object LocalPhoneEngine {
    private const val MIN_MODEL_BYTES = 10_000_000L
    private const val MAX_TOKENS = 1024
    private const val MAX_TOP_K = 16
    private const val MAX_PROMPT_CHARS = 2400
    private const val GENERATE_TIMEOUT_SEC = 90L

    @Volatile
    private var execThread: Thread? = null

    private val exec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SkyDroid-LocalLLM").apply {
            isDaemon = true
            execThread = this
        }
    }

    private val dlClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.MINUTES)
        .followRedirects(true)
        .build()

    @Volatile
    private var loadedPath: String? = null

    @Volatile
    private var llm: LlmInference? = null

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
        val req = Request.Builder().url(preset.downloadUrl).header("User-Agent", "SkyDroid/3.4").build()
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
        runCatching { llm?.close() }
        llm = null
        loadedPath = null
    }

    private fun ensureLoaded(ctx: Context, preset: PhoneModelPreset): LlmInference {
        val f = modelFile(ctx, preset)
        if (!isDownloaded(ctx, preset)) {
            throw RuntimeException("Model ${preset.label} not downloaded yet. Open Models tab → Download.")
        }
        val cur = llm
        if (cur != null && loadedPath == f.absolutePath) return cur
        closeInternal()
        // All bundled .task files use ekv1280 (1280-token KV cache); 1024 leaves safe headroom
        // while avoiding truncation on prompt + JSON response.
        val opts = LlmInference.LlmInferenceOptions.builder()
            .setModelPath(f.absolutePath)
            .setMaxTokens(MAX_TOKENS)
            .setMaxTopK(MAX_TOP_K)
            .build()
        val created = LlmInference.createFromOptions(ctx.applicationContext, opts)
        llm = created
        loadedPath = f.absolutePath
        return created
    }

    private fun runInference(engine: LlmInference, prompt: String, deterministic: Boolean): String {
        val trimmed = if (prompt.length > MAX_PROMPT_CHARS) prompt.take(MAX_PROMPT_CHARS) else prompt
        return try {
            val sessionOpts = LlmInferenceSession.LlmInferenceSessionOptions.builder()
                .setTemperature(if (deterministic) 0.0f else 0.4f)
                .setTopK(if (deterministic) 1 else MAX_TOP_K)
                .setTopP(if (deterministic) 1.0f else 0.9f)
                .build()
            val session = LlmInferenceSession.createFromOptions(engine, sessionOpts)
            try {
                session.addQueryChunk(trimmed)
                session.generateResponse().orEmpty().trim()
            } finally {
                runCatching { session.close() }
            }
        } catch (_: Throwable) {
            engine.generateResponse(trimmed).orEmpty().trim()
        }
    }

    fun generate(
        ctx: Context,
        preset: PhoneModelPreset,
        prompt: String,
        deterministic: Boolean = false
    ): Pair<String, Long> {
        val appCtx = ctx.applicationContext
        val future = exec.submit<Pair<String, Long>> {
            val t0 = System.currentTimeMillis()
            val engine = ensureLoaded(appCtx, preset)
            val reply = runInference(engine, prompt, deterministic)
            reply to (System.currentTimeMillis() - t0)
        }
        return try {
            future.get(GENERATE_TIMEOUT_SEC, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            throw RuntimeException("Local AI timed out after ${GENERATE_TIMEOUT_SEC}s")
        } catch (e: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw e
        } catch (e: java.util.concurrent.ExecutionException) {
            throw (e.cause as? RuntimeException) ?: RuntimeException(e.cause?.message ?: "Local AI error", e.cause)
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

