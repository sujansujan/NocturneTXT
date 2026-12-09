package com.plaintext.audible.data

import org.junit.Assert.*
import org.junit.Test

class ReleaseRepositoryLogicTest {

    private fun sampleRelease(
        asin: String = "B0TEST0001",
        title: String = "Waybound: Cradle, Book 12",
        authors: String = "Will Wight",
        narrators: String = "Travis Baldree",
        seriesTitle: String = "Cradle",
        seriesAsin: String = "B0753FP6SP",
        seriesSequence: Int? = 12,
        releaseDateIso: String = "2026-12-15",
        runtimeMinutes: Int = 1320,
        abbAvailable: Boolean = false
    ) = ReleaseEntity(
        asin = asin,
        title = title,
        authors = authors,
        narrators = narrators,
        seriesTitle = seriesTitle,
        seriesAsin = seriesAsin,
        seriesSequence = seriesSequence,
        releaseDateIso = releaseDateIso,
        matchedTags = "SERIES,AUTHOR",
        runtimeMinutes = runtimeMinutes,
        abbAvailable = abbAvailable
    )

    @Test
    fun normalizeTitleForGrouping_normalizesSubtitlesAndRomanNumerals() {
        assertEquals(
            ReleaseRepository.normalizeTitleForGrouping("Dune Book IV: God Emperor"),
            ReleaseRepository.normalizeTitleForGrouping("Dune Book 4 (Unabridged)")
        )
        assertEquals(
            "waybound_willwight",
            ReleaseRepository.computeGroupKey("Waybound: A Progression Fantasy", "Will Wight, Co Author")
        )
    }

    @Test
    fun isReleaseRead_matchesByAsinAltAsinAndGroupKey() {
        val rel = sampleRelease(asin = "B0AAA11111").copy(altAsins = "B0AAA11111,B0BBB22222")
        assertTrue(ReleaseRepository.isReleaseRead(rel, setOf("b0aaa11111"), emptySet()))
        assertTrue(ReleaseRepository.isReleaseRead(rel, setOf("b0bbb22222"), emptySet()))
        assertTrue(ReleaseRepository.isReleaseRead(rel, emptySet(), setOf(ReleaseRepository.computeGroupKey(rel.title, rel.authors))))
        assertFalse(ReleaseRepository.isReleaseRead(rel, setOf("b0ccc33333"), setOf("other_author")))
    }

    @Test
    fun releaseMatchesTrackedItem_respectsSeriesAsinAndPinnedAuthor() {
        val rel = sampleRelease()
        val matchingSeries = TrackedItemEntity(
            id = 1,
            type = TrackType.SERIES,
            queryValue = "Cradle",
            externalId = "B0753FP6SP|Will Wight"
        )
        val wrongAuthorSeries = TrackedItemEntity(
            id = 2,
            type = TrackType.SERIES,
            queryValue = "Cradle",
            externalId = "|Other Author"
        )
        assertTrue(ReleaseRepository.releaseMatchesTrackedItem(rel, matchingSeries))
        assertFalse(ReleaseRepository.releaseMatchesTrackedItem(rel, wrongAuthorSeries))
    }

    @Test
    fun matchesLocalFilter_supportsPlainAndPowerUserPrefixes() {
        val rel = sampleRelease(runtimeMinutes = 1320, abbAvailable = true) // 22 hours
        assertTrue(ReleaseRepository.matchesLocalFilter(rel, "waybound"))
        assertTrue(ReleaseRepository.matchesLocalFilter(rel, "nar:baldree"))
        assertTrue(ReleaseRepository.matchesLocalFilter(rel, "aut:wight ser:cradle >20h abb"))
        assertFalse(ReleaseRepository.matchesLocalFilter(rel, "nar:porter"))
        assertFalse(ReleaseRepository.matchesLocalFilter(rel, "<10h"))
        assertFalse(ReleaseRepository.matchesLocalFilter(rel, "tba"))
        assertTrue(ReleaseRepository.matchesLocalFilter(rel, "pin", isPinned = true))
        assertFalse(ReleaseRepository.matchesLocalFilter(rel, "pin", isPinned = false))
    }

    @Test
    fun audibleMarketplace_supportsExpandedRegionsAndDefaultsToUs() {
        assertEquals(AudibleMarketplace.DE, AudibleMarketplace.fromCode("de"))
        assertEquals(AudibleMarketplace.JP, AudibleMarketplace.fromCode("JP"))
        assertEquals(AudibleMarketplace.US, AudibleMarketplace.fromCode("UNKNOWN"))
    }

    private fun sampleCatalogProduct(
        asin: String,
        title: String,
        author: String = "Ryan Rimmel",
        seriesTitle: String = "Noobtown",
        seriesAsin: String = "B07WX8HP59",
        seriesSeq: Int? = null,
        releaseDateIso: String,
        subtitle: String = "",
        language: String = "english",
        formatType: String = "unabridged"
    ) = CatalogProduct(
        asin = asin,
        title = title,
        subtitle = subtitle,
        authors = listOf(author),
        primaryAuthorAsin = "",
        narrators = listOf("Johnathan McClain"),
        seriesTitle = seriesTitle,
        seriesAsin = seriesAsin,
        seriesSequence = seriesSeq,
        releaseDateIso = releaseDateIso,
        language = language,
        formatType = formatType,
        contentDeliveryType = "SinglePartBook",
        contentType = "Product",
        coverUrl = "",
        synopsis = "",
        runtimeMinutes = 700,
        publisher = "Podium Audio"
    )

    @Test
    fun reissueDetection_hidesOldSeriesBookReissueWhenLaterBooksExist() {
        val cutoff = "2026-11-01"
        val origBook3 = sampleCatalogProduct(
            asin = "177424389X",
            title = "Castle of the Noobs",
            seriesSeq = 3,
            releaseDateIso = "2020-05-19"
        )
        val book9 = sampleCatalogProduct(
            asin = "B0GHZN9WWQ",
            title = "The Noob Returns",
            seriesSeq = 9,
            releaseDateIso = "2026-03-17"
        )
        val reissueBook3 = sampleCatalogProduct(
            asin = "B0HGP5MK9K",
            title = "Castle of the Noobs",
            seriesSeq = 3,
            releaseDateIso = "2027-05-25"
        )
        val renamedReissueBook2 = sampleCatalogProduct(
            asin = "B0HGP50002",
            title = "Village of Noobtown: Collector Edition",
            seriesSeq = 2,
            releaseDateIso = "2027-02-01"
        )
        val genuineBook10 = sampleCatalogProduct(
            asin = "B0FUTURE10",
            title = "Noob Forever",
            seriesSeq = 10,
            releaseDateIso = "2027-09-01"
        )
        val dramatizedBook3 = sampleCatalogProduct(
            asin = "B0DRAMAT03",
            title = "Castle of the Noobs (Dramatized Adaptation)",
            seriesSeq = 3,
            releaseDateIso = "2027-06-01"
        )

        val history = ReleaseRepository.buildPastReleaseHistory(
            products = listOf(origBook3, book9, reissueBook3, renamedReissueBook2, genuineBook10),
            cutoffIso = cutoff,
            englishOnly = true,
            hideAbridged = true
        )

        // Exact publisher re-issue of Book #3 -> detected as re-issue
        assertTrue(ReleaseRepository.isProductReissue(reissueBook3, history, cutoff, hideDramatized = false))
        // Even if original Book #2 wasn't returned and title changed, seq 2 < maxSeq 9 -> detected as re-issue
        assertTrue(ReleaseRepository.isProductReissue(renamedReissueBook2, history, cutoff, hideDramatized = false))
        // Brand-new Book #10 -> NOT a re-issue
        assertFalse(ReleaseRepository.isProductReissue(genuineBook10, history, cutoff, hideDramatized = false))
        // Dramatized adaptation when user explicitly allows dramatized -> NOT suppressed as re-issue
        assertFalse(ReleaseRepository.isProductReissue(dramatizedBook3, history, cutoff, hideDramatized = false))
    }

    @Test
    fun reissueDetection_catchesStandaloneDuplicateTitleReissue() {
        val cutoff = "2026-11-01"
        val originalStandalone = sampleCatalogProduct(
            asin = "B0OLD00001",
            title = "Standalone Classic",
            seriesTitle = "",
            seriesAsin = "",
            seriesSeq = null,
            releaseDateIso = "2021-01-10"
        )
        val futureReissue = sampleCatalogProduct(
            asin = "B0NEW00001",
            title = "Standalone Classic: 10th Anniversary Edition",
            seriesTitle = "",
            seriesAsin = "",
            seriesSeq = null,
            releaseDateIso = "2027-04-01"
        )

        val history = ReleaseRepository.buildPastReleaseHistory(
            products = listOf(originalStandalone, futureReissue),
            cutoffIso = cutoff,
            englishOnly = true,
            hideAbridged = true
        )

        assertTrue(ReleaseRepository.isProductReissue(futureReissue, history, cutoff, hideDramatized = false))
    }

    @Test
    fun externalMarkReadMatching_handlesExactContainedAndAuthorDisambiguation() {
        assertTrue(
            ReleaseRepository.matchesExternalBook(
                relTitle = "Book 13: Divine Apostasy — A LitRPG Adventure",
                relAuthors = "A.F. Kay",
                targetTitle = "Book 13 Divine Apostasy",
                targetAuthors = "A.F. Kay",
            ),
        )
        assertFalse(
            ReleaseRepository.matchesExternalBook(
                relTitle = "Book 13: Divine Apostasy",
                relAuthors = "A.F. Kay",
                targetTitle = "Book 13: Divine Apostasy",
                targetAuthors = "Someone Else",
            ),
        )
        assertTrue(
            ReleaseRepository.matchesExternalBook(
                relTitle = "Short Title",
                relAuthors = "Author One",
                targetTitle = "Short Title",
                targetAuthors = "",
            ),
        )
    }
}
