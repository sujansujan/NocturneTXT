package com.plaintext.audible.data

import android.content.Context
import java.util.Locale

/**
 * Tracks which AudioBookBay releases / info-hashes have been explicitly acknowledged by
 * AudPlayBooks (`com.sujansujan.audplaybooks`), so un-acknowledged releases are automatically
 * re-pushed on every background check or sync.
 */
internal object AudPlayBooksHandoffStore {
    private const val PREFS_NAME = "audplaybooks_handoff"
    private const val KEY_ACKED_HASHES = "acked_hashes"
    private const val KEY_ACKED_ASINS = "acked_asins"
    private val magnetHashRegex = Regex("""urn:btih:([0-9a-fA-F]{40})""")

    fun extractHash(magnetUri: String): String? =
        magnetHashRegex.find(magnetUri)?.groupValues?.getOrNull(1)?.lowercase(Locale.US)

    fun markAcked(context: Context, asin: String, hash: String) {
        val cleanAsin = asin.trim().lowercase(Locale.US)
        val cleanHash = hash.trim().lowercase(Locale.US)
        if (cleanAsin.isEmpty() && cleanHash.isEmpty()) return

        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val hashes = prefs.getStringSet(KEY_ACKED_HASHES, emptySet()).orEmpty().toMutableSet()
        val asins = prefs.getStringSet(KEY_ACKED_ASINS, emptySet()).orEmpty().toMutableSet()
        if (cleanHash.isNotEmpty()) hashes.add(cleanHash)
        if (cleanAsin.isNotEmpty()) asins.add(cleanAsin)
        prefs.edit()
            .putStringSet(KEY_ACKED_HASHES, hashes)
            .putStringSet(KEY_ACKED_ASINS, asins)
            .apply()
    }

    fun isAcked(context: Context, asin: String, magnetUri: String): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cleanHash = extractHash(magnetUri)
        if (!cleanHash.isNullOrEmpty()) {
            val hashes = prefs.getStringSet(KEY_ACKED_HASHES, emptySet()).orEmpty()
            if (cleanHash in hashes) return true
        }
        val cleanAsin = asin.trim().lowercase(Locale.US)
        if (cleanAsin.isNotEmpty()) {
            val asins = prefs.getStringSet(KEY_ACKED_ASINS, emptySet()).orEmpty()
            if (cleanAsin in asins) return true
        }
        return false
    }

    fun clearAck(context: Context, asin: String, magnetUri: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cleanHash = extractHash(magnetUri).orEmpty()
        val cleanAsin = asin.trim().lowercase(Locale.US)
        val hashes = prefs.getStringSet(KEY_ACKED_HASHES, emptySet()).orEmpty().toMutableSet()
        val asins = prefs.getStringSet(KEY_ACKED_ASINS, emptySet()).orEmpty().toMutableSet()
        if (cleanHash.isNotEmpty()) hashes.remove(cleanHash)
        if (cleanAsin.isNotEmpty()) asins.remove(cleanAsin)
        prefs.edit()
            .putStringSet(KEY_ACKED_HASHES, hashes)
            .putStringSet(KEY_ACKED_ASINS, asins)
            .apply()
    }
}
