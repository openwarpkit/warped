package org.openwarpkit.warped

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProjectLinksTest {
    @Test
    fun linksAreDistinctAndUseTheIntendedDestinations() {
        val links =
            with(ProjectLinks) {
                listOf(
                    AUTHOR,
                    SUPPORT,
                    SOURCE,
                    LICENSES,
                    RELEASES,
                    CHANNEL,
                    WARP_CHANNEL,
                    CHAT,
                    FORUM,
                    ISSUES,
                )
            }
        assertEquals(10, links.distinct().size)
        for (link in links) {
            val uri = URI(link)
            assertEquals("https", uri.scheme)
            assertNull(uri.rawUserInfo)
        }
        assertEquals("https://pay.cloudtips.ru/p/74c885a8", ProjectLinks.SUPPORT)
        assertEquals("https://t.me/+Yr77WgKrgu01Y2Ni", ProjectLinks.CHANNEL)
        assertEquals("https://t.me/warp_1_1_1_1", ProjectLinks.WARP_CHANNEL)
        assertEquals("https://t.me/+uP82UlLX6Ls3ZDdi", ProjectLinks.CHAT)
        assertEquals("https://4pda.to/forum/index.php?showtopic=1132753", ProjectLinks.FORUM)
        assertEquals("https://github.com/nellimonix", ProjectLinks.AUTHOR)
        val project = "https://github.com/openwarpkit/warped"
        assertEquals(project, ProjectLinks.SOURCE)
        assertEquals("$project/releases/latest", ProjectLinks.RELEASES)
        assertEquals("$project/issues", ProjectLinks.ISSUES)
        assertEquals("$project/blob/main/THIRD_PARTY_NOTICES.md", ProjectLinks.LICENSES)
    }
}
