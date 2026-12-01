package com.plaintext.audible.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.plaintext.audible.data.*
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun TrackedEntitiesView(
    listState: LazyListState,
    today: LocalDate,
    trackedItems: List<TrackedItemEntity>,
    releases: List<ReleaseEntity>,
    readAsins: Set<String>,
    readGroupKeys: Set<String>,
    localFilterQuery: String,
    sourceFilter: TrackedSourceFilter,
    sortOrder: TrackedSortOrder,
    hideCoverArt: Boolean,
    recentlyDeletedItem: TrackedItemEntity?,
    liveSearchState: LiveSearchUiState,
    onUpdateLiveSearchQuery: (String) -> Unit,
    onSetDirectMode: (Boolean) -> Unit,
    onSetDirectType: (TrackType) -> Unit,
    onSetDirectLastRead: (String) -> Unit,
    onPerformLiveSearch: () -> Unit,
    onClearLiveSearch: () -> Unit,
    onAddTracked: (TrackType, String, Int, String, String?) -> Unit,
    onSelectSourceForFilter: (TrackedItemEntity) -> Unit,
    onOpenSeriesTimeline: (TrackedItemEntity) -> Unit,
    onEditTracked: (TrackedItemEntity, String, Boolean) -> Unit,
    onDeleteTracked: (TrackedItemEntity) -> Unit,
    onUndoDelete: (TrackedItemEntity) -> Unit,
    onUpdateSeriesSeq: (TrackedItemEntity, Int) -> Unit,
    onOpenAbbQuery: (String) -> Unit
) {
    val palette = LocalPtsPalette.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val todayIso = remember(today) { today.toString() }
    val localQ = localFilterQuery.trim()

    var editingItemId by remember { mutableStateOf<Long?>(null) }
    var editDraft by remember { mutableStateOf("") }

    var pendingDeleteId by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(pendingDeleteId) {
        if (pendingDeleteId != null) {
            delay(3000L)
            pendingDeleteId = null
        }
    }

    val searchSpinner = rememberAsciiSpinner(active = liveSearchState.isSearching)

    val upcomingCountsByItemId = remember(trackedItems, releases, readAsins, readGroupKeys, todayIso) {
        val futureReleases = releases.filter { rel ->
            !ReleaseRepository.isReleaseRead(rel, readAsins, readGroupKeys) &&
                (rel.releaseDateIso == "TBA" || rel.releaseDateIso >= todayIso)
        }
        trackedItems.associate { item ->
            val count = futureReleases.count { rel ->
                ReleaseRepository.releaseMatchesTrackedItem(rel, item)
            }
            item.id to count
        }
    }

    val filteredTrackedItems = remember(trackedItems, sourceFilter, sortOrder, localQ, upcomingCountsByItemId) {
        val byType = if (sourceFilter.trackType == null) {
            trackedItems
        } else {
            trackedItems.filter { it.type == sourceFilter.trackType }
        }
        val base = if (localQ.isBlank()) {
            byType
        } else {
            byType.filter { item ->
                item.queryValue.contains(localQ, ignoreCase = true) ||
                    item.pinnedAuthor.contains(localQ, ignoreCase = true) ||
                    item.type.name.contains(localQ, ignoreCase = true)
            }
        }
        when (sortOrder) {
            TrackedSortOrder.A_TO_Z -> base.sortedWith(
                compareBy<TrackedItemEntity> { it.type.ordinal }
                    .thenBy { it.queryValue.lowercase(Locale.US) }
            )
            TrackedSortOrder.MOST_UPCOMING -> base.sortedWith(
                compareByDescending<TrackedItemEntity> { upcomingCountsByItemId[it.id] ?: 0 }
                    .thenBy { it.queryValue.lowercase(Locale.US) }
            )
        }
    }

    val trackedKeySet = remember(trackedItems) {
        trackedItems.map { "${it.type.name}:${it.queryValue.trim().lowercase(Locale.US)}" }.toSet()
    }

    val triggerSearch = {
        if (liveSearchState.query.trim().isNotBlank() && !liveSearchState.isSearching) {
            focusManager.clearFocus()
            keyboardController?.hide()
            onPerformLiveSearch()
        }
    }

    LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 112.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        if (recentlyDeletedItem != null) {
            item(key = "undo_delete_banner", contentType = "undo_banner") {
                AsciiBox(
                    headerLabel = "SOURCE REMOVED",
                    borderColor = palette.orange,
                    headerColor = palette.orange
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MonoText(
                            text = "Removed ${recentlyDeletedItem.type.name}: ${recentlyDeletedItem.queryValue}",
                            color = palette.orange,
                            fontSizeSp = 12,
                            modifier = Modifier.weight(1f)
                        )
                        BracketButton(
                            label = "UNDO",
                            color = palette.green,
                            onClick = { onUndoDelete(recentlyDeletedItem) }
                        )
                    }
                }
            }
        }

        item(key = "search_box", contentType = "search_box") {
            AsciiBox(
                headerLabel = if (liveSearchState.useDirectMode) "DIRECT MANUAL ADD" else "LIVE CATALOG SEARCH"
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AsciiRadioButton(
                        label = "LIVE SEARCH",
                        selected = !liveSearchState.useDirectMode,
                        activeColor = palette.cyan,
                        onClick = { onSetDirectMode(false) }
                    )
                    AsciiRadioButton(
                        label = "DIRECT ADD",
                        selected = liveSearchState.useDirectMode,
                        activeColor = palette.green,
                        onClick = { onSetDirectMode(true) }
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))

                if (liveSearchState.useDirectMode) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TrackType.values().forEach { t ->
                            AsciiRadioButton(
                                label = t.name,
                                selected = liveSearchState.directType == t,
                                activeColor = palette.purple,
                                onClick = { onSetDirectType(t) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                }

                val placeholderStr = if (liveSearchState.useDirectMode) {
                    if (liveSearchState.directType == TrackType.BOOK) "Book title or 10-char Audible ASIN..."
                    else "Exact ${liveSearchState.directType.name.lowercase().replaceFirstChar { it.uppercase() }} name..."
                } else {
                    "Search book, series, author, or narrator..."
                }

                AsciiTextField(
                    value = liveSearchState.query,
                    onValueChange = onUpdateLiveSearchQuery,
                    placeholder = placeholderStr,
                    imeAction = ImeAction.Search,
                    onImeAction = {
                        if (liveSearchState.useDirectMode) {
                            if (liveSearchState.query.isNotBlank()) {
                                onAddTracked(
                                    liveSearchState.directType,
                                    liveSearchState.query,
                                    liveSearchState.directLastRead.toIntOrNull() ?: 0,
                                    "",
                                    null
                                )
                                onUpdateLiveSearchQuery("")
                            }
                        } else {
                            triggerSearch()
                        }
                    }
                )

                if (liveSearchState.useDirectMode && liveSearchState.directType == TrackType.SERIES) {
                    Spacer(modifier = Modifier.height(6.dp))
                    MonoText(
                        text = "Last Completed Book # in Series:",
                        color = palette.secondaryText,
                        fontSizeSp = 11
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    AsciiTextField(
                        value = liveSearchState.directLastRead,
                        onValueChange = onSetDirectLastRead,
                        placeholder = "0"
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (liveSearchState.useDirectMode) {
                        BracketButton(
                            label = "+ ADD DIRECTLY",
                            color = palette.green,
                            onClick = {
                                if (liveSearchState.query.isNotBlank()) {
                                    onAddTracked(
                                        liveSearchState.directType,
                                        liveSearchState.query,
                                        liveSearchState.directLastRead.toIntOrNull() ?: 0,
                                        "",
                                        null
                                    )
                                    onUpdateLiveSearchQuery("")
                                }
                            }
                        )
                    } else {
                        BracketButton(
                            label = if (liveSearchState.isSearching) "$searchSpinner SEARCHING..." else "SEARCH CATALOG",
                            color = palette.cyan,
                            onClick = triggerSearch
                        )
                    }
                    if (liveSearchState.query.isNotBlank()) {
                        BracketButton(
                            label = "ABB SEARCH",
                            color = palette.orange,
                            onClick = { onOpenAbbQuery(liveSearchState.query) }
                        )
                    }
                    if ((liveSearchState.results.isNotEmpty() || liveSearchState.hasSearched) && !liveSearchState.useDirectMode) {
                        BracketButton(
                            label = "CLEAR",
                            color = palette.secondaryText,
                            onClick = onClearLiveSearch
                        )
                    }
                }
            }
        }

        if (liveSearchState.hasSearched && !liveSearchState.isSearching && liveSearchState.results.isEmpty() && !liveSearchState.useDirectMode) {
            item(key = "live_empty", contentType = "live_empty") {
                AsciiBox(
                    headerLabel = "NO CATALOG MATCHES",
                    borderColor = palette.orange,
                    headerColor = palette.orange
                ) {
                    MonoText(
                        text = "No Audible catalog matches found for '${liveSearchState.lastSearchedQuery}'. Try a shorter query or switch to DIRECT ADD.",
                        color = palette.secondaryText,
                        fontSizeSp = 12
                    )
                }
            }
        }

        if (liveSearchState.results.isNotEmpty() && !liveSearchState.useDirectMode) {
            stickyHeader(key = "live_hdr") {
                AsciiSectionHeader(
                    title = "LIVE CATALOG RESULTS (${liveSearchState.results.size})",
                    color = palette.cyan
                )
            }
            items(
                items = liveSearchState.results,
                key = { "live_${it.asin}" },
                contentType = { "live_result" }
            ) { prod ->
                val seriesTracked = prod.seriesTitle.isNotBlank() &&
                    "SERIES:${prod.seriesTitle.trim().lowercase(Locale.US)}" in trackedKeySet
                val firstAuthor = prod.authors.firstOrNull()?.trim().orEmpty()
                val bookTracked = "BOOK:${prod.asin.lowercase(Locale.US)}" in trackedKeySet ||
                    "BOOK:${prod.title.trim().lowercase(Locale.US)}" in trackedKeySet

                val cleanedTitle = cleanDisplayTitle(prod.title)
                val authorsStr = prod.authors.joinToString(", ")
                val narratorsStr = prod.narrators.joinToString(", ")
                val sameAuthorAndNarrator = authorsStr.trim().equals(narratorsStr.trim(), ignoreCase = true)

                AsciiBox(
                    headerLabel = "${prod.releaseDateIso} | ${prod.asin}",
                    borderColor = palette.cyan,
                    headerColor = palette.cyan
                ) {
                    Row(verticalAlignment = Alignment.Top) {
                        if (!hideCoverArt) {
                            CoverThumbnail(
                                coverUrl = prod.coverUrl,
                                sizeDp = StandardThumbnailSize,
                                borderColor = palette.cyan
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            MonoText(text = cleanedTitle.uppercase(), bold = true, fontSizeSp = 14)
                            if (prod.seriesTitle.isNotBlank()) {
                                val seqPart = prod.seriesSequence?.let { " #$it" }.orEmpty()
                                AsciiFieldRow("SER", "${prod.seriesTitle}$seqPart", palette.purple)
                            }
                            if (sameAuthorAndNarrator && authorsStr.isNotBlank()) {
                                AsciiFieldRow("AUT", "$authorsStr (Narr)", palette.foreground)
                            } else {
                                AsciiFieldRow("AUT", authorsStr, palette.foreground)
                                AsciiFieldRow("NAR", narratorsStr, palette.yellow)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    AsciiRule(pattern = "- ")
                    Spacer(modifier = Modifier.height(2.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (prod.seriesTitle.isNotBlank()) {
                            BracketButton(
                                label = if (seriesTracked) "[x] Series" else "[+ Series]",
                                active = seriesTracked,
                                color = palette.purple,
                                onClick = {
                                    val pinnedSeriesMeta = "${prod.seriesAsin}|$firstAuthor"
                                    onAddTracked(TrackType.SERIES, prod.seriesTitle, 0, prod.coverUrl, pinnedSeriesMeta)
                                }
                            )
                        }
                        prod.authors.take(2).forEachIndexed { aIdx, authorName ->
                            val aTracked = "AUTHOR:${authorName.trim().lowercase(Locale.US)}" in trackedKeySet
                            val btnLabel = if (prod.authors.size > 1) {
                                val shortName = authorName.substringAfterLast(" ")
                                if (aTracked) "[x] $shortName" else "[+ $shortName]"
                            } else {
                                if (aTracked) "[x] Author" else "[+ Author]"
                            }
                            BracketButton(
                                label = btnLabel,
                                active = aTracked,
                                color = palette.yellow,
                                onClick = {
                                    onAddTracked(
                                        TrackType.AUTHOR,
                                        authorName,
                                        0,
                                        prod.coverUrl,
                                        if (aIdx == 0) prod.primaryAuthorAsin.ifBlank { null } else null
                                    )
                                }
                            )
                        }
                        prod.narrators.take(2).forEach { narName ->
                            val nTracked = "NARRATOR:${narName.trim().lowercase(Locale.US)}" in trackedKeySet
                            val btnLabel = if (prod.narrators.size > 1) {
                                val shortName = narName.substringAfterLast(" ")
                                if (nTracked) "[x] $shortName" else "[+ $shortName]"
                            } else {
                                if (nTracked) "[x] Narrator" else "[+ Narrator]"
                            }
                            BracketButton(
                                label = btnLabel,
                                active = nTracked,
                                color = palette.orange,
                                onClick = { onAddTracked(TrackType.NARRATOR, narName, 0, prod.coverUrl, null) }
                            )
                        }
                        BracketButton(
                            label = if (bookTracked) "[x] Book" else "[+ Book]",
                            active = bookTracked,
                            color = palette.green,
                            onClick = {
                                val pinnedBookMeta = "${prod.asin}|$firstAuthor"
                                onAddTracked(TrackType.BOOK, prod.title, 0, prod.coverUrl, pinnedBookMeta)
                            }
                        )
                        BracketButton(
                            label = "ABB",
                            color = palette.orange,
                            onClick = { onOpenAbbQuery("${prod.title} $firstAuthor") }
                        )
                    }
                }
            }
        }

        stickyHeader(key = "followed_hdr") {
            AsciiSectionHeader(
                title = "FOLLOWED SOURCES (${filteredTrackedItems.size}/${trackedItems.size})",
                color = palette.purple
            )
        }

        items(
            items = filteredTrackedItems,
            key = { it.id },
            contentType = { "tracked_item" }
        ) { item ->
            val upcomingBadgeCount = upcomingCountsByItemId[item.id] ?: 0
            val hasUpcoming = upcomingBadgeCount > 0
            val typeAccent = when (item.type) {
                TrackType.SERIES -> palette.purple
                TrackType.AUTHOR -> palette.yellow
                TrackType.NARRATOR -> palette.orange
                TrackType.BOOK -> palette.green
            }
            val fallbackBadge = when (item.type) {
                TrackType.SERIES -> "[SER]"
                TrackType.AUTHOR -> "[AUT]"
                TrackType.NARRATOR -> "[NAR]"
                TrackType.BOOK -> "[BOK]"
            }

            val headerTint = if (hasUpcoming) palette.green else palette.secondaryText
            val borderTint = if (editingItemId == item.id) palette.cyan else if (hasUpcoming) typeAccent else palette.comment.copy(alpha = 0.6f)
            val isConfirmingDelete = pendingDeleteId == item.id
            val isEditing = editingItemId == item.id

            AsciiBox(
                headerLabel = "${item.type.name} | $upcomingBadgeCount UPCOMING",
                borderColor = borderTint,
                headerColor = headerTint,
                animateSizeChange = true,
                onClick = {
                    if (!isEditing) onSelectSourceForFilter(item)
                }
            ) {
                // Row 1: Full-width thumbnail + title/metadata (never squeezed by buttons on narrow or large-font screens)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!hideCoverArt) {
                        CoverThumbnail(
                            coverUrl = item.thumbnailUrl,
                            sizeDp = StandardThumbnailSize,
                            fallbackText = fallbackBadge,
                            borderColor = borderTint
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        MonoText(
                            text = item.queryValue.uppercase(),
                            color = if (hasUpcoming) palette.foreground else palette.foreground.copy(alpha = 0.85f),
                            fontSizeSp = 14,
                            bold = true
                        )
                        if ((item.type == TrackType.SERIES || item.type == TrackType.BOOK) && item.pinnedAuthor.isNotBlank()) {
                            AsciiFieldRow("AUT", item.pinnedAuthor, palette.foreground)
                        }
                        if (item.type == TrackType.SERIES) {
                            AsciiFieldRow("SEQ", "Last Read #${item.lastReadSequence}", palette.purple)
                        }
                    }
                }

                // Row 2: Dedicated action strip with comfortable touch targets
                Spacer(modifier = Modifier.height(4.dp))
                AsciiRule(pattern = "- ")
                Spacer(modifier = Modifier.height(2.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (item.type == TrackType.SERIES) {
                            BracketButton(
                                label = "-1",
                                color = palette.secondaryText,
                                onClick = {
                                    onUpdateSeriesSeq(item, (item.lastReadSequence - 1).coerceAtLeast(0))
                                }
                            )
                            BracketButton(
                                label = "+1",
                                color = palette.cyan,
                                onClick = { onUpdateSeriesSeq(item, item.lastReadSequence + 1) }
                            )
                            BracketButton(
                                label = "BOOKS",
                                color = palette.purple,
                                onClick = { onOpenSeriesTimeline(item) }
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BracketButton(
                            label = "EDIT",
                            color = if (isEditing) palette.cyan else palette.secondaryText,
                            active = isEditing,
                            onClick = {
                                if (isEditing) {
                                    editingItemId = null
                                } else {
                                    editingItemId = item.id
                                    editDraft = item.queryValue
                                }
                            }
                        )
                        if (isConfirmingDelete) {
                            AsciiInvertButton(
                                label = "del?",
                                active = true,
                                color = palette.red,
                                hapticType = HapticFeedbackType.LongPress,
                                onClick = {
                                    pendingDeleteId = null
                                    if (editingItemId == item.id) editingItemId = null
                                    onDeleteTracked(item)
                                }
                            )
                        } else {
                            BracketButton(
                                label = "x",
                                color = palette.red,
                                onClick = { pendingDeleteId = item.id }
                            )
                        }
                    }
                }

                if (isEditing) {
                    Spacer(modifier = Modifier.height(6.dp))
                    AsciiRule(pattern = "- ")
                    Spacer(modifier = Modifier.height(4.dp))
                    AsciiTextField(
                        value = editDraft,
                        onValueChange = { editDraft = it },
                        placeholder = "Edit ${item.type.name.lowercase()} name...",
                        imeAction = ImeAction.Done,
                        onImeAction = {
                            if (editDraft.isNotBlank()) {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                editingItemId = null
                                onEditTracked(item, editDraft, false)
                            }
                        }
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        BracketButton(
                            label = "SAVE",
                            color = palette.green,
                            onClick = {
                                if (editDraft.isNotBlank()) {
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                    editingItemId = null
                                    onEditTracked(item, editDraft, false)
                                }
                            }
                        )
                        BracketButton(
                            label = "REFRESH META",
                            color = palette.cyan,
                            onClick = {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                editingItemId = null
                                onEditTracked(item, editDraft.ifBlank { item.queryValue }, true)
                            }
                        )
                        BracketButton(
                            label = "CANCEL",
                            color = palette.secondaryText,
                            onClick = { editingItemId = null }
                        )
                    }
                }
            }
        }
    }
}
