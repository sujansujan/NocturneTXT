package com.plaintext.audible.ui

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.plaintext.audible.data.*
import com.plaintext.audible.worker.ReleaseCheckWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

enum class ActiveTab {
    UPCOMING, TRACKED, SETTINGS
}

enum class QuickFilter(val label: String) {
    ALL("ALL"),
    PINNED("PIN"),
    SERIES("SERIES"),
    AUTHOR("AUTHOR"),
    NARRATOR("NARRATOR"),
    SOON_30D("<=30d"),
    RECENT_30D("RECENT"),
    ABB("ABB"),
    READ("READ"),
    DND("DND")
}

enum class TrackedSourceFilter(val label: String, val trackType: TrackType?) {
    ALL("ALL", null),
    SERIES("SERIES", TrackType.SERIES),
    AUTHOR("AUTHOR", TrackType.AUTHOR),
    NARRATOR("NARRATOR", TrackType.NARRATOR),
    BOOK("BOOK", TrackType.BOOK)
}

enum class TrackedSortOrder(val label: String) {
    A_TO_Z("A-Z"),
    MOST_UPCOMING("UPCOMING")
}

@Immutable
data class ReleaseCardUiModel(
    val entity: ReleaseEntity,
    val upperTitle: String,
    val headerLabel: String,
    val urgencyTone: Int, // 0 = green (OUT TODAY/ABB), 1 = orange (1..7d), 2 = cyan (8..30d), 3 = comment (>30d/TBA/past)
    val isFutureOrTba: Boolean,
    val isPastOrToday: Boolean,
    val isPinned: Boolean,
    val hasDateShift: Boolean,
    val seriesValue: String,
    val sameAuthorAndNarrator: Boolean,
    val runtimeFormatted: String,
    val publisherFormatted: String,
    val matchedSourcesFormatted: String,
    val matchedSeriesItem: TrackedItemEntity?,
    val hasSeriesGap: Boolean,
    val unreadGapBookNum: Int,
    val primaryAuthor: String
)

@Immutable
data class MonthGroupUiModel(
    val monthHeader: String,
    val cards: List<ReleaseCardUiModel>
)

@Immutable
data class TelemetryStripUiModel(
    val nextLabel: String = "NONE",
    val upcomingCount: Int = 0,
    val soon30Count: Int = 0,
    val readCount: Int = 0,
    val readHours: Int = 0
)

@Immutable
data class UpcomingFeedComputedState(
    val monthGroups: List<MonthGroupUiModel> = emptyList(),
    val tbaCards: List<ReleaseCardUiModel> = emptyList(),
    val newDiscoveryCount: Int = 0,
    val upcomingCount: Int = 0,
    val abbAvailableCount: Int = 0,
    val pinnedActiveCount: Int = 0,
    val telemetryStrip: TelemetryStripUiModel = TelemetryStripUiModel()
)

@Immutable
data class SeriesTimelineState(
    val seriesTitle: String,
    val seriesAsin: String = "",
    val pinnedAuthor: String = "",
    val trackedSeriesItem: TrackedItemEntity? = null,
    val isLoading: Boolean = true,
    val books: List<CatalogProduct> = emptyList()
)

@Immutable
data class LiveSearchUiState(
    val query: String = "",
    val isSearching: Boolean = false,
    val hasSearched: Boolean = false,
    val lastSearchedQuery: String = "",
    val results: List<CatalogProduct> = emptyList(),
    val useDirectMode: Boolean = false,
    val directType: TrackType = TrackType.SERIES,
    val directLastRead: String = "0"
)

@Immutable
data class StatusTickerState(
    val text: String? = null,
    val isWarn: Boolean = false,
    val seq: Int = 0
)

@Immutable
data class SharedImportUiState(
    val activeQuery: String? = null,
    val isResolving: Boolean = false,
    val resolution: SharedImportResolution? = null
)

class TrackerViewModel(application: Application) : AndroidViewModel(application) {
    val repo: ReleaseRepository = ReleaseRepository.get(application)

    val prefsFlow: StateFlow<FilterPrefs> = repo.prefsFlow
    val telemetryFlow: StateFlow<SyncTelemetry> = repo.telemetryFlow
    val isSyncing: StateFlow<Boolean> = repo.isSyncing
    val isCheckingAbb: StateFlow<Boolean> = repo.isCheckingAbb
    val syncProgress: StateFlow<SyncProgressState> = repo.syncProgress

    val releases: StateFlow<List<ReleaseEntity>> = repo.dao.observeReleases()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val trackedItems: StateFlow<List<TrackedItemEntity>> = repo.dao.observeTrackedItems()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val dndRules: StateFlow<List<DndRuleEntity>> = repo.dao.observeDndRules()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val readBooks: StateFlow<List<ReadBookEntity>> = repo.dao.observeReadBooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val pinnedReleases: StateFlow<List<PinnedReleaseEntity>> = repo.dao.observePinnedReleases()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _activeTab = MutableStateFlow(ActiveTab.UPCOMING)
    val activeTab: StateFlow<ActiveTab> = _activeTab.asStateFlow()

    private var lastNonHomeTab: ActiveTab? = null

    private val _activeFilter = MutableStateFlow(QuickFilter.ALL)
    val activeFilter: StateFlow<QuickFilter> = _activeFilter.asStateFlow()

    private val _trackedSourceFilter = MutableStateFlow(TrackedSourceFilter.ALL)
    val trackedSourceFilter: StateFlow<TrackedSourceFilter> = _trackedSourceFilter.asStateFlow()

    private val _trackedSortOrder = MutableStateFlow(TrackedSortOrder.A_TO_Z)
    val trackedSortOrder: StateFlow<TrackedSortOrder> = _trackedSortOrder.asStateFlow()

    private val _focusedSourceId = MutableStateFlow<Long?>(null)
    val focusedSourceItem: StateFlow<TrackedItemEntity?> = combine(_focusedSourceId, trackedItems) { id, list ->
        if (id == null) null else list.firstOrNull { it.id == id }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _localFilterOpen = MutableStateFlow(false)
    val localFilterOpen: StateFlow<Boolean> = _localFilterOpen.asStateFlow()

    private val _localFilterQuery = MutableStateFlow("")
    val localFilterQuery: StateFlow<String> = _localFilterQuery.asStateFlow()

    private val _showTbaExpanded = MutableStateFlow(false)
    val showTbaExpanded: StateFlow<Boolean> = _showTbaExpanded.asStateFlow()

    private val _showAboutPage = MutableStateFlow(false)
    val showAboutPage: StateFlow<Boolean> = _showAboutPage.asStateFlow()

    private val _showReadStats = MutableStateFlow(false)
    val showReadStats: StateFlow<Boolean> = _showReadStats.asStateFlow()

    private val _recentlyDeletedItem = MutableStateFlow<TrackedItemEntity?>(null)
    val recentlyDeletedItem: StateFlow<TrackedItemEntity?> = _recentlyDeletedItem.asStateFlow()

    private val _recentlyMarkedRead = MutableStateFlow<MarkReadOutcome?>(null)
    val recentlyMarkedRead: StateFlow<MarkReadOutcome?> = _recentlyMarkedRead.asStateFlow()

    private val _checkingAbbAsins = MutableStateFlow<Set<String>>(emptySet())
    val checkingAbbAsins: StateFlow<Set<String>> = _checkingAbbAsins.asStateFlow()

    private val _actionSheetAsin = MutableStateFlow<String?>(null)
    val actionSheetAsin: StateFlow<String?> = _actionSheetAsin.asStateFlow()

    private val _sourceSheetItemId = MutableStateFlow<Long?>(null)
    val sourceSheetItemId: StateFlow<Long?> = _sourceSheetItemId.asStateFlow()

    private val _seriesTimeline = MutableStateFlow<SeriesTimelineState?>(null)
    val seriesTimeline: StateFlow<SeriesTimelineState?> = _seriesTimeline.asStateFlow()

    private val _liveSearch = MutableStateFlow(LiveSearchUiState())
    val liveSearch: StateFlow<LiveSearchUiState> = _liveSearch.asStateFlow()

    private val _statusTicker = MutableStateFlow(StatusTickerState())
    val statusTicker: StateFlow<StatusTickerState> = _statusTicker.asStateFlow()

    private val _sharedImport = MutableStateFlow(SharedImportUiState())
    val sharedImport: StateFlow<SharedImportUiState> = _sharedImport.asStateFlow()

    private val _today = MutableStateFlow(LocalDate.now())
    val today: StateFlow<LocalDate> = _today.asStateFlow()

    private var statusClearJob: Job? = null
    private var deleteUndoJob: Job? = null
    private var readUndoJob: Job? = null

    private data class FeedFilterParams(
        val filter: QuickFilter,
        val localQuery: String,
        val focusedSource: TrackedItemEntity?,
        val today: LocalDate
    )

    private val feedFilterParams = combine(
        _activeFilter,
        _localFilterQuery,
        focusedSourceItem,
        _today
    ) { filter, q, focused, day ->
        FeedFilterParams(filter, q.trim(), focused, day)
    }

    val feedState: StateFlow<UpcomingFeedComputedState> = combine(
        releases,
        trackedItems,
        readBooks,
        pinnedReleases,
        feedFilterParams
    ) { rels, tracked, reads, pins, params ->
        computeFeedState(rels, tracked, reads, pins, params)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UpcomingFeedComputedState())

    init {
        viewModelScope.launch {
            repo.syncCatalog(forceRefresh = false)
        }
    }

    fun refreshTodayIfNeeded() {
        val now = LocalDate.now()
        if (now != _today.value) {
            _today.value = now
        }
    }

    fun postStatus(message: String, isWarn: Boolean = false) {
        val nextSeq = _statusTicker.value.seq + 1
        _statusTicker.value = StatusTickerState(text = message, isWarn = isWarn, seq = nextSeq)
        statusClearJob?.cancel()
        statusClearJob = viewModelScope.launch {
            delay(3600L)
            if (_statusTicker.value.seq == nextSeq) {
                _statusTicker.value = _statusTicker.value.copy(text = null)
            }
        }
    }

    fun dismissStatusTicker() {
        statusClearJob?.cancel()
        _statusTicker.value = _statusTicker.value.copy(text = null)
    }

    fun navigateToTab(targetTab: ActiveTab): Boolean {
        val current = _activeTab.value
        if (targetTab != current) {
            if (targetTab == ActiveTab.UPCOMING) {
                lastNonHomeTab = null
            } else if (current != ActiveTab.UPCOMING) {
                lastNonHomeTab = current
            }
            if (targetTab != ActiveTab.SETTINGS) {
                _showAboutPage.value = false
            }
            _localFilterOpen.value = false
            _localFilterQuery.value = ""
            _activeTab.value = targetTab
            return false
        } else if (targetTab == ActiveTab.SETTINGS && _showAboutPage.value) {
            _showAboutPage.value = false
            return false
        }
        return true // caller should scroll active list to top
    }

    fun shouldInterceptBack(): Boolean {
        return _seriesTimeline.value != null ||
            _sourceSheetItemId.value != null ||
            _actionSheetAsin.value != null ||
            _sharedImport.value.activeQuery != null ||
            _localFilterOpen.value ||
            _localFilterQuery.value.isNotBlank() ||
            _showAboutPage.value ||
            _focusedSourceId.value != null ||
            _activeTab.value != ActiveTab.UPCOMING ||
            _activeFilter.value != QuickFilter.ALL
    }

    fun handleBackPress() {
        when {
            _seriesTimeline.value != null -> _seriesTimeline.value = null
            _sourceSheetItemId.value != null -> _sourceSheetItemId.value = null
            _actionSheetAsin.value != null -> _actionSheetAsin.value = null
            _sharedImport.value.activeQuery != null -> _sharedImport.value = SharedImportUiState()
            _localFilterOpen.value || _localFilterQuery.value.isNotBlank() -> {
                _localFilterOpen.value = false
                _localFilterQuery.value = ""
            }
            _showAboutPage.value -> _showAboutPage.value = false
            _focusedSourceId.value != null -> {
                _focusedSourceId.value = null
                _activeTab.value = ActiveTab.TRACKED
            }
            _activeTab.value != ActiveTab.UPCOMING -> {
                val prev = lastNonHomeTab
                if (prev != null && prev != _activeTab.value) {
                    lastNonHomeTab = null
                    _activeTab.value = prev
                } else {
                    lastNonHomeTab = null
                    _activeTab.value = ActiveTab.UPCOMING
                }
            }
            _activeFilter.value != QuickFilter.ALL -> _activeFilter.value = QuickFilter.ALL
        }
    }

    fun toggleLocalFilter() {
        if (_localFilterOpen.value) {
            _localFilterOpen.value = false
            _localFilterQuery.value = ""
        } else {
            _localFilterOpen.value = true
        }
    }

    fun updateLocalFilterQuery(q: String) {
        _localFilterQuery.value = q
    }

    fun selectFilter(filter: QuickFilter) {
        _focusedSourceId.value = null
        _activeFilter.value = filter
    }

    fun selectTrackedSourceFilter(filter: TrackedSourceFilter) {
        _trackedSourceFilter.value = filter
    }

    fun selectTrackedSortOrder(order: TrackedSortOrder) {
        _trackedSortOrder.value = order
    }

    fun focusOnTrackedSource(item: TrackedItemEntity) {
        _focusedSourceId.value = item.id
        _activeFilter.value = QuickFilter.ALL
        lastNonHomeTab = ActiveTab.TRACKED
        _localFilterOpen.value = false
        _localFilterQuery.value = ""
        _activeTab.value = ActiveTab.UPCOMING
    }

    fun clearFocusedSource() {
        _focusedSourceId.value = null
    }

    fun toggleTbaExpanded() {
        _showTbaExpanded.value = !_showTbaExpanded.value
    }

    fun setShowAboutPage(show: Boolean) {
        _showAboutPage.value = show
    }

    fun toggleReadStats() {
        _showReadStats.value = !_showReadStats.value
    }

    fun openActionSheet(asin: String) {
        _actionSheetAsin.value = asin
    }

    fun closeActionSheet() {
        _actionSheetAsin.value = null
    }

    fun openSourceSheet(itemId: Long) {
        _sourceSheetItemId.value = itemId
    }

    fun closeSourceSheet() {
        _sourceSheetItemId.value = null
    }

    fun resolveSharedImport(incomingRaw: String) {
        val incoming = incomingRaw.trim()
        if (incoming.isBlank()) return
        viewModelScope.launch {
            _sharedImport.value = SharedImportUiState(
                activeQuery = incoming,
                isResolving = true,
                resolution = null
            )
            val resolved = AudibleApiClient.resolveSharedInput(incoming)
            _sharedImport.value = SharedImportUiState(
                activeQuery = incoming,
                isResolving = false,
                resolution = resolved
            )
            if (resolved.products.isEmpty()) {
                postStatus("WARN: NO CATALOG MATCH FOR SHARED LINK", isWarn = true)
            } else {
                postStatus(
                    "SHARE IMPORT: ${resolved.products.size} MATCH(ES) FOR ${resolved.extractedAsin ?: resolved.extractedQuery.uppercase()}",
                    isWarn = false
                )
            }
        }
    }

    fun closeSharedImport() {
        _sharedImport.value = SharedImportUiState()
    }

    fun triggerSync(forceRefresh: Boolean) {
        if (repo.isSyncing.value) return
        viewModelScope.launch {
            repo.syncCatalog(forceRefresh = forceRefresh)
            val latestTelemetry = repo.telemetryFlow.value
            postStatus(
                "SYNC COMPLETE (${latestTelemetry.statusSummary})",
                isWarn = latestTelemetry.lastSyncErrorCount > 0
            )
        }
    }

    fun addTracked(
        type: TrackType,
        query: String,
        lastRead: Int = 0,
        initialThumb: String = "",
        externalId: String? = null
    ) {
        viewModelScope.launch {
            val cleaned = query.trim()
            val added = repo.addTrackedItemUnique(type, cleaned, lastRead, initialThumb, externalId)
            if (added) {
                postStatus("+ TRACKED ${type.name}: ${cleaned.uppercase()}", isWarn = false)
                repo.syncCatalog(forceRefresh = false)
            } else {
                postStatus("ALREADY TRACKED: ${cleaned.uppercase()}", isWarn = true)
            }
        }
    }

    fun editTracked(item: TrackedItemEntity, newQuery: String, refreshMeta: Boolean) {
        viewModelScope.launch {
            val ok = repo.editTrackedItemAndRefresh(item, newQuery, refreshMeta)
            if (ok) {
                postStatus(
                    if (refreshMeta) "REFRESHING META: ${newQuery.trim().uppercase()}"
                    else "UPDATED ${item.type.name}: ${newQuery.trim().uppercase()}",
                    isWarn = false
                )
                repo.syncCatalog(forceRefresh = refreshMeta)
            } else {
                postStatus("WARN: INVALID OR DUPLICATE NAME", isWarn = true)
            }
        }
    }

    fun deleteTracked(item: TrackedItemEntity) {
        viewModelScope.launch {
            _recentlyDeletedItem.value = item
            deleteUndoJob?.cancel()
            deleteUndoJob = viewModelScope.launch {
                delay(5000L)
                _recentlyDeletedItem.value = null
            }
            repo.dao.deleteTrackedItem(item)
            repo.syncCatalog(forceRefresh = false)
        }
    }

    fun undoDeleteTracked(restored: TrackedItemEntity) {
        deleteUndoJob?.cancel()
        _recentlyDeletedItem.value = null
        viewModelScope.launch {
            repo.dao.insertTrackedItem(restored)
            repo.syncCatalog(forceRefresh = false)
            postStatus("RESTORED ${restored.type.name}: ${restored.queryValue.uppercase()}", isWarn = false)
        }
    }

    fun updateSeriesSequence(item: TrackedItemEntity, newSeq: Int) {
        val safeSeq = newSeq.coerceAtLeast(0)
        viewModelScope.launch {
            repo.dao.updateSeriesReadSequence(item.id, safeSeq)
            postStatus("${item.queryValue.uppercase()} LAST READ -> #$safeSeq", isWarn = false)
        }
    }

    fun clearNewDiscoveryBadges() {
        viewModelScope.launch {
            repo.dao.clearNewDiscoveryFlags()
            postStatus("OK: NEW & SHIFT BADGES CLEARED", isWarn = false)
        }
    }

    fun markReleaseRead(rel: ReleaseEntity) {
        viewModelScope.launch {
            val outcome = repo.markReleaseRead(rel)
            _recentlyMarkedRead.value = outcome
            readUndoJob?.cancel()
            readUndoJob = viewModelScope.launch {
                delay(5000L)
                _recentlyMarkedRead.value = null
            }
            postStatus("MARKED READ: ${cleanDisplayTitle(rel.title).uppercase()}", isWarn = false)
        }
    }

    fun undoMarkRead(outcome: MarkReadOutcome) {
        readUndoJob?.cancel()
        _recentlyMarkedRead.value = null
        viewModelScope.launch {
            repo.undoMarkRead(outcome)
            postStatus("UNDID READ: ${outcome.readBook.title.uppercase()}", isWarn = false)
        }
    }

    fun unmarkReadBook(book: ReadBookEntity) {
        viewModelScope.launch {
            repo.unmarkReadBook(book)
            postStatus("UNMARKED READ: ${book.title.uppercase()}", isWarn = false)
        }
    }

    fun togglePin(rel: ReleaseEntity) {
        viewModelScope.launch {
            val nowPinned = repo.togglePinRelease(rel)
            val titleUp = cleanDisplayTitle(rel.title).uppercase()
            postStatus(
                if (nowPinned) "* PINNED: $titleUp" else "UNPINNED: $titleUp",
                isWarn = false
            )
        }
    }

    fun muteBook(rel: ReleaseEntity) {
        _actionSheetAsin.value = null
        viewModelScope.launch {
            repo.muteBook(rel.asin, rel.title)
            postStatus("DND MUTED BOOK: ${cleanDisplayTitle(rel.title).uppercase()}", isWarn = true)
        }
    }

    fun muteSeries(rel: ReleaseEntity) {
        _actionSheetAsin.value = null
        viewModelScope.launch {
            repo.muteSeries(rel.seriesTitle, rel.seriesTitle, rel.seriesAsin)
            postStatus("DND MUTED SERIES: ${rel.seriesTitle.uppercase()}", isWarn = true)
        }
    }

    fun unmuteRule(rule: DndRuleEntity) {
        viewModelScope.launch {
            repo.dao.deleteDndRule(rule)
            repo.syncCatalog(forceRefresh = false)
            postStatus("UNMUTED: ${rule.displayTitle.uppercase()}", isWarn = false)
        }
    }

    fun checkSingleReleaseAbb(rel: ReleaseEntity) {
        val asin = rel.asin
        if (asin in _checkingAbbAsins.value) return
        viewModelScope.launch {
            _checkingAbbAsins.value = _checkingAbbAsins.value + asin
            val found = try {
                repo.checkSingleReleaseOnAbb(rel)
            } finally {
                _checkingAbbAsins.value = _checkingAbbAsins.value - asin
            }
            if (found) {
                postStatus("ABB VERIFIED: ${cleanDisplayTitle(rel.title).uppercase()}", isWarn = false)
            } else {
                postStatus("ABB: NOT FOUND YET", isWarn = true)
            }
        }
    }

    fun runManualAbbCheck() {
        if (repo.isCheckingAbb.value) return
        viewModelScope.launch {
            postStatus("CHECKING AUDIOBOOKBAY...", isWarn = false)
            val newlyFound = repo.runManualAbbCheck()
            postStatus(
                if (newlyFound > 0) "ABB CHECK: +$newlyFound NEWLY VERIFIED" else "ABB CHECK COMPLETE (0 NEW)",
                isWarn = false
            )
        }
    }

    // Series Reading-Order Drawer
    fun openSeriesTimeline(seriesItem: TrackedItemEntity) {
        openSeriesTimeline(
            seriesTitle = seriesItem.queryValue,
            seriesAsin = seriesItem.pinnedAsin,
            pinnedAuthor = seriesItem.pinnedAuthor,
            trackedSeriesItem = seriesItem
        )
    }

    fun openSeriesTimeline(
        seriesTitle: String,
        seriesAsin: String = "",
        pinnedAuthor: String = "",
        trackedSeriesItem: TrackedItemEntity? = null
    ) {
        if (seriesTitle.isBlank()) return
        val matchedTracked = trackedSeriesItem ?: trackedItems.value.firstOrNull { s ->
            s.type == TrackType.SERIES && (
                (seriesAsin.isNotBlank() && s.pinnedAsin.equals(seriesAsin, ignoreCase = true)) ||
                    s.queryValue.equals(seriesTitle, ignoreCase = true)
                )
        }
        _actionSheetAsin.value = null
        _seriesTimeline.value = SeriesTimelineState(
            seriesTitle = seriesTitle,
            seriesAsin = seriesAsin.ifBlank { matchedTracked?.pinnedAsin.orEmpty() },
            pinnedAuthor = pinnedAuthor.ifBlank { matchedTracked?.pinnedAuthor.orEmpty() },
            trackedSeriesItem = matchedTracked,
            isLoading = true,
            books = emptyList()
        )
        viewModelScope.launch {
            val prefs = repo.prefsFlow.value
            val books = AudibleApiClient.fetchSeriesCatalog(
                seriesTitle = seriesTitle,
                author = pinnedAuthor.ifBlank { matchedTracked?.pinnedAuthor }.orEmpty(),
                seriesAsin = seriesAsin.ifBlank { matchedTracked?.pinnedAsin }.orEmpty(),
                englishOnly = prefs.englishOnly,
                hideAbridged = prefs.hideAbridged,
                hideDramatized = prefs.hideDramatized
            )
            val current = _seriesTimeline.value
            if (current != null && current.seriesTitle.equals(seriesTitle, ignoreCase = true)) {
                _seriesTimeline.value = current.copy(isLoading = false, books = books)
            }
        }
    }

    fun closeSeriesTimeline() {
        _seriesTimeline.value = null
    }

    fun markTimelineProductRead(prod: CatalogProduct, trackedSeries: TrackedItemEntity?) {
        viewModelScope.launch {
            repo.markCatalogProductRead(prod)
            val seq = prod.seriesSequence
            if (trackedSeries != null && seq != null && seq > trackedSeries.lastReadSequence) {
                repo.dao.updateSeriesReadSequence(trackedSeries.id, seq)
                val current = _seriesTimeline.value
                if (current != null && current.trackedSeriesItem?.id == trackedSeries.id) {
                    _seriesTimeline.value = current.copy(
                        trackedSeriesItem = trackedSeries.copy(lastReadSequence = seq)
                    )
                }
            }
            postStatus("MARKED READ: ${cleanDisplayTitle(prod.title).uppercase()}", isWarn = false)
        }
    }

    fun setTimelineSeriesSequence(trackedSeries: TrackedItemEntity, seq: Int) {
        val safeSeq = seq.coerceAtLeast(0)
        viewModelScope.launch {
            repo.dao.updateSeriesReadSequence(trackedSeries.id, safeSeq)
            val current = _seriesTimeline.value
            if (current != null && current.trackedSeriesItem?.id == trackedSeries.id) {
                _seriesTimeline.value = current.copy(
                    trackedSeriesItem = trackedSeries.copy(lastReadSequence = safeSeq)
                )
            }
            postStatus("${trackedSeries.queryValue.uppercase()} LAST READ -> #$safeSeq", isWarn = false)
        }
    }

    // Live Search state helpers (persisted across rotation)
    fun updateLiveSearchQuery(q: String) {
        _liveSearch.value = _liveSearch.value.copy(
            query = q,
            hasSearched = if (q.isBlank()) false else _liveSearch.value.hasSearched
        )
    }

    fun setDirectMode(direct: Boolean) {
        _liveSearch.value = _liveSearch.value.copy(useDirectMode = direct)
    }

    fun setDirectType(type: TrackType) {
        _liveSearch.value = _liveSearch.value.copy(directType = type)
    }

    fun setDirectLastRead(digits: String) {
        _liveSearch.value = _liveSearch.value.copy(directLastRead = digits.filter { it.isDigit() })
    }

    fun clearLiveSearch() {
        _liveSearch.value = _liveSearch.value.copy(
            query = "",
            results = emptyList(),
            hasSearched = false,
            lastSearchedQuery = ""
        )
    }

    fun performLiveSearch() {
        val cur = _liveSearch.value
        val trimmed = cur.query.trim()
        if (trimmed.isBlank() || cur.isSearching) return
        viewModelScope.launch {
            _liveSearch.value = cur.copy(isSearching = true, lastSearchedQuery = trimmed)
            val results = AudibleApiClient.searchCatalog(
                titleOrSeries = trimmed,
                numResults = 15,
                maxPages = 1,
                forceRefresh = false
            )
            _liveSearch.value = _liveSearch.value.copy(
                isSearching = false,
                hasSearched = true,
                results = results
            )
        }
    }

    fun updatePrefs(updated: FilterPrefs) {
        val prev = repo.prefsFlow.value
        repo.savePrefs(updated)
        if (updated.notifyHour != prev.notifyHour || updated.notifyMinute != prev.notifyMinute) {
            ReleaseCheckWorker.scheduleDailyCheck(
                context = getApplication(),
                targetHour = updated.notifyHour,
                targetMinute = updated.notifyMinute,
                replaceExisting = true
            )
        }
        val marketplaceChanged = updated.marketplaceCode != prev.marketplaceCode
        val catalogPrefsChanged = marketplaceChanged ||
            updated.englishOnly != prev.englishOnly ||
            updated.hideAbridged != prev.hideAbridged ||
            updated.hideDramatized != prev.hideDramatized ||
            updated.hideReissues != prev.hideReissues
        if (catalogPrefsChanged) {
            viewModelScope.launch {
                repo.syncCatalog(forceRefresh = marketplaceChanged)
            }
        }
    }

    private fun computeFeedState(
        releases: List<ReleaseEntity>,
        trackedItems: List<TrackedItemEntity>,
        readBooks: List<ReadBookEntity>,
        pinnedReleases: List<PinnedReleaseEntity>,
        params: FeedFilterParams
    ): UpcomingFeedComputedState {
        val today = params.today
        val todayIso = today.toString()
        val monthFormatter = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)

        val readAsins = readBooks.map { it.asin.lowercase(Locale.US) }.toSet()
        val readGroupKeys = readBooks.mapNotNull { it.groupKey.takeIf { gk -> gk.isNotBlank() } }.toSet()
        val pinnedAsins = pinnedReleases.map { it.asin.lowercase(Locale.US) }.toSet()
        val pinnedGroupKeys = pinnedReleases.mapNotNull { it.groupKey.takeIf { gk -> gk.isNotBlank() } }.toSet()

        val unread = releases.filterNot { ReleaseRepository.isReleaseRead(it, readAsins, readGroupKeys) }

        val unreadUpcoming = unread.filter { it.releaseDateIso != "TBA" && it.releaseDateIso >= todayIso }
            .sortedBy { it.releaseDateIso }
        val nextDays = unreadUpcoming.firstOrNull()?.let { rel ->
            runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(rel.releaseDateIso)) }.getOrNull()
        }
        val nextLabel = when {
            nextDays == null -> "NONE"
            nextDays <= 0L -> "TODAY"
            else -> "T-${nextDays}d"
        }
        val soon30Count = unreadUpcoming.count { rel ->
            val d = runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(rel.releaseDateIso)) }.getOrNull()
            d != null && d in 0L..30L
        }
        val readHours = readBooks.sumOf { it.runtimeMinutes } / 60
        val abbAvailableCount = unread.count { it.abbAvailable }
        val pinnedActiveCount = unread.count { ReleaseRepository.isReleasePinned(it, pinnedAsins, pinnedGroupKeys) }

        val seriesList = trackedItems.filter { it.type == TrackType.SERIES }

        fun toUiModel(rel: ReleaseEntity): ReleaseCardUiModel {
            val parsedDate = runCatching { LocalDate.parse(rel.releaseDateIso) }.getOrNull()
            val daysUntil = parsedDate?.let { ChronoUnit.DAYS.between(today, it) }

            val isFutureOrTba = daysUntil == null || daysUntil >= 0L
            val isPastOrToday = daysUntil != null && daysUntil <= 0L
            val isPinned = ReleaseRepository.isReleasePinned(rel, pinnedAsins, pinnedGroupKeys)
            val hasDateShift = rel.previousReleaseDateIso.isNotBlank() &&
                rel.previousReleaseDateIso != rel.releaseDateIso

            val countdownPart = when {
                daysUntil == null -> "TBA"
                daysUntil == 0L -> "OUT TODAY"
                daysUntil < 0L -> "${-daysUntil}d AGO"
                daysUntil in 1L..30L -> "${asciiCountdownBar(daysUntil)} T-${daysUntil}d"
                else -> "T-${daysUntil}d"
            }
            val statusSuffix = buildString {
                if (rel.abbAvailable) append(" | ABB")
                if (rel.isReissue && isFutureOrTba) append(" | RE-ISSUE")
                if (hasDateShift && isFutureOrTba) append(" | MOVED")
                if (rel.narratorJustAnnounced && isFutureOrTba) append(" | NAR!")
                if (isEmpty() && rel.isNewDiscovery && isFutureOrTba) append(" | NEW")
            }
            val pinPrefix = if (isPinned) "* " else ""

            val urgencyTone = when {
                rel.abbAvailable || daysUntil == 0L -> 0
                daysUntil != null && daysUntil in 1L..7L -> 1
                daysUntil != null && daysUntil in 8L..30L -> 2
                else -> 3
            }

            val matchedSeries = if (rel.seriesTitle.isNotBlank()) {
                seriesList.firstOrNull { s -> ReleaseRepository.releaseMatchesTrackedItem(rel, s) }
            } else null

            val primaryAuthor = rel.authors.split(",").firstOrNull()?.trim().orEmpty()
            val seq = rel.seriesSequence
            val hasGap = matchedSeries != null && seq != null && seq > 1 && matchedSeries.lastReadSequence < (seq - 1)

            val hours = rel.runtimeMinutes / 60
            val mins = rel.runtimeMinutes % 60
            val runtimeStr = if (rel.runtimeMinutes > 0) "${hours}h ${mins}m" else "TBA"
            val pubStr = rel.publisher.ifBlank { "TBA" }
            val matchedFormatted = "[${rel.matchedTags.replace(",", "] [")}]"

            val cleanedTitle = cleanDisplayTitle(rel.title)
            val sameAuthorAndNarrator = rel.authors.trim().equals(rel.narrators.trim(), ignoreCase = true)

            return ReleaseCardUiModel(
                entity = rel,
                upperTitle = cleanedTitle.uppercase(),
                headerLabel = "$pinPrefix${rel.releaseDateIso} | $countdownPart$statusSuffix",
                urgencyTone = urgencyTone,
                isFutureOrTba = isFutureOrTba,
                isPastOrToday = isPastOrToday,
                isPinned = isPinned,
                hasDateShift = hasDateShift,
                seriesValue = if (rel.seriesTitle.isNotBlank()) {
                    "${rel.seriesTitle}${seq?.let { " #$it" }.orEmpty()}"
                } else "",
                sameAuthorAndNarrator = sameAuthorAndNarrator,
                runtimeFormatted = runtimeStr,
                publisherFormatted = pubStr,
                matchedSourcesFormatted = matchedFormatted,
                matchedSeriesItem = matchedSeries,
                hasSeriesGap = hasGap,
                unreadGapBookNum = (seq ?: 1) - 1,
                primaryAuthor = primaryAuthor
            )
        }

        val filtered = unread.filter { rel ->
            if (params.focusedSource != null) {
                if (!ReleaseRepository.releaseMatchesTrackedItem(rel, params.focusedSource)) {
                    return@filter false
                }
            }
            val isPinned = ReleaseRepository.isReleasePinned(rel, pinnedAsins, pinnedGroupKeys)
            if (params.localQuery.isNotBlank()) {
                if (!ReleaseRepository.matchesLocalFilter(rel, params.localQuery, isPinned)) {
                    return@filter false
                }
            }

            val isPastRelease = rel.releaseDateIso != "TBA" && rel.releaseDateIso < todayIso
            when (params.filter) {
                QuickFilter.PINNED -> isPinned
                QuickFilter.RECENT_30D -> isPastRelease
                QuickFilter.ABB -> rel.abbAvailable
                QuickFilter.ALL -> !isPastRelease
                QuickFilter.SERIES -> !isPastRelease && rel.matchedTags.contains("SERIES", ignoreCase = true)
                QuickFilter.AUTHOR -> !isPastRelease && rel.matchedTags.contains("AUTHOR", ignoreCase = true)
                QuickFilter.NARRATOR -> !isPastRelease && rel.matchedTags.contains("NARRATOR", ignoreCase = true)
                QuickFilter.SOON_30D -> {
                    val d = runCatching { ChronoUnit.DAYS.between(today, LocalDate.parse(rel.releaseDateIso)) }.getOrNull()
                    d != null && d in 0..30
                }
                QuickFilter.READ, QuickFilter.DND -> false
            }
        }

        val scheduledRaw = filtered.filter { it.releaseDateIso != "TBA" }
        val sortedScheduled = if (params.filter == QuickFilter.RECENT_30D || params.filter == QuickFilter.ABB) {
            scheduledRaw.sortedByDescending { it.releaseDateIso }
        } else {
            scheduledRaw.sortedBy { it.releaseDateIso }
        }

        val groups = sortedScheduled
            .map(::toUiModel)
            .groupBy { card ->
                runCatching {
                    val ym = YearMonth.from(LocalDate.parse(card.entity.releaseDateIso))
                    ym.format(monthFormatter).uppercase()
                }.getOrDefault("SCHEDULED")
            }
            .map { (monthName, list) ->
                val totalMins = list.sumOf { it.entity.runtimeMinutes }
                val runtimeBadge = if (totalMins > 0) {
                    " | ${totalMins / 60}H ${totalMins % 60}M"
                } else ""
                MonthGroupUiModel(
                    monthHeader = "$monthName (${list.size})$runtimeBadge",
                    cards = list
                )
            }

        val tbas = if (params.filter == QuickFilter.RECENT_30D || params.filter == QuickFilter.ABB) {
            emptyList()
        } else {
            filtered.filter { it.releaseDateIso == "TBA" }.map(::toUiModel)
        }

        val newlyDiscovered = unread.count { rel ->
            val hasShift = rel.previousReleaseDateIso.isNotBlank() && rel.previousReleaseDateIso != rel.releaseDateIso
            (rel.isNewDiscovery || rel.narratorJustAnnounced || hasShift) &&
                (rel.releaseDateIso == "TBA" || rel.releaseDateIso >= todayIso)
        }

        return UpcomingFeedComputedState(
            monthGroups = groups,
            tbaCards = tbas,
            newDiscoveryCount = newlyDiscovered,
            upcomingCount = unreadUpcoming.size,
            abbAvailableCount = abbAvailableCount,
            pinnedActiveCount = pinnedActiveCount,
            telemetryStrip = TelemetryStripUiModel(
                nextLabel = nextLabel,
                upcomingCount = unreadUpcoming.size,
                soon30Count = soon30Count,
                readCount = readBooks.size,
                readHours = readHours
            )
        )
    }
}
