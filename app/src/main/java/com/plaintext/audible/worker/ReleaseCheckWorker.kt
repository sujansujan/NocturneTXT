package com.plaintext.audible.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.plaintext.audible.data.ReleaseEntity
import com.plaintext.audible.data.ReleaseRepository
import com.plaintext.audible.ui.IntentActions
import com.plaintext.audible.widget.NocturneWidgetProvider
import java.net.URLEncoder
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.TimeUnit

class ReleaseCheckWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val repo = ReleaseRepository.get(applicationContext)
        val releases = repo.syncCatalog(forceRefresh = true)
        val telemetry = repo.telemetryFlow.value

        if (telemetry.lastSyncSourcesCount > 0 &&
            telemetry.lastSyncErrorCount >= telemetry.lastSyncSourcesCount &&
            telemetry.lastSyncUsedCachedFallback &&
            runAttemptCount < 3
        ) {
            return Result.retry()
        }

        val readBooks = repo.dao.getAllReadBooks()
        val readAsins = readBooks.map { it.asin.lowercase(Locale.US) }.toSet()
        val readGroupKeys = readBooks.mapNotNull { it.groupKey.takeIf { gk -> gk.isNotBlank() } }.toSet()
        val domain = repo.getPrefs().marketplace.domain
        val today = LocalDate.now()

        ensureChannels()

        for (rel in releases) {
            if (ReleaseRepository.isReleaseRead(rel, readAsins, readGroupKeys)) continue

            val relDate = runCatching { LocalDate.parse(rel.releaseDateIso) }.getOrNull()
            val daysUntil = relDate?.let { ChronoUnit.DAYS.between(today, it) }

            if (daysUntil != null) {
                if (daysUntil in 1L..7L && !rel.notifiedSevenDay) {
                    val tag = if (daysUntil == 1L) "[T-1 DAY]" else "[T-${daysUntil} DAYS]"
                    sendReleaseNotification(
                        rel = rel,
                        domain = domain,
                        channelId = CHANNEL_RELEASES,
                        tag = tag,
                        targetUrl = null,
                        includeMarkReadAction = false
                    )
                    repo.dao.updateNotificationFlags(rel.asin, sevenDay = true, releaseDay = rel.notifiedReleaseDay)
                } else if (daysUntil == 0L && !rel.notifiedReleaseDay) {
                    sendReleaseNotification(
                        rel = rel,
                        domain = domain,
                        channelId = CHANNEL_RELEASES,
                        tag = "[OUT TODAY]",
                        targetUrl = null,
                        includeMarkReadAction = true
                    )
                    repo.dao.updateNotificationFlags(rel.asin, sevenDay = rel.notifiedSevenDay, releaseDay = true)
                }
            }

            val isFutureOrTba = daysUntil == null || daysUntil >= 0L
            if (isFutureOrTba &&
                rel.previousReleaseDateIso.isNotBlank() &&
                rel.previousReleaseDateIso != rel.releaseDateIso &&
                !rel.notifiedDateShift
            ) {
                sendReleaseNotification(
                    rel = rel,
                    domain = domain,
                    channelId = CHANNEL_CHANGES,
                    tag = "[DATE MOVED]",
                    targetUrl = null,
                    customBody = "Moved ${rel.previousReleaseDateIso} -> ${rel.releaseDateIso} | By ${rel.authors}"
                )
                repo.dao.updateDateShiftNotified(rel.asin, notified = true)
            }

            if (isFutureOrTba && rel.narratorJustAnnounced && !rel.notifiedNarratorAnnounced) {
                sendReleaseNotification(
                    rel = rel,
                    domain = domain,
                    channelId = CHANNEL_CHANGES,
                    tag = "[NARRATOR]",
                    targetUrl = null,
                    customBody = "Narrator announced: ${rel.narrators} | By ${rel.authors}"
                )
                repo.dao.updateNarratorNotified(rel.asin, notified = true)
            }

            if (rel.abbAvailable && !rel.notifiedAbbAvailable) {
                val autoSent = rel.abbMagnetUri.startsWith("magnet:", ignoreCase = true) &&
                    repo.getPrefs().autoSendToAudPlayBooks &&
                    IntentActions.sendMagnetToAudPlayBooks(applicationContext, rel, forceCellular = false)
                val body = if (autoSent) {
                    "Auto-sent magnet to AudPlayBooks | By ${rel.authors}"
                } else {
                    null
                }
                sendReleaseNotification(
                    rel = rel,
                    domain = domain,
                    channelId = CHANNEL_ABB,
                    tag = "[ON ABB]",
                    targetUrl = rel.abbPostUrl.ifBlank { null },
                    customBody = body,
                    includeMarkReadAction = true
                )
                repo.dao.updateAbbNotifiedFlag(rel.asin, notified = true)
            }
        }

        runCatching { repo.repushUnackedMagnetsToAudPlayBooks() }
        runCatching { NocturneWidgetProvider.refreshAll(applicationContext) }
        return Result.success()
    }

    private fun ensureChannels() {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val releaseChannel = NotificationChannel(
            CHANNEL_RELEASES,
            "Release Drops (T-7d, Out Today)",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Countdown and release-day alerts for tracked audiobooks"
        }
        val changesChannel = NotificationChannel(
            CHANNEL_CHANGES,
            "Catalog Changes (Date Shifts, Narrator)",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Alerts when a release date moves or a narrator is announced"
        }
        val abbChannel = NotificationChannel(
            CHANNEL_ABB,
            "AudioBookBay Availability",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Alerts when a tracked release is verified on AudioBookBay"
        }
        nm.createNotificationChannels(listOf(releaseChannel, changesChannel, abbChannel))
    }

    private fun sendReleaseNotification(
        rel: ReleaseEntity,
        domain: String,
        channelId: String,
        tag: String,
        targetUrl: String?,
        customBody: String? = null,
        includeMarkReadAction: Boolean = false
    ) {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notifId = (rel.asin + tag).hashCode()

        val title = "$tag ${rel.title}"
        val seriesPart = if (rel.seriesTitle.isNotBlank()) " (${rel.seriesTitle})" else ""
        val body = customBody ?: "By ${rel.authors} | Narrated by ${rel.narrators}$seriesPart"

        val url = targetUrl ?: run {
            val query = URLEncoder.encode("${rel.title} ${rel.authors.split(",").firstOrNull().orEmpty()}", "UTF-8")
            "https://www.$domain/search?keywords=$query&ipRedirectOverride=true&overrideBaseCountry=true"
        }
        val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        val contentPending = PendingIntent.getActivity(
            applicationContext,
            notifId,
            viewIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(com.plaintext.audible.R.drawable.ic_stat_pts_book)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(contentPending)
            .setAutoCancel(true)

        var actionsAdded = 0

        if (includeMarkReadAction && actionsAdded < 3) {
            val markReadIntent = Intent(applicationContext, NotificationMuteReceiver::class.java).apply {
                action = NotificationMuteReceiver.ACTION_MARK_READ
                putExtra(NotificationMuteReceiver.EXTRA_NOTIFICATION_ID, notifId)
                putExtra(NotificationMuteReceiver.EXTRA_ASIN, rel.asin)
            }
            val markReadPending = PendingIntent.getBroadcast(
                applicationContext,
                notifId + 4,
                markReadIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "[ Mark Read ]", markReadPending)
            actionsAdded++
        }

        if (rel.abbMagnetUri.startsWith("magnet:") && actionsAdded < 3) {
            val magnetIntent = Intent(applicationContext, NotificationMuteReceiver::class.java).apply {
                action = NotificationMuteReceiver.ACTION_COPY_MAGNET
                putExtra(NotificationMuteReceiver.EXTRA_NOTIFICATION_ID, notifId)
                putExtra(NotificationMuteReceiver.EXTRA_MAGNET_URI, rel.abbMagnetUri)
            }
            val magnetPending = PendingIntent.getBroadcast(
                applicationContext,
                notifId + 3,
                magnetIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "[ Magnet ]", magnetPending)
            actionsAdded++
        }

        if (actionsAdded < 3) {
            val muteBookIntent = Intent(applicationContext, NotificationMuteReceiver::class.java).apply {
                action = NotificationMuteReceiver.ACTION_MUTE_BOOK
                putExtra(NotificationMuteReceiver.EXTRA_NOTIFICATION_ID, notifId)
                putExtra(NotificationMuteReceiver.EXTRA_ASIN, rel.asin)
                putExtra(NotificationMuteReceiver.EXTRA_BOOK_TITLE, rel.title)
            }
            val muteBookPending = PendingIntent.getBroadcast(
                applicationContext,
                notifId + 1,
                muteBookIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "[ Mute Book ]", muteBookPending)
            actionsAdded++
        }

        if (rel.seriesTitle.isNotBlank() && actionsAdded < 3) {
            val muteSeriesIntent = Intent(applicationContext, NotificationMuteReceiver::class.java).apply {
                action = NotificationMuteReceiver.ACTION_MUTE_SERIES
                putExtra(NotificationMuteReceiver.EXTRA_NOTIFICATION_ID, notifId)
                putExtra(NotificationMuteReceiver.EXTRA_SERIES_KEY, rel.seriesTitle)
                putExtra(NotificationMuteReceiver.EXTRA_SERIES_ASIN, rel.seriesAsin)
            }
            val muteSeriesPending = PendingIntent.getBroadcast(
                applicationContext,
                notifId + 2,
                muteSeriesIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "[ Mute Series ]", muteSeriesPending)
        }

        nm.notify(notifId, builder.build())
    }

    companion object {
        private const val CHANNEL_RELEASES = "pts_audible_releases"
        private const val CHANNEL_CHANGES = "pts_audible_changes"
        private const val CHANNEL_ABB = "pts_audible_abb"
        private const val WORK_NAME = "pts_audible_daily_check"

        fun scheduleDailyCheck(
            context: Context,
            targetHour: Int,
            targetMinute: Int,
            replaceExisting: Boolean = false
        ) {
            val now = LocalDateTime.now()
            var nextRun = now.withHour(targetHour).withMinute(targetMinute).withSecond(0).withNano(0)
            if (!nextRun.isAfter(now)) {
                nextRun = nextRun.plusDays(1)
            }
            val initialDelayMinutes = Duration.between(now, nextRun).toMinutes().coerceAtLeast(1)

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val workRequest = PeriodicWorkRequestBuilder<ReleaseCheckWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(initialDelayMinutes, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()

            val policy = if (replaceExisting) {
                ExistingPeriodicWorkPolicy.UPDATE
            } else {
                ExistingPeriodicWorkPolicy.KEEP
            }

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                policy,
                workRequest
            )
        }
    }
}
