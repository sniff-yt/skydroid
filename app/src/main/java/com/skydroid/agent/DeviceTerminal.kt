package com.skydroid.agent

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * Built-in safe, read-only on-device diagnostic Terminal.
 * Auto-profiles the phone before Step #1 so the AI knows the exact device, screen, RAM,
 * storage, battery, active keyboard, and installed games it's working with — AND lets the
 * AI or user run allowlisted read-only commands without root or destructive access.
 */
object DeviceTerminal {

    private val ALLOWED_BINS = setOf(
        "getprop", "uname", "date", "whoami", "id", "uptime", "df", "wm", "echo", "pm", "dumpsys"
    )

    private val BLOCKED_SUBSTRINGS = listOf(
        "rm ", "mv ", "cp ", "dd ", "chmod", "chown", "reboot", "shutdown", "su ", "su\t",
        "sudo", "curl", "wget", "nc ", "kill", "pkill", "pm uninstall", "pm clear",
        "pm disable", "settings put", "mount", "umount", ";", "|", "&", ">", "<", "`", "$(", "\n", "\r"
    )

    /** Builds a crisp ~60-token device fingerprint injected once at agent start. */
    fun profileSummary(ctx: Context, screenW: Int, screenH: Int, activePkg: String): String {
        val dm = ctx.resources.displayMetrics
        val orient = if (screenW > screenH) "landscape" else "portrait"
        val (ramAvailMb, ramTotalMb) = readMemoryMb(ctx)
        val freeGb = readFreeStorageGb()
        val batt = readBattery(ctx)
        val net = readNetwork(ctx)
        val ime = if (SkyDroidImeService.isSelected()) "SkyDroidIME" else "SystemIME"
        val games = findInstalledGames(ctx).take(6).joinToString(",")
        return buildString {
            append("${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) | ")
            append("${screenW}x${screenH} ${orient} ${dm.densityDpi}dpi | ")
            append("RAM ${ramAvailMb}/${ramTotalMb}MB | Free ${freeGb}GB | Batt $batt | Net $net | IME $ime")
            if (activePkg.isNotBlank()) append(" | FG $activePkg")
            if (games.isNotEmpty()) append(" | Games: $games")
        }
    }

    /** Executes either a fast built-in diagnostic command or an allowlisted read-only shell command. */
    fun exec(ctx: Context, rawCmd: String, screenW: Int = 1080, screenH: Int = 2400): String {
        val cmd = rawCmd.trim()
        if (cmd.isEmpty()) return "Type 'help' to list safe device commands."
        val low = cmd.lowercase()

        when (low) {
            "help", "?" -> return buildString {
                appendLine("SkyDroid Read-Only Terminal")
                appendLine("Built-in: device, screen, battery, memory, storage, games, apps, network, ime")
                append("Shell (read-only): getprop, uname, wm size, wm density, df, date, uptime, dumpsys battery, pm list packages")
            }
            "device", "info" -> return profileSummary(ctx, screenW, screenH, "")
            "screen" -> {
                val dm = ctx.resources.displayMetrics
                val (cols, rows) = ScreenGridMapper.gridDims(screenW, screenH)
                return "${screenW}x${screenH} (${if (screenW > screenH) "landscape" else "portrait"}), ${dm.densityDpi} dpi, grid ${cols}x${rows} (24 boxes)"
            }
            "battery" -> return "Battery: ${readBattery(ctx)}"
            "memory", "ram", "free" -> {
                val (avail, total) = readMemoryMb(ctx)
                return "RAM: ${avail} MB free / ${total} MB total"
            }
            "storage", "disk" -> return "Internal storage free: ${readFreeStorageGb()} GB"
            "network", "net" -> return "Network: ${readNetwork(ctx)}"
            "ime", "keyboard" -> return if (SkyDroidImeService.isSelected()) {
                "SkyDroid AI Keyboard is ACTIVE (real KeyEvents enabled)"
            } else {
                "System keyboard active (enable SkyDroid AI Keyboard in Setup for real KeyEvents)"
            }
            "games" -> {
                val g = findInstalledGames(ctx)
                return if (g.isEmpty()) "No known GameKnowledge packages detected." else "Installed games: ${g.joinToString(", ")}"
            }
            "apps" -> {
                val apps = runCatching {
                    val pm = ctx.packageManager
                    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    pm.queryIntentActivities(intent, 0)
                        .map { it.loadLabel(pm).toString() }
                        .distinct()
                        .sorted()
                        .take(35)
                }.getOrDefault(emptyList())
                return if (apps.isEmpty()) "No launchable apps visible." else apps.joinToString(", ")
            }
        }

        if (!isCommandSafe(cmd)) {
            return "Blocked (read-only allowlist): $cmd"
        }

        return try {
            val parts = cmd.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (parts.isEmpty()) return ""
            val proc = ProcessBuilder(parts)
                .redirectErrorStream(true)
                .start()
            val buf = StringBuilder()
            val readerThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                        val tmp = CharArray(512)
                        while (buf.length < 2400) {
                            val n = br.read(tmp)
                            if (n < 0) break
                            buf.append(tmp, 0, n.coerceAtMost(2400 - buf.length))
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val finished = proc.waitFor(3, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                runCatching { proc.inputStream.close() }
                readerThread.join(150)
                return buf.toString().trim().take(1200).ifBlank { "Timed out after 3s: $cmd" }
            }
            readerThread.join(250)
            runCatching { proc.inputStream.close() }
            buf.toString().trim().ifBlank { "(no output)" }.take(1200)
        } catch (e: Exception) {
            "Error: ${e.message ?: "exec failed"}"
        }
    }

    /** Strictly validates read-only commands and rejects shell metacharacters or mutating calls. */
    fun isCommandSafe(cmd: String): Boolean {
        val trimmed = cmd.trim()
        if (trimmed.isEmpty() || trimmed.length > 120) return false
        val low = trimmed.lowercase()
        if (BLOCKED_SUBSTRINGS.any { low.contains(it) }) return false
        val tokens = trimmed.split(Regex("\\s+"))
        val bin = tokens.firstOrNull()?.lowercase() ?: return false
        if (bin !in ALLOWED_BINS) return false
        if (bin == "pm" && (tokens.getOrNull(1)?.lowercase() != "list")) return false
        if (bin == "wm" && (tokens.size != 2 || tokens.getOrNull(1)?.lowercase() !in listOf("size", "density"))) return false
        if (bin == "dumpsys" && (tokens.size != 2 || tokens.getOrNull(1)?.lowercase() !in listOf("battery", "display"))) return false
        return true
    }

    private fun readMemoryMb(ctx: Context): Pair<Long, Long> = runCatching {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        (mi.availMem / (1024L * 1024L)) to (mi.totalMem / (1024L * 1024L))
    }.getOrDefault(0L to 0L)

    private fun readFreeStorageGb(): String = runCatching {
        val stat = StatFs(Environment.getDataDirectory().path)
        val gb = stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
        String.format(java.util.Locale.US, "%.1f", gb)
    }.getOrDefault("?")

    private fun readBattery(ctx: Context): String = runCatching {
        val bm = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bm?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = bm?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
        val status = bm?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val pct = if (level >= 0) (level * 100 / scale) else -1
        val chg = if (status == BatteryManager.BATTERY_STATUS_CHARGING) " charging" else ""
        if (pct >= 0) "$pct%$chg" else "unknown"
    }.getOrDefault("unknown")

    private fun readNetwork(ctx: Context): String = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return "offline") ?: return "offline"
        when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "Online"
        }
    }.getOrDefault("unknown")

    private fun findInstalledGames(ctx: Context): List<String> = runCatching {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val pkgs = pm.queryIntentActivities(intent, 0).map { it.activityInfo.packageName.lowercase() }
        GameKnowledge.ALL.filter { gp ->
            gp.packages.any { known -> pkgs.any { it.contains(known.lowercase()) } }
        }.map { it.name }
    }.getOrDefault(emptyList())
}
