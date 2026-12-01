package com.plaintext.audible.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.plaintext.audible.data.CatalogProduct
import com.plaintext.audible.data.ReleaseRepository
import com.plaintext.audible.data.TrackedItemEntity
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

@Composable
internal fun SeriesTimelineSheet(
    state: SeriesTimelineState,
    today: LocalDate,
    readAsins: Set<String>,
    readGroupKeys: Set<String>,
    onMarkProductRead: (CatalogProduct) -> Unit,
    onSetSeriesSeq: (TrackedItemEntity, Int) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalPtsPalette.current
    val spinner = rememberAsciiSpinner(active = state.isLoading)
    val tracked = state.trackedSeriesItem
    val lastReadSeq = tracked?.lastReadSequence ?: 0

    Box(
        contentAlignment = Alignment.BottomCenter,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .padding(horizontal = 12.dp, vertical = 12.dp)
        ) {
            AsciiBox(
                headerLabel = "SERIES TIMELINE | ${state.seriesTitle.uppercase()}",
                borderColor = palette.purple,
                headerColor = palette.purple
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val subInfo = if (tracked != null) {
                        "PROGRESS: LAST READ #$lastReadSeq | ${state.books.size} BOOK(S)"
                    } else {
                        "${state.books.size} BOOK(S) IN CATALOG"
                    }
                    MonoText(
                        text = if (state.isLoading) "[ $spinner LOADING SERIES CATALOG... ]" else subInfo,
                        color = if (state.isLoading) palette.cyan else palette.secondaryText,
                        fontSizeSp = 11,
                        bold = true,
                        modifier = Modifier.weight(1f)
                    )
                    BracketButton(
                        label = "CLOSE x",
                        color = palette.secondaryText,
                        onClick = onDismiss
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))
                AsciiRule(pattern = "- ")
                Spacer(modifier = Modifier.height(4.dp))

                if (!state.isLoading && state.books.isEmpty()) {
                    MonoText(
                        text = "No catalog entries returned for '${state.seriesTitle}'.",
                        color = palette.secondaryText,
                        fontSizeSp = 12
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                    ) {
                        items(
                            items = state.books,
                            key = { it.asin }
                        ) { prod ->
                            val seq = prod.seriesSequence
                            val gk = ReleaseRepository.computeGroupKey(prod.title, prod.authors.joinToString(", "))
                            val isExplicitlyRead = prod.asin.lowercase(Locale.US) in readAsins || gk in readGroupKeys
                            val isSeqRead = seq != null && seq <= lastReadSeq
                            val isRead = isExplicitlyRead || isSeqRead

                            val parsedDate = runCatching { LocalDate.parse(prod.releaseDateIso) }.getOrNull()
                            val daysUntil = parsedDate?.let { ChronoUnit.DAYS.between(today, it) }
                            val dateTag = when {
                                daysUntil == null -> "TBA"
                                daysUntil > 0L -> "T-${daysUntil}d"
                                daysUntil == 0L -> "TODAY"
                                else -> prod.releaseDateIso
                            }
                            val statusGlyph = if (isRead) "[x]" else if (daysUntil != null && daysUntil > 0L) "[>]" else "[ ]"
                            val statusColor = when {
                                isRead -> palette.green
                                daysUntil != null && daysUntil >= 0L -> palette.cyan
                                else -> palette.orange
                            }

                            val seqPrefix = seq?.let { "#$it " }.orEmpty()
                            val cleanTitle = cleanDisplayTitle(prod.title)
                            val durStr = if (prod.runtimeMinutes > 0) {
                                "${prod.runtimeMinutes / 60}h ${prod.runtimeMinutes % 60}m"
                            } else "TBA"

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(palette.surfaceLine.copy(alpha = 0.22f))
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    MonoText(
                                        text = "$statusGlyph $seqPrefix${cleanTitle.uppercase()}",
                                        color = if (isRead) palette.green else palette.foreground,
                                        fontSizeSp = 12,
                                        bold = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    MonoText(
                                        text = dateTag,
                                        color = statusColor,
                                        fontSizeSp = 11,
                                        bold = true
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    MonoText(
                                        text = "Runtime: $durStr | ${prod.narrators.firstOrNull() ?: "TBA"}",
                                        color = palette.secondaryText,
                                        fontSizeSp = 11,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (!isRead) {
                                        BracketButton(
                                            label = if (seq != null && tracked != null) "READ #$seq" else "READ",
                                            color = palette.green,
                                            onClick = { onMarkProductRead(prod) }
                                        )
                                    } else if (tracked != null && seq != null && seq == lastReadSeq) {
                                        BracketButton(
                                            label = "SET #${(seq - 1).coerceAtLeast(0)}",
                                            color = palette.orange,
                                            onClick = { onSetSeriesSeq(tracked, (seq - 1).coerceAtLeast(0)) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
