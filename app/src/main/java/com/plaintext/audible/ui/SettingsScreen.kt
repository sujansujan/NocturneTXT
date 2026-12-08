package com.plaintext.audible.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.plaintext.audible.BuildConfig
import com.plaintext.audible.data.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsAndBackupView(
    listState: LazyListState,
    prefs: FilterPrefs,
    syncTelemetry: SyncTelemetry,
    isSyncing: Boolean,
    isCheckingAbbBatch: Boolean,
    syncProgress: SyncProgressState,
    onRunManualAbbCheck: () -> Unit,
    onUpdatePrefs: (FilterPrefs) -> Unit,
    onPostStatus: (String, Boolean) -> Unit,
    onOpenAbout: () -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
    onExportReadMarkdown: () -> Unit,
    onExportReadCsv: () -> Unit
) {
    val palette = LocalPtsPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val abbSpinner = rememberAsciiSpinner(active = isCheckingAbbBatch)
    val audPlayBooksInstalled = remember { IntentActions.isAudPlayBooksInstalled(context) }

    var cacheStats by remember { mutableStateOf(CacheStats(0, 0L)) }
    var mirrorDraft by remember(prefs.abbMirrorUrl) { mutableStateOf(prefs.abbMirrorUrl) }

    LaunchedEffect(isSyncing) {
        cacheStats = AudibleApiClient.getCacheStats()
    }

    LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 100.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "cfg_options") {
            AsciiBox(headerLabel = "CATALOG & TRACKER OPTIONS") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    MonoText(text = "Theme", color = palette.secondaryText, fontSizeSp = 12)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ThemeMode.values().forEach { mode ->
                            AsciiRadioButton(
                                label = mode.code,
                                selected = prefs.themeMode == mode,
                                activeColor = palette.orange,
                                onClick = {
                                    onUpdatePrefs(prefs.copy(themeModeCode = mode.code))
                                    onPostStatus("THEME -> ${mode.label}", false)
                                }
                            )
                        }
                    }
                }
                AsciiRule(pattern = "- ")
                AsciiToggleRow(
                    label = "English Language Only",
                    checked = prefs.englishOnly,
                    onToggle = { onUpdatePrefs(prefs.copy(englishOnly = !prefs.englishOnly)) }
                )
                AsciiToggleRow(
                    label = "Hide Abridged Editions",
                    checked = prefs.hideAbridged,
                    onToggle = { onUpdatePrefs(prefs.copy(hideAbridged = !prefs.hideAbridged)) }
                )
                AsciiToggleRow(
                    label = "Hide Dramatized / Full-Cast",
                    checked = prefs.hideDramatized,
                    onToggle = { onUpdatePrefs(prefs.copy(hideDramatized = !prefs.hideDramatized)) }
                )
                AsciiToggleRow(
                    label = "Hide Re-Issues / Re-Releases",
                    checked = prefs.hideReissues,
                    onToggle = { onUpdatePrefs(prefs.copy(hideReissues = !prefs.hideReissues)) }
                )
                AsciiToggleRow(
                    label = "Always Show Card Actions",
                    checked = prefs.alwaysShowCardActions,
                    onToggle = { onUpdatePrefs(prefs.copy(alwaysShowCardActions = !prefs.alwaysShowCardActions)) }
                )
                AsciiToggleRow(
                    label = "Hide Cover Art (Pure Text)",
                    checked = prefs.hideCoverArt,
                    onToggle = {
                        val next = !prefs.hideCoverArt
                        onUpdatePrefs(prefs.copy(hideCoverArt = next))
                        onPostStatus(if (next) "PURE TEXT MODE: ON" else "COVER ART: ON", false)
                    }
                )
                AsciiToggleRow(
                    label = "Daily AudioBookBay Check",
                    checked = prefs.checkAbbDaily,
                    onToggle = { onUpdatePrefs(prefs.copy(checkAbbDaily = !prefs.checkAbbDaily)) }
                )
                AsciiToggleRow(
                    label = if (audPlayBooksInstalled) "Auto-send Magnets -> AudPlayBooks (Detected)"
                    else "Auto-send Magnets -> AudPlayBooks",
                    checked = prefs.autoSendToAudPlayBooks,
                    onToggle = {
                        val next = !prefs.autoSendToAudPlayBooks
                        onUpdatePrefs(prefs.copy(autoSendToAudPlayBooks = next))
                        onPostStatus(
                            if (next) "AUTO-SEND -> AUDPLAYBOOKS ON" else "AUTO-SEND -> OFF",
                            false
                        )
                    }
                )
            }
        }

        item(key = "cfg_region") {
            AsciiBox(headerLabel = "AUDIBLE STORE REGION") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AudibleMarketplace.values().forEach { mp ->
                        AsciiRadioButton(
                            label = mp.label,
                            selected = prefs.marketplace == mp,
                            activeColor = palette.cyan,
                            onClick = {
                                onUpdatePrefs(prefs.copy(marketplaceCode = mp.code))
                                onPostStatus("REGION -> ${mp.label}", false)
                            }
                        )
                    }
                }
            }
        }

        item(key = "cfg_abb_mirror") {
            AsciiBox(headerLabel = "AUDIOBOOKBAY MIRROR") {
                AsciiLeaderRow(
                    key = "Active Mirror",
                    value = AudibleApiClient.activeAbbMirrors().firstOrNull() ?: "audiobookbay.lu",
                    valueColor = palette.green,
                    fontSizeSp = 11
                )
                Spacer(modifier = Modifier.height(6.dp))
                AsciiTextField(
                    value = mirrorDraft,
                    onValueChange = { mirrorDraft = it },
                    placeholder = "Custom mirror URL (optional, e.g. https://audiobookbay.lu)",
                    imeAction = ImeAction.Done,
                    onImeAction = {
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        val normalized = AudibleApiClient.normalizeMirrorBaseUrl(mirrorDraft)
                        onUpdatePrefs(prefs.copy(abbMirrorUrl = normalized))
                        onPostStatus(
                            if (normalized.isNotBlank()) "ABB MIRROR -> $normalized" else "ABB MIRROR -> AUTO",
                            false
                        )
                    }
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)
                ) {
                    BracketButton(
                        label = "AUTO",
                        color = palette.secondaryText,
                        onClick = {
                            mirrorDraft = ""
                            onUpdatePrefs(prefs.copy(abbMirrorUrl = ""))
                            onPostStatus("ABB MIRROR -> AUTO FALLBACK", false)
                        }
                    )
                    BracketButton(
                        label = "SAVE MIRROR",
                        color = palette.cyan,
                        onClick = {
                            focusManager.clearFocus()
                            keyboardController?.hide()
                            val normalized = AudibleApiClient.normalizeMirrorBaseUrl(mirrorDraft)
                            if (mirrorDraft.isNotBlank() && normalized.isBlank()) {
                                onPostStatus("WARN: INVALID MIRROR URL", true)
                            } else {
                                onUpdatePrefs(prefs.copy(abbMirrorUrl = normalized))
                                onPostStatus(
                                    if (normalized.isNotBlank()) "ABB MIRROR -> $normalized" else "ABB MIRROR -> AUTO",
                                    false
                                )
                            }
                        }
                    )
                }
            }
        }

        item(key = "cfg_notif") {
            AsciiBox(headerLabel = "NOTIFICATION SCHEDULE (T-7d, T-0d, ABB)") {
                AsciiLeaderRow(
                    key = "Daily Alert Time",
                    value = "%02d:%02d Local".format(prefs.notifyHour, prefs.notifyMinute),
                    valueColor = palette.cyan,
                    fontSizeSp = 12
                )
                Spacer(modifier = Modifier.height(2.dp))
                MonoText(
                    text = "Tip: Mute individual alert types (Drops, Changes, ABB) in Android Notification Channels.",
                    color = palette.secondaryText,
                    fontSizeSp = 11
                )
                Spacer(modifier = Modifier.height(4.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)
                ) {
                    val shiftAlertMinutes: (Int) -> Unit = { deltaMins ->
                        val total = ((prefs.notifyHour * 60 + prefs.notifyMinute + deltaMins) % 1440 + 1440) % 1440
                        val h = total / 60
                        val m = total % 60
                        onUpdatePrefs(prefs.copy(notifyHour = h, notifyMinute = m))
                        onPostStatus("ALERT TIME -> %02d:%02d".format(h, m), false)
                    }
                    BracketButton(label = "-1h", onClick = { shiftAlertMinutes(-60) })
                    BracketButton(label = "+1h", onClick = { shiftAlertMinutes(60) })
                    BracketButton(label = "-15m", color = palette.secondaryText, onClick = { shiftAlertMinutes(-15) })
                    BracketButton(label = "+15m", color = palette.cyan, onClick = { shiftAlertMinutes(15) })
                }
            }
        }

        item(key = "cfg_cache") {
            AsciiBox(headerLabel = "METADATA, SYNC STATUS & CACHE") {
                if (isSyncing && syncProgress.total > 0) {
                    AsciiLeaderRow(
                        key = "Active Sync",
                        value = asciiProgressBar(syncProgress.done, syncProgress.total),
                        valueColor = palette.green,
                        fontSizeSp = 12
                    )
                }
                AsciiLeaderRow(
                    key = "Last Synced",
                    value = syncTelemetry.formattedTimestamp,
                    valueColor = palette.foreground,
                    fontSizeSp = 12
                )
                AsciiLeaderRow(
                    key = "Sync Telemetry",
                    value = "${syncTelemetry.lastSyncSourcesCount} src | ${syncTelemetry.statusSummary}",
                    valueColor = if (syncTelemetry.lastSyncUsedCachedFallback) palette.orange else palette.green,
                    fontSizeSp = 12
                )
                AsciiLeaderRow(
                    key = "Disk Cache",
                    value = "${cacheStats.fileCount} files (${cacheStats.formattedSize})",
                    valueColor = palette.cyan,
                    fontSizeSp = 12
                )
                AsciiLeaderRow(
                    key = "Retention Policy",
                    value = "30d / 15 MB LRU (16 MB RAM)",
                    valueColor = palette.secondaryText,
                    fontSizeSp = 11
                )
                Spacer(modifier = Modifier.height(6.dp))
                AsciiRule(pattern = "- ")
                Spacer(modifier = Modifier.height(4.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                ) {
                    BracketButton(
                        label = if (isCheckingAbbBatch) "$abbSpinner CHECKING ABB" else "CHECK ABB NOW",
                        color = palette.green,
                        onClick = onRunManualAbbCheck
                    )
                    BracketButton(
                        label = "CLEAR CACHE",
                        color = palette.red,
                        hapticType = HapticFeedbackType.LongPress,
                        onClick = {
                            scope.launch {
                                ThumbnailCache.clear()
                                cacheStats = AudibleApiClient.clearAllCaches()
                                onPostStatus("OK: DISK & MEMORY CACHE CLEARED", false)
                            }
                        }
                    )
                }
            }
        }

        item(key = "cfg_backup") {
            AsciiBox(headerLabel = "PLAIN-TEXT BACKUP & READ LOG EXPORT") {
                AsciiLeaderRow(
                    key = "Backup Format",
                    value = "Schema v9 (.json)",
                    valueColor = palette.secondaryText,
                    fontSizeSp = 11
                )
                Spacer(modifier = Modifier.height(4.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BracketButton(
                        label = "EXPORT .JSON",
                        color = palette.green,
                        onClick = onExportBackup
                    )
                    BracketButton(
                        label = "IMPORT .JSON",
                        color = palette.yellow,
                        onClick = onImportBackup
                    )
                    BracketButton(
                        label = "LOG .MD",
                        color = palette.cyan,
                        onClick = onExportReadMarkdown
                    )
                    BracketButton(
                        label = "LOG .CSV",
                        color = palette.purple,
                        onClick = onExportReadCsv
                    )
                }
            }
        }

        item(key = "cfg_about") {
            AsciiBox(headerLabel = "APPLICATION INFO") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MonoText(
                        text = "Version ${BuildConfig.VERSION_NAME}, credits & architecture",
                        color = palette.secondaryText,
                        fontSizeSp = 12,
                        modifier = Modifier.weight(1f)
                    )
                    BracketButton(
                        label = "ABOUT ->",
                        color = palette.purple,
                        onClick = onOpenAbout
                    )
                }
            }
        }
    }
}

@Composable
internal fun AboutPageView(onBack: () -> Unit) {
    val palette = LocalPtsPalette.current
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 100.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            BracketButton(
                label = "< BACK TO SETTINGS",
                color = palette.cyan,
                onClick = onBack
            )
        }

        item {
            AsciiBox(
                headerLabel = "ABOUT APPLICATION",
                borderColor = palette.purple,
                headerColor = palette.purple
            ) {
                MonoText(
                    text = "NOCTURNETXT",
                    color = palette.purple,
                    fontSizeSp = 18,
                    bold = true
                )
                MonoText(
                    text = "Version ${BuildConfig.VERSION_NAME} | Plain-Text Audiobook Release Tracker",
                    color = palette.cyan,
                    fontSizeSp = 12,
                    bold = true
                )
                Spacer(modifier = Modifier.height(8.dp))
                MonoText(
                    text = "NocturneTXT is a lean, native Android tracker for upcoming audiobook releases across Series, Authors, Narrators, and individual Books.",
                    color = palette.foreground,
                    fontSizeSp = 13
                )
            }
        }

        item {
            AsciiBox(headerLabel = "DESIGN & AESTHETIC CREDITS") {
                MonoText(
                    text = "- Layout & Typography: Inspired by PlainTextSports.com, with pure 7-bit ASCII headers (+---[ ... ]---+), column-aligned SER/AUT/NAR fields, countdown bars, dotted-leader rows, pull-to-sync, and inverse-video terminal controls.",
                    color = palette.foreground,
                    fontSizeSp = 12
                )
                Spacer(modifier = Modifier.height(4.dp))
                MonoText(
                    text = "- Color Palettes: Official Dracula Dark (#282A36) and Alucard Light (#FFFBEB) specifications with AA-compliant secondary ink and System Auto theme synchronization.",
                    color = palette.foreground,
                    fontSizeSp = 12
                )
            }
        }

        item {
            AsciiBox(headerLabel = "ENGINE & PRIVACY") {
                MonoText(
                    text = "- Zero-Bloat Native Stack: Built with Kotlin, Jetpack Compose, ViewModel, Room SQLite, WorkManager, native HttpURLConnection, and a pure-text Home Screen Widget.",
                    color = palette.foreground,
                    fontSizeSp = 12
                )
                Spacer(modifier = Modifier.height(4.dp))
                MonoText(
                    text = "- Power-User Tools: `/` filter prefixes (nar:, aut:, ser:, >20h, tba, abb, pin), Series Reading-Order Drawer, Read Log ASCII analytics + Markdown/CSV export, multi-channel notifications, and configurable ABB mirrors.",
                    color = palette.foreground,
                    fontSizeSp = 12
                )
            }
        }
    }
}
