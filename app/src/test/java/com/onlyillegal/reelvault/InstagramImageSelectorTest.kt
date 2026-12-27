package com.onlyillegal.reelvault

import com.onlyillegal.reelvault.data.extractor.InstagramImageSelector
import com.onlyillegal.reelvault.data.extractor.InstagramImageSelector.ImageCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstagramImageSelectorTest {

    @Test
    fun detectsCropSegmentsInPathAndStpQueryParam() {
        assertTrue(
            InstagramImageSelector.hasCropSegment(
                "https://scontent.cdninstagram.com/v/t51.2885-15/c0.135.1080.1080a/12345_n.jpg?_nc_ht=scontent.cdninstagram.com"
            )
        )
        assertTrue(
            InstagramImageSelector.hasCropSegment(
                "https://scontent.cdninstagram.com/v/t51.2885-15/c180.0.1080.1080/12345_n.jpg"
            )
        )
        assertTrue(
            InstagramImageSelector.hasCropSegment(
                "https://scontent.cdninstagram.com/v/t51.2885-15/12345_n.jpg?stp=c0.135.1080.1080a_dst-jpg_e35_s640x640_tt6"
            )
        )
        assertTrue(
            InstagramImageSelector.hasCropSegment(
                "https://scontent.cdninstagram.com/v/t51.2885-15/12345_n.jpg?crop=square"
            )
        )
        assertFalse(
            InstagramImageSelector.hasCropSegment(
                "https://scontent.cdninstagram.com/v/t51.2885-15/12345_n.jpg?stp=dst-jpg_e35_tt6&_nc_ht=scontent.cdninstagram.com"
            )
        )
        assertFalse(
            InstagramImageSelector.hasCropSegment(
                "https://scontent.cdninstagram.com/v/t51.2885-15/12345_n.jpg?stp=dst-jpg_e35_p1080x1080_sh0.08_tt6"
            )
        )
    }

    @Test
    fun filtersProfilePicsStaticAndTinyThumbnails() {
        assertFalse(InstagramImageSelector.isAllowedMediaUrl("https://scontent.cdninstagram.com/profile_pic/123.jpg"))
        assertFalse(InstagramImageSelector.isAllowedMediaUrl("https://static.cdninstagram.com/rsrc.php/foo.png"))
        assertFalse(InstagramImageSelector.isAllowedMediaUrl("https://scontent.cdninstagram.com/v/t51.2885-15/s150x150/123_n.jpg"))
        assertFalse(InstagramImageSelector.isAllowedMediaUrl("https://scontent.cdninstagram.com/v/t51.2885-15/123_n.jpg?stp=dst-jpg_e35_p320x320_tt6"))
        assertTrue(InstagramImageSelector.isAllowedMediaUrl("https://scontent.cdninstagram.com/v/t51.2885-15/123_n.jpg?stp=dst-jpg_e35_tt6"))
        assertTrue(InstagramImageSelector.isAllowedMediaUrl("https://scontent.cdninstagram.com/v/t51.2885-15/123_n.jpg?stp=dst-jpg_e35_p1080x1080_tt6"))
    }

    @Test
    fun prefersUncroppedFullResOverSquareCroppedAndSmallPreviews() {
        val cropped = ImageCandidate(
            "https://scontent.cdninstagram.com/v/t51.2885-15/c0.135.1080.1080a/123_n.jpg",
            width = 1080,
            height = 1080
        )
        val smallResized = ImageCandidate(
            "https://scontent.cdninstagram.com/v/t51.2885-15/123_n.jpg?stp=dst-jpg_e35_s640x640_tt6",
            width = 640,
            height = 800
        )
        val fullUncropped = ImageCandidate(
            "https://scontent.cdninstagram.com/v/t51.2885-15/123_n.jpg?stp=dst-jpg_e35_tt6",
            width = 1080,
            height = 1350
        )
        assertEquals(fullUncropped.url, InstagramImageSelector.pickBest(listOf(cropped, smallResized, fullUncropped)))

        // Landscape uncropped still beats a square-cropped sibling with larger pixel area
        val landscapeUncropped = ImageCandidate(
            "https://scontent.cdninstagram.com/v/t51.2885-15/999_n.jpg?stp=dst-jpg_e35_tt6",
            width = 1080,
            height = 608
        )
        assertEquals(landscapeUncropped.url, InstagramImageSelector.pickBest(listOf(cropped, landscapeUncropped)))
    }

    @Test
    fun prefersLargerUncroppedCandidateAndUnresizedOnTies() {
        val hdProportional = ImageCandidate(
            "https://scontent.cdninstagram.com/v/t51.2885-15/123_n.jpg?stp=dst-jpg_e35_p1440x1440_tt6",
            width = 1440,
            height = 1800
        )
        val smallerUnresized = ImageCandidate(
            "https://scontent.cdninstagram.com/v/t51.2885-15/123_n.jpg?stp=dst-jpg_e35_tt6",
            width = 720,
            height = 900
        )
        assertEquals(hdProportional.url, InstagramImageSelector.pickBest(listOf(smallerUnresized, hdProportional)))

        val sameAreaResized = ImageCandidate(
            "https://scontent.cdninstagram.com/v/t51.2885-15/123_n.jpg?stp=dst-jpg_e35_p1080x1080_tt6",
            width = 1080,
            height = 1350
        )
        val sameAreaUnresized = ImageCandidate(
            "https://scontent.cdninstagram.com/v/t51.2885-15/123_n.jpg?stp=dst-jpg_e35_tt6",
            width = 1080,
            height = 1350
        )
        assertEquals(sameAreaUnresized.url, InstagramImageSelector.pickBest(listOf(sameAreaResized, sameAreaUnresized)))
    }

    @Test
    fun canonicalPathKeyMatchesCroppedAndUncroppedSiblings() {
        val croppedPath = "https://scontent.cdninstagram.com/v/t51.2885-15/c0.135.1080.1080a/12345_n.jpg?stp=dst-jpg_e35"
        val resizedPath = "https://scontent.cdninstagram.com/v/t51.2885-15/s640x640/12345_n.jpg?stp=dst-jpg_e35"
        val fullPath = "https://scontent.cdninstagram.com/v/t51.2885-15/12345_n.jpg?stp=dst-jpg_e35_tt6"

        assertEquals(
            InstagramImageSelector.canonicalPathKey(fullPath),
            InstagramImageSelector.canonicalPathKey(croppedPath)
        )
        assertEquals(
            InstagramImageSelector.canonicalPathKey(fullPath),
            InstagramImageSelector.canonicalPathKey(resizedPath)
        )
        assertTrue(InstagramImageSelector.isBetterUrl(fullPath, croppedPath))
        assertTrue(InstagramImageSelector.isBetterUrl(fullPath, resizedPath))
    }

    @Test
    fun picksBestSrcsetAndExtractsDisplayResourcesArrays() {
        val srcset = "https://scontent.cdninstagram.com/v/t51.2885-15/c0.135.1080.1080a/123_n.jpg 1080w, " +
            "https://scontent.cdninstagram.com/v/t51.2885-15/123_n.jpg?stp=dst-jpg_e35_p640x640_tt6 640w, " +
            "https://scontent.cdninstagram.com/v/t51.2885-15/123_n.jpg?stp=dst-jpg_e35_tt6 1080w"
        assertEquals(
            "https://scontent.cdninstagram.com/v/t51.2885-15/123_n.jpg?stp=dst-jpg_e35_tt6",
            InstagramImageSelector.pickBestFromSrcset(srcset)
        )

        val html = """{"display_resources":[{"src":"https://a/1.jpg","config_width":640,"config_height":800},{"src":"https://a/2.jpg","config_width":1080,"config_height":1350}]}"""
        val bodies = InstagramImageSelector.extractJsonArrayBodies(html, "display_resources")
        assertEquals(1, bodies.size)
        assertTrue(bodies[0].contains("https://a/2.jpg"))
    }
}
