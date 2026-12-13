package com.plaintext.audible.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.content.pm.PackageManager
import com.plaintext.audible.data.AudPlayBooksHandoffStore
import com.plaintext.audible.data.AudibleApiClient
import com.plaintext.audible.data.ReleaseEntity
import com.plaintext.audible.provider.MagnetOutboxProvider
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZoneOffset

internal val marketingSubtitleRegex = Regex(
    ":\\s*(?:a\\s+|an\\s+)?(?:[a-z-]+\\s+){0,3}(?:litrpg|progression\\s+fantasy|xianxia|cultivation|wuxia|isekai|sci-fi|fantasy|gamelit|portal\\s+fantasy|dungeon\\s+core)(?:\\s+[a-z-]+){0,3}\\s*(?:adventure|epic|novel|series|saga|story|tale|book|fantasy).*$",
    RegexOption.IGNORE_CASE
)

internal fun cleanDisplayTitle(rawTitle: String): String {
    return rawTitle.replace(marketingSubtitleRegex, "").trim().ifBlank { rawTitle }
}

internal object IntentActions {
    const val AUDPLAYBOOKS_PACKAGE = "com.sujansujan.audplaybooks"
    const val AUDPLAYBOOKS_RECEIVER = "com.example.myapplication.audiobooks.integration.NocturneBridgeReceiver"
    const val ACTION_AUDPLAYBOOKS_AUTO_DOWNLOAD =
        "com.sujansujan.audplaybooks.ACTION_AUTO_DOWNLOAD_MAGNET"

    fun isAudPlayBooksInstalled(context: Context): Boolean =
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(AUDPLAYBOOKS_PACKAGE, PackageManager.GET_ACTIVITIES)
        }.isSuccess

    fun sendMagnetToAudPlayBooks(
        context: Context,
        rel: ReleaseEntity,
        forceCellular: Boolean = false,
        onStatus: ((String, Boolean) -> Unit)? = null
    ): Boolean {
        if (!rel.abbMagnetUri.startsWith("magnet:", ignoreCase = true)) {
            onStatus?.invoke("WARN: NO MAGNET URI FOUND", true)
            return false
        }
        if (!isAudPlayBooksInstalled(context)) {
            onStatus?.invoke("WARN: AUDPLAYBOOKS NOT INSTALLED", true)
            return false
        }
        if (forceCellular) {
            AudPlayBooksHandoffStore.clearAck(context, rel.asin, rel.abbMagnetUri)
        }
        val intent = Intent(ACTION_AUDPLAYBOOKS_AUTO_DOWNLOAD).apply {
            setPackage(AUDPLAYBOOKS_PACKAGE)
            component = ComponentName(AUDPLAYBOOKS_PACKAGE, AUDPLAYBOOKS_RECEIVER)
            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
            putExtra("magnet_uri", rel.abbMagnetUri)
            putExtra("title", cleanDisplayTitle(rel.title))
            putExtra("authors", rel.authors)
            putExtra("narrators", rel.narrators)
            putExtra("cover_url", rel.coverUrl)
            putExtra("asin", rel.asin)
            putExtra("abb_mirror", AudibleApiClient.activeAbbMirrors().firstOrNull().orEmpty())
            putExtra("force_cellular", forceCellular)
        }
        runCatching { context.contentResolver.notifyChange(MagnetOutboxProvider.CONTENT_URI, null) }
        return runCatching {
            context.sendBroadcast(intent)
            onStatus?.invoke("OK: SENT TO AUDPLAYBOOKS", false)
            true
        }.getOrElse {
            onStatus?.invoke("WARN: FAILED TO SEND TO AUDPLAYBOOKS", true)
            false
        }
    }

    fun openExternalUrl(
        context: Context,
        url: String,
        errMsg: String = "WARN: NO BROWSER APP FOUND",
        onStatus: (String, Boolean) -> Unit
    ) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            onStatus(errMsg, true)
        }
    }

    fun openAudibleSearch(
        context: Context,
        domain: String,
        title: String,
        primaryAuthor: String,
        onStatus: (String, Boolean) -> Unit
    ) {
        val q = URLEncoder.encode("$title $primaryAuthor".trim(), "UTF-8")
        val url = "https://www.$domain/search?keywords=$q&ipRedirectOverride=true&overrideBaseCountry=true"
        openExternalUrl(context, url, "WARN: NO BROWSER APP FOUND", onStatus)
    }

    fun openAudioBookBay(
        context: Context,
        directPostUrl: String,
        title: String,
        primaryAuthor: String,
        onStatus: (String, Boolean) -> Unit
    ) {
        val abbUrl = if (directPostUrl.startsWith("https://") || directPostUrl.startsWith("http://")) {
            directPostUrl
        } else {
            AudibleApiClient.resolveAbbSearchUrl("$title $primaryAuthor")
        }
        openExternalUrl(context, abbUrl, "WARN: NO BROWSER APP FOUND", onStatus)
    }

    fun openAudioBookBayQuery(
        context: Context,
        rawQuery: String,
        onStatus: (String, Boolean) -> Unit
    ) {
        openExternalUrl(
            context = context,
            url = AudibleApiClient.resolveAbbSearchUrl(rawQuery),
            errMsg = "WARN: NO BROWSER APP FOUND",
            onStatus = onStatus
        )
    }

    fun openOrCopyMagnet(
        context: Context,
        magnetUri: String,
        onStatus: (String, Boolean) -> Unit
    ) {
        if (!magnetUri.startsWith("magnet:")) return
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("ABB Magnet URI", magnetUri))
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(magnetUri)))
        }.onFailure {
            onStatus("OK: MAGNET URI COPIED TO CLIPBOARD", false)
        }
    }

    fun copyReleaseDetails(
        context: Context,
        rel: ReleaseEntity,
        onStatus: (String, Boolean) -> Unit
    ) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val seriesPart = if (rel.seriesTitle.isNotBlank()) {
            " (${rel.seriesTitle}${rel.seriesSequence?.let { " #$it" }.orEmpty()})"
        } else ""
        val summary = "${rel.title}$seriesPart | By ${rel.authors} | Narrated by ${rel.narrators} | Release: ${rel.releaseDateIso}"
        clipboard.setPrimaryClip(ClipData.newPlainText("Audiobook Release", summary))
        onStatus("OK: RELEASE DETAILS COPIED TO CLIPBOARD", false)
    }

    fun exportReleaseToCalendar(
        context: Context,
        rel: ReleaseEntity,
        onStatus: (String, Boolean) -> Unit
    ) {
        val date = runCatching { LocalDate.parse(rel.releaseDateIso) }.getOrNull() ?: return
        val startMs = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val calIntent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, "Audiobook Release: ${rel.title}")
            putExtra(
                CalendarContract.Events.DESCRIPTION,
                "By ${rel.authors} | Narrated by ${rel.narrators} | Series: ${rel.seriesTitle} | ASIN: ${rel.asin}"
            )
            putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, startMs + 86_400_000L)
        }
        runCatching { context.startActivity(calIntent) }.onFailure {
            onStatus("WARN: NO CALENDAR APP FOUND", true)
        }
    }
}
