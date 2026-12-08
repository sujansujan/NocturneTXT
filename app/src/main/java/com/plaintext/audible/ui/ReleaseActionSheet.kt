package com.plaintext.audible.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.dp
import com.plaintext.audible.data.*

@Composable
internal fun ReleaseActionSheet(
    rel: ReleaseEntity,
    trackedItems: List<TrackedItemEntity>,
    pinnedAsins: Set<String>,
    pinnedGroupKeys: Set<String>,
    onTogglePin: () -> Unit,
    onQuickTrack: (TrackType, String, String, String?) -> Unit,
    onOpenSeriesTimeline: () -> Unit,
    onSendToAudPlayBooks: (() -> Unit)? = null,
    onOpenOrCopyMagnet: () -> Unit,
    onCopyRelease: () -> Unit,
    onExportCalendar: () -> Unit,
    onMuteBook: () -> Unit,
    onMuteSeries: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalPtsPalette.current
    val cleanedTitle = remember(rel.title) { cleanDisplayTitle(rel.title).uppercase() }
    val isPinned = remember(rel, pinnedAsins, pinnedGroupKeys) {
        ReleaseRepository.isReleasePinned(rel, pinnedAsins, pinnedGroupKeys)
    }

    val allAuthors = remember(rel.authors) {
        rel.authors.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.equals("Unknown Author", ignoreCase = true) }
            .distinct()
    }
    val primaryAuthor = allAuthors.firstOrNull().orEmpty()

    val allNarrators = remember(rel.narrators) {
        rel.narrators.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.equals("TBA", ignoreCase = true) }
            .distinct()
    }

    val isSeriesTracked = remember(rel, trackedItems) {
        rel.seriesTitle.isNotBlank() && trackedItems.any { s ->
            s.type == TrackType.SERIES && ReleaseRepository.releaseMatchesTrackedItem(rel, s)
        }
    }

    Box(
        contentAlignment = Alignment.BottomCenter,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.68f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .padding(horizontal = 12.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState())
        ) {
            AsciiBox(
                headerLabel = cleanedTitle,
                borderColor = palette.cyan,
                headerColor = palette.cyan
            ) {
                AsciiToggleRow(
                    label = "Pin Release",
                    checked = isPinned,
                    onToggle = onTogglePin
                )

                if (rel.seriesTitle.isNotBlank()) {
                    AsciiActionRow(
                        label = "Series Reading Order",
                        token = "[#]",
                        labelColor = palette.foreground,
                        tokenColor = palette.purple,
                        onClick = onOpenSeriesTimeline
                    )
                    AsciiActionRow(
                        label = "Follow Series: ${rel.seriesTitle}",
                        token = if (isSeriesTracked) "[x]" else "[+]",
                        labelColor = palette.foreground,
                        tokenColor = if (isSeriesTracked) palette.green else palette.purple,
                        enabled = !isSeriesTracked,
                        onClick = {
                            val ext = "${rel.seriesAsin}|$primaryAuthor"
                            onQuickTrack(TrackType.SERIES, rel.seriesTitle, rel.coverUrl, ext)
                        }
                    )
                }

                // Expose ALL authors (including co-authors)
                allAuthors.forEach { authorName ->
                    val isTracked = remember(authorName, trackedItems) {
                        trackedItems.any { a ->
                            a.type == TrackType.AUTHOR && AudibleApiClient.isExactAuthorNameMatch(a.queryValue, authorName)
                        }
                    }
                    AsciiActionRow(
                        label = "Follow Author: $authorName",
                        token = if (isTracked) "[x]" else "[+]",
                        labelColor = palette.foreground,
                        tokenColor = if (isTracked) palette.green else palette.yellow,
                        enabled = !isTracked,
                        onClick = {
                            onQuickTrack(TrackType.AUTHOR, authorName, rel.coverUrl, null)
                        }
                    )
                }

                // Expose ALL narrators (including dual/multi-cast narrators)
                allNarrators.forEach { narratorName ->
                    val isTracked = remember(narratorName, trackedItems) {
                        trackedItems.any { n ->
                            n.type == TrackType.NARRATOR && AudibleApiClient.isExactAuthorNameMatch(n.queryValue, narratorName)
                        }
                    }
                    AsciiActionRow(
                        label = "Follow Narrator: $narratorName",
                        token = if (isTracked) "[x]" else "[+]",
                        labelColor = palette.foreground,
                        tokenColor = if (isTracked) palette.green else palette.orange,
                        enabled = !isTracked,
                        onClick = {
                            onQuickTrack(TrackType.NARRATOR, narratorName, rel.coverUrl, null)
                        }
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))
                AsciiRule(pattern = "- ")
                Spacer(modifier = Modifier.height(2.dp))

                if (rel.abbMagnetUri.startsWith("magnet:")) {
                    if (onSendToAudPlayBooks != null) {
                        AsciiActionRow(
                            label = "Send to AudPlayBooks",
                            token = "[>]",
                            labelColor = palette.purple,
                            tokenColor = palette.purple,
                            onClick = onSendToAudPlayBooks
                        )
                    }
                    AsciiActionRow(
                        label = "Open / Copy ABB Magnet",
                        token = "[>]",
                        labelColor = palette.green,
                        tokenColor = palette.green,
                        onClick = onOpenOrCopyMagnet
                    )
                }

                AsciiActionRow(
                    label = "Copy Release Details",
                    token = "[>]",
                    labelColor = palette.foreground,
                    tokenColor = palette.cyan,
                    onClick = onCopyRelease
                )

                if (rel.releaseDateIso != "TBA") {
                    AsciiActionRow(
                        label = "Export to Calendar",
                        token = "[>]",
                        labelColor = palette.foreground,
                        tokenColor = palette.yellow,
                        onClick = onExportCalendar
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))
                AsciiRule(pattern = "- ")
                Spacer(modifier = Modifier.height(2.dp))

                AsciiActionRow(
                    label = "Mute Book (DND)",
                    token = "[!]",
                    labelColor = palette.red,
                    tokenColor = palette.red,
                    hapticType = HapticFeedbackType.LongPress,
                    onClick = onMuteBook
                )

                if (rel.seriesTitle.isNotBlank()) {
                    AsciiActionRow(
                        label = "Mute Series (DND)",
                        token = "[!]",
                        labelColor = palette.red,
                        tokenColor = palette.red,
                        hapticType = HapticFeedbackType.LongPress,
                        onClick = onMuteSeries
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))
                AsciiRule(pattern = "- ")
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    BracketButton(
                        label = "CLOSE x",
                        color = palette.secondaryText,
                        onClick = onDismiss
                    )
                }
            }
        }
    }
}
