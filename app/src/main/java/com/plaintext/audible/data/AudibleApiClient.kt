package com.plaintext.audible.data

import android.util.LruCache
import androidx.compose.runtime.Immutable
import androidx.core.text.HtmlCompat
import com.plaintext.audible.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream

@Immutable
data class CatalogProduct(
    val asin: String,
    val title: String,
    val subtitle: String,
    val authors: List<String>,
    val primaryAuthorAsin: String,
    val narrators: List<String>,
    val seriesTitle: String,
    val seriesAsin: String,
    val seriesSequence: Int?,
    val releaseDateIso: String,
    val language: String,
    val formatType: String,
    val contentDeliveryType: String,
    val contentType: String,
    val coverUrl: String,
    val synopsis: String,
    val runtimeMinutes: Int,
    val publisher: String
)

@Immutable
data class AbbMatchResult(
    val available: Boolean,
    val postUrl: String = "",
    val magnetUri: String = ""
)

@Immutable
data class SharedImportResolution(
    val rawSharedText: String,
    val extractedAsin: String?,
    val extractedQuery: String,
    val products: List<CatalogProduct>
)

@Immutable
data class CacheStats(
    val fileCount: Int,
    val totalBytes: Long
) {
    val formattedSize: String
        get() {
            val kb = totalBytes / 1024.0
            return if (kb >= 1024.0) {
                "%.2f MB".format(kb / 1024.0)
            } else {
                "%.0f KB".format(kb.coerceAtLeast(0.0))
            }
        }
}

class SyncMetricsCollector {
    val networkErrorCount = AtomicInteger(0)
    val usedStaleCacheCount = AtomicInteger(0)
}

object AudibleApiClient {
    private const val RESPONSE_GROUPS =
        "contributors,product_attrs,product_desc,product_extended_attrs,series,relationships,media"
    private const val IMAGE_SIZES = "252,500"
    private const val DISK_CACHE_TTL_MS = 12L * 60L * 60L * 1000L
    private const val PRUNE_MAX_AGE_MS = 30L * 24L * 60L * 60L * 1000L
    private const val PRUNE_MAX_BYTES = 15L * 1024L * 1024L
    private const val CACHE_DIR_PREFIX = "audible_catalog_json"
    private const val CACHE_DIR_NAME = "audible_catalog_json_v26"

    @Volatile
    var activeMarketplace: AudibleMarketplace = AudibleMarketplace.US

    private val ABB_MIRRORS = listOf(
        "https://audiobookbay.lu",
        "https://audiobookbay.is",
        "https://audiobookbay.fi",
        "https://theaudiobookbay.se"
    )

    @Volatile
    var customAbbMirror: String = ""

    @Volatile
    var lastWorkingAbbMirror: String = ABB_MIRRORS.first()

    fun normalizeMirrorBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isBlank()) return ""
        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
        return runCatching {
            val u = URL(withScheme)
            if (u.host.isNullOrBlank()) "" else "${u.protocol}://${u.host}${if (u.port > 0) ":${u.port}" else ""}"
        }.getOrDefault("")
    }

    fun activeAbbMirrors(): List<String> {
        val ordered = linkedSetOf<String>()
        val custom = normalizeMirrorBaseUrl(customAbbMirror)
        if (custom.isNotBlank()) ordered.add(custom)
        val lastGood = normalizeMirrorBaseUrl(lastWorkingAbbMirror)
        if (lastGood.isNotBlank()) ordered.add(lastGood)
        ordered.addAll(ABB_MIRRORS)
        return ordered.toList()
    }

    fun resolveAbbSearchUrl(query: String): String {
        val base = activeAbbMirrors().firstOrNull() ?: ABB_MIRRORS.first()
        val encoded = URLEncoder.encode(query.trim().lowercase(Locale.US), "UTF-8")
        return "$base/?s=$encoded&cat=undefined%2Cundefined"
    }

    private fun catalogBaseUrl(marketplace: AudibleMarketplace = activeMarketplace): String =
        "https://api.${marketplace.domain}/1.0/catalog/products"

    private fun audnexRegion(marketplace: AudibleMarketplace = activeMarketplace): String =
        marketplace.code.lowercase(Locale.US)

    fun cacheKeyHash(input: String): String {
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.UTF_8))
            buildString(16) {
                for (i in 0 until 8) {
                    val b = digest[i].toInt() and 0xFF
                    append("0123456789abcdef"[b ushr 4])
                    append("0123456789abcdef"[b and 0x0F])
                }
            }
        }.getOrElse { input.hashCode().toUInt().toString(16) }
    }

    private val STOP_WORDS = setOf(
        "the", "and", "with", "for", "from", "into", "that", "this", "who", "what",
        "when", "where", "why", "how", "book", "volume", "vol", "part", "series", "novel", "audiobook"
    )

    private val abbPostedDateFormatter: DateTimeFormatter = DateTimeFormatterBuilder()
        .parseCaseInsensitive()
        .appendPattern("d MMM yyyy")
        .toFormatter(Locale.US)

    private val memoryCache by lazy { object : LruCache<String, List<CatalogProduct>>(140) {} }
    private val personPortraitCache by lazy { object : LruCache<String, String>(160) {} }

    private val roleSuffixRegex = Regex(
        "(\\s*[-–—,/]\\s*(translator|translated by|editor|edited by|foreword|foreword by|afterword|introduction|adapter|adapted by|illustrator|compiler|narrator|author|contributor))+\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val roleParenRegex = Regex(
        "\\s*\\((translator|translated by|editor|edited by|foreword|afterword|introduction|adapter|illustrator|compiler)\\)\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val secondaryContributorRoleRegex = Regex(
        "\\b(translator|translated by|editor|edited by|foreword|afterword|introduction|illustrator|adapter)\\b",
        RegexOption.IGNORE_CASE
    )

    private val audiblePathAsinRegex = Regex(
        "/(?:pd|series|author|dp|gp/product)/(?:[^/?#\\s]+/)?([A-Z0-9]{10})\\b",
        RegexOption.IGNORE_CASE
    )
    private val standaloneAsinRegex = Regex("\\b(B[0-9A-Z]{9}|[0-9]{9}[0-9X])\\b")
    private val audibleSlugRegex = Regex(
        "/(?:pd|series|author)/([^/?#\\s]+?)(?:/[A-Z0-9]{10}|[?#]|$)",
        RegexOption.IGNORE_CASE
    )

    @Volatile
    private var rootCacheDir: File? = null
    @Volatile
    private var diskCacheDir: File? = null

    fun initCache(baseCacheDir: File) {
        rootCacheDir = baseCacheDir
        diskCacheDir = File(baseCacheDir, CACHE_DIR_NAME).apply { mkdirs() }
        runCatching {
            baseCacheDir.listFiles()?.forEach { f ->
                if (f.isDirectory && f.name.startsWith(CACHE_DIR_PREFIX) && f.name != CACHE_DIR_NAME) {
                    f.deleteRecursively()
                }
            }
        }
    }

    private fun writeTextAtomic(targetFile: File, content: String) {
        runCatching {
            val tmp = File(targetFile.parentFile, "${targetFile.name}.${System.nanoTime()}.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(targetFile)) {
                targetFile.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    /**
     * Strict person-name matcher that normalizes punctuation and spacing
     * (e.g., "C. Mantis" matches "C Mantis" or "C. Mantis", never "Mantis" or "C. M. Mantis").
     */
    fun isExactAuthorNameMatch(candidateName: String, targetName: String): Boolean {
        val c = cleanContributorName(candidateName)
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
        val t = cleanContributorName(targetName)
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
        if (c.isBlank() || t.isBlank()) return false
        return c == t
    }

    fun extractSharedAsinOrQuery(sharedText: String): Pair<String?, String> {
        val trimmed = sharedText.trim()
        if (trimmed.isBlank()) return null to ""

        val pathAsin = audiblePathAsinRegex.find(trimmed)?.groupValues?.getOrNull(1)?.uppercase(Locale.US)
        val rawAsin = pathAsin ?: standaloneAsinRegex.find(trimmed)?.groupValues?.getOrNull(1)?.uppercase(Locale.US)

        val urlSlug = audibleSlugRegex.find(trimmed)?.groupValues?.getOrNull(1)?.let { slug ->
            runCatching { URLDecoder.decode(slug, "UTF-8") }.getOrDefault(slug)
                .replace(Regex("-(?:Audiobook|Series|Podcast)s?$", RegexOption.IGNORE_CASE), "")
                .replace('-', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
        }.orEmpty()

        val textWithoutUrls = trimmed
            .replace(Regex("https?://\\S+"), " ")
            .replace(Regex("(?i)\\b(?:listen\\s+to|check\\s+out|on\\s+audible|audible\\.com|by)\\b"), " ")
            .replace(Regex("[\"'“”‘’]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        val fallbackQuery = when {
            urlSlug.isNotBlank() && !urlSlug.matches(Regex("^[A-Z0-9]{10}$", RegexOption.IGNORE_CASE)) -> urlSlug
            textWithoutUrls.isNotBlank() -> textWithoutUrls.take(80)
            !rawAsin.isNullOrBlank() -> rawAsin
            else -> trimmed.take(80)
        }

        return rawAsin to fallbackQuery
    }

    suspend fun resolveSharedInput(sharedText: String): SharedImportResolution = withContext(Dispatchers.IO) {
        val (asin, query) = extractSharedAsinOrQuery(sharedText)
        val results = LinkedHashMap<String, CatalogProduct>()

        if (!asin.isNullOrBlank()) {
            val direct = searchCatalog(asin = asin, numResults = 5, maxPages = 1, forceRefresh = false)
            for (p in direct) {
                results.putIfAbsent(p.asin, p)
            }
        }

        if (results.isEmpty() && query.isNotBlank()) {
            val searched = searchCatalog(titleOrSeries = query, numResults = 12, maxPages = 1, forceRefresh = false)
            for (p in searched) {
                results.putIfAbsent(p.asin, p)
            }
        }

        SharedImportResolution(
            rawSharedText = sharedText.trim(),
            extractedAsin = asin,
            extractedQuery = query,
            products = results.values.toList()
        )
    }

    suspend fun pruneStaleDiskCache() = withContext(Dispatchers.IO) {
        val base = rootCacheDir ?: return@withContext
        val now = System.currentTimeMillis()
        val folders = listOf(File(base, CACHE_DIR_NAME), File(base, "covers"))
        val survivingFiles = mutableListOf<File>()

        for (folder in folders) {
            folder.listFiles()?.forEach { f ->
                if (f.isFile) {
                    if (f.name.endsWith(".tmp") || now - f.lastModified() > PRUNE_MAX_AGE_MS) {
                        runCatching { f.delete() }
                    } else {
                        survivingFiles += f
                    }
                }
            }
        }

        var totalBytes = survivingFiles.sumOf { it.length() }
        if (totalBytes > PRUNE_MAX_BYTES) {
            val sortedOldestFirst = survivingFiles.sortedBy { it.lastModified() }
            for (f in sortedOldestFirst) {
                if (totalBytes <= PRUNE_MAX_BYTES) break
                val len = f.length()
                if (runCatching { f.delete() }.getOrDefault(false)) {
                    totalBytes -= len
                }
            }
        }
    }

    fun cleanContributorName(rawName: String): String {
        return rawName
            .replace(roleParenRegex, "")
            .replace(roleSuffixRegex, "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun isSecondaryContributorRole(rawName: String): Boolean {
        return secondaryContributorRoleRegex.containsMatchIn(rawName)
    }

    fun formatCanonicalName(raw: String): String {
        val cleaned = cleanContributorName(raw)
        if (cleaned.isBlank()) return raw.trim()
        val dottedInitialsRegex = Regex("^(?:[A-Za-z]\\.){1,4}[A-Za-z]?$")
        return cleaned.split(" ").joinToString(" ") { word ->
            when {
                word.isEmpty() -> word
                dottedInitialsRegex.matches(word) -> word.uppercase(Locale.US)
                word.length <= 3 && word.all { it.isUpperCase() || it == '.' } -> word
                else -> word.lowercase(Locale.US).replaceFirstChar { ch -> ch.titlecase(Locale.US) }
            }
        }
    }

    internal fun extractAuthorVerificationTokens(allAuthors: String): List<String> {
        val tokens = mutableListOf<String>()
        for (authorPart in allAuthors.split(",")) {
            val cleaned = cleanContributorName(authorPart).lowercase(Locale.US).trim()
            if (cleaned.isBlank() || cleaned == "unknown author" || cleaned == "full cast") continue
            val words = cleaned.split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
            val surnameOrPenName = words.lastOrNull() ?: continue
            if (surnameOrPenName !in STOP_WORDS && surnameOrPenName !in tokens) {
                tokens += surnameOrPenName
            }
        }
        return tokens
    }

    internal fun parseAbbPostedDate(text: String): LocalDate? {
        val match = Regex("Posted:\\s*(\\d{1,2}\\s+[A-Za-z]{3,9}\\s+\\d{4})", RegexOption.IGNORE_CASE)
            .find(text) ?: return null
        val rawDate = match.groupValues.getOrNull(1)?.trim()?.replace(Regex("\\s+"), " ") ?: return null
        val parts = rawDate.split(" ")
        if (parts.size != 3) return null
        val normalized = "${parts[0]} ${parts[1].take(3)} ${parts[2]}"
        return runCatching { LocalDate.parse(normalized, abbPostedDateFormatter) }.getOrNull()
    }

    suspend fun checkAudioBookBayAvailability(
        bookTitle: String,
        allAuthors: String,
        releaseDateIso: String = "",
        seriesTitle: String = "",
        seriesSequence: Int? = null
    ): AbbMatchResult = withContext(Dispatchers.IO) {
        val coreTitle = bookTitle
            .substringBefore(":")
            .replace(Regex("\\(.*?\\)"), "")
            .replace(Regex("\\[.*?\\]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (coreTitle.isBlank()) return@withContext AbbMatchResult(false)

        val releaseDate = runCatching { LocalDate.parse(releaseDateIso) }.getOrNull()
        val earliestAllowedPostDate = releaseDate?.minusDays(10)

        val explicitTitleNumbers = Regex("\\b(\\d+)\\b").findAll(coreTitle)
            .map { it.groupValues[1] }
            .toSet()

        val significantTitleWords = coreTitle.lowercase(Locale.US)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 && it !in STOP_WORDS && !it.all { ch -> ch.isDigit() } }

        val cleanSeries = seriesTitle
            .replace(Regex("\\(.*?\\)"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        val significantSeriesWords = cleanSeries.lowercase(Locale.US)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 && it !in STOP_WORDS && !it.all { ch -> ch.isDigit() } }

        val authorTokens = extractAuthorVerificationTokens(allAuthors)
        val primaryAuthorFirst = allAuthors.split(",").firstOrNull()?.trim().orEmpty()
        val primaryAuthorSurname = authorTokens.firstOrNull().orEmpty()

        val candidateQueries = linkedSetOf<String>()
        if (primaryAuthorSurname.isNotBlank()) {
            candidateQueries.add("${coreTitle.lowercase(Locale.US)} $primaryAuthorSurname")
        }
        candidateQueries.add(coreTitle.lowercase(Locale.US))
        if (cleanSeries.isNotBlank() && seriesSequence != null) {
            val seriesQ = if (primaryAuthorSurname.isNotBlank()) {
                "${cleanSeries.lowercase(Locale.US)} $seriesSequence $primaryAuthorSurname"
            } else {
                "${cleanSeries.lowercase(Locale.US)} $seriesSequence"
            }
            candidateQueries.add(seriesQ)
        }

        val h2LinkRegex = Regex(
            "<h[12][^>]*>\\s*<a\\s+[^>]*href=[\"']([^\"'#?]+)[\"'][^>]*>(.*?)</a>\\s*</h[12]>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        val fallbackBookLinkRegex = Regex(
            "<a\\s+[^>]*href=[\"']((?:https?://[^\"'/]+)?/(?:audio-books|abss)/[^\"'#?]+)[\"'][^>]*>(.*?)</a>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        val infoHashRegex = Regex(
            "Info\\s*Hash\\s*:?\\s*</t[dh]>\\s*<td[^>]*>\\s*([a-fA-F0-9]{40})\\s*</td>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        val fallbackHashRegex = Regex("\\b([a-fA-F0-9]{40})\\b")

        for (mirror in activeAbbMirrors()) {
            var mirrorServedValidAbbPage = false
            for (qRaw in candidateQueries) {
                val encodedQ = URLEncoder.encode(qRaw, "UTF-8")
                val searchUrl = URL("$mirror/?s=$encodedQ")
                val searchHtml = executeGetWithRetry(
                    url = searchUrl,
                    acceptHtml = true,
                    originUrl = mirror
                ) ?: continue

                if (searchHtml.contains("postTitle", ignoreCase = true) ||
                    (searchHtml.contains("audiobookbay", ignoreCase = true) && searchHtml.contains("id=\"content\"", ignoreCase = true))
                ) {
                    mirrorServedValidAbbPage = true
                    lastWorkingAbbMirror = mirror
                }

                val linkMatches = h2LinkRegex.findAll(searchHtml).toList().ifEmpty {
                    fallbackBookLinkRegex.findAll(searchHtml).toList()
                }

                for (match in linkMatches) {
                    val rawHref = match.groupValues.getOrNull(1)?.trim().orEmpty()
                    if (rawHref.isBlank() || rawHref == "/" || rawHref.contains("/page/") || rawHref.contains("/category/")) {
                        continue
                    }

                    val rawAnchorHtml = match.groupValues.getOrNull(2).orEmpty()
                    val linkTitle = HtmlCompat.fromHtml(rawAnchorHtml, HtmlCompat.FROM_HTML_MODE_COMPACT)
                        .toString()
                        .lowercase(Locale.US)

                    val windowStart = match.range.first.coerceAtLeast(0)
                    val windowEnd = (match.range.last + 1400).coerceAtMost(searchHtml.length)
                    val postContextPlain = HtmlCompat.fromHtml(
                        searchHtml.substring(windowStart, windowEnd),
                        HtmlCompat.FROM_HTML_MODE_COMPACT
                    ).toString()
                    val postContextLower = postContextPlain.lowercase(Locale.US)

                    val wordsMatch = significantTitleWords.isNotEmpty() && significantTitleWords.all { w ->
                        Regex("\\b${Regex.escape(w)}\\b").containsMatchIn(linkTitle)
                    }

                    val numbersMatch = explicitTitleNumbers.all { num ->
                        val padded = num.padStart(2, '0')
                        Regex("\\b(?:$num|$padded)\\b").containsMatchIn(linkTitle)
                    }

                    val seriesAndSeqMatch = significantSeriesWords.isNotEmpty() && seriesSequence != null &&
                        significantSeriesWords.all { w ->
                            Regex("\\b${Regex.escape(w)}\\b").containsMatchIn(linkTitle)
                        } && run {
                            val seqStr = seriesSequence.toString()
                            val padded = seqStr.padStart(2, '0')
                            Regex("\\b(?:book\\s+|vol(?:ume)?\\s+|#)?(?:$seqStr|$padded)\\b").containsMatchIn(linkTitle)
                        }

                    val authorMatches = authorTokens.isNotEmpty() && authorTokens.any { authTok ->
                        val boundary = Regex("\\b${Regex.escape(authTok)}\\b")
                        boundary.containsMatchIn(linkTitle) || boundary.containsMatchIn(postContextLower)
                    }

                    val snippetPostedDate = parseAbbPostedDate(postContextPlain)
                    if (earliestAllowedPostDate != null && snippetPostedDate != null && snippetPostedDate.isBefore(earliestAllowedPostDate)) {
                        continue
                    }

                    if (((wordsMatch && numbersMatch) || seriesAndSeqMatch) && authorMatches) {
                        val fullPostUrl = when {
                            rawHref.startsWith("http") -> rawHref
                            rawHref.startsWith("/") -> "$mirror$rawHref"
                            else -> "$mirror/$rawHref"
                        }

                        var magnetUri = ""
                        val postHtml = executeGetWithRetry(
                            url = URL(fullPostUrl),
                            acceptHtml = true,
                            originUrl = mirror
                        )
                        if (postHtml != null) {
                            val postPlain = HtmlCompat.fromHtml(postHtml, HtmlCompat.FROM_HTML_MODE_COMPACT).toString()
                            val detailPostedDate = parseAbbPostedDate(postPlain)
                            if (earliestAllowedPostDate != null && detailPostedDate != null && detailPostedDate.isBefore(earliestAllowedPostDate)) {
                                continue
                            }

                            val hash = infoHashRegex.find(postHtml)?.groupValues?.getOrNull(1)
                                ?: fallbackHashRegex.find(postHtml)?.groupValues?.getOrNull(1)
                                ?: ""
                            if (hash.length == 40) {
                                val scrapedTrackers = extractTrackersFromAbbHtml(postHtml)
                                magnetUri = buildMagnetUri(
                                    hash = hash,
                                    displayName = "$coreTitle - $primaryAuthorFirst",
                                    scrapedTrackers = scrapedTrackers,
                                )
                            }
                        }

                        lastWorkingAbbMirror = mirror
                        return@withContext AbbMatchResult(
                            available = true,
                            postUrl = fullPostUrl,
                            magnetUri = magnetUri
                        )
                    }
                }
            }
            if (mirrorServedValidAbbPage) {
                break
            }
        }

        AbbMatchResult(false)
    }

    private val announceUrlRegex = Regex(
        """(?:udp|https?)://[^\s<>"'`]+?(?::\d+)?/announce[^\s<>"'`]*""",
        RegexOption.IGNORE_CASE,
    )

    private val defaultAbbTrackers = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://tracker.openbittorrent.com:6969/announce",
        "udp://explodie.org:6969/announce",
        "udp://tracker.tiny-vps.com:6969/announce",
    )

    internal fun extractTrackersFromAbbHtml(html: String): List<String> =
        announceUrlRegex.findAll(html)
            .map { it.value.trim().trimEnd(',', ';', '.', ')', ']', '"', '\'') }
            .filter { it.length in 14..180 }
            .distinct()
            .take(12)
            .toList()

    internal fun buildMagnetUri(
        hash: String,
        displayName: String,
        scrapedTrackers: List<String> = emptyList(),
    ): String {
        val cleanHash = hash.trim().lowercase(Locale.US)
        val dn = URLEncoder.encode(displayName.ifBlank { cleanHash }, "UTF-8")
        val trackers = (scrapedTrackers + defaultAbbTrackers)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(16)
        val trParams = trackers.joinToString("") { "&tr=" + URLEncoder.encode(it, "UTF-8") }
        return "magnet:?xt=urn:btih:$cleanHash&dn=$dn$trParams"
    }

    suspend fun fetchAbbMagnetFromPostUrl(
        postUrl: String,
        displayName: String,
    ): String = withContext(Dispatchers.IO) {
        if (postUrl.isBlank()) return@withContext ""
        val parsedUrl = runCatching { URL(postUrl) }.getOrNull() ?: return@withContext ""
        val origin = "${parsedUrl.protocol}://${parsedUrl.host}"
        val postHtml = executeGetWithRetry(
            url = parsedUrl,
            acceptHtml = true,
            originUrl = origin,
        ) ?: return@withContext ""

        val infoHashRegex = Regex(
            "Info\\s*Hash\\s*:?\\s*</t[dh]>\\s*<td[^>]*>\\s*([a-fA-F0-9]{40})\\s*</td>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val fallbackHashRegex = Regex("\\b([a-fA-F0-9]{40})\\b")
        val hash = infoHashRegex.find(postHtml)?.groupValues?.getOrNull(1)
            ?: fallbackHashRegex.find(postHtml)?.groupValues?.getOrNull(1)
            ?: return@withContext ""
        if (hash.length != 40) return@withContext ""
        val trackers = extractTrackersFromAbbHtml(postHtml)
        buildMagnetUri(hash = hash, displayName = displayName, scrapedTrackers = trackers)
    }

    suspend fun getCacheStats(): CacheStats = withContext(Dispatchers.IO) {
        val base = rootCacheDir ?: return@withContext CacheStats(0, 0L)
        val folders = listOf(File(base, CACHE_DIR_NAME), File(base, "covers"))
        var count = 0
        var bytes = 0L
        for (folder in folders) {
            folder.listFiles()?.forEach { f ->
                if (f.isFile) {
                    count++
                    bytes += f.length()
                }
            }
        }
        CacheStats(count, bytes)
    }

    suspend fun clearAllCaches(): CacheStats = withContext(Dispatchers.IO) {
        memoryCache.evictAll()
        personPortraitCache.evictAll()
        val base = rootCacheDir
        if (base != null) {
            base.listFiles()?.forEach { folder ->
                if (folder.isDirectory && (folder.name.startsWith(CACHE_DIR_PREFIX) || folder.name == "covers")) {
                    folder.listFiles()?.forEach { f -> runCatching { f.delete() } }
                }
            }
        }
        CacheStats(0, 0L)
    }

    fun evictPortraitCache(name: String) {
        val cleaned = cleanContributorName(name).lowercase(Locale.US)
        if (cleaned.isNotBlank()) {
            personPortraitCache.remove("audible_author_v32:$cleaned")
            personPortraitCache.remove("narrator:$cleaned")
        }
    }

    /**
     * Extracts the underlying Amazon author-media asset token so resized variants
     * (`abc.jpg`, `abc.__01_SX120...jpg`, `abc._SX100_CR0,0,100,100_.jpg`) compare equal.
     */
    fun authorPortraitAssetId(url: String): String {
        val m = Regex("amzn-author-media[^/]*/([A-Za-z0-9_-]+)", RegexOption.IGNORE_CASE).find(url)
        return m?.groupValues?.getOrNull(1)?.lowercase(Locale.US).orEmpty()
    }

    suspend fun fetchAudibleAuthorImageUrl(
        authorName: String,
        knownAuthorAsin: String? = null
    ): String? = withContext(Dispatchers.IO) {
        val cleaned = cleanContributorName(authorName)
        if (cleaned.isBlank()) return@withContext null

        val cacheKey = "audible_author_v32:${cleaned.lowercase(Locale.US)}"
        personPortraitCache.get(cacheKey)?.let { cached ->
            if (cached.isNotBlank()) return@withContext cached
        }

        val candidateAsins = linkedSetOf<String>()
        knownAuthorAsin?.trim()?.takeIf { it.isNotBlank() }?.let { candidateAsins.add(it) }

        val encodedName = URLEncoder.encode(cleaned, "UTF-8")
        val primaryRegion = audnexRegion()
        val regionsToTry = if (primaryRegion == "us") listOf("us") else listOf(primaryRegion, "us")

        for (region in regionsToTry) {
            val audnexSearchJson = executeGetWithRetry(URL("https://api.audnex.us/authors?name=$encodedName&region=$region"))
            if (audnexSearchJson != null) {
                runCatching {
                    val arr = JSONArray(audnexSearchJson)
                    for (i in 0 until arr.length().coerceAtMost(8)) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val returnedName = obj.optString("name", "").trim()
                        if (!isExactAuthorNameMatch(returnedName, cleaned)) continue

                        val directImg = obj.optString("image", "").trim()
                        if (isValidAudibleAuthorPortraitUrl(directImg)) {
                            personPortraitCache.put(cacheKey, directImg)
                            return@withContext directImg
                        }
                        val asin = obj.optString("asin", "").trim()
                        if (asin.isNotBlank()) candidateAsins.add(asin)
                    }
                }
            }
            if (candidateAsins.isNotEmpty()) break
        }

        if (candidateAsins.isEmpty()) {
            val baseUrl = catalogBaseUrl()
            val searchUrl = URL("$baseUrl?author=$encodedName&num_results=15&response_groups=contributors")
            val searchJson = executeGetWithRetry(searchUrl)
            if (searchJson != null) {
                runCatching {
                    val products = JSONObject(searchJson).optJSONArray("products")
                    if (products != null) {
                        for (i in 0 until products.length()) {
                            val authors = products.optJSONObject(i)?.optJSONArray("authors") ?: continue
                            for (j in 0 until authors.length()) {
                                val aObj = authors.optJSONObject(j) ?: continue
                                val aName = cleanContributorName(aObj.optString("name", ""))
                                val asin = aObj.optString("asin", "").trim()
                                if (asin.isNotBlank() && isExactAuthorNameMatch(aName, cleaned)) {
                                    candidateAsins.add(asin)
                                }
                            }
                        }
                    }
                }
            }
        }

        val marketDomain = activeMarketplace.domain
        for (authorAsin in candidateAsins) {
            for (region in regionsToTry) {
                val audnexProfileJson = executeGetWithRetry(URL("https://api.audnex.us/authors/$authorAsin?region=$region"))
                if (audnexProfileJson != null) {
                    val img = runCatching {
                        val obj = JSONObject(audnexProfileJson)
                        val profileName = obj.optString("name", "").trim()
                        if (profileName.isNotBlank() && !isExactAuthorNameMatch(profileName, cleaned)) {
                            ""
                        } else {
                            obj.optString("image", "").trim()
                        }
                    }.getOrDefault("")
                    if (isValidAudibleAuthorPortraitUrl(img)) {
                        personPortraitCache.put(cacheKey, img)
                        return@withContext img
                    }
                }
            }

            val authorPageUrl = URL(
                "https://www.$marketDomain/author/$authorAsin?ipRedirectOverride=true&overrideBaseCountry=true"
            )
            val html = executeGetWithRetry(authorPageUrl, acceptHtml = true)
            if (html != null) {
                val extracted = extractAuthorImageFromAudibleHtml(html, cleaned)
                if (isValidAudibleAuthorPortraitUrl(extracted)) {
                    personPortraitCache.put(cacheKey, extracted)
                    return@withContext extracted
                }
            }
        }

        null
    }

    /**
     * Extracts ONLY the page owner's hero portrait from an Audible author page:
     *  1. `<meta property="og:image" content="...">` (Audible sets this to the real author portrait
     *     when present, and to generic `Facebook_Placement_v1_OG_Tag.jpg` when absent).
     *  2. `<img ... class="... author-image-outline ...">` hero portrait element.
     *  3. `<img ... alt="<authorName>">` with an `amzn-author-media` src.
     * Never scrapes unscoped `amzn-author-media` URLs from the "Similar Authors" carousel at the
     * bottom of the page (`._SX100_CR0,0,100,100_.jpg`), which previously caused authors without a
     * portrait (e.g. C. Mantis) to inherit a recommended author's photo (e.g. Zogarth).
     */
    internal fun extractAuthorImageFromAudibleHtml(html: String, authorName: String = ""): String {
        val ogRegex = Regex("<meta\\s+[^>]*property=[\"']og:image[\"'][^>]*content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
        val ogReverseRegex = Regex("<meta\\s+[^>]*content=[\"']([^\"']+)[\"'][^>]*property=[\"']og:image[\"']", RegexOption.IGNORE_CASE)
        val ogUrl = ogRegex.find(html)?.groupValues?.getOrNull(1)?.trim()
            ?: ogReverseRegex.find(html)?.groupValues?.getOrNull(1)?.trim()
            ?: ""
        if (isValidAudibleAuthorPortraitUrl(ogUrl)) return ogUrl

        val imgTagRegex = Regex("<img\\s+[^>]*>", RegexOption.IGNORE_CASE)
        val srcAttrRegex = Regex("\\bsrc=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
        val altAttrRegex = Regex("\\balt=[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)

        var altMatchedCandidate = ""
        for (tagMatch in imgTagRegex.findAll(html)) {
            val tag = tagMatch.value
            val src = srcAttrRegex.find(tag)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (!isValidAudibleAuthorPortraitUrl(src)) continue

            if (tag.contains("author-image-outline", ignoreCase = true)) {
                return src
            }

            if (altMatchedCandidate.isBlank() && authorName.isNotBlank() &&
                src.contains("amzn-author-media", ignoreCase = true)
            ) {
                val alt = altAttrRegex.find(tag)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                if (alt.isNotBlank() && isExactAuthorNameMatch(alt, authorName)) {
                    altMatchedCandidate = src
                }
            }
        }
        return altMatchedCandidate
    }

    fun isValidAudibleAuthorPortraitUrl(url: String): Boolean {
        if (!url.startsWith("https://")) return false
        val lower = url.lowercase(Locale.US)
        if (lower.contains("audible_logo") ||
            lower.contains("facebook_placement") ||
            lower.contains("og_tag") ||
            lower.contains("favicon") ||
            lower.contains("/navigation/") ||
            lower.contains("signpost/audible") ||
            lower.contains("default_author") ||
            lower.contains("avatar_placeholder") ||
            lower.contains("transparent-pixel") ||
            lower.contains("sprite") ||
            lower.contains("_sx100_cr0,0,100,100_") ||
            lower.contains("_ro112")
        ) {
            return false
        }
        return lower.contains("amzn-author-media") ||
            lower.contains("media-amazon.com/images/") ||
            lower.contains("ssl-images-amazon.com/images/") ||
            lower.contains("wikimedia.org")
    }

    suspend fun fetchNarratorPortraitUrl(narratorName: String): String? = withContext(Dispatchers.IO) {
        val cleaned = cleanContributorName(narratorName)
        if (cleaned.isBlank()) return@withContext null
        val cacheKey = "narrator:${cleaned.lowercase(Locale.US)}"
        personPortraitCache.get(cacheKey)?.let { cached ->
            return@withContext cached.ifBlank { null }
        }

        val slug = URLEncoder.encode(cleaned.replace(" ", "_"), "UTF-8")
        val wikiUrl = URL("https://en.wikipedia.org/api/rest_v1/page/summary/$slug")
        val jsonStr = executeGetWithRetry(wikiUrl)
        val thumbUrl = if (jsonStr != null) {
            runCatching {
                JSONObject(jsonStr).optJSONObject("thumbnail")?.optString("source").orEmpty()
            }.getOrDefault("")
        } else ""

        personPortraitCache.put(cacheKey, thumbUrl)
        thumbUrl.ifBlank { null }
    }

    /**
     * Fetches the full catalog timeline for a series (including backlist books beyond 30 days)
     * for the Series Reading-Order Drawer.
     */
    suspend fun fetchSeriesCatalog(
        seriesTitle: String,
        author: String? = null,
        seriesAsin: String? = null,
        englishOnly: Boolean = true,
        hideAbridged: Boolean = true,
        hideDramatized: Boolean = false
    ): List<CatalogProduct> = withContext(Dispatchers.IO) {
        val raw = searchCatalog(
            author = author?.takeIf { it.isNotBlank() },
            titleOrSeries = seriesTitle,
            numResults = 50,
            maxPages = 3,
            forceRefresh = false,
            stopAtRecentCutoff = false
        )
        val qNorm = seriesTitle.trim()
        val pAsin = seriesAsin?.trim().orEmpty()
        val pAuthor = author?.trim().orEmpty()

        val filtered = raw.filter { prod ->
            val asinExactMatch = pAsin.isNotBlank() &&
                prod.seriesAsin.isNotBlank() &&
                prod.seriesAsin.equals(pAsin, ignoreCase = true)
            val titleMatch = prod.seriesTitle.isNotBlank() && (
                prod.seriesTitle.equals(qNorm, ignoreCase = true) ||
                    prod.seriesTitle.equals("$qNorm Series", ignoreCase = true) ||
                    prod.seriesTitle.equals("The $qNorm Series", ignoreCase = true) ||
                    (pAsin.isBlank() && prod.seriesTitle.contains(qNorm, ignoreCase = true))
                )
            val authorMatch = pAuthor.isBlank() || prod.authors.any { a ->
                ReleaseRepository.matchesPersonNameExactOrWordBoundary(a, pAuthor)
            }
            if (!asinExactMatch && !(titleMatch && authorMatch)) return@filter false
            if (englishOnly && !prod.language.equals("english", ignoreCase = true)) return@filter false
            if (hideAbridged && prod.formatType.equals("abridged", ignoreCase = true)) return@filter false
            val isDramatized = prod.title.contains("Dramatized", ignoreCase = true) ||
                prod.subtitle.contains("Dramatized", ignoreCase = true) ||
                prod.authors.any { it.contains("Full Cast", ignoreCase = true) }
            if (hideDramatized && isDramatized) return@filter false
            true
        }

        // Deduplicate editions by normalized title/author
        val deduped = LinkedHashMap<String, CatalogProduct>()
        for (prod in filtered) {
            val key = ReleaseRepository.computeGroupKey(prod.title, prod.authors.joinToString(", "))
            val existing = deduped[key]
            if (existing == null) {
                deduped[key] = prod
            } else if (existing.coverUrl.isBlank() && prod.coverUrl.isNotBlank()) {
                deduped[key] = prod
            }
        }

        deduped.values.sortedWith(
            compareBy<CatalogProduct> { it.seriesSequence ?: Int.MAX_VALUE }
                .thenBy { if (it.releaseDateIso == "TBA") "9999-99-99" else it.releaseDateIso }
                .thenBy { it.title.lowercase(Locale.US) }
        )
    }

    suspend fun searchCatalog(
        author: String? = null,
        narrator: String? = null,
        titleOrSeries: String? = null,
        asin: String? = null,
        numResults: Int = 50,
        maxPages: Int = 3,
        forceRefresh: Boolean = false,
        stopAtRecentCutoff: Boolean = true,
        metrics: SyncMetricsCollector? = null
    ): List<CatalogProduct> = withContext(Dispatchers.IO) {
        if (!asin.isNullOrBlank() && asin.trim().matches(Regex("^[A-Z0-9]{10}$", RegexOption.IGNORE_CASE))) {
            return@withContext fetchByAsin(asin.trim().uppercase(Locale.US), forceRefresh, metrics)
        }

        val baseParams = mutableListOf(
            "response_groups=$RESPONSE_GROUPS",
            "image_sizes=$IMAGE_SIZES",
            "products_sort_by=-ReleaseDate",
            "num_results=${numResults.coerceAtMost(50)}"
        )
        author?.takeIf { it.isNotBlank() }?.let {
            baseParams += "author=${URLEncoder.encode(it.trim(), "UTF-8")}"
        }
        narrator?.takeIf { it.isNotBlank() }?.let {
            baseParams += "narrator=${URLEncoder.encode(it.trim(), "UTF-8")}"
        }
        titleOrSeries?.takeIf { it.isNotBlank() }?.let {
            baseParams += "keywords=${URLEncoder.encode(it.trim(), "UTF-8")}"
        }

        val baseUrl = catalogBaseUrl()
        val combinedKey = "$baseUrl?${baseParams.joinToString("&")}&maxPages=$maxPages&cutoff=$stopAtRecentCutoff"
        if (!forceRefresh) {
            memoryCache.get(combinedKey)?.let { return@withContext it }
        }

        val cutoffIso = LocalDate.now().minusDays(30).toString()
        val accumulated = LinkedHashMap<String, CatalogProduct>()

        for (page in 0 until maxPages.coerceAtLeast(1)) {
            val pageUrlStr = "$baseUrl?${baseParams.joinToString("&")}&page=$page"
            val jsonStr = fetchWithDiskCache(pageUrlStr, forceRefresh, metrics) ?: break
            val rootObj = runCatching { JSONObject(jsonStr) }.getOrNull() ?: break
            val rawProductsArr = rootObj.optJSONArray("products") ?: break
            val rawCount = rawProductsArr.length()
            val parsedPage = parseProductsArray(rootObj)

            for (prod in parsedPage) {
                accumulated.putIfAbsent(prod.asin, prod)
            }

            val reachedPastCutoff = stopAtRecentCutoff &&
                parsedPage.any { it.releaseDateIso != "TBA" && it.releaseDateIso < cutoffIso }
            if (rawCount < numResults.coerceAtMost(50) || reachedPastCutoff) {
                break
            }
        }

        val finalList = accumulated.values.toList()
        if (finalList.isNotEmpty()) {
            memoryCache.put(combinedKey, finalList)
        }
        finalList
    }

    private suspend fun fetchByAsin(
        asin: String,
        forceRefresh: Boolean,
        metrics: SyncMetricsCollector? = null
    ): List<CatalogProduct> {
        val urlStr = "${catalogBaseUrl()}/$asin?response_groups=$RESPONSE_GROUPS&image_sizes=$IMAGE_SIZES"
        if (!forceRefresh) {
            memoryCache.get(urlStr)?.let { return it }
        }
        val jsonStr = fetchWithDiskCache(urlStr, forceRefresh, metrics) ?: return emptyList()
        val root = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return emptyList()
        val prodObj = root.optJSONObject("product") ?: return emptyList()
        val parsed = listOfNotNull(parseProductObject(prodObj))
        if (parsed.isNotEmpty()) {
            memoryCache.put(urlStr, parsed)
        }
        return parsed
    }

    private suspend fun fetchWithDiskCache(
        urlStr: String,
        forceRefresh: Boolean,
        metrics: SyncMetricsCollector? = null
    ): String? {
        val dir = diskCacheDir
        val cacheFile = dir?.let { File(it, cacheKeyHash(urlStr) + ".json") }

        if (!forceRefresh && cacheFile != null && cacheFile.exists()) {
            val ageMs = System.currentTimeMillis() - cacheFile.lastModified()
            if (ageMs in 0..DISK_CACHE_TTL_MS && cacheFile.length() > 0) {
                runCatching { return cacheFile.readText(Charsets.UTF_8) }
            }
        }

        val freshJson = executeGetWithRetry(URL(urlStr))
        if (freshJson != null && cacheFile != null) {
            writeTextAtomic(cacheFile, freshJson)
        } else if (freshJson == null) {
            metrics?.networkErrorCount?.incrementAndGet()
            if (cacheFile != null && cacheFile.exists() && cacheFile.length() > 0) {
                metrics?.usedStaleCacheCount?.incrementAndGet()
                runCatching { return cacheFile.readText(Charsets.UTF_8) }
            }
        }
        return freshJson
    }

    private suspend fun executeGetWithRetry(
        url: URL,
        acceptHtml: Boolean = false,
        originUrl: String? = null
    ): String? {
        repeat(2) { attempt ->
            var shouldRetry = false
            val conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty(
                    "Accept",
                    if (acceptHtml) "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8" else "application/json"
                )
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                setRequestProperty("Accept-Encoding", "gzip")
                if (originUrl != null) {
                    setRequestProperty("Origin", originUrl)
                    setRequestProperty("Referer", "$originUrl/")
                    setRequestProperty("Upgrade-Insecure-Requests", "1")
                    setRequestProperty("Sec-Fetch-Dest", "document")
                    setRequestProperty("Sec-Fetch-Mode", "navigate")
                    setRequestProperty("Sec-Fetch-Site", "same-origin")
                }
                setRequestProperty(
                    "User-Agent",
                    if (acceptHtml) {
                        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                    } else {
                        "NocturneTXT/${BuildConfig.VERSION_NAME} (Android)"
                    }
                )
            }
            try {
                val code = conn.responseCode
                if (code in 200..299) {
                    val rawStream = conn.inputStream
                    val decodedStream = if ("gzip".equals(conn.contentEncoding, ignoreCase = true)) {
                        GZIPInputStream(rawStream)
                    } else {
                        rawStream
                    }
                    return decodedStream.bufferedReader().use { it.readText() }
                } else if (code == 429 || code in 500..599) {
                    shouldRetry = true
                }
            } catch (_: Exception) {
                shouldRetry = true
            } finally {
                conn.disconnect()
            }
            if (shouldRetry && attempt == 0) {
                delay(450L)
            } else {
                return null
            }
        }
        return null
    }

    private fun parseProductsArray(root: JSONObject): List<CatalogProduct> {
        val arr = root.optJSONArray("products") ?: return emptyList()
        val list = mutableListOf<CatalogProduct>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            parseProductObject(item)?.let { list += it }
        }
        return list
    }

    private fun parseProductObject(obj: JSONObject): CatalogProduct? {
        val asin = obj.optString("asin").takeIf { it.isNotBlank() } ?: return null
        val title = obj.optString("title").takeIf { it.isNotBlank() } ?: return null
        val subtitle = obj.optString("subtitle", "")

        val contentDeliveryType = obj.optString("content_delivery_type", "")
        val contentType = obj.optString("content_type", "")

        val combinedType = "$contentDeliveryType $contentType ${obj.optString("thesaurus_subject_keywords", "")}".lowercase(Locale.US)
        if (combinedType.contains("podcast") ||
            combinedType.contains("periodical") ||
            combinedType.contains("episode") ||
            combinedType.contains("radio") ||
            combinedType.contains("speech") ||
            combinedType.contains("newspaper")
        ) {
            return null
        }

        if (title.startsWith("Bonus Episode", ignoreCase = true) ||
            title.contains("Podcast Episode", ignoreCase = true)
        ) {
            return null
        }

        val primaryAuthors = mutableListOf<String>()
        val fallbackSecondaryAuthors = mutableListOf<String>()
        var primaryAuthorAsin = ""

        obj.optJSONArray("authors")?.let { arr ->
            for (i in 0 until arr.length()) {
                val aObj = arr.optJSONObject(i) ?: continue
                val rawName = aObj.optString("name", "").trim()
                if (rawName.isBlank()) continue
                val cleanedName = cleanContributorName(rawName)
                if (cleanedName.isBlank()) continue

                if (isSecondaryContributorRole(rawName)) {
                    if (cleanedName !in fallbackSecondaryAuthors) {
                        fallbackSecondaryAuthors += cleanedName
                    }
                } else {
                    if (cleanedName !in primaryAuthors) {
                        primaryAuthors += cleanedName
                    }
                    if (primaryAuthorAsin.isBlank()) {
                        primaryAuthorAsin = aObj.optString("asin", "").trim()
                    }
                }
            }
        }

        val finalAuthors = if (primaryAuthors.isNotEmpty()) primaryAuthors else fallbackSecondaryAuthors
        if (finalAuthors.isEmpty()) {
            return null
        }

        val narrators = mutableListOf<String>()
        obj.optJSONArray("narrators")?.let { arr ->
            for (i in 0 until arr.length()) {
                val rawNar = arr.optJSONObject(i)?.optString("name", "")?.trim().orEmpty()
                val cleanedNar = cleanContributorName(rawNar)
                if (cleanedNar.isNotBlank() && cleanedNar !in narrators) {
                    narrators += cleanedNar
                }
            }
        }

        var seriesTitle = ""
        var seriesAsin = ""
        var seriesSeq: Int? = null
        obj.optJSONArray("series")?.let { sArr ->
            if (sArr.length() > 0) {
                val primarySeries = sArr.optJSONObject(0)
                if (primarySeries != null) {
                    seriesTitle = primarySeries.optString("title", "").trim()
                    seriesAsin = primarySeries.optString("asin", "").trim()
                    val rawSeq = primarySeries.optString("sequence", "").trim()
                    seriesSeq = rawSeq.toIntOrNull()
                        ?: Regex("(\\d+)").find(rawSeq)?.groupValues?.getOrNull(1)?.toIntOrNull()
                }
            }
        }

        if (seriesSeq == null && seriesTitle.isNotBlank()) {
            seriesSeq = extractSequenceFromTitle(title, subtitle)
        }

        val releaseDate = obj.optString("release_date", obj.optString("issue_date", "TBA"))
            .takeIf { it.isNotBlank() } ?: "TBA"
        val language = obj.optString("language", "english")
        val formatType = obj.optString("format_type", "unabridged")

        var coverUrl = ""
        obj.optJSONObject("product_images")?.let { imgObj ->
            coverUrl = imgObj.optString("500").ifBlank { imgObj.optString("252") }
        }

        val rawHtmlSummary = obj.optString("publisher_summary")
            .ifBlank { obj.optString("merchandising_summary", "") }
        val cleanSynopsis = if (rawHtmlSummary.isNotBlank()) {
            HtmlCompat.fromHtml(rawHtmlSummary, HtmlCompat.FROM_HTML_MODE_COMPACT)
                .toString()
                .replace(Regex("\\s+"), " ")
                .trim()
        } else {
            ""
        }

        val runtimeMinutes = obj.optInt("runtime_length_min", 0)
        val publisher = obj.optString("publisher_name", "")

        return CatalogProduct(
            asin = asin,
            title = title,
            subtitle = subtitle,
            authors = finalAuthors,
            primaryAuthorAsin = primaryAuthorAsin,
            narrators = narrators,
            seriesTitle = seriesTitle,
            seriesAsin = seriesAsin,
            seriesSequence = seriesSeq,
            releaseDateIso = releaseDate,
            language = language,
            formatType = formatType,
            contentDeliveryType = contentDeliveryType,
            contentType = contentType,
            coverUrl = coverUrl,
            synopsis = cleanSynopsis,
            runtimeMinutes = runtimeMinutes,
            publisher = publisher
        )
    }

    private fun extractSequenceFromTitle(title: String, subtitle: String): Int? {
        val combined = "$title $subtitle"
        val bookNumMatch = Regex("(?:Book|Vol(?:ume)?|Part|#)\\s*(\\d+)", RegexOption.IGNORE_CASE).find(combined)
        if (bookNumMatch != null) {
            return bookNumMatch.groupValues.getOrNull(1)?.toIntOrNull()
        }
        val trailingNumMatch = Regex("\\s(\\d{1,2})$").find(title.trim())
        return trailingNumMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
    }
}
