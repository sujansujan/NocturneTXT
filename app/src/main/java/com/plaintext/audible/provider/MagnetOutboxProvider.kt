package com.plaintext.audible.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import com.plaintext.audible.data.AppDatabase
import com.plaintext.audible.data.AudibleApiClient
import com.plaintext.audible.data.ReleaseRepository
import com.plaintext.audible.ui.cleanDisplayTitle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Read-only exported ContentProvider allowing AudPlayBooks to pull pending AudioBookBay magnet
 * releases directly on resume, periodic background sync, or user refresh — even if OEM background
 * broadcast restrictions dropped an earlier push Intent.
 */
class MagnetOutboxProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val cursor = MatrixCursor(COLUMNS)
        val ctx = context?.applicationContext ?: return cursor
        runCatching {
            val dao = AppDatabase.get(ctx).dao()
            val (releases, readBooks) = runBlocking(Dispatchers.IO) {
                dao.getAllReleases() to dao.getAllReadBooks()
            }
            val readAsins = readBooks.map { it.asin.lowercase(Locale.US) }.toSet()
            val readGroupKeys = readBooks.mapNotNull { it.groupKey.takeIf { gk -> gk.isNotBlank() } }.toSet()
            val mirror = AudibleApiClient.activeAbbMirrors().firstOrNull().orEmpty()

            for (rel in releases) {
                if (!rel.abbAvailable || !rel.abbMagnetUri.startsWith("magnet:", ignoreCase = true)) continue
                if (ReleaseRepository.isReleaseRead(rel, readAsins, readGroupKeys)) continue
                cursor.addRow(
                    arrayOf<Any?>(
                        rel.asin,
                        cleanDisplayTitle(rel.title),
                        rel.authors,
                        rel.narrators,
                        rel.coverUrl,
                        rel.abbMagnetUri,
                        rel.abbPostUrl,
                        mirror,
                        rel.releaseDateIso,
                    )
                )
            }
        }
        return cursor
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/vnd.com.plaintext.audible.magnet"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    companion object {
        const val AUTHORITY = "com.plaintext.audible.magnets"
        val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY/pending")
        val COLUMNS = arrayOf(
            "asin",
            "title",
            "authors",
            "narrators",
            "cover_url",
            "magnet_uri",
            "post_url",
            "abb_mirror",
            "release_date_iso",
        )
    }
}
