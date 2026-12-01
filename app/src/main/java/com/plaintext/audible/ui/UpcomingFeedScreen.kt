package com.plaintext.audible.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.plaintext.audible.data.*
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun UpcomingFeedView(
    listState: LazyListState,
    feedState: UpcomingFeedComputedState,
    dndRules: List<DndRuleEntity>,
    readBooks: List<ReadBookEntity>,
    quickFilter: QuickFilter,
    localFilterQuery: String,
    focusedSourceItem: TrackedItemEntity?,
    recentlyMarkedRead: MarkReadOutcome?,
    onClearFocusedSource: () -> Unit,
    alwaysShowCardActions: Boolean,
    hideCoverArt: Boolean,
    showTbaExpanded: Boolean,
    showReadStats: Boolean,
    isSyncing: Boolean,
    checkingAbbAsins: Set<String>,
    isCheckingAbbBatch: Boolean,
    onPullRefresh: () -> Unit,
    onToggleTba: () -> Unit,
    onToggleReadStats: () -> Unit,
    onRunManualAbbCheck: () -> Unit,
    onClearNewBadges: () -> Unit,
    onOpenAudibleSearch: (ReleaseCardUiModel) -> Unit,
    onOpenAudioBookBay: (ReleaseCardUiModel) -> Unit,
    onUnmuteRule: (DndRuleEntity) -> Unit,
    onMarkSeriesSeqRead: (TrackedItemEntity, Int) -> Unit,
    onAutoCheckAbb: (ReleaseCardUiModel) -> Unit,
    onMarkRead: (ReleaseCardUiModel) -> Unit,
    onUndoMarkRead: (MarkReadOutcome) -> Unit,
    onUnmarkReadBook: (ReadBookEntity) -> Unit,
    onOpenActionMenu: (ReleaseCardUiModel) -> Unit,
    onExportReadMarkdown: () -> Unit,
    onExportReadCsv: () -> Unit
) {
    val palette = LocalPtsPalette.current
    val monthFormatter = remember { DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US) }
    val dateFormatter = remember { DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US) }
    val localQ = localFilterQuery.trim()
    val batchAbbSpinner = rememberAsciiSpinner(active = isCheckingAbbBatch)

    if (quickFilter == QuickFilter.DND) {
        val visibleDnd = remember(dndRules, localQ) {
            if (localQ.isBlank()) dndRules
            else dndRules.filter {
                it.displayTitle.contains(localQ, ignoreCase = true) ||
                    it.targetKey.contains(localQ, ignoreCase = true)
            }
        }
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 112.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            item(key = "dnd_info", contentType = "info") {
                AsciiSectionHeader(
                    title = "DO NOT DISTURB (${visibleDnd.size} MUTED)",
                    color = palette.red
                )
            }
            if (visibleDnd.isEmpty()) {
                item(key = "dnd_empty", contentType = "empty") {
                    AsciiBox(headerLabel = "DND FILTER EMPTY") {
                        MonoText(
                            text = if (localQ.isNotBlank()) "No muted entries match '$localQ'." else "No muted books or series.",
                            color = palette.secondaryText
                        )
                    }
                }
            }
            items(
                items = visibleDnd,
                key = { "dnd_${it.targetKey}" },
                contentType = { "dnd_card" }
            ) { rule ->
                AsciiBox(
                    headerLabel = "MUTED ${rule.targetType.name}",
                    borderColor = palette.red,
                    headerColor = palette.red
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MonoText(
                            text = "${rule.displayTitle.uppercase()} (${rule.targetKey})",
                            fontSizeSp = 13,
                            bold = true,
                            modifier = Modifier.weight(1f)
                        )
                        BracketButton(
                            label = "UNMUTE",
                            color = palette.green,
                            onClick = { onUnmuteRule(rule) }
                        )
                    }
                }
            }
        }
        return
    }

    if (quickFilter == QuickFilter.READ) {
        val visibleRead = remember(readBooks, localQ) {
            if (localQ.isBlank()) readBooks
            else readBooks.filter { b ->
                b.title.contains(localQ, ignoreCase = true) ||
                    b.authors.contains(localQ, ignoreCase = true) ||
                    b.narrators.contains(localQ, ignoreCase = true) ||
                    b.seriesTitle.contains(localQ, ignoreCase = true) ||
                    b.asin.equals(localQ, ignoreCase = true)
            }
        }
        val totalReadMins = remember(visibleRead) { visibleRead.sumOf { it.runtimeMinutes } }
        val readGroups = remember(visibleRead) {
            visibleRead.groupBy { b ->
                runCatching {
                    val d = Instant.ofEpochMilli(b.readAtEpochMs).atZone(ZoneId.systemDefault()).toLocalDate()
                    YearMonth.from(d).format(monthFormatter).uppercase()
                }.getOrDefault("COMPLETED")
            }.map { (monthLabel, list) ->
                val mins = list.sumOf { it.runtimeMinutes }
                val dur = if (mins > 0) " | ${mins / 60}H ${mins % 60}M" else ""
                "$monthLabel (${list.size})$dur" to list
            }
        }

        val monthlyBars = remember(visibleRead) {
            val shortFmt = DateTimeFormatter.ofPattern("yyyy-MM", Locale.US)
            val grouped = visibleRead.groupBy { b ->
                runCatching {
                    Instant.ofEpochMilli(b.readAtEpochMs).atZone(ZoneId.systemDefault()).toLocalDate().format(shortFmt)
                }.getOrDefault("UNKNOWN")
            }.entries.sortedByDescending { it.key }.take(6)
            val maxCount = grouped.maxOfOrNull { it.value.size }?.coerceAtLeast(1) ?: 1
            grouped.map { (ym, list) ->
                val filled = ((list.size.toFloat() / maxCount) * 8f).roundToInt().coerceIn(1, 8)
                val bar = "[" + "#".repeat(filled) + ".".repeat(8 - filled) + "]"
                val hrs = list.sumOf { it.runtimeMinutes } / 60
                Triple(ym, bar, "${list.size} (${hrs}h)")
            }
        }

        val topAuthors = remember(visibleRead) {
            visibleRead
                .flatMap { it.authors.split(",").map { a -> a.trim() }.filter { a -> a.isNotBlank() } }
                .groupingBy { it }
                .eachCount()
                .entries
                .sortedByDescending { it.value }
                .take(4)
        }

        val topNarrators = remember(visibleRead) {
            visibleRead
                .flatMap { it.narrators.split(",").map { n -> n.trim() }.filter { n -> n.isNotBlank() && !n.equals("TBA", ignoreCase = true) } }
                .groupingBy { it }
                .eachCount()
                .entries
                .sortedByDescending { it.value }
                .take(4)
        }

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 112.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            item(key = "read_summary", contentType = "info") {
                val totalDur = if (totalReadMins > 0) " | ${totalReadMins / 60}H ${totalReadMins % 60}M" else ""
                AsciiSectionHeader(
                    title = "READ LOG (${visibleRead.size} BOOKS$totalDur)",
                    color = palette.cyan
                )
            }

            if (visibleRead.isNotEmpty()) {
                item(key = "read_controls", contentType = "banner") {
                    AsciiBox(
                        headerLabel = "ANALYTICS & LOG EXPORT",
                        trailingHeaderBadge = if (showReadStats) "-" else "+",
                        borderColor = palette.cyan,
                        headerColor = palette.cyan,
                        animateSizeChange = true
                    ) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            BracketButton(
                                label = if (showReadStats) "HIDE STATS" else "STATS",
                                active = showReadStats,
                                color = palette.purple,
                                onClick = onToggleReadStats
                            )
                            BracketButton(
                                label = "EXPORT .MD",
                                color = palette.green,
                                onClick = onExportReadMarkdown
                            )
                            BracketButton(
                                label = "EXPORT .CSV",
                                color = palette.yellow,
                                onClick = onExportReadCsv
                            )
                        }

                        if (showReadStats) {
                            Spacer(modifier = Modifier.height(6.dp))
                            AsciiRule(pattern = "- ")
                            Spacer(modifier = Modifier.height(4.dp))
                            MonoText(
                                text = "MONTHLY VELOCITY",
                                color = palette.purple,
                                fontSizeSp = 11,
                                bold = true
                            )
                            monthlyBars.forEach { (ym, bar, label) ->
                                AsciiLeaderRow(
                                    key = "$ym $bar",
                                    value = label,
                                    keyColor = palette.cyan,
                                    valueColor = palette.foreground,
                                    fontSizeSp = 11
                                )
                            }
                            if (topAuthors.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                MonoText(
                                    text = "TOP AUTHORS",
                                    color = palette.yellow,
                                    fontSizeSp = 11,
                                    bold = true
                                )
                                topAuthors.forEach { (author, count) ->
                                    AsciiLeaderRow(
                                        key = author,
                                        value = "$count book(s)",
                                        keyColor = palette.foreground,
                                        valueColor = palette.yellow,
                                        fontSizeSp = 11
                                    )
                                }
                            }
                            if (topNarrators.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                MonoText(
                                    text = "TOP NARRATORS",
                                    color = palette.orange,
                                    fontSizeSp = 11,
                                    bold = true
                                )
                                topNarrators.forEach { (narrator, count) ->
                                    AsciiLeaderRow(
                                        key = narrator,
                                        value = "$count book(s)",
                                        keyColor = palette.foreground,
                                        valueColor = palette.orange,
                                        fontSizeSp = 11
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (visibleRead.isEmpty()) {
                item(key = "read_empty", contentType = "empty") {
                    AsciiBox(headerLabel = "READ LOG EMPTY") {
                        MonoText(
                            text = if (localQ.isNotBlank()) {
                                "No completed books match '$localQ'."
                            } else {
                                "No books marked read yet.\nTap [ Mark Read ] on any release card to log it here."
                            },
                            color = palette.secondaryText,
                            fontSizeSp = 12
                        )
                    }
                }
            }
            readGroups.forEach { (groupHeader, books) ->
                stickyHeader(key = "read_hdr_$groupHeader") {
                    AsciiSectionHeader(title = groupHeader, color = palette.purple)
                }
                items(
                    items = books,
                    key = { "read_${it.asin}" },
                    contentType = { "read_card" }
                ) { book ->
                    val completedDateStr = remember(book.readAtEpochMs) {
                        runCatching {
                            Instant.ofEpochMilli(book.readAtEpochMs)
                                .atZone(ZoneId.systemDefault())
                                .toLocalDate()
                                .format(dateFormatter)
                        }.getOrDefault("READ")
                    }
                    val runtimeStr = if (book.runtimeMinutes > 0) {
                        "${book.runtimeMinutes / 60}h ${book.runtimeMinutes % 60}m"
                    } else "TBA"
                    val cleanedTitle = cleanDisplayTitle(book.title)
                    AsciiBox(
                        headerLabel = "READ $completedDateStr | ${book.asin}",
                        borderColor = palette.green.copy(alpha = 0.7f),
                        headerColor = palette.green
                    ) {
                        Row(verticalAlignment = Alignment.Top) {
                            if (!hideCoverArt) {
                                CoverThumbnail(
                                    coverUrl = book.coverUrl,
                                    sizeDp = StandardThumbnailSize,
                                    borderColor = palette.green
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                MonoText(
                                    text = cleanedTitle.uppercase(),
                                    color = palette.foreground,
                                    fontSizeSp = 14,
                                    bold = true
                                )
                                if (book.seriesTitle.isNotBlank()) {
                                    val seqPart = book.seriesSequence?.let { " #$it" }.orEmpty()
                                    AsciiFieldRow("SER", "${book.seriesTitle}$seqPart", palette.purple)
                                }
                                AsciiFieldRow("AUT", book.authors, palette.foreground)
                                if (book.narrators.isNotBlank() && !book.narrators.equals(book.authors, ignoreCase = true)) {
                                    AsciiFieldRow("NAR", book.narrators, palette.yellow)
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        AsciiRule(pattern = "- ")
                        Spacer(modifier = Modifier.height(2.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MonoText(
                                text = "Runtime: $runtimeStr",
                                color = palette.secondaryText,
                                fontSizeSp = 11
                            )
                            BracketButton(
                                label = "UNREAD",
                                color = palette.orange,
                                onClick = { onUnmarkReadBook(book) }
                            )
                        }
                    }
                }
            }
        }
        return
    }

    val monthGroups = feedState.monthGroups
    val tbaCards = feedState.tbaCards
    val newCount = feedState.newDiscoveryCount
    val strip = feedState.telemetryStrip

    AsciiPullToRefreshBox(
        isRefreshing = isSyncing,
        onRefresh = onPullRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 112.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            if (focusedSourceItem == null && localQ.isBlank() && quickFilter != QuickFilter.RECENT_30D && quickFilter != QuickFilter.ABB) {
                item(key = "stats_strip", contentType = "stats_strip") {
                    val stripText = buildAnnotatedString {
                        withStyle(SpanStyle(color = palette.secondaryText)) { append("NEXT: ") }
                        withStyle(
                            SpanStyle(
                                color = if (strip.nextLabel == "TODAY") palette.green else palette.orange,
                                fontWeight = FontWeight.Bold
                            )
                        ) { append(strip.nextLabel) }
                        withStyle(SpanStyle(color = palette.secondaryText)) { append(" | UP: ") }
                        withStyle(SpanStyle(color = palette.cyan, fontWeight = FontWeight.Bold)) { append("${strip.upcomingCount}") }
                        withStyle(SpanStyle(color = palette.secondaryText)) { append(" | <=30d: ") }
                        withStyle(SpanStyle(color = palette.purple, fontWeight = FontWeight.Bold)) { append("${strip.soon30Count}") }
                        withStyle(SpanStyle(color = palette.secondaryText)) { append(" | READ: ") }
                        withStyle(SpanStyle(color = palette.green, fontWeight = FontWeight.Bold)) { append("${strip.readCount}(${strip.readHours}H)") }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(palette.surfaceLine.copy(alpha = 0.25f))
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = stripText,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            maxLines = 1,
                            softWrap = false,
                            style = TextStyle(fontFeatureSettings = "liga 0, calt 0")
                        )
                    }
                }
            }

            if (recentlyMarkedRead != null) {
                item(key = "undo_read_banner", contentType = "banner") {
                    AsciiBox(
                        headerLabel = "MARKED AS READ",
                        borderColor = palette.green,
                        headerColor = palette.green
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MonoText(
                                text = recentlyMarkedRead.readBook.title.uppercase(),
                                color = palette.green,
                                fontSizeSp = 12,
                                bold = true,
                                modifier = Modifier.weight(1f)
                            )
                            BracketButton(
                                label = "UNDO",
                                color = palette.orange,
                                onClick = { onUndoMarkRead(recentlyMarkedRead) }
                            )
                        }
                    }
                }
            }

            if (quickFilter == QuickFilter.ABB) {
                item(key = "abb_action_bar", contentType = "banner") {
                    AsciiBox(
                        headerLabel = "AUDIOBOOKBAY VERIFICATION",
                        borderColor = palette.green,
                        headerColor = palette.green
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MonoText(
                                text = if (isCheckingAbbBatch) "Checking recent unread drops..." else "Check recent unread releases on ABB",
                                color = palette.secondaryText,
                                fontSizeSp = 11,
                                modifier = Modifier.weight(1f)
                            )
                            BracketButton(
                                label = if (isCheckingAbbBatch) "$batchAbbSpinner CHECKING" else "CHECK ABB NOW",
                                color = palette.green,
                                onClick = onRunManualAbbCheck
                            )
                        }
                    }
                }
            }

            if (focusedSourceItem != null) {
                item(key = "focused_source_banner", contentType = "banner") {
                    AsciiBox(
                        headerLabel = "FILTERED BY ${focusedSourceItem.type.name}",
                        borderColor = palette.cyan,
                        headerColor = palette.cyan
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MonoText(
                                text = "SRC: ${focusedSourceItem.queryValue}",
                                color = palette.cyan,
                                fontSizeSp = 12,
                                bold = true,
                                modifier = Modifier.weight(1f)
                            )
                            BracketButton(
                                label = "SHOW ALL",
                                color = palette.green,
                                onClick = onClearFocusedSource
                            )
                        }
                    }
                }
            }

            if (newCount > 0 && quickFilter != QuickFilter.RECENT_30D && focusedSourceItem == null && localQ.isBlank()) {
                item(key = "new_discovery_banner", contentType = "banner") {
                    AsciiBox(
                        headerLabel = "NEW UPDATES DISCOVERED",
                        borderColor = palette.pink,
                        headerColor = palette.pink
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MonoText(
                                text = "$newCount new / updated release(s) found.",
                                color = palette.pink,
                                fontSizeSp = 12,
                                bold = true,
                                modifier = Modifier.weight(1f)
                            )
                            BracketButton(
                                label = "ACK / CLEAR",
                                color = palette.pink,
                                onClick = onClearNewBadges
                            )
                        }
                    }
                }
            }

            if (monthGroups.isEmpty()) {
                item(key = "empty_scoreboard", contentType = "empty") {
                    AsciiBox(headerLabel = "SCOREBOARD EMPTY") {
                        MonoText(
                            text = if (localQ.isNotBlank()) {
                                "No releases match filter '$localQ'.\nTip: use prefixes like nar:baldree, ser:cradle, >20h, tba, abb, pin."
                            } else if (focusedSourceItem != null) {
                                "No scheduled upcoming releases found for '${focusedSourceItem.queryValue}'."
                            } else if (quickFilter == QuickFilter.PINNED) {
                                "No pinned releases yet. Expand any card, open [ MENU ], and toggle Pin Release."
                            } else if (quickFilter == QuickFilter.RECENT_30D) {
                                "No unread releases from the past 30 days found for your followed sources."
                            } else if (quickFilter == QuickFilter.ABB) {
                                "No verified unread AudioBookBay releases found yet. Tap [ CHECK ABB NOW ] above or expand any released card."
                            } else {
                                "No scheduled upcoming releases match [${quickFilter.label}].\nTap [ 2:TRACKED ] on the bottom bar to search the live catalog."
                            },
                            color = palette.secondaryText,
                            fontSizeSp = 12
                        )
                    }
                }
            }

            monthGroups.forEach { group ->
                stickyHeader(key = "hdr_${group.monthHeader}") {
                    AsciiSectionHeader(title = group.monthHeader, color = palette.purple)
                }
                items(
                    items = group.cards,
                    key = { it.entity.asin },
                    contentType = { "release_card" }
                ) { card ->
                    ReleaseScorecard(
                        card = card,
                        alwaysShowCardActions = alwaysShowCardActions,
                        hideCoverArt = hideCoverArt,
                        isCheckingAbb = card.entity.asin in checkingAbbAsins,
                        onOpenAudibleSearch = { onOpenAudibleSearch(card) },
                        onOpenAudioBookBay = { onOpenAudioBookBay(card) },
                        onMarkSeriesSeqRead = onMarkSeriesSeqRead,
                        onMarkRead = { onMarkRead(card) },
                        onOpenActionMenu = { onOpenActionMenu(card) },
                        onAutoCheckAbb = { cardItem ->
                            if (!cardItem.entity.abbAvailable && cardItem.isPastOrToday) {
                                onAutoCheckAbb(cardItem)
                            }
                        }
                    )
                }
            }

            if (tbaCards.isNotEmpty()) {
                item(key = "tba_toggle", contentType = "tba_toggle") {
                    BracketButton(
                        label = if (showTbaExpanded) "- HIDE TBA / UNSCHEDULED (${tbaCards.size})"
                        else "+ SHOW TBA / UNSCHEDULED (${tbaCards.size})",
                        color = palette.secondaryText,
                        onClick = onToggleTba
                    )
                }
                if (showTbaExpanded) {
                    items(
                        items = tbaCards,
                        key = { "tba_${it.entity.asin}" },
                        contentType = { "release_card" }
                    ) { card ->
                        ReleaseScorecard(
                            card = card,
                            alwaysShowCardActions = alwaysShowCardActions,
                            hideCoverArt = hideCoverArt,
                            isCheckingAbb = card.entity.asin in checkingAbbAsins,
                            onOpenAudibleSearch = { onOpenAudibleSearch(card) },
                            onOpenAudioBookBay = { onOpenAudioBookBay(card) },
                            onMarkSeriesSeqRead = onMarkSeriesSeqRead,
                            onMarkRead = { onMarkRead(card) },
                            onOpenActionMenu = { onOpenActionMenu(card) },
                            onAutoCheckAbb = { cardItem ->
                                if (!cardItem.entity.abbAvailable && cardItem.isPastOrToday) {
                                    onAutoCheckAbb(cardItem)
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReleaseScorecard(
    card: ReleaseCardUiModel,
    alwaysShowCardActions: Boolean,
    hideCoverArt: Boolean,
    isCheckingAbb: Boolean,
    onOpenAudibleSearch: () -> Unit,
    onOpenAudioBookBay: () -> Unit,
    onMarkSeriesSeqRead: (TrackedItemEntity, Int) -> Unit,
    onMarkRead: () -> Unit,
    onOpenActionMenu: () -> Unit,
    onAutoCheckAbb: (ReleaseCardUiModel) -> Unit
) {
    val palette = LocalPtsPalette.current
    val rel = card.entity
    var isExpanded by remember(rel.asin) { mutableStateOf(false) }
    val abbSpinner = rememberAsciiSpinner(active = isCheckingAbb)

    val urgencyColor = when (card.urgencyTone) {
        0 -> palette.green   // OUT TODAY / ABB
        1 -> palette.orange  // T-1d..7d
        2 -> palette.cyan    // T-8d..30d
        else -> palette.comment // >30d / TBA / past
    }

    val frameBorderColor = when {
        isExpanded -> palette.cyan
        rel.abbAvailable -> palette.green
        card.isPinned -> palette.yellow
        card.hasDateShift && card.isFutureOrTba -> palette.orange
        rel.isNewDiscovery && card.isFutureOrTba -> palette.pink
        else -> urgencyColor
    }

    AsciiBox(
        headerLabel = card.headerLabel,
        trailingHeaderBadge = if (isExpanded) "-" else "+",
        borderColor = frameBorderColor,
        headerColor = urgencyColor,
        animateSizeChange = true,
        onClick = {
            val nextExpanded = !isExpanded
            isExpanded = nextExpanded
            if (nextExpanded && !rel.abbAvailable && card.isPastOrToday) {
                onAutoCheckAbb(card)
            }
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top
        ) {
            if (!hideCoverArt) {
                CoverThumbnail(
                    coverUrl = rel.coverUrl,
                    sizeDp = StandardThumbnailSize,
                    borderColor = urgencyColor
                )
                Spacer(modifier = Modifier.width(10.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                MonoText(
                    text = card.upperTitle,
                    color = palette.foreground,
                    fontSizeSp = 14,
                    bold = true
                )
                if (card.seriesValue.isNotEmpty()) {
                    AsciiFieldRow(tag = "SER", value = card.seriesValue, valueColor = palette.purple)
                }
                if (card.sameAuthorAndNarrator) {
                    AsciiFieldRow(tag = "AUT", value = "${rel.authors} (Narr)", valueColor = palette.foreground)
                } else {
                    AsciiFieldRow(tag = "AUT", value = rel.authors, valueColor = palette.foreground)
                    AsciiFieldRow(tag = "NAR", value = rel.narrators, valueColor = palette.yellow)
                }
            }
        }

        if (card.hasSeriesGap && card.matchedSeriesItem != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                MonoText(
                    text = "[ ! GAP: #${card.unreadGapBookNum} Unread (Read: #${card.matchedSeriesItem.lastReadSequence}) ]",
                    color = palette.red,
                    fontSizeSp = 11,
                    bold = true,
                    modifier = Modifier.weight(1f)
                )
                BracketButton(
                    label = "[x] Mark #${card.unreadGapBookNum} Read",
                    color = palette.green,
                    onClick = { onMarkSeriesSeqRead(card.matchedSeriesItem, card.unreadGapBookNum) }
                )
            }
        }

        if (!isExpanded && !alwaysShowCardActions && card.isPastOrToday) {
            Spacer(modifier = Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                BracketButton(
                    label = "Mark Read",
                    color = palette.green,
                    onClick = onMarkRead
                )
            }
        }

        if (isExpanded) {
            Spacer(modifier = Modifier.height(4.dp))
            AsciiRule(pattern = "- ")
            Spacer(modifier = Modifier.height(3.dp))
            AsciiLeaderRow(
                key = "Runtime",
                value = card.runtimeFormatted,
                valueColor = palette.cyan,
                fontSizeSp = 11
            )
            if (rel.previousReleaseDateIso.isNotBlank() && rel.previousReleaseDateIso != rel.releaseDateIso) {
                AsciiLeaderRow(
                    key = "Date Moved",
                    value = "${rel.previousReleaseDateIso} -> ${rel.releaseDateIso}",
                    keyColor = palette.orange,
                    valueColor = palette.orange,
                    fontSizeSp = 11
                )
            }
            if (rel.narratorJustAnnounced) {
                AsciiLeaderRow(
                    key = "Narrator Alert",
                    value = rel.narrators,
                    keyColor = palette.green,
                    valueColor = palette.green,
                    fontSizeSp = 11
                )
            }
            AsciiLeaderRow(
                key = "Publisher",
                value = card.publisherFormatted,
                valueColor = palette.foreground,
                fontSizeSp = 11
            )
            AsciiLeaderRow(
                key = "Match",
                value = card.matchedSourcesFormatted,
                valueColor = palette.purple,
                fontSizeSp = 11
            )

            Spacer(modifier = Modifier.height(4.dp))
            AsciiRule(pattern = "- ")
            Spacer(modifier = Modifier.height(4.dp))

            MonoText(
                text = rel.synopsis.ifBlank { "No publisher summary posted yet for this listing." },
                color = palette.foreground,
                fontSizeSp = 12
            )
        }

        if (isExpanded || alwaysShowCardActions) {
            Spacer(modifier = Modifier.height(4.dp))
            AsciiRule(pattern = "- ")
            Spacer(modifier = Modifier.height(2.dp))

            if (isCheckingAbb) {
                MonoText(
                    text = "[ $abbSpinner CHECKING AUDIOBOOKBAY... ]",
                    color = palette.orange,
                    fontSizeSp = 11,
                    bold = true
                )
                Spacer(modifier = Modifier.height(2.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                BracketButton(
                    label = "READ",
                    color = palette.green,
                    onClick = onMarkRead
                )
                BracketButton(
                    label = "AUDIBLE",
                    color = palette.cyan,
                    onClick = onOpenAudibleSearch
                )
                BracketButton(
                    label = "ABB",
                    active = rel.abbAvailable,
                    color = if (rel.abbAvailable) palette.green else palette.orange,
                    onClick = onOpenAudioBookBay
                )
                BracketButton(
                    label = "MENU",
                    color = palette.purple,
                    onClick = onOpenActionMenu
                )
            }
        }
    }
}
