package com.plaintext.audible.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.plaintext.audible.data.TrackType
import com.plaintext.audible.data.TrackedItemEntity
import kotlinx.coroutines.delay

@Composable
internal fun TrackedSourceActionSheet(
    item: TrackedItemEntity,
    upcomingCount: Int,
    onFilterUpcoming: () -> Unit,
    onOpenSeriesTimeline: () -> Unit,
    onUpdateSeriesSeq: (Int) -> Unit,
    onSaveRename: (String, Boolean) -> Unit,
    onSearchAbb: () -> Unit,
    onDeleteSource: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalPtsPalette.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    var isRenaming by remember(item.id) { mutableStateOf(false) }
    var renameDraft by remember(item.id, item.queryValue) { mutableStateOf(item.queryValue) }
    var confirmingDelete by remember(item.id) { mutableStateOf(false) }

    LaunchedEffect(confirmingDelete) {
        if (confirmingDelete) {
            delay(3500L)
            confirmingDelete = false
        }
    }

    val typeAccent = when (item.type) {
        TrackType.SERIES -> palette.purple
        TrackType.AUTHOR -> palette.yellow
        TrackType.NARRATOR -> palette.orange
        TrackType.BOOK -> palette.green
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
                headerLabel = "${item.type.name} | ${item.queryValue.uppercase()}",
                borderColor = typeAccent,
                headerColor = typeAccent
            ) {
                AsciiActionRow(
                    label = "Filter Upcoming Feed ($upcomingCount)",
                    token = "[>]",
                    labelColor = palette.foreground,
                    tokenColor = palette.cyan,
                    onClick = {
                        onDismiss()
                        onFilterUpcoming()
                    }
                )

                if (item.type == TrackType.SERIES) {
                    AsciiActionRow(
                        label = "Series Reading Order",
                        token = "[#]",
                        labelColor = palette.foreground,
                        tokenColor = palette.purple,
                        onClick = {
                            onDismiss()
                            onOpenSeriesTimeline()
                        }
                    )

                    Spacer(modifier = Modifier.height(2.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(palette.surfaceLine.copy(alpha = 0.25f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MonoText(
                            text = "Last Read Sequence: #${item.lastReadSequence}",
                            color = palette.purple,
                            fontSizeSp = 12,
                            bold = true,
                            modifier = Modifier.weight(1f)
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BracketButton(
                                label = "-1",
                                color = palette.secondaryText,
                                onClick = {
                                    onUpdateSeriesSeq((item.lastReadSequence - 1).coerceAtLeast(0))
                                }
                            )
                            BracketButton(
                                label = "+1",
                                color = palette.cyan,
                                onClick = {
                                    onUpdateSeriesSeq(item.lastReadSequence + 1)
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))
                AsciiRule(pattern = "- ")
                Spacer(modifier = Modifier.height(2.dp))

                AsciiActionRow(
                    label = if (isRenaming) "Hide Rename Field" else "Rename Source",
                    token = if (isRenaming) "[-]" else "[e]",
                    labelColor = palette.foreground,
                    tokenColor = palette.cyan,
                    onClick = {
                        isRenaming = !isRenaming
                        if (isRenaming) renameDraft = item.queryValue
                    }
                )

                if (isRenaming) {
                    Spacer(modifier = Modifier.height(4.dp))
                    AsciiTextField(
                        value = renameDraft,
                        onValueChange = { renameDraft = it },
                        placeholder = "Edit ${item.type.name.lowercase()} name...",
                        imeAction = ImeAction.Done,
                        onImeAction = {
                            if (renameDraft.isNotBlank()) {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                onSaveRename(renameDraft, false)
                                onDismiss()
                            }
                        }
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)
                    ) {
                        BracketButton(
                            label = "CANCEL",
                            color = palette.secondaryText,
                            onClick = { isRenaming = false }
                        )
                        BracketButton(
                            label = "SAVE NAME",
                            color = palette.green,
                            onClick = {
                                if (renameDraft.isNotBlank()) {
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                    onSaveRename(renameDraft, false)
                                    onDismiss()
                                }
                            }
                        )
                    }
                }

                AsciiActionRow(
                    label = "Refresh Metadata & Portrait",
                    token = "[~]",
                    labelColor = palette.foreground,
                    tokenColor = palette.green,
                    onClick = {
                        onSaveRename(renameDraft.ifBlank { item.queryValue }, true)
                        onDismiss()
                    }
                )

                AsciiActionRow(
                    label = "Search on AudioBookBay",
                    token = "[>]",
                    labelColor = palette.foreground,
                    tokenColor = palette.orange,
                    onClick = {
                        onDismiss()
                        onSearchAbb()
                    }
                )

                Spacer(modifier = Modifier.height(2.dp))
                AsciiRule(pattern = "- ")
                Spacer(modifier = Modifier.height(2.dp))

                if (confirmingDelete) {
                    AsciiActionRow(
                        label = "Confirm Remove ${item.type.name}?",
                        token = "[del!]",
                        labelColor = palette.red,
                        tokenColor = palette.red,
                        hapticType = HapticFeedbackType.LongPress,
                        onClick = {
                            confirmingDelete = false
                            onDismiss()
                            onDeleteSource()
                        }
                    )
                } else {
                    AsciiActionRow(
                        label = "Remove Source",
                        token = "[!]",
                        labelColor = palette.red,
                        tokenColor = palette.red,
                        hapticType = HapticFeedbackType.LongPress,
                        onClick = { confirmingDelete = true }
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
