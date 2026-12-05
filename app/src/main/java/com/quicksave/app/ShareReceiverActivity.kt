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
        
        // We finish immediately so the user doesn't see a blank screen
        // They stay in their social media app while the download starts in the background.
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
        val matcher = Patterns.WEB_URL.matcher(text)
        if (matcher.find()) {
            var url = matcher.group()
            // Clean up trailing punctuation that Android's Patterns.WEB_URL might accidentally include
            url = url.trimEnd('.', ',', ';', '!', '?', '"', '\'')
            return url
        }
        return null
    }
}
