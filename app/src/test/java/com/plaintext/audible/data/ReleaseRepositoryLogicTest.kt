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
}
