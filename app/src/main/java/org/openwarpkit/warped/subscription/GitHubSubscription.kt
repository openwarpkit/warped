package org.openwarpkit.warped.subscription

import java.net.URI
import java.net.URL
import kotlin.random.Random

internal object GitHubSubscription {
    private const val RAW = "raw.githubusercontent.com"
    private const val MAX_ATTEMPTS = 5
    private val mirrors =
        listOf(
            "cdn.jsdelivr.net",
            "fastly.jsdelivr.net",
            "gcore.jsdelivr.net",
            "cdn.statically.io",
            "raw.bgithub.xyz",
        )
    private val repositoryPart = Regex("[A-Za-z0-9._-]{1,100}")
    private val filePart = Regex("[\\p{L}\\p{N}._ ~+-]+")
    private val publicDomains =
        setOf(
            "github.com",
            "githubusercontent.com",
            "jsdelivr.net",
            "statically.io",
            "githack.com",
            "githubraw.com",
        ) + mirrors

    fun isPublicHost(host: String): Boolean {
        val name = host.lowercase().trimEnd('.')
        return publicDomains.any { name == it || name.endsWith(".$it") }
    }

    fun candidates(source: URL, random: Random): List<URL> {
        val original = listOf(source)
        val uri = source.toURI()
        if (
            !uri.scheme.equals("https", true) ||
                uri.port !in setOf(-1, 443) ||
                uri.rawUserInfo != null ||
                uri.rawFragment != null
        )
            return original
        val host = uri.host?.lowercase() ?: return original
        if (host !in setOf(RAW, "github.com", "www.github.com")) return original
        if (uri.rawQuery != null && uri.rawQuery !in setOf("raw=1", "raw=true")) return original

        val raw = uri.rawPath.drop(1).split('/')
        val decoded = uri.path.drop(1).split('/')
        if (
            raw.size != decoded.size ||
                raw.size < 4 ||
                decoded.any {
                    it == "." || it == ".." || it.isBlank() || !filePart.matches(it)
                }
        )
            return original
        if (!repositoryPart.matches(raw[0]) || !repositoryPart.matches(raw[1])) return original
        val repo = raw[0] + "/" + raw[1]
        val offset =
            when {
                host == RAW -> 2
                raw[2] == "blob" || raw[2] == "raw" -> 3
                else -> return original
            }
        val path = raw.drop(offset)
        val refIndex =
            if (path.firstOrNull() == "refs" && path.getOrNull(1) in setOf("heads", "tags")) 2
            else 0
        if (path.size < refIndex + 2 || !repositoryPart.matches(path[refIndex])) return original
        val ref = path[refIndex]
        val file = path.drop(refIndex + 1).joinToString("/")
        val rawPath = "$repo/" + path.joinToString("/")
        return buildList {
            add(URI("https://$RAW/$rawPath").toURL())
            for (domain in mirrors.shuffled(random).take(MAX_ATTEMPTS - 1)) {
                val location = if (domain == "raw.bgithub.xyz") rawPath else "gh/$repo@$ref/$file"
                add(URI("https://$domain/$location").toURL())
            }
        }
    }
}
