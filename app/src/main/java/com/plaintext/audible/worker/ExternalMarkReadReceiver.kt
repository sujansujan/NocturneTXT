package com.plaintext.audible.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.plaintext.audible.data.ReleaseRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Receives completion notifications from AudPlayBooks when the user finishes a book
 * and automatically marks the matching NocturneTXT release as read.
 */
class ExternalMarkReadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_EXTERNAL_MARK_READ) return
        val asin = intent.getStringExtra(EXTRA_ASIN).orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val authors = intent.getStringExtra(EXTRA_AUTHORS).orEmpty()
        if (asin.isBlank() && title.isBlank()) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                ReleaseRepository.get(context).markReleaseReadExternal(asin, title, authors)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_EXTERNAL_MARK_READ = "com.plaintext.audible.ACTION_EXTERNAL_MARK_READ"
        const val EXTRA_ASIN = "asin"
        const val EXTRA_TITLE = "title"
        const val EXTRA_AUTHORS = "authors"
    }
}
