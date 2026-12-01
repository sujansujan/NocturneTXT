package com.plaintext.audible.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.Settings
import android.util.LruCache
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.plaintext.audible.BuildConfig
import com.plaintext.audible.data.AudibleApiClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

object ThumbnailCache {
    private const val MAX_MEMORY_BYTES = 16 * 1024 * 1024 // 16 MB

    val memory = object : LruCache<String, ImageBitmap>(MAX_MEMORY_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            return (value.width * value.height * 4).coerceAtLeast(1)
        }
    }

    private val downloadSemaphore = Semaphore(4)
    private val loaderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap<String, Deferred<ImageBitmap?>>()

    fun clear() {
        memory.evictAll()
    }

    suspend fun loadOrFetch(context: Context, coverUrl: String): ImageBitmap? {
        if (coverUrl.isBlank()) return null
        memory.get(coverUrl)?.let { return it }

        val appCtx = context.applicationContext
        val deferred = inFlight.computeIfAbsent(coverUrl) { url ->
            loaderScope.async {
                try {
                    fetchInternal(appCtx, url)?.also { bmp ->
                        memory.put(url, bmp)
                    }
                } finally {
                    inFlight.remove(url)
                }
            }
        }
        return runCatching { deferred.await() }.getOrNull()
    }

    private suspend fun fetchInternal(appCtx: Context, coverUrl: String): ImageBitmap? {
        val cacheDir = File(appCtx.cacheDir, "covers").apply { mkdirs() }
        val cacheFile = File(cacheDir, AudibleApiClient.cacheKeyHash(coverUrl) + ".jpg")

        if (cacheFile.exists() && cacheFile.length() > 0) {
            val cached = runCatching {
                val bytes = cacheFile.readBytes()
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
            if (cached != null) return cached
        }

        return downloadSemaphore.withPermit {
            try {
                val conn = (URL(coverUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    setRequestProperty("User-Agent", "NocturneTXT/${BuildConfig.VERSION_NAME} (Android)")
                }
                try {
                    if (conn.responseCode in 200..299) {
                        val rawBytes = conn.inputStream.readBytes()
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
                        var sampleSize = 1
                        val minOrig = minOf(bounds.outWidth, bounds.outHeight)
                        while (minOrig > 0 && (minOrig / sampleSize) >= 360) {
                            sampleSize *= 2
                        }
                        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
                        if (decoded != null) {
                            val w = decoded.width.coerceAtLeast(1)
                            val h = decoded.height.coerceAtLeast(1)
                            val minDim = minOf(w, h)
                            val maxDim = maxOf(w, h)
                            val scale = when {
                                minDim > 180 -> minOf(180f / minDim.toFloat(), 360f / maxDim.toFloat())
                                maxDim > 360 -> 360f / maxDim.toFloat()
                                else -> 1f
                            }
                            val scaled = if (scale < 1f) {
                                val targetW = (w * scale).roundToInt().coerceAtLeast(1)
                                val targetH = (h * scale).roundToInt().coerceAtLeast(1)
                                Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                                    if (it !== decoded) decoded.recycle()
                                }
                            } else {
                                decoded
                            }
                            runCatching {
                                val out = ByteArrayOutputStream()
                                scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
                                val tmp = File(cacheDir, "${cacheFile.name}.${System.nanoTime()}.tmp")
                                tmp.writeBytes(out.toByteArray())
                                if (!tmp.renameTo(cacheFile)) {
                                    cacheFile.writeBytes(out.toByteArray())
                                    tmp.delete()
                                }
                            }
                            scaled.asImageBitmap()
                        } else null
                    } else null
                } finally {
                    conn.disconnect()
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}

val StandardThumbnailSize = 56.dp

private const val MONO_FONT_FEATURES = "liga 0, calt 0"

@Immutable
data class AsciiGridMetrics(
    val cols: Int,
    val cellWidthPx: Int
)

@Composable
fun BoxWithConstraintsScope.rememberAsciiMetrics(
    fontSizeSp: Int = 12,
    bold: Boolean = false
): AsciiGridMetrics {
    val tm = rememberTextMeasurer()
    val style = remember(fontSizeSp, bold) {
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = fontSizeSp.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            fontFeatureSettings = MONO_FONT_FEATURES
        )
    }
    val cellPx = remember(style) {
        tm.measure("M", style).size.width.coerceAtLeast(1)
    }
    val cols = (constraints.maxWidth / cellPx).coerceAtLeast(16)
    return AsciiGridMetrics(cols = cols, cellWidthPx = cellPx)
}

@Composable
fun BoxWithConstraintsScope.rememberAsciiCols(
    fontSizeSp: Int = 12,
    bold: Boolean = false
): Int = rememberAsciiMetrics(fontSizeSp, bold).cols

@Composable
fun rememberAnimationsEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) != 0f
        }.getOrDefault(true)
    }
}

@Composable
fun rememberAsciiSpinner(active: Boolean): String {
    val animate = rememberAnimationsEnabled()
    val frames = remember { arrayOf("|", "/", "-", "\\") }
    var idx by remember { mutableIntStateOf(0) }
    LaunchedEffect(active, animate) {
        if (active && animate) {
            while (true) {
                delay(120L)
                idx = (idx + 1) % frames.size
            }
        } else {
            idx = 0
        }
    }
    return if (active) frames[idx] else "*"
}

fun asciiProgressBar(done: Int, total: Int, cells: Int = 8): String {
    if (total <= 0) return "[........]"
    val ratio = (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    val filled = (ratio * cells).roundToInt().coerceIn(0, cells)
    return "[" + "#".repeat(filled) + "-".repeat(cells - filled) + "] $done/$total"
}

/**
 * Compact 6-cell ASCII countdown bar for releases within 30 days:
 * T-0d -> [######], T-15d -> [###---], T-30d -> [------]
 */
fun asciiCountdownBar(daysUntil: Long, cells: Int = 6): String {
    val clamped = daysUntil.coerceIn(0L, 30L)
    val ratio = (30L - clamped).toFloat() / 30f
    val filled = (ratio * cells).roundToInt().coerceIn(0, cells)
    return "[" + "#".repeat(filled) + "-".repeat(cells - filled) + "]"
}

/**
 * Pure-Compose ASCII pull-to-refresh wrapper:
 * `v PULL TO SYNC [###---]` -> `^ RELEASE TO SYNC [######]`
 */
@Composable
fun AsciiPullToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val palette = LocalPtsPalette.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val thresholdPx = remember(density) { with(density) { 68.dp.toPx() } }
    val spinner = rememberAsciiSpinner(active = isRefreshing)

    var pullPx by remember { mutableFloatStateOf(0f) }
    var triggeredHaptic by remember { mutableStateOf(false) }

    val connection = remember(isRefreshing, thresholdPx, onRefresh) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.Drag && pullPx > 0f && available.y < 0f) {
                    val consumed = available.y.coerceAtLeast(-pullPx)
                    pullPx = (pullPx + consumed).coerceAtLeast(0f)
                    if (pullPx < thresholdPx) triggeredHaptic = false
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (!isRefreshing && source == NestedScrollSource.Drag && available.y > 0f) {
                    val next = (pullPx + available.y * 0.55f).coerceAtMost(thresholdPx * 1.45f)
                    if (next >= thresholdPx && !triggeredHaptic) {
                        triggeredHaptic = true
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    pullPx = next
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!isRefreshing && pullPx >= thresholdPx) {
                    pullPx = 0f
                    triggeredHaptic = false
                    onRefresh()
                } else {
                    pullPx = 0f
                    triggeredHaptic = false
                }
                return Velocity.Zero
            }
        }
    }

    Column(modifier = modifier.nestedScroll(connection)) {
        if (pullPx > 8f || isRefreshing) {
            val ratio = (pullPx / thresholdPx).coerceIn(0f, 1f)
            val filled = (ratio * 6).roundToInt().coerceIn(0, 6)
            val bar = "[" + "#".repeat(filled) + "-".repeat(6 - filled) + "]"
            val label = when {
                isRefreshing -> "[ $spinner SYNCING CATALOG... ]"
                pullPx >= thresholdPx -> "^ RELEASE TO SYNC $bar"
                else -> "v PULL TO SYNC $bar"
            }
            val color = when {
                isRefreshing -> palette.green
                pullPx >= thresholdPx -> palette.cyan
                else -> palette.secondaryText
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surfaceLine.copy(alpha = 0.28f))
                    .padding(vertical = 4.dp)
            ) {
                MonoText(
                    text = label,
                    color = color,
                    fontSizeSp = 11,
                    bold = true
                )
            }
        }
        Box(modifier = Modifier.weight(1f)) {
            content()
        }
    }
}

@Composable
fun CoverThumbnail(
    coverUrl: String,
    sizeDp: Dp = StandardThumbnailSize,
    fallbackText: String = "[IMG]",
    borderColor: Color = LocalPtsPalette.current.comment,
    modifier: Modifier = Modifier
) {
    val palette = LocalPtsPalette.current
    val context = LocalContext.current
    var imageBitmap by remember(coverUrl) {
        mutableStateOf(
            if (coverUrl.isNotBlank()) ThumbnailCache.memory.get(coverUrl) else null
        )
    }
    var isLoading by remember(coverUrl) {
        mutableStateOf(coverUrl.isNotBlank() && imageBitmap == null)
    }

    if (coverUrl.isNotBlank() && imageBitmap == null) {
        LaunchedEffect(coverUrl) {
            isLoading = true
            val loaded = ThumbnailCache.loadOrFetch(context, coverUrl)
            if (loaded != null) {
                imageBitmap = loaded
            }
            isLoading = false
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(sizeDp)
            .background(palette.surfaceLine.copy(alpha = 0.35f))
            .border(1.dp, borderColor)
            .clearAndSetSemantics {}
    ) {
        val bmp = imageBitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Medium,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text(
                text = if (isLoading) "[...]" else fallbackText,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = borderColor,
                style = TextStyle(fontFeatureSettings = MONO_FONT_FEATURES)
            )
        }
    }
}

/**
 * Column-aligned 3-letter tag + value row (`SER: `, `AUT: `, `NAR: `)
 * with muted comment key and bright syntax-highlighted value.
 */
@Composable
fun AsciiFieldRow(
    tag: String,
    value: String,
    valueColor: Color = LocalPtsPalette.current.foreground,
    fontSizeSp: Int = 12,
    modifier: Modifier = Modifier
) {
    val palette = LocalPtsPalette.current
    val paddedTag = tag.uppercase().take(3).padEnd(3, ' ')
    val annotated = buildAnnotatedString {
        withStyle(SpanStyle(color = palette.secondaryText, fontWeight = FontWeight.Normal)) {
            append("$paddedTag: ")
        }
        withStyle(SpanStyle(color = valueColor, fontWeight = FontWeight.Normal)) {
            append(value)
        }
    }
    Text(
        text = annotated,
        modifier = modifier,
        fontFamily = FontFamily.Monospace,
        fontSize = fontSizeSp.sp,
        lineHeight = (fontSizeSp + 5).sp,
        style = TextStyle(fontFeatureSettings = MONO_FONT_FEATURES)
    )
}

/**
 * Full-width column-measured ASCII section banner:
 * `+=== DECEMBER 2026 (4) | 83H 53M =================+`
 */
@Composable
fun AsciiSectionHeader(
    title: String,
    color: Color = LocalPtsPalette.current.purple,
    modifier: Modifier = Modifier
) {
    val palette = LocalPtsPalette.current
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.background)
            .padding(vertical = 4.dp)
            .clearAndSetSemantics {
                heading()
                contentDescription = title
            }
    ) {
        val cols = rememberAsciiCols(fontSizeSp = 12, bold = true)
        val clean = title.uppercase().trim()
        val maxTitleLen = (cols - 10).coerceAtLeast(6)
        val displayTitle = if (clean.length > maxTitleLen) {
            clean.take((maxTitleLen - 2).coerceAtLeast(4)) + ".."
        } else {
            clean
        }
        val prefix = "+=== $displayTitle "
        val padCount = (cols - prefix.length - 1).coerceAtLeast(2)
        val line = prefix + "=".repeat(padCount) + "+"

        Text(
            text = line,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = color,
            softWrap = false,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            style = TextStyle(fontFeatureSettings = MONO_FONT_FEATURES)
        )
    }
}

/**
 * Full-width column-measured ASCII character rule (`- - - - - -`)
 * invisible to TalkBack screen readers.
 */
@Composable
fun AsciiRule(
    pattern: String = "- ",
    color: Color = LocalPtsPalette.current.comment.copy(alpha = 0.55f),
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clearAndSetSemantics {}
    ) {
        val cols = rememberAsciiCols(fontSizeSp = 11, bold = false)
        val safePattern = pattern.ifEmpty { "-" }
        val repeatTimes = (cols / safePattern.length).coerceAtLeast(1)
        val line = safePattern.repeat(repeatTimes + 1).take(cols)
        Text(
            text = line,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = color,
            softWrap = false,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            style = TextStyle(fontFeatureSettings = MONO_FONT_FEATURES)
        )
    }
}

/**
 * Column-measured dotted-leader key/value row:
 * `Runtime ................................. 24h 15m`
 */
@Composable
fun AsciiLeaderRow(
    key: String,
    value: String,
    keyColor: Color = LocalPtsPalette.current.secondaryText,
    valueColor: Color = LocalPtsPalette.current.foreground,
    fontSizeSp: Int = 12,
    boldValue: Boolean = true,
    modifier: Modifier = Modifier
) {
    val palette = LocalPtsPalette.current
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = "$key: $value" }
    ) {
        val cols = rememberAsciiCols(fontSizeSp = fontSizeSp, bold = boldValue)
        val cleanKey = key.trim()
        val cleanVal = value.trim()
        val maxValLen = (cols - cleanKey.length - 4).coerceAtLeast(6)
        val displayVal = if (cleanVal.length > maxValLen) {
            cleanVal.take((maxValLen - 2).coerceAtLeast(4)) + ".."
        } else {
            cleanVal
        }
        val dotCount = (cols - cleanKey.length - displayVal.length - 2).coerceAtLeast(2)
        val dots = ".".repeat(dotCount)

        val annotated = buildAnnotatedString {
            withStyle(SpanStyle(color = keyColor, fontWeight = FontWeight.Normal)) {
                append(cleanKey)
            }
            withStyle(SpanStyle(color = palette.comment.copy(alpha = 0.38f), fontWeight = FontWeight.Normal)) {
                append(" $dots ")
            }
            withStyle(
                SpanStyle(
                    color = valueColor,
                    fontWeight = if (boldValue) FontWeight.Bold else FontWeight.Normal
                )
            ) {
                append(displayVal)
            }
        }

        Text(
            text = annotated,
            fontFamily = FontFamily.Monospace,
            fontSize = fontSizeSp.sp,
            softWrap = false,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            style = TextStyle(
                fontFeatureSettings = MONO_FONT_FEATURES,
                lineHeight = (fontSizeSp + 5).sp
            )
        )
    }
}

/**
 * Full-width dotted-leader interactive boolean switch row for Settings:
 * `English Language Only ................... [x] on `
 */
@Composable
fun AsciiToggleRow(
    label: String,
    checked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPtsPalette.current
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val stateToken = if (checked) "[x] on " else "[ ] off"
    val stateColor = if (checked) palette.green else palette.secondaryText
    val rowBg = if (isPressed) palette.surfaceLine.copy(alpha = 0.55f) else Color.Transparent

    BoxWithConstraints(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 46.dp)
            .background(rowBg)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Checkbox,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggle()
                }
            )
            .padding(vertical = 4.dp)
            .clearAndSetSemantics {
                contentDescription = "$label, ${if (checked) "on" else "off"}"
            }
    ) {
        val cols = rememberAsciiCols(fontSizeSp = 12, bold = false)
        val cleanLabel = label.trim()
        val maxLabelLen = (cols - stateToken.length - 4).coerceAtLeast(6)
        val displayLabel = if (cleanLabel.length > maxLabelLen) {
            cleanLabel.take((maxLabelLen - 2).coerceAtLeast(4)) + ".."
        } else {
            cleanLabel
        }
        val dotCount = (cols - displayLabel.length - stateToken.length - 2).coerceAtLeast(2)
        val dots = ".".repeat(dotCount)

        val annotated = buildAnnotatedString {
            withStyle(SpanStyle(color = palette.foreground, fontWeight = FontWeight.Normal)) {
                append(displayLabel)
            }
            withStyle(SpanStyle(color = palette.comment.copy(alpha = 0.38f), fontWeight = FontWeight.Normal)) {
                append(" $dots ")
            }
            withStyle(SpanStyle(color = stateColor, fontWeight = FontWeight.Bold)) {
                append(stateToken)
            }
        }

        Text(
            text = annotated,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            softWrap = false,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            style = TextStyle(fontFeatureSettings = MONO_FONT_FEATURES)
        )
    }
}

/**
 * Full-width dotted-leader interactive action row for ASCII command sheets:
 * `Follow Series: The Last Horizon .......... [+]`
 */
@Composable
fun AsciiActionRow(
    label: String,
    token: String = "[>]",
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    labelColor: Color = LocalPtsPalette.current.foreground,
    tokenColor: Color = LocalPtsPalette.current.cyan,
    enabled: Boolean = true,
    hapticType: HapticFeedbackType? = HapticFeedbackType.TextHandleMove
) {
    val palette = LocalPtsPalette.current
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val rowBg = if (enabled && isPressed) palette.surfaceLine.copy(alpha = 0.55f) else Color.Transparent

    BoxWithConstraints(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 46.dp)
            .background(rowBg)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = {
                    if (hapticType != null) {
                        haptic.performHapticFeedback(hapticType)
                    }
                    onClick()
                }
            )
            .padding(vertical = 4.dp)
            .clearAndSetSemantics { contentDescription = label }
    ) {
        val cols = rememberAsciiCols(fontSizeSp = 12, bold = false)
        val cleanLabel = label.trim()
        val cleanToken = token.trim()
        val maxLabelLen = (cols - cleanToken.length - 4).coerceAtLeast(6)
        val displayLabel = if (cleanLabel.length > maxLabelLen) {
            cleanLabel.take((maxLabelLen - 2).coerceAtLeast(4)) + ".."
        } else {
            cleanLabel
        }
        val dotCount = (cols - displayLabel.length - cleanToken.length - 2).coerceAtLeast(2)
        val dots = ".".repeat(dotCount)

        val annotated = buildAnnotatedString {
            withStyle(
                SpanStyle(
                    color = if (enabled) labelColor else palette.secondaryText,
                    fontWeight = FontWeight.Normal
                )
            ) {
                append(displayLabel)
            }
            withStyle(SpanStyle(color = palette.comment.copy(alpha = 0.38f), fontWeight = FontWeight.Normal)) {
                append(" $dots ")
            }
            withStyle(SpanStyle(color = tokenColor, fontWeight = FontWeight.Bold)) {
                append(cleanToken)
            }
        }

        Text(
            text = annotated,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            softWrap = false,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            style = TextStyle(fontFeatureSettings = MONO_FONT_FEATURES)
        )
    }
}

/**
 * Interactive ASCII Radio Option (`(*) LABEL` / `( ) LABEL`) with inverse press state.
 */
@Composable
fun AsciiRadioButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    activeColor: Color = LocalPtsPalette.current.cyan
) {
    val palette = LocalPtsPalette.current
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val ink = if (selected) activeColor else palette.secondaryText
    val prefix = if (selected) "(*)" else "( )"
    val text = "$prefix $label"

    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .defaultMinSize(minHeight = 42.dp)
            .background(if (isPressed) ink else Color.Transparent)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.RadioButton,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                }
            )
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .clearAndSetSemantics {
                contentDescription = "$label, ${if (selected) "selected" else "not selected"}"
            }
    ) {
        Text(
            text = text,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (isPressed) palette.background else ink,
            style = TextStyle(fontFeatureSettings = MONO_FONT_FEATURES)
        )
    }
}

/**
 * Inverted-video active pill/tab control for BottomThumbBar filters & numbered navigation tabs.
 */
@Composable
fun AsciiInvertButton(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = LocalPtsPalette.current.purple,
    fontSizeSp: Int = 12,
    hapticType: HapticFeedbackType? = HapticFeedbackType.TextHandleMove
) {
    val palette = LocalPtsPalette.current
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val inverted = active || isPressed
    val bgColor = if (inverted) color else Color.Transparent
    val fgColor = if (inverted) palette.background else color

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minHeight = 40.dp)
            .background(bgColor)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = {
                    if (hapticType != null) {
                        haptic.performHapticFeedback(hapticType)
                    }
                    onClick()
                }
            )
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .clearAndSetSemantics {
                contentDescription = "$label${if (active) ", active" else ""}"
            }
    ) {
        Text(
            text = if (active) " $label " else "[$label]",
            fontFamily = FontFamily.Monospace,
            fontSize = fontSizeSp.sp,
            fontWeight = if (inverted) FontWeight.Bold else FontWeight.Medium,
            color = fgColor,
            softWrap = false,
            style = TextStyle(fontFeatureSettings = MONO_FONT_FEATURES)
        )
    }
}

@Composable
fun AsciiTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    imeAction: ImeAction = ImeAction.Done,
    onImeAction: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val palette = LocalPtsPalette.current
    val haptic = LocalHapticFeedback.current
    var isFocused by remember { mutableStateOf(false) }
    val borderColor = if (isFocused) palette.cyan else palette.comment

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 44.dp)
            .background(palette.surfaceLine.copy(alpha = 0.25f))
            .border(1.dp, borderColor)
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        Text(
            text = "> ",
            fontFamily = FontFamily.Monospace,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = if (isFocused) palette.cyan else palette.secondaryText,
            style = TextStyle(fontFeatureSettings = MONO_FONT_FEATURES),
            modifier = Modifier.clearAndSetSemantics {}
        )
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty() && placeholder.isNotEmpty()) {
                Text(
                    text = placeholder,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    color = palette.secondaryText.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(fontFeatureSettings = MONO_FONT_FEATURES)
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = imeAction),
                keyboardActions = KeyboardActions(
                    onSearch = { onImeAction() },
                    onDone = { onImeAction() }
                ),
                textStyle = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp,
                    color = palette.foreground,
                    fontFeatureSettings = MONO_FONT_FEATURES
                ),
                cursorBrush = SolidColor(palette.cyan),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { isFocused = it.isFocused }
            )
        }
        if (value.isNotEmpty()) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "[x]",
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = palette.secondaryText,
                style = TextStyle(fontFeatureSettings = MONO_FONT_FEATURES),
                modifier = Modifier
                    .clickable(
                        role = Role.Button,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onValueChange("")
                        }
                    )
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .clearAndSetSemantics { contentDescription = "Clear input" }
            )
        }
    }
}

/**
 * Single-frame ASCII box (`+---[ HEADER ]---+` top border, crisp aligned vertical side rails,
 * and `+----------------+` bottom border) with clean screen-reader semantics.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AsciiBox(
    modifier: Modifier = Modifier,
    headerLabel: String? = null,
    trailingHeaderBadge: String? = null,
    borderColor: Color = LocalPtsPalette.current.comment,
    headerColor: Color = LocalPtsPalette.current.purple,
    animateSizeChange: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = LocalPtsPalette.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val animationsEnabled = rememberAnimationsEnabled()
    val clickableModifier = when {
        onLongClick != null -> modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { onClick?.invoke() },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                }
            )
        onClick != null -> modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
        else -> modifier.fillMaxWidth()
    }

    BoxWithConstraints(
        modifier = clickableModifier.background(palette.background)
    ) {
        val metrics = rememberAsciiMetrics(fontSizeSp = 12, bold = true)
        val cols = metrics.cols
        val cellPx = metrics.cellWidthPx

        val plainLine = remember(cols) {
            "+" + "-".repeat((cols - 2).coerceAtLeast(2)) + "+"
        }

        val leftRailX = cellPx * 0.5f
        val rightRailX = (cols - 0.5f) * cellPx

        Column(modifier = Modifier.fillMaxWidth()) {
            if (!headerLabel.isNullOrBlank()) {
                val cleanHeader = headerLabel.trim()
                val badgeToken = trailingHeaderBadge?.trim()?.takeIf { it.isNotEmpty() }?.let { "[$it]" }
                val suffixLen = if (badgeToken != null) badgeToken.length + 2 else 1
                val maxHeaderLen = (cols - 10 - suffixLen).coerceAtLeast(6)
                val displayHeader = if (cleanHeader.length > maxHeaderLen) {
                    cleanHeader.take((maxHeaderLen - 2).coerceAtLeast(4)) + ".."
                } else {
                    cleanHeader
                }
                val bracketTitle = "[ $displayHeader ]"
                val dashRightCount = (cols - 4 - bracketTitle.length - suffixLen).coerceAtLeast(2)
                val annotatedTop = buildAnnotatedString {
                    withStyle(SpanStyle(color = borderColor, fontWeight = FontWeight.Bold)) {
                        append("+---")
                    }
                    withStyle(SpanStyle(color = headerColor, fontWeight = FontWeight.Bold)) {
                        append(bracketTitle)
                    }
                    withStyle(SpanStyle(color = borderColor, fontWeight = FontWeight.Bold)) {
                        append("-".repeat(dashRightCount))
                    }
                    if (badgeToken != null) {
                        withStyle(SpanStyle(color = palette.secondaryText, fontWeight = FontWeight.Bold)) {
                            append(badgeToken)
                        }
                        withStyle(SpanStyle(color = borderColor, fontWeight = FontWeight.Bold)) {
                            append("-+")
                        }
                    } else {
                        withStyle(SpanStyle(color = borderColor, fontWeight = FontWeight.Bold)) {
                            append("+")
                        }
                    }
                }
                Text(
                    text = annotatedTop,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    softWrap = false,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                    style = TextStyle(
                        fontFeatureSettings = MONO_FONT_FEATURES,
                        lineHeight = 14.sp
                    ),
                    modifier = Modifier.clearAndSetSemantics {
                        contentDescription = cleanHeader
                    }
                )
            } else {
                Text(
                    text = plainLine,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = borderColor,
                    softWrap = false,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                    style = TextStyle(
                        fontFeatureSettings = MONO_FONT_FEATURES,
                        lineHeight = 14.sp
                    ),
                    modifier = Modifier.clearAndSetSemantics {}
                )
            }

            val bodyModifier = Modifier
                .fillMaxWidth()
                .then(
                    if (animateSizeChange && animationsEnabled) {
                        Modifier.animateContentSize(animationSpec = tween(durationMillis = 140))
                    } else {
                        Modifier
                    }
                )
                .drawBehind {
                    val strokePx = with(density) { 1.25.dp.toPx() }
                    val rx = rightRailX.coerceAtMost(size.width - strokePx)
                    drawLine(
                        color = borderColor,
                        start = Offset(leftRailX, 0f),
                        end = Offset(leftRailX, size.height),
                        strokeWidth = strokePx
                    )
                    drawLine(
                        color = borderColor,
                        start = Offset(rx, 0f),
                        end = Offset(rx, size.height),
                        strokeWidth = strokePx
                    )
                }
                .padding(horizontal = 12.dp, vertical = 6.dp)

            Column(
                modifier = bodyModifier,
                content = content
            )

            Text(
                text = plainLine,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = borderColor,
                softWrap = false,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                style = TextStyle(
                    fontFeatureSettings = MONO_FONT_FEATURES,
                    lineHeight = 14.sp
                ),
                modifier = Modifier.clearAndSetSemantics {}
            )
        }
    }
}

/**
 * Interactive ASCII bracket button with inverse-video press feedback (`bg = ink, fg = bg`).
 */
@Composable
fun BracketButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = LocalPtsPalette.current.cyan,
    active: Boolean = false,
    hapticType: HapticFeedbackType? = HapticFeedbackType.TextHandleMove
) {
    val palette = LocalPtsPalette.current
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val ink = if (active) palette.green else color
    val text = when {
        label.startsWith("[x]") || label.startsWith("[+") || label.startsWith("[ ]") -> label
        active -> "[x] $label"
        else -> "[ $label ]"
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = 42.dp, minHeight = 42.dp)
            .background(if (isPressed) ink else Color.Transparent)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = {
                    if (hapticType != null) {
                        haptic.performHapticFeedback(hapticType)
                    }
                    onClick()
                }
            )
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .clearAndSetSemantics { contentDescription = label }
    ) {
        Text(
            text = text,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            fontWeight = if (active || isPressed) FontWeight.Bold else FontWeight.Medium,
            color = if (isPressed) palette.background else ink,
            style = TextStyle(fontFeatureSettings = MONO_FONT_FEATURES)
        )
    }
}

@Composable
fun MonoText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LocalPtsPalette.current.foreground,
    fontSizeSp: Int = 14,
    bold: Boolean = false
) {
    Text(
        text = text,
        modifier = modifier,
        fontFamily = FontFamily.Monospace,
        fontSize = fontSizeSp.sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        color = color,
        lineHeight = (fontSizeSp + 5).sp,
        style = TextStyle(fontFeatureSettings = MONO_FONT_FEATURES)
    )
}
