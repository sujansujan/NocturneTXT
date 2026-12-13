package com.plaintext.audible.data

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class AudibleApiClientTest {

    @Test
    fun exactAuthorNameMatch_handlesPunctuationAndInitials() {
        assertTrue(AudibleApiClient.isExactAuthorNameMatch("C. Mantis", "C Mantis"))
        assertTrue(AudibleApiClient.isExactAuthorNameMatch("J.R.R. Tolkien", "J R R Tolkien"))
        assertTrue(AudibleApiClient.isExactAuthorNameMatch("Will Wight - author", "Will Wight"))
        assertFalse(AudibleApiClient.isExactAuthorNameMatch("Mantis", "C. Mantis"))
        assertFalse(AudibleApiClient.isExactAuthorNameMatch("C. M. Mantis", "C. Mantis"))
        assertFalse(AudibleApiClient.isExactAuthorNameMatch("", "Will Wight"))
    }

    @Test
    fun cleanContributorName_stripsRolesAndSuffixes() {
        assertEquals("Travis Baldree", AudibleApiClient.cleanContributorName("Travis Baldree - narrator"))
        assertEquals("Jane Doe", AudibleApiClient.cleanContributorName("Jane Doe (translator)"))
        assertTrue(AudibleApiClient.isSecondaryContributorRole("Jane Doe - translator"))
        assertFalse(AudibleApiClient.isSecondaryContributorRole("Brandon Sanderson"))
    }

    @Test
    fun formatCanonicalName_preservesInitialsAndTitleCases() {
        assertEquals("J.K. Rowling", AudibleApiClient.formatCanonicalName("J.K. ROWLING"))
        assertEquals("J.R.R. Tolkien", AudibleApiClient.formatCanonicalName("j.r.r. tolkien"))
        assertEquals("Brandon Sanderson", AudibleApiClient.formatCanonicalName("brandon sanderson"))
    }

    @Test
    fun extractSharedAsinOrQuery_parsesAudibleLinksAndRawAsins() {
        val (asin1, slug1) = AudibleApiClient.extractSharedAsinOrQuery(
            "https://www.audible.com/pd/Waybound-Audiobook/B0C34X1234?source_code=TEST"
        )
        assertEquals("B0C34X1234", asin1)
        assertEquals("Waybound", slug1)

        val (asin2, _) = AudibleApiClient.extractSharedAsinOrQuery(
            "Check out this book on Audible: B09XYZ1234"
        )
        assertEquals("B09XYZ1234", asin2)

        val (asin3, query3) = AudibleApiClient.extractSharedAsinOrQuery("Dungeon Crawler Carl")
        assertNull(asin3)
        assertEquals("Dungeon Crawler Carl", query3)
    }

    @Test
    fun extractAuthorVerificationTokens_extractsSurnamesAndIgnoresFullCast() {
        val tokens = AudibleApiClient.extractAuthorVerificationTokens("Matt Dinniman, Full Cast, Unknown Author")
        assertEquals(listOf("dinniman"), tokens)
    }

    @Test
    fun parseAbbPostedDate_parsesStandardAndFullMonthNames() {
        assertEquals(
            LocalDate.of(2026, 11, 24),
            AudibleApiClient.parseAbbPostedDate("Category: Sci-Fi Posted: 24 Nov 2026 Format: M4B")
        )
        assertEquals(
            LocalDate.of(2026, 3, 5),
            AudibleApiClient.parseAbbPostedDate("Posted: 5 March 2026")
        )
        assertNull(AudibleApiClient.parseAbbPostedDate("No date present here"))
    }

    @Test
    fun normalizeMirrorBaseUrl_normalizesAndRejectsEmpty() {
        assertEquals("https://audiobookbay.is", AudibleApiClient.normalizeMirrorBaseUrl("audiobookbay.is/"))
        assertEquals("https://custom.abb.mirror", AudibleApiClient.normalizeMirrorBaseUrl("https://custom.abb.mirror/path"))
        assertEquals("", AudibleApiClient.normalizeMirrorBaseUrl("   "))
    }

    @Test
    fun cacheKeyHash_isDeterministic16CharHex() {
        val h1 = AudibleApiClient.cacheKeyHash("https://api.audible.com/1.0/catalog/products?author=Will")
        val h2 = AudibleApiClient.cacheKeyHash("https://api.audible.com/1.0/catalog/products?author=Will")
        assertEquals(h1, h2)
        assertEquals(16, h1.length)
        assertTrue(h1.all { it in "0123456789abcdef" })
    }

    @Test
    fun extractAuthorImageFromAudibleHtml_neverStealsSimilarAuthorCarouselPhoto() {
        // Real HTML structure from C. Mantis's Audible page (no hero portrait, Zogarth in Similar Authors carousel)
        val cMantisHtml = """
            <html><head>
              <meta property="og:image" content="https://m.media-amazon.com/images/G/01/Audible/en_US/images/Facebook_Placement_v1_OG_Tag.jpg" />
            </head><body>
              <adbl-color-splash slot="background" src="https://m.media-amazon.com/images/I/61cvsjneULL._SL240_CATL,225,225_RO112,1,0,0,0,0,0,0,8_.jpg"></adbl-color-splash>
              <div class="similar-authors">
                <img class="image-mask js-only-element" src="https://images-na.ssl-images-amazon.com/images/S/amzn-author-media-prod/5h5ku57lfi2ccv6k9ksihfd8s3._SX100_CR0,0,100,100_.jpg" alt="" height="100" width="100" aria-hidden="true" />
              </div>
            </body></html>
        """.trimIndent()

        assertEquals("", AudibleApiClient.extractAuthorImageFromAudibleHtml(cMantisHtml, "C. Mantis"))
    }

    @Test
    fun extractAuthorImageFromAudibleHtml_extractsRealHeroPortraitForZogarth() {
        val zogarthHtml = """
            <html><head>
              <meta property="og:image" content="https://images-na.ssl-images-amazon.com/images/S/amzn-author-media-prod/5h5ku57lfi2ccv6k9ksihfd8s3.jpg" />
            </head><body>
              <img class="image-mask app-image-position author-image-outline js-only-element" src="https://images-na.ssl-images-amazon.com/images/S/amzn-author-media-prod/5h5ku57lfi2ccv6k9ksihfd8s3.__01_SX120_CR0,0,120,120__.jpg" alt="Zogarth" />
            </body></html>
        """.trimIndent()

        assertEquals(
            "https://images-na.ssl-images-amazon.com/images/S/amzn-author-media-prod/5h5ku57lfi2ccv6k9ksihfd8s3.jpg",
            AudibleApiClient.extractAuthorImageFromAudibleHtml(zogarthHtml, "Zogarth")
        )
    }

    @Test
    fun authorPortraitValidationAndAssetId_handlesCreativeHeadshotsAndResizedVariants() {
        assertTrue(
            AudibleApiClient.isValidAudibleAuthorPortraitUrl(
                "https://m.media-amazon.com/images/G/01/Audible/en_US/images/creative/Will_Headshot_3.1.23.jpg"
            )
        )
        assertFalse(
            AudibleApiClient.isValidAudibleAuthorPortraitUrl(
                "https://m.media-amazon.com/images/G/01/Audible/en_US/images/Facebook_Placement_v1_OG_Tag.jpg"
            )
        )
        assertFalse(
            AudibleApiClient.isValidAudibleAuthorPortraitUrl(
                "https://images-na.ssl-images-amazon.com/images/S/amzn-author-media-prod/5h5ku57lfi2ccv6k9ksihfd8s3._SX100_CR0,0,100,100_.jpg"
            )
        )
        assertEquals(
            "5h5ku57lfi2ccv6k9ksihfd8s3",
            AudibleApiClient.authorPortraitAssetId(
                "https://images-na.ssl-images-amazon.com/images/S/amzn-author-media-prod/5h5ku57lfi2ccv6k9ksihfd8s3.__01_SX120_CR0,0,120,120__.jpg"
            )
        )
        assertEquals(
            "5h5ku57lfi2ccv6k9ksihfd8s3",
            AudibleApiClient.authorPortraitAssetId(
                "https://images-na.ssl-images-amazon.com/images/S/amzn-author-media-prod/5h5ku57lfi2ccv6k9ksihfd8s3._SX100_CR0,0,100,100_.jpg"
            )
        )
    }

    @Test
    fun extractTrackersFromAbbHtml_and_buildMagnetUri_includeScrapedAndFallbackTrackers() {
        val sampleHtml = """
            <table>
              <tr><td>Tracker:</td><td>udp://custom.abb.tracker:6969/announce</td></tr>
              <tr><td>Tracker:</td><td>https://backup.tracker.org:443/announce</td></tr>
              <tr><td>Info Hash:</td><td>ABCDEF0123456789ABCDEF0123456789ABCDEF01</td></tr>
            </table>
        """.trimIndent()

        val trackers = AudibleApiClient.extractTrackersFromAbbHtml(sampleHtml)
        assertEquals(
            listOf(
                "udp://custom.abb.tracker:6969/announce",
                "https://backup.tracker.org:443/announce",
            ),
            trackers,
        )

        val magnet = AudibleApiClient.buildMagnetUri(
            hash = "ABCDEF0123456789ABCDEF0123456789ABCDEF01",
            displayName = "Test Book - Author",
            scrapedTrackers = trackers,
        )
        assertTrue(magnet.startsWith("magnet:?xt=urn:btih:abcdef0123456789abcdef0123456789abcdef01"))
        assertTrue(magnet.contains("&dn=Test+Book+-+Author"))
        assertTrue(magnet.contains("&tr=udp%3A%2F%2Fcustom.abb.tracker%3A6969%2Fannounce"))
        assertTrue(magnet.contains("&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce"))
    }
}
