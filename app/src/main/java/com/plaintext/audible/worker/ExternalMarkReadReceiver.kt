package com.plaintext.audible.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.plaintext.audible.data.AudPlayBooksHandoffStore
import com.plaintext.audible.data.ReleaseRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Receives completion notifications and magnet delivery ACKs from AudPlayBooks.
 */
class ExternalMarkReadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_MAGNET_ACK -> {
                val asin = intent.getStringExtra(EXTRA_ASIN).orEmpty()
                val hash = intent.getStringExtra(EXTRA_HASH).orEmpty()
                if (asin.isNotBlank() || hash.isNotBlank()) {
                    AudPlayBooksHandoffStore.markAcked(context, asin, hash)
                }
            }
            ACTION_EXTERNAL_MARK_READ -> {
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
        }
    }

    companion object {
        const val ACTION_EXTERNAL_MARK_READ = "com.plaintext.audible.ACTION_EXTERNAL_MARK_READ"
        const val ACTION_MAGNET_ACK = "com.plaintext.audible.ACTION_MAGNET_ACK"
        const val EXTRA_ASIN = "asin"
        const val EXTRA_HASH = "hash"
        const val EXTRA_TITLE = "title"
        const val EXTRA_AUTHORS = "authors"
    }
}
