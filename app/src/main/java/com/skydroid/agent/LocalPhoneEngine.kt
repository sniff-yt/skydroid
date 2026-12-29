package com.skydroid.agent

import android.content.Context
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Real on-device LLM inference running directly on the user's phone via MediaPipe tasks-genai.
 * Zero VPS, zero API key, zero internet required after downloading the .task file!
 */
object LocalPhoneEngine {
    private val exec = Executors.newSingleThreadExecutor()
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
        return f.exists() && f.length() > 10_000_000L
    }

    fun deleteModel(ctx: Context, preset: PhoneModelPreset) {
        val f = modelFile(ctx, preset)
        if (loadedPath == f.absolutePath) close()
        runCatching { f.delete() }
    }

    fun download(
        ctx: Context,
        preset: PhoneModelPreset,
        onProgress: (percent: Int, mbDone: Int, mbTotal: Int) -> Unit
    ): File {
        val target = modelFile(ctx, preset)
        val tmp = File(target.parentFile, "${target.name}.part")
        val req = Request.Builder().url(preset.downloadUrl).header("User-Agent", "SkyDroid/3.0").build()
        dlClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw RuntimeException("Download failed: HTTP ${resp.code}")
            }
            val body = resp.body ?: throw RuntimeException("Empty download body")
            val total = body.contentLength().coerceAtLeast(1L)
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
                        val pct = ((done * 100L) / total).toInt().coerceIn(0, 100)
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(pct, (done / (1024 * 1024)).toInt(), (total / (1024 * 1024)).toInt())
                        }
                    }
                    out.flush()
                }
            }
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            throw RuntimeException("Could not save model file")
        }
        return target
    }

    private fun ensureLoaded(ctx: Context, preset: PhoneModelPreset): LlmInference {
        val f = modelFile(ctx, preset)
        if (!isDownloaded(ctx, preset)) {
            throw RuntimeException("Model ${preset.label} not downloaded yet. Open Models tab → Download.")
        }
        val cur = llm
        if (cur != null && loadedPath == f.absolutePath) return cur
        close()
        val opts = LlmInference.LlmInferenceOptions.builder()
            .setModelPath(f.absolutePath)
            .setMaxTokens(512)
            .build()
        val created = LlmInference.createFromOptions(ctx.applicationContext, opts)
        llm = created
        loadedPath = f.absolutePath
        return created
    }

    fun generate(ctx: Context, preset: PhoneModelPreset, prompt: String): Pair<String, Long> {
        val future = exec.submit<Pair<String, Long>> {
            val t0 = System.currentTimeMillis()
            val engine = ensureLoaded(ctx, preset)
            val reply = engine.generateResponse(prompt).orEmpty().trim()
            reply to (System.currentTimeMillis() - t0)
        }
        return future.get()
    }

    fun close() {
        runCatching { llm?.close() }
        llm = null
        loadedPath = null
    }
}
