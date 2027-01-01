package com.quicksave.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.util.Patterns

class ShareReceiverActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        handleIntent(intent)

        // Finish immediately so the user stays in their social media app while download runs.
        finish()
    }

    private fun handleIntent(intent: Intent) {
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (sharedText != null) {
                val url = extractUrl(sharedText)
                if (url != null) {
                    Log.i("ShareReceiverActivity", "Received URL: $url")
                    ClipboardMonitorService.downloadManual(this, url)
                } else {
                    Log.w("ShareReceiverActivity", "No valid URL found in shared text: $sharedText")
                }
            }
        }
    }

    private fun extractUrl(text: String): String? {
        // Prefer explicit http(s):// match so caption words like "Mr.Bean" are never matched as URLs
        UrlExtractor.extractHttpUrl(text)?.let { return it }

        val matcher = Patterns.WEB_URL.matcher(text)
        if (matcher.find()) {
            val candidate = matcher.group().trimEnd('.', ',', ';', '!', '?', '"', '\'')
            return if (candidate.startsWith("http://", ignoreCase = true) ||
                candidate.startsWith("https://", ignoreCase = true)
            ) {
                candidate
            } else {
                "https://$candidate"
            }
        }
        return null
    }
}
