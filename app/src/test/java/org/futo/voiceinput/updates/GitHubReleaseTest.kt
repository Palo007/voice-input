package org.futo.voiceinput.updates

import org.junit.Assert.*
import org.junit.Test

class GitHubReleaseTest {
    private fun release(tag: String = "palo-1.4.4", prerelease: Boolean = false,
                        name: String = "futo-voice-input-moonshine-dev-v1.4.4-dev-abc1234-devRelease.apk",
                        url: String = "$FORK_RELEASES_URL/download/$tag/$name") = """
        {"tag_name":"$tag","draft":false,"prerelease":$prerelease,
         "assets":[{"name":"$name","browser_download_url":"$url"}],
         "ignored_future_field":true}
    """.trimIndent()

    @Test fun parsesStableForkApk() {
        val result = parseGitHubRelease(release())!!
        assertEquals("1.4.4", result.nextVersionString)
        assertTrue(result.githubRelease)
    }

    @Test fun rejectsPrereleasesMissingApksAndOtherRepositories() {
        assertNull(parseGitHubRelease(release(prerelease = true)))
        assertNull(parseGitHubRelease(release(tag = "palo-1.4.4-beta.1")))
        assertNull(parseGitHubRelease(release(tag = "v1.4.4")))
        assertNull(parseGitHubRelease(release(url = "https://example.com/update.apk")))
        assertNull(parseGitHubRelease(release().replace("\"draft\":false", "\"draft\":true")))
        assertNull(parseGitHubRelease(release(name = "other-dev-v1.4.4-abc1234-devRelease.apk")))
        assertNull(parseGitHubRelease(release(name = "futo-voice-input-moonshine-dev-v1.4.40-abc1234-devRelease.apk")))
        assertNull(parseGitHubRelease(release(name = "futo-voice-input-moonshine-dev-v1.4.4-abc1234.zip")))
    }

    @Test fun rejectsAReleaseWithTwoMatchingApks() {
        val name = "futo-voice-input-moonshine-dev-v1.4.4-dev-def5678-devDebug.apk"
        val second = """{"name":"$name","browser_download_url":"$FORK_RELEASES_URL/download/palo-1.4.4/$name"},"""
        assertNull(parseGitHubRelease(release().replace("\"assets\":[", "\"assets\":[$second")))
    }

    @Test fun comparesVersionsNumericallyAndHandlesFlavorSuffixes() {
        assertTrue(isNewerRelease("1.10.0", "1.9.9-moonshine"))
        assertFalse(isNewerRelease("1.4.4", "1.4.4-moonshine"))
        assertFalse(isNewerRelease("1.4.3", "1.4.4-moonshine"))
        assertTrue(isNewerRelease("1.4.4", "1.4.4-harper-beta.1-moonshine"))
        assertFalse(isNewerRelease("1.4.4", "1.5.0-beta.1-moonshine"))
        assertFalse(isNewerRelease("invalid", "1.4.4"))
    }

    @Test fun ignoresCachedUpstreamResults() {
        assertNull(UpdateResult.fromString("""{"nextVersion":999,"apkUrl":"https://voiceinput.futo.org/app.apk","nextVersionString":"9.0.0"}"""))
    }
}
