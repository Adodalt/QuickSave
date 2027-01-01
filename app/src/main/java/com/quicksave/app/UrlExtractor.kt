package com.quicksave.app

/**
 * Pure URL extraction and classification helpers shared between ShareReceiverActivity,
 * ClipboardMonitorService, and JVM unit tests.
 */
object UrlExtractor {
    private val EXPLICIT_HTTP_URL = Regex("""https?://[^\s<>"'\]\)]+""", RegexOption.IGNORE_CASE)

    /**
     * Extract the first HTTP/HTTPS URL from shared text while preserving paths like /shorts/,
     * /reel/, and query parameters (?si=, ?evlk=), trimming only trailing sentence punctuation.
     */
    fun extractHttpUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val match = EXPLICIT_HTTP_URL.find(text) ?: return null
        return match.value.trimEnd('.', ',', ';', '!', '?', '"', '\'', ')', ']')
    }

    /**
     * Returns true when the URL structurally targets a video post (Shorts, Reels, Watch, TikTok video, etc.).
     * Used as a defense-in-depth guard so thumbnails/images are never silently saved as completed video downloads.
     */
    fun isExplicitVideoUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase()
        if (
            lower.contains("youtube.com/shorts/") ||
            lower.contains("youtube.com/watch") ||
            lower.contains("youtube.com/live/") ||
            lower.contains("youtu.be/") ||
            lower.contains("instagram.com/reel/") ||
            lower.contains("instagram.com/reels/") ||
            lower.contains("instagram.com/tv/") ||
            lower.contains("instagram.com/share/reel/") ||
            lower.contains("fb.watch/") ||
            lower.contains("facebook.com/reel/") ||
            lower.contains("facebook.com/watch") ||
            lower.contains("facebook.com/share/r/") ||
            lower.contains("facebook.com/share/v/") ||
            lower.contains("vimeo.com/") ||
            lower.contains("dailymotion.com/video/") ||
            lower.contains("clips.twitch.tv/")
        ) {
            return true
        }
        if (lower.contains("facebook.com/") && lower.contains("/videos/")) return true
        if (lower.contains("tiktok.com/") && !lower.contains("/photo/")) return true
        return false
    }
}
