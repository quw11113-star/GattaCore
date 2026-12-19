package io.gatta.core.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCheckerTest {

    @Test
    fun newerPatchVersionIsNewer() {
        assertTrue(AppUpdateChecker.isNewer("3.0.7", "3.0.6"))
    }

    @Test
    fun sameVersionIsNotNewer() {
        assertFalse(AppUpdateChecker.isNewer("3.0.6", "3.0.6"))
    }

    @Test
    fun olderVersionIsNotNewer() {
        assertFalse(AppUpdateChecker.isNewer("3.0.5", "3.0.6"))
    }

    @Test
    fun missingSegmentsCountAsZero() {
        assertTrue(AppUpdateChecker.isNewer("3.1", "3.0.9"))
        assertFalse(AppUpdateChecker.isNewer("3.0", "3.0.1"))
    }

    @Test
    fun vPrefixIsIgnored() {
        assertTrue(AppUpdateChecker.isNewer("v3.1.0", "3.0.6"))
        assertFalse(AppUpdateChecker.isNewer("v3.0.6", "3.0.6"))
    }

    @Test
    fun debugSuffixIsIgnored() {
        assertFalse(AppUpdateChecker.isNewer("3.0.6", "3.0.6-debug"))
        assertTrue(AppUpdateChecker.isNewer("3.0.10", "3.0.9-debug"))
    }

    @Test
    fun buildMetadataIsIgnored() {
        assertFalse(AppUpdateChecker.isNewer("3.0.6", "3.0.6+a1b2c3d"))
        assertFalse(AppUpdateChecker.isNewer("3.0.6", "3.0.6-debug+a1b2c3d"))
        assertTrue(AppUpdateChecker.isNewer("3.0.7", "3.0.6+a1b2c3d"))
    }

    @Test
    fun parsesReleaseFromAbsoluteRedirectUrl() {
        val parsed = AppUpdateChecker.parseReleaseFromRedirectUrl(
            "https://github.com/quw11113-star/GattaCore/releases/tag/v3.11.227",
        )
        assertEquals(
            AppLatestRelease(
                version = "3.11.227",
                url = "https://github.com/quw11113-star/GattaCore/releases/tag/v3.11.227",
            ),
            parsed,
        )
    }

    @Test
    fun parsesReleaseFromRelativeAndDecoratedRedirectUrl() {
        val rel = AppUpdateChecker.parseReleaseFromRedirectUrl(
            "/quw11113-star/GattaCore/releases/tag/v3.11.228",
        )
        assertEquals(
            AppLatestRelease(
                version = "3.11.228",
                url = "https://github.com/quw11113-star/GattaCore/releases/tag/v3.11.228",
            ),
            rel,
        )

        val decorated = AppUpdateChecker.parseReleaseFromRedirectUrl(
            "https://github.com/quw11113-star/GattaCore/releases/tag/v3.11.228/?ref=app#top",
        )
        assertEquals(
            AppLatestRelease(
                version = "3.11.228",
                url = "https://github.com/quw11113-star/GattaCore/releases/tag/v3.11.228",
            ),
            decorated,
        )

        assertTrue(AppUpdateChecker.isNewer("3.11.228", "3.11.227-debug"))
    }

    @Test
    fun returnsNullForNonTagRedirectUrl() {
        assertNull(
            AppUpdateChecker.parseReleaseFromRedirectUrl(
                "https://github.com/quw11113-star/GattaCore/releases",
            ),
        )
        assertNull(AppUpdateChecker.parseReleaseFromRedirectUrl(""))
    }
}
