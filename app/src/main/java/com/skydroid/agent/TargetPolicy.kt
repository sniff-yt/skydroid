package com.skydroid.agent

/**
 * Pure Kotlin window-targeting and app-lookup safety rules (inspired by fundotinc/joyride).
 * Guarantees the agent NEVER sees, reads, taps, or launches SkyDroid itself!
 */
object TargetPolicy {
    const val SELF_PACKAGE = "com.skydroid.agent"

    private val blockedPackages = setOf(
        SELF_PACKAGE,
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller"
    )

    val defaultAppPackages: Map<String, String> = mapOf(
        "settings" to "com.android.settings",
        "chrome" to "com.android.chrome",
        "browser" to "com.android.chrome",
        "youtube" to "com.google.android.youtube",
        "gmail" to "com.google.android.gm",
        "maps" to "com.google.android.apps.maps",
        "play store" to "com.android.vending",
        "playstore" to "com.android.vending",
        "camera" to "com.android.camera2",
        "photos" to "com.google.android.apps.photos",
        "gallery" to "com.google.android.apps.photos",
        "files" to "com.google.android.documentsui",
        "calculator" to "com.google.android.calculator",
        "clock" to "com.google.android.deskclock",
        "calendar" to "com.google.android.calendar",
        "messages" to "com.google.android.apps.messaging",
        "phone" to "com.android.dialer",
        "whatsapp" to "com.whatsapp",
        "telegram" to "org.telegram.messenger",
        "instagram" to "com.instagram.android",
        "spotify" to "com.spotify.music",
        "notes" to "com.google.android.keep"
    )

    /** Returns true iff this package is safe for SkyDroid to read UI / tap / swipe. */
    fun isAllowedTargetPackage(pkg: String?, selfPkg: String = SELF_PACKAGE): Boolean {
        if (pkg.isNullOrBlank()) return false
        if (pkg == selfPkg || pkg in blockedPackages) return false
        if (pkg == "com.android.systemui") return false
        return true
    }

    /**
     * Resolves an app name (e.g. "settings", "WhatsApp", "chrome") to an installed package name.
     * NEVER returns [selfPkg], rejects queries shorter than 2 chars, and matches exact -> prefix -> word boundary
     * before falling back to safe label substring (never package substring).
     */
    fun matchInstalledPackage(
        query: String,
        installed: List<Pair<String, String>>, // (label, packageName)
        selfPkg: String = SELF_PACKAGE
    ): String? {
        val key = query.lowercase().trim()
        if (key.length < 2) return null

        // Block self-referential guesses explicitly
        if (key == "skydroid" || key == "sky droid" || key == "agent" || key == "ai" || key == "app") {
            return null
        }

        val candidates = installed.filter { (_, pkg) -> pkg.isNotBlank() && pkg != selfPkg }
        if (candidates.isEmpty()) return null

        // 1) Known alias match — ONLY if actually installed (otherwise let label matching find OEM apps like Vivo Gallery/Camera)
        val knownPkg = defaultAppPackages[key]
        if (knownPkg != null && candidates.any { it.second == knownPkg }) {
            return knownPkg
        }

        // 2) Exact label match (case-insensitive)
        candidates.firstOrNull { (label, _) -> label.lowercase().trim() == key }?.let { return it.second }

        // 3) Prefix label match
        candidates.firstOrNull { (label, _) -> label.lowercase().trim().startsWith(key) }?.let { return it.second }

        // 4) Word-token match in label (e.g. "play" -> "Play Store", "vivo" -> "Vivo Browser")
        val wordRe = Regex("\\b${Regex.escape(key)}\\b", RegexOption.IGNORE_CASE)
        candidates.firstOrNull { (label, _) -> wordRe.containsMatchIn(label) }?.let { return it.second }

        // 5) Safe label substring (minimum 3 chars, NEVER matches raw packageName so "android"/"agent" won't misfire!)
        if (key.length >= 3) {
            candidates.firstOrNull { (label, _) -> label.lowercase().contains(key) }?.let { return it.second }
        }

        // 6) Fallback to known alias even if launcher list didn't expose it (e.g. com.android.settings)
        return knownPkg?.takeIf { it != selfPkg }
    }
}
