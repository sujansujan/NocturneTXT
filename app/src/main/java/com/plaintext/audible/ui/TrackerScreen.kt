package com.plaintext.audible.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.plaintext.audible.data.*
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun TrackerScreen(
    sharedImportText: String? = null,
    onConsumeSharedImport: () -> Unit = {},
    externalStatusMessage: String? = null,
    externalStatusIsWarn: Boolean = false,
    onConsumeExternalStatus: () -> Unit = {},
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
    onExportReadMarkdown: () -> Unit,
    onExportReadCsv: () -> Unit,
    vm: TrackerViewModel = viewModel()
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val prefs by vm.prefsFlow.collectAsState()
    val syncTelemetry by vm.telemetryFlow.collectAsState()
    val isSyncing by vm.isSyncing.collectAsState()
    val isCheckingAbbBatch by vm.isCheckingAbb.collectAsState()
    val syncProgress by vm.syncProgress.collectAsState()

    val releases by vm.releases.collectAsState()
    val trackedItems by vm.trackedItems.collectAsState()
    val dndRules by vm.dndRules.collectAsState()
    val readBooks by vm.readBooks.collectAsState()
    val pinnedReleases by vm.pinnedReleases.collectAsState()
    val feedState by vm.feedState.collectAsState()

    val activeTab by vm.activeTab.collectAsState()
    val activeFilter by vm.activeFilter.collectAsState()
    val trackedSourceFilter by vm.trackedSourceFilter.collectAsState()
    val trackedSortOrder by vm.trackedSortOrder.collectAsState()
    val focusedSourceItem by vm.focusedSourceItem.collectAsState()
    val localFilterOpen by vm.localFilterOpen.collectAsState()
    val localFilterQuery by vm.localFilterQuery.collectAsState()
    val showTbaExpanded by vm.showTbaExpanded.collectAsState()
    val showAboutPage by vm.showAboutPage.collectAsState()
    val showReadStats by vm.showReadStats.collectAsState()
    val recentlyDeletedItem by vm.recentlyDeletedItem.collectAsState()
    val recentlyMarkedRead by vm.recentlyMarkedRead.collectAsState()
    val checkingAbbAsins by vm.checkingAbbAsins.collectAsState()
    val actionSheetAsin by vm.actionSheetAsin.collectAsState()
    val sourceSheetItemId by vm.sourceSheetItemId.collectAsState()
    val seriesTimeline by vm.seriesTimeline.collectAsState()
    val liveSearch by vm.liveSearch.collectAsState()
    val statusTicker by vm.statusTicker.collectAsState()
    val sharedImport by vm.sharedImport.collectAsState()
    val today by vm.today.collectAsState()

    val readAsins = remember(readBooks) { readBooks.map { it.asin.lowercase(Locale.US) }.toSet() }
    val readGroupKeys = remember(readBooks) { readBooks.mapNotNull { it.groupKey.takeIf { gk -> gk.isNotBlank() } }.toSet() }
    val pinnedAsins = remember(pinnedReleases) { pinnedReleases.map { it.asin.lowercase(Locale.US) }.toSet() }
    val pinnedGroupKeys = remember(pinnedReleases) { pinnedReleases.mapNotNull { it.groupKey.takeIf { gk -> gk.isNotBlank() } }.toSet() }
    val trackedKeySet = remember(trackedItems) {
        trackedItems.map { "${it.type.name}:${it.queryValue.trim().lowercase(Locale.US)}" }.toSet()
    }

    val systemDark = isSystemInDarkTheme()
    val useDarkPalette = when (prefs.themeMode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val palette = if (useDarkPalette) DraculaPalette else AlucardPalette

    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !useDarkPalette
            controller.isAppearanceLightNavigationBars = !useDarkPalette
        }
    }

    val upcomingListState = rememberLazyListState()
    val trackedListState = rememberLazyListState()
    val settingsListState = rememberLazyListState()

    LaunchedEffect(externalStatusMessage, externalStatusIsWarn) {
        if (!externalStatusMessage.isNullOrBlank()) {
            vm.postStatus(externalStatusMessage, externalStatusIsWarn)
            onConsumeExternalStatus()
        }
    }

    LaunchedEffect(sharedImportText) {
        val incoming = sharedImportText?.trim()
        if (!incoming.isNullOrBlank()) {
            onConsumeSharedImport()
            vm.resolveSharedImport(incoming)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.refreshTodayIfNeeded()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val shouldInterceptBack = seriesTimeline != null ||
        sourceSheetItemId != null ||
        actionSheetAsin != null ||
        sharedImport.activeQuery != null ||
        localFilterOpen ||
        localFilterQuery.isNotBlank() ||
        showAboutPage ||
        focusedSourceItem != null ||
        activeTab != ActiveTab.UPCOMING ||
        activeFilter != QuickFilter.ALL

    BackHandler(enabled = shouldInterceptBack) {
        vm.handleBackPress()
    }

    val isBottomBarVisible = remember { mutableStateOf(true) }
    LaunchedEffect(statusTicker.seq, activeTab) {
        isBottomBarVisible.value = true
    }
    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < -8f && isBottomBarVisible.value) {
                    isBottomBarVisible.value = false
                } else if (available.y > 8f && !isBottomBarVisible.value) {
                    isBottomBarVisible.value = true
                }
                return Offset.Zero
            }
        }
    }

    val syncSpinner = rememberAsciiSpinner(active = isSyncing)

    CompositionLocalProvider(LocalPtsPalette provides palette) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background)
                .systemBarsPadding()
                .nestedScroll(nestedScrollConnection)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 40.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MonoText(
                        text = if (activeTab == ActiveTab.SETTINGS && showAboutPage) "~/nocturnetxt/about"
                        else "~/nocturnetxt/${activeTab.name.lowercase(Locale.US)}",
                        color = palette.secondaryText,
                        fontSizeSp = 13,
                        bold = true
                    )
                    if (activeTab != ActiveTab.SETTINGS) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            AsciiInvertButton(
                                label = if (localFilterQuery.isNotBlank()) "/:${localFilterQuery.take(6)}" else "/",
                                active = localFilterOpen || localFilterQuery.isNotBlank(),
                                color = palette.cyan,
                                onClick = { vm.toggleLocalFilter() }
                            )
                            val syncLabel = if (isSyncing) {
                                if (syncProgress.total > 0) {
                                    "$syncSpinner SYNC ${syncProgress.done}/${syncProgress.total}"
                                } else {
                                    "$syncSpinner SYNCING"
                                }
                            } else {
                                "SYNC"
                            }
                            BracketButton(
                                label = syncLabel,
                                color = palette.green,
                                onClick = { vm.triggerSync(forceRefresh = true) }
                            )
                        }
                    }
                }

                AsciiRule(pattern = "- ")
                Spacer(modifier = Modifier.height(4.dp))

                if (localFilterOpen && activeTab != ActiveTab.SETTINGS) {
                    val focusManager = LocalFocusManager.current
                    val keyboardController = LocalSoftwareKeyboardController.current
                    AsciiTextField(
                        value = localFilterQuery,
                        onValueChange = { vm.updateLocalFilterQuery(it) },
                        placeholder = if (activeTab == ActiveTab.UPCOMING) {
                            "Filter or use nar:, aut:, ser:, >20h, tba, abb..."
                        } else {
                            "Filter followed sources..."
                        },
                        imeAction = ImeAction.Search,
                        onImeAction = {
                            focusManager.clearFocus()
                            keyboardController?.hide()
                        }
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }

                if (sharedImport.activeQuery != null) {
                    SharedImportAsciiPanel(
                        rawInput = sharedImport.activeQuery.orEmpty(),
                        isResolving = sharedImport.isResolving,
                        resolution = sharedImport.resolution,
                        trackedKeySet = trackedKeySet,
                        hideCoverArt = prefs.hideCoverArt,
                        onTrack = { type, valStr, thumb, ext ->
                            vm.addTracked(type, valStr, 0, thumb, ext)
                        },
                        onOpenAbbQuery = { rawQuery ->
                            IntentActions.openAudioBookBayQuery(context, rawQuery, vm::postStatus)
                        },
                        onClose = { vm.closeSharedImport() }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }

                Box(modifier = Modifier.weight(1f)) {
                    when (activeTab) {
                        ActiveTab.UPCOMING -> UpcomingFeedView(
                            listState = upcomingListState,
                            feedState = feedState,
                            dndRules = dndRules,
                            readBooks = readBooks,
                            quickFilter = activeFilter,
                            localFilterQuery = localFilterQuery,
                            focusedSourceItem = focusedSourceItem,
                            recentlyMarkedRead = recentlyMarkedRead,
                            onClearFocusedSource = { vm.clearFocusedSource() },
                            alwaysShowCardActions = prefs.alwaysShowCardActions,
                            hideCoverArt = prefs.hideCoverArt,
                            showTbaExpanded = showTbaExpanded,
                            showReadStats = showReadStats,
                            isSyncing = isSyncing,
                            checkingAbbAsins = checkingAbbAsins,
                            isCheckingAbbBatch = isCheckingAbbBatch,
                            onPullRefresh = { vm.triggerSync(forceRefresh = true) },
                            onToggleTba = { vm.toggleTbaExpanded() },
                            onToggleReadStats = { vm.toggleReadStats() },
                            onRunManualAbbCheck = { vm.runManualAbbCheck() },
                            onClearNewBadges = { vm.clearNewDiscoveryBadges() },
                            onOpenAudibleSearch = { card ->
                                IntentActions.openAudibleSearch(
                                    context = context,
                                    domain = prefs.marketplace.domain,
                                    title = card.entity.title,
                                    primaryAuthor = card.primaryAuthor,
                                    onStatus = vm::postStatus
                                )
                            },
                            onOpenAudioBookBay = { card ->
                                IntentActions.openAudioBookBay(
                                    context = context,
                                    directPostUrl = card.entity.abbPostUrl,
                                    title = card.entity.title,
                                    primaryAuthor = card.primaryAuthor,
                                    onStatus = vm::postStatus
                                )
                            },
                            onUnmuteRule = { vm.unmuteRule(it) },
                            onMarkSeriesSeqRead = { trackedSeries, seq ->
                                vm.updateSeriesSequence(trackedSeries, seq)
                            },
                            onAutoCheckAbb = { cardItem ->
                                vm.checkSingleReleaseAbb(cardItem.entity)
                            },
                            onMarkRead = { cardItem ->
                                vm.markReleaseRead(cardItem.entity)
                            },
                            onUndoMarkRead = { vm.undoMarkRead(it) },
                            onUnmarkReadBook = { vm.unmarkReadBook(it) },
                            onOpenActionMenu = { cardItem ->
                                vm.openActionSheet(cardItem.entity.asin)
                            },
                            onExportReadMarkdown = onExportReadMarkdown,
                            onExportReadCsv = onExportReadCsv
                        )

                        ActiveTab.TRACKED -> TrackedEntitiesView(
                            listState = trackedListState,
                            today = today,
                            trackedItems = trackedItems,
                            releases = releases,
                            readAsins = readAsins,
                            readGroupKeys = readGroupKeys,
                            localFilterQuery = localFilterQuery,
                            sourceFilter = trackedSourceFilter,
                            sortOrder = trackedSortOrder,
                            hideCoverArt = prefs.hideCoverArt,
                            recentlyDeletedItem = recentlyDeletedItem,
                            liveSearchState = liveSearch,
                            onUpdateLiveSearchQuery = { vm.updateLiveSearchQuery(it) },
                            onSetDirectMode = { vm.setDirectMode(it) },
                            onSetDirectType = { vm.setDirectType(it) },
                            onSetDirectLastRead = { vm.setDirectLastRead(it) },
                            onPerformLiveSearch = { vm.performLiveSearch() },
                            onClearLiveSearch = { vm.clearLiveSearch() },
                            onAddTracked = { type, q, lastRead, thumb, ext ->
                                vm.addTracked(type, q, lastRead, thumb, ext)
                            },
                            onSelectSourceForFilter = { vm.focusOnTrackedSource(it) },
                            onOpenSourceMenu = { vm.openSourceSheet(it.id) },
                            onUndoDelete = { vm.undoDeleteTracked(it) },
                            onOpenAbbQuery = { rawQuery ->
                                IntentActions.openAudioBookBayQuery(context, rawQuery, vm::postStatus)
                            }
                        )

                        ActiveTab.SETTINGS -> {
                            if (showAboutPage) {
                                AboutPageView(onBack = { vm.setShowAboutPage(false) })
                            } else {
                                SettingsAndBackupView(
                                    listState = settingsListState,
                                    prefs = prefs,
                                    syncTelemetry = syncTelemetry,
                                    isSyncing = isSyncing,
                                    isCheckingAbbBatch = isCheckingAbbBatch,
                                    syncProgress = syncProgress,
                                    onRunManualAbbCheck = { vm.runManualAbbCheck() },
                                    onUpdatePrefs = { vm.updatePrefs(it) },
                                    onPostStatus = vm::postStatus,
                                    onOpenAbout = { vm.setShowAboutPage(true) },
                                    onExportBackup = onExportBackup,
                                    onImportBackup = onImportBackup,
                                    onExportReadMarkdown = onExportReadMarkdown,
                                    onExportReadCsv = onExportReadCsv
                                )
                            }
                        }
                    }
                }
            }

            BottomThumbBar(
                visibleState = isBottomBarVisible,
                activeTab = activeTab,
                activeFilter = activeFilter,
                trackedSourceFilter = trackedSourceFilter,
                trackedSortOrder = trackedSortOrder,
                upcomingCount = feedState.upcomingCount,
                trackedCount = trackedItems.size,
                pinnedCount = feedState.pinnedActiveCount,
                abbCount = feedState.abbAvailableCount,
                readCount = readBooks.size,
                dndCount = dndRules.size,
                statusTickerText = statusTicker.text,
                statusTickerIsWarn = statusTicker.isWarn,
                onDismissStatusTicker = { vm.dismissStatusTicker() },
                onSelectFilter = { vm.selectFilter(it) },
                onSelectTrackedFilter = { vm.selectTrackedSourceFilter(it) },
                onSelectTrackedSort = { vm.selectTrackedSortOrder(it) },
                onSelectTab = { targetTab ->
                    val shouldScrollTop = vm.navigateToTab(targetTab)
                    if (shouldScrollTop) {
                        val targetList = when (targetTab) {
                            ActiveTab.UPCOMING -> upcomingListState
                            ActiveTab.TRACKED -> trackedListState
                            ActiveTab.SETTINGS -> settingsListState
                        }
                        scope.launch { targetList.animateScrollToItem(0) }
                    }
                },
                modifier = Modifier.align(Alignment.BottomCenter)
            )

            val sheetRelease = remember(actionSheetAsin, releases, readAsins, readGroupKeys) {
                val targetAsin = actionSheetAsin ?: return@remember null
                releases.firstOrNull { rel ->
                    rel.asin == targetAsin && !ReleaseRepository.isReleaseRead(rel, readAsins, readGroupKeys)
                }
            }
            if (sheetRelease != null) {
                ReleaseActionSheet(
                    rel = sheetRelease,
                    trackedItems = trackedItems,
                    pinnedAsins = pinnedAsins,
                    pinnedGroupKeys = pinnedGroupKeys,
                    onTogglePin = { vm.togglePin(sheetRelease) },
                    onQuickTrack = { type, value, thumbUrl, extId ->
                        vm.addTracked(type, value, 0, thumbUrl, extId)
                    },
                    onOpenSeriesTimeline = {
                        vm.openSeriesTimeline(
                            seriesTitle = sheetRelease.seriesTitle,
                            seriesAsin = sheetRelease.seriesAsin,
                            pinnedAuthor = sheetRelease.authors.split(",").firstOrNull()?.trim().orEmpty()
                        )
                    },
                    onSendToAudPlayBooks = {
                        IntentActions.sendMagnetToAudPlayBooks(
                            context = context,
                            rel = sheetRelease,
                            forceCellular = true,
                            onStatus = vm::postStatus
                        )
                        vm.closeActionSheet()
                    },
                    onOpenOrCopyMagnet = {
                        IntentActions.openOrCopyMagnet(context, sheetRelease.abbMagnetUri, vm::postStatus)
                        vm.closeActionSheet()
                    },
                    onCopyRelease = {
                        IntentActions.copyReleaseDetails(context, sheetRelease, vm::postStatus)
                        vm.closeActionSheet()
                    },
                    onExportCalendar = {
                        IntentActions.exportReleaseToCalendar(context, sheetRelease, vm::postStatus)
                        vm.closeActionSheet()
                    },
                    onMuteBook = { vm.muteBook(sheetRelease) },
                    onMuteSeries = { vm.muteSeries(sheetRelease) },
                    onDismiss = { vm.closeActionSheet() }
                )
            }

            val sheetSource = remember(sourceSheetItemId, trackedItems) {
                val targetId = sourceSheetItemId ?: return@remember null
                trackedItems.firstOrNull { it.id == targetId }
            }
            if (sheetSource != null) {
                val todayIso = remember(today) { today.toString() }
                val sourceUpcomingCount = remember(sheetSource, releases, readAsins, readGroupKeys, todayIso) {
                    releases.count { rel ->
                        !ReleaseRepository.isReleaseRead(rel, readAsins, readGroupKeys) &&
                            (rel.releaseDateIso == "TBA" || rel.releaseDateIso >= todayIso) &&
                            ReleaseRepository.releaseMatchesTrackedItem(rel, sheetSource)
                    }
                }
                TrackedSourceActionSheet(
                    item = sheetSource,
                    upcomingCount = sourceUpcomingCount,
                    onFilterUpcoming = { vm.focusOnTrackedSource(sheetSource) },
                    onOpenSeriesTimeline = { vm.openSeriesTimeline(sheetSource) },
                    onUpdateSeriesSeq = { seq -> vm.updateSeriesSequence(sheetSource, seq) },
                    onSaveRename = { newQ, refresh -> vm.editTracked(sheetSource, newQ, refresh) },
                    onSearchAbb = {
                        IntentActions.openAudioBookBayQuery(context, sheetSource.queryValue, vm::postStatus)
                    },
                    onDeleteSource = { vm.deleteTracked(sheetSource) },
                    onDismiss = { vm.closeSourceSheet() }
                )
            }

            val timeline = seriesTimeline
            if (timeline != null) {
                SeriesTimelineSheet(
                    state = timeline,
                    today = today,
                    readAsins = readAsins,
                    readGroupKeys = readGroupKeys,
                    onMarkProductRead = { prod ->
                        vm.markTimelineProductRead(prod, timeline.trackedSeriesItem)
                    },
                    onSetSeriesSeq = { trackedSeries, seq ->
                        vm.setTimelineSeriesSequence(trackedSeries, seq)
                    },
                    onDismiss = { vm.closeSeriesTimeline() }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SharedImportAsciiPanel(
    rawInput: String,
    isResolving: Boolean,
    resolution: SharedImportResolution?,
    trackedKeySet: Set<String>,
    hideCoverArt: Boolean,
    onTrack: (TrackType, String, String, String?) -> Unit,
    onOpenAbbQuery: (String) -> Unit,
    onClose: () -> Unit
) {
    val palette = LocalPtsPalette.current
    val spinner = rememberAsciiSpinner(active = isResolving)

    val headerTag = resolution?.extractedAsin?.let { "ASIN $it" } ?: "SHARED LINK"
    AsciiBox(
        headerLabel = "SHARE IMPORT | $headerTag",
        borderColor = palette.cyan,
        headerColor = palette.cyan
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            MonoText(
                text = if (isResolving) {
                    "[ $spinner RESOLVING AUDIBLE METADATA... ]"
                } else {
                    "SRC: ${rawInput.take(64)}"
                },
                color = if (isResolving) palette.cyan else palette.secondaryText,
                fontSizeSp = 11,
                bold = isResolving,
                modifier = Modifier.weight(1f)
            )
            BracketButton(
                label = "CLOSE x",
                color = palette.red,
                onClick = onClose
            )
        }

        if (!isResolving && resolution != null) {
            if (resolution.products.isEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                MonoText(
                    text = "! Could not find matching Audible product for '${resolution.extractedQuery}'.",
                    color = palette.orange,
                    fontSizeSp = 12
                )
            } else {
                val topMatches = resolution.products.take(3)
                topMatches.forEachIndexed { idx, prod ->
                    Spacer(modifier = Modifier.height(4.dp))
                    if (idx > 0) {
                        AsciiRule(pattern = "- ")
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                    val seriesTracked = prod.seriesTitle.isNotBlank() &&
                        "SERIES:${prod.seriesTitle.trim().lowercase(Locale.US)}" in trackedKeySet
                    val firstAuthor = prod.authors.firstOrNull()?.trim().orEmpty()
                    val bookTracked = "BOOK:${prod.asin.lowercase(Locale.US)}" in trackedKeySet ||
                        "BOOK:${prod.title.trim().lowercase(Locale.US)}" in trackedKeySet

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
                            MonoText(
                                text = cleanDisplayTitle(prod.title).uppercase(),
                                color = palette.foreground,
                                fontSizeSp = 13,
                                bold = true
                            )
                            if (prod.seriesTitle.isNotBlank()) {
                                val seqPart = prod.seriesSequence?.let { " #$it" }.orEmpty()
                                AsciiFieldRow("SER", "${prod.seriesTitle}$seqPart", palette.purple, 11)
                            }
                            AsciiFieldRow(
                                "AUT",
                                "${prod.authors.joinToString(", ")} | ${prod.releaseDateIso}",
                                palette.foreground,
                                11
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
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
                                    onTrack(
                                        TrackType.SERIES,
                                        prod.seriesTitle,
                                        prod.coverUrl,
                                        "${prod.seriesAsin}|$firstAuthor"
                                    )
                                }
                            )
                        }
                        prod.authors.take(2).forEachIndexed { aIdx, authorName ->
                            val aTracked = "AUTHOR:${authorName.trim().lowercase(Locale.US)}" in trackedKeySet
                            val lbl = if (prod.authors.size > 1) {
                                val shortName = authorName.substringAfterLast(" ")
                                if (aTracked) "[x] $shortName" else "[+ $shortName]"
                            } else {
                                if (aTracked) "[x] Author" else "[+ Author]"
                            }
                            BracketButton(
                                label = lbl,
                                active = aTracked,
                                color = palette.yellow,
                                onClick = {
                                    onTrack(
                                        TrackType.AUTHOR,
                                        authorName,
                                        prod.coverUrl,
                                        if (aIdx == 0) prod.primaryAuthorAsin.ifBlank { null } else null
                                    )
                                }
                            )
                        }
                        prod.narrators.take(2).forEach { narName ->
                            val nTracked = "NARRATOR:${narName.trim().lowercase(Locale.US)}" in trackedKeySet
                            val lbl = if (prod.narrators.size > 1) {
                                val shortName = narName.substringAfterLast(" ")
                                if (nTracked) "[x] $shortName" else "[+ $shortName]"
                            } else {
                                if (nTracked) "[x] Narrator" else "[+ Narrator]"
                            }
                            BracketButton(
                                label = lbl,
                                active = nTracked,
                                color = palette.orange,
                                onClick = { onTrack(TrackType.NARRATOR, narName, prod.coverUrl, null) }
                            )
                        }
                        BracketButton(
                            label = if (bookTracked) "[x] Book" else "[+ Book]",
                            active = bookTracked,
                            color = palette.green,
                            onClick = {
                                onTrack(
                                    TrackType.BOOK,
                                    prod.title,
                                    prod.coverUrl,
                                    "${prod.asin}|$firstAuthor"
                                )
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
    }
}

@Composable
private fun BottomThumbBar(
    visibleState: State<Boolean>,
    activeTab: ActiveTab,
    activeFilter: QuickFilter,
    trackedSourceFilter: TrackedSourceFilter,
    trackedSortOrder: TrackedSortOrder,
    upcomingCount: Int,
    trackedCount: Int,
    pinnedCount: Int,
    abbCount: Int,
    readCount: Int,
    dndCount: Int,
    statusTickerText: String?,
    statusTickerIsWarn: Boolean,
    onDismissStatusTicker: () -> Unit,
    onSelectFilter: (QuickFilter) -> Unit,
    onSelectTrackedFilter: (TrackedSourceFilter) -> Unit,
    onSelectTrackedSort: (TrackedSortOrder) -> Unit,
    onSelectTab: (ActiveTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPtsPalette.current
    val density = LocalDensity.current
    val defaultOffsetPx = remember(density) { with(density) { 140.dp.toPx() } }
    var measuredBarHeightPx by remember { mutableIntStateOf(0) }
    val hideOffsetPx = if (measuredBarHeightPx > 0) measuredBarHeightPx.toFloat() else defaultOffsetPx

    val translationY by animateFloatAsState(
        targetValue = if (visibleState.value) 0f else hideOffsetPx,
        animationSpec = tween(durationMillis = 180),
        label = "bottomBarSlide"
    )

    Surface(
        color = palette.background,
        border = BorderStroke(1.dp, palette.comment.copy(alpha = 0.6f)),
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { measuredBarHeightPx = it.height }
            .graphicsLayer {
                this.translationY = translationY
            }
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (!statusTickerText.isNullOrBlank()) {
                val tickerColor = if (statusTickerIsWarn) palette.orange else palette.green
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.surfaceLine.copy(alpha = 0.35f))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MonoText(
                        text = "> $statusTickerText",
                        color = tickerColor,
                        fontSizeSp = 11,
                        bold = true,
                        modifier = Modifier.weight(1f)
                    )
                    BracketButton(
                        label = "x",
                        color = palette.secondaryText,
                        onClick = onDismissStatusTicker
                    )
                }
                AsciiRule(pattern = "-")
            }

            if (activeTab == ActiveTab.UPCOMING) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MonoText(text = "FLT:", color = palette.secondaryText, fontSizeSp = 11)
                    QuickFilter.values().forEach { filter ->
                        val chipLabel = when (filter) {
                            QuickFilter.PINNED -> "PIN:$pinnedCount"
                            QuickFilter.ABB -> "ABB:$abbCount"
                            QuickFilter.READ -> "READ:$readCount"
                            QuickFilter.DND -> "DND:$dndCount"
                            else -> filter.label
                        }
                        val chipColor = when (filter) {
                            QuickFilter.PINNED -> palette.yellow
                            QuickFilter.ABB -> palette.green
                            QuickFilter.READ -> palette.cyan
                            QuickFilter.DND -> palette.red
                            QuickFilter.RECENT_30D -> palette.orange
                            else -> palette.purple
                        }
                        AsciiInvertButton(
                            label = chipLabel,
                            active = activeFilter == filter,
                            color = chipColor,
                            onClick = { onSelectFilter(filter) }
                        )
                    }
                }
                AsciiRule(pattern = "-")
            } else if (activeTab == ActiveTab.TRACKED) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MonoText(text = "FLT:", color = palette.secondaryText, fontSizeSp = 11)
                    TrackedSourceFilter.values().forEach { tf ->
                        AsciiInvertButton(
                            label = tf.label,
                            active = trackedSourceFilter == tf,
                            color = palette.purple,
                            onClick = { onSelectTrackedFilter(tf) }
                        )
                    }
                    MonoText(text = "| SRT:", color = palette.secondaryText, fontSizeSp = 11)
                    TrackedSortOrder.values().forEach { so ->
                        AsciiInvertButton(
                            label = so.label,
                            active = trackedSortOrder == so,
                            color = palette.cyan,
                            onClick = { onSelectTrackedSort(so) }
                        )
                    }
                }
                AsciiRule(pattern = "-")
            }

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                val navCols = rememberAsciiCols(fontSizeSp = 12, bold = true)
                val fullUp = "1:UPCOMING($upcomingCount)"
                val fullTrk = "2:TRACKED($trackedCount)"
                val fullSet = "3:SET"
                val useCompactNav = (fullUp.length + fullTrk.length + fullSet.length + 10) > navCols
                val upLabel = if (useCompactNav) "1:UP($upcomingCount)" else fullUp
                val trkLabel = if (useCompactNav) "2:TRK($trackedCount)" else fullTrk
                val navFontSp = if (useCompactNav && navCols < 30) 11 else 12

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AsciiInvertButton(
                        label = upLabel,
                        active = activeTab == ActiveTab.UPCOMING,
                        color = palette.cyan,
                        fontSizeSp = navFontSp,
                        onClick = { onSelectTab(ActiveTab.UPCOMING) }
                    )
                    AsciiInvertButton(
                        label = trkLabel,
                        active = activeTab == ActiveTab.TRACKED,
                        color = palette.cyan,
                        fontSizeSp = navFontSp,
                        onClick = { onSelectTab(ActiveTab.TRACKED) }
                    )
                    AsciiInvertButton(
                        label = fullSet,
                        active = activeTab == ActiveTab.SETTINGS,
                        color = palette.cyan,
                        fontSizeSp = navFontSp,
                        onClick = { onSelectTab(ActiveTab.SETTINGS) }
                    )
                }
            }
        }
    }
}
