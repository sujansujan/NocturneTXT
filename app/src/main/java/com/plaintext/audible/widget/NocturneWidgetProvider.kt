package com.plaintext.audible.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.widget.RemoteViews
import com.plaintext.audible.MainActivity
import com.plaintext.audible.R
import com.plaintext.audible.data.ReleaseRepository
import com.plaintext.audible.data.ThemeMode
import com.plaintext.audible.ui.asciiCountdownBar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

class NocturneWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        if (appWidgetIds.isEmpty()) return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val views = buildRemoteViews(context)
                for (id in appWidgetIds) {
                    appWidgetManager.updateAppWidget(id, views)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        fun refreshAll(context: Context) {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)
            val ids = manager.getAppWidgetIds(ComponentName(appCtx, NocturneWidgetProvider::class.java))
            if (ids.isEmpty()) return
            CoroutineScope(Dispatchers.IO).launch {
                runCatching {
                    val views = buildRemoteViews(appCtx)
                    for (id in ids) {
                        manager.updateAppWidget(id, views)
                    }
                }
            }
        }

        private suspend fun buildRemoteViews(context: Context): RemoteViews {
            val repo = ReleaseRepository.get(context)
            val prefs = repo.getPrefs()
            val releases = repo.dao.getAllReleases()
            val readBooks = repo.dao.getAllReadBooks()
            val pinned = repo.dao.getAllPinnedReleases()

            val readAsins = readBooks.map { it.asin.lowercase(Locale.US) }.toSet()
            val readGroupKeys = readBooks.mapNotNull { it.groupKey.takeIf { gk -> gk.isNotBlank() } }.toSet()
            val pinnedAsins = pinned.map { it.asin.lowercase(Locale.US) }.toSet()
            val pinnedGroupKeys = pinned.mapNotNull { it.groupKey.takeIf { gk -> gk.isNotBlank() } }.toSet()

            val today = LocalDate.now()
            val todayIso = today.toString()

            val upcoming = releases.filter { rel ->
                !ReleaseRepository.isReleaseRead(rel, readAsins, readGroupKeys) &&
                    rel.releaseDateIso != "TBA" &&
                    rel.releaseDateIso >= todayIso
            }.sortedBy { it.releaseDateIso }

            val nextDays = upcoming.firstOrNull()?.let { rel ->
                runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(rel.releaseDateIso)) }.getOrNull()
            }
            val nextLabel = when {
                nextDays == null -> "NONE"
                nextDays <= 0L -> "TODAY"
                else -> "T-${nextDays}d"
            }
            val soon30 = upcoming.count { rel ->
                val d = runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(rel.releaseDateIso)) }.getOrNull()
                d != null && d in 0L..30L
            }

            val telemetry = "NEXT: $nextLabel | UP: ${upcoming.size} | <=30d: $soon30"
            val bodyLines = if (upcoming.isEmpty()) {
                "No scheduled upcoming releases.\nTap to open NocturneTXT."
            } else {
                upcoming.take(4).joinToString("\n") { rel ->
                    val d = runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(rel.releaseDateIso)) }.getOrNull()
                    val star = if (ReleaseRepository.isReleasePinned(rel, pinnedAsins, pinnedGroupKeys)) "*" else " "
                    val tag = when {
                        d == null -> "TBA   "
                        d <= 0L -> "TODAY "
                        d <= 30L -> "T-${d}d".padEnd(6, ' ')
                        else -> rel.releaseDateIso.substring(5) + " "
                    }
                    val bar = if (d != null && d in 0L..30L) "${asciiCountdownBar(d, cells = 5)} " else ""
                    val cleanTitle = rel.title.substringBefore(":").trim().ifBlank { rel.title }.uppercase(Locale.US)
                    "$star$tag $bar$cleanTitle"
                }
            }

            val systemDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val useDark = when (prefs.themeMode) {
                ThemeMode.SYSTEM -> systemDark
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
            }

            val bgColor = if (useDark) Color.parseColor("#282A36") else Color.parseColor("#FFFBEB")
            val headerColor = if (useDark) Color.parseColor("#BD93F9") else Color.parseColor("#644AC9")
            val telemetryColor = if (useDark) Color.parseColor("#8BE9FD") else Color.parseColor("#036A96")
            val fgColor = if (useDark) Color.parseColor("#F8F8F2") else Color.parseColor("#1F1F1F")

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            return RemoteViews(context.packageName, R.layout.widget_nocturne).apply {
                setInt(R.id.widget_root, "setBackgroundColor", bgColor)
                setTextViewText(R.id.widget_header, "+---[ NOCTURNETXT ]--------+")
                setTextColor(R.id.widget_header, headerColor)
                setTextViewText(R.id.widget_telemetry, telemetry)
                setTextColor(R.id.widget_telemetry, telemetryColor)
                setTextViewText(R.id.widget_body, bodyLines)
                setTextColor(R.id.widget_body, fgColor)
                setOnClickPendingIntent(R.id.widget_root, pendingIntent)
            }
        }
    }
}
