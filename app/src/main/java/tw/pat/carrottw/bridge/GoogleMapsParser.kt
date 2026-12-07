package tw.pat.carrottw.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import tw.pat.carrottw.geo.GeoUtils
import tw.pat.carrottw.model.ParsedDestination
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

object GoogleMapsParser {
    private val URL_REGEX = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val BANG_COORD_REGEX = Regex("""!3d([-+]?\d+(?:\.\d+)?)!4d([-+]?\d+(?:\.\d+)?)""")
    private val QUERY_COORD_REGEX = Regex("""(?:[?&](?:q|ll|destination|daddr|sll|center)=|geo:)([-+]?\d+(?:\.\d+)?)(?:,|%2C)([-+]?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val AT_COORD_REGEX = Regex("""@([-+]?\d+(?:\.\d+)?),([-+]?\d+(?:\.\d+)?)""")
    private val RAW_COORD_REGEX = Regex("""([-+]?\d{1,2}\.\d{3,})\s*,\s*([-+]?\d{1,3}\.\d{3,})""")
    private val PLACE_PATH_REGEX = Regex("""/maps/place/([^/?]+)""")
    private val QUERY_TEXT_REGEX = Regex("""[?&]q=([^&]+)""")
    private val HTML_META_TITLE_REGEX = Regex("""<meta\s+(?:property|name)=["'](?:og:title|title)["']\s+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val HTML_TITLE_REGEX = Regex("""<title>([^<]+)</title>""", RegexOption.IGNORE_CASE)

    private val ALLOWED_HOSTS = setOf(
        "maps.app.goo.gl",
        "goo.gl",
        "www.google.com",
        "maps.google.com",
        "google.com",
        "www.google.com.tw",
        "maps.google.com.tw"
    )

    suspend fun resolveShareText(rawText: String, httpClient: OkHttpClient): ParsedDestination? =
        withContext(Dispatchers.IO) {
            val trimmed = rawText.trim()
            if (trimmed.isEmpty()) return@withContext null

            val candidateUrl = URL_REGEX.find(trimmed)?.value
            var resolvedUrl = candidateUrl
            var htmlSnippet: String? = null

            if (candidateUrl != null && isAllowedMapsUrl(candidateUrl)) {
                val (finalUrl, body) = followRedirectsAndPeekBody(candidateUrl, httpClient)
                if (finalUrl != null) resolvedUrl = finalUrl
                htmlSnippet = body
            }

            extractFromTextAndUrl(trimmed, resolvedUrl, htmlSnippet)
        }

    fun extractFromTextAndUrl(
        rawText: String,
        resolvedUrl: String?,
        htmlSnippet: String? = null
    ): ParsedDestination? {
        val searchHaystack = listOfNotNull(resolvedUrl, htmlSnippet, rawText).joinToString("\n")

        val coords = extractBestCoordinates(resolvedUrl, htmlSnippet, rawText)
            ?: extractBestCoordinates(searchHaystack, null, searchHaystack)
            ?: return null

        val name = extractPlaceName(rawText, resolvedUrl, htmlSnippet) ?: "Google Maps 目的地"
        return ParsedDestination(
            latitude = coords.first,
            longitude = coords.second,
            placeName = name,
            sourceUrl = resolvedUrl
        )
    }

    private fun extractBestCoordinates(
        resolvedUrl: String?,
        htmlSnippet: String?,
        rawText: String
    ): Pair<Double, Double>? {
        val urlPlusHtml = listOfNotNull(resolvedUrl, htmlSnippet).joinToString("\n")

        // 1. Exact pinned place !3d<lat>!4d<lon> (highest precision)
        BANG_COORD_REGEX.findAll(urlPlusHtml).lastOrNull()?.let { m ->
            parseValidPair(m.groupValues[1], m.groupValues[2])?.let { return it }
        }

        // 2. Explicit query / geo coordinates (?q=lat,lon, ll=lat,lon, destination=lat,lon, geo:lat,lon)
        val combinedAll = listOfNotNull(resolvedUrl, rawText, htmlSnippet).joinToString("\n")
        QUERY_COORD_REGEX.find(combinedAll)?.let { m ->
            parseValidPair(m.groupValues[1], m.groupValues[2])?.let { return it }
        }

        // 3. Viewport center @lat,lon
        AT_COORD_REGEX.find(urlPlusHtml)?.let { m ->
            parseValidPair(m.groupValues[1], m.groupValues[2])?.let { return it }
        }

        // 4. Raw decimal lat, lon anywhere in text
        RAW_COORD_REGEX.find(rawText)?.let { m ->
            parseValidPair(m.groupValues[1], m.groupValues[2])?.let { return it }
        }

        return null
    }

    private fun parseValidPair(latStr: String, lonStr: String): Pair<Double, Double>? {
        val lat = latStr.toDoubleOrNull() ?: return null
        val lon = lonStr.toDoubleOrNull() ?: return null
        if (!GeoUtils.isValidCoord(lat, lon)) return null
        if (lat == 0.0 && lon == 0.0) return null
        return Pair(lat, lon)
    }

    private fun extractPlaceName(rawText: String, resolvedUrl: String?, htmlSnippet: String?): String? {
        // First non-URL line of shared text is usually the exact place name from Google Maps app
        val textWithoutUrls = URL_REGEX.replace(rawText, "").trim()
        val firstLine = textWithoutUrls
            .lineSequence()
            .map { it.trim().trim('"', '「', '」') }
            .firstOrNull { line ->
                line.isNotEmpty() &&
                    !RAW_COORD_REGEX.matches(line) &&
                    !line.startsWith("geo:", ignoreCase = true)
            }
        if (!firstLine.isNullOrBlank()) {
            return firstLine.take(120)
        }

        if (!resolvedUrl.isNullOrBlank()) {
            PLACE_PATH_REGEX.find(resolvedUrl)?.let { m ->
                val decoded = decodeUrlPart(m.groupValues[1]).replace('+', ' ').trim()
                if (decoded.isNotEmpty() && !RAW_COORD_REGEX.matches(decoded)) {
                    return decoded.take(120)
                }
            }
            QUERY_TEXT_REGEX.find(resolvedUrl)?.let { m ->
                val decoded = decodeUrlPart(m.groupValues[1]).replace('+', ' ').trim()
                if (decoded.isNotEmpty() && !RAW_COORD_REGEX.matches(decoded)) {
                    return decoded.take(120)
                }
            }
        }

        if (!htmlSnippet.isNullOrBlank()) {
            val metaTitle = HTML_META_TITLE_REGEX.find(htmlSnippet)?.groupValues?.get(1)
                ?: HTML_TITLE_REGEX.find(htmlSnippet)?.groupValues?.get(1)
            val cleaned = metaTitle
                ?.replace(" - Google 地圖", "")
                ?.replace(" - Google Maps", "")
                ?.trim()
            if (!cleaned.isNullOrBlank() && cleaned != "Google Maps") {
                return cleaned.take(120)
            }
        }
        return null
    }

    private fun decodeUrlPart(value: String): String {
        return try {
            URLDecoder.decode(value, StandardCharsets.UTF_8.name())
        } catch (_: Exception) {
            value
        }
    }

    private fun isAllowedMapsUrl(url: String): Boolean {
        val host = url.substringAfter("://", "")
            .substringBefore('/')
            .substringBefore('?')
            .lowercase()
        return ALLOWED_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    private fun followRedirectsAndPeekBody(startUrl: String, client: OkHttpClient): Pair<String?, String?> {
        var current = startUrl.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
        val noRedirectClient = client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        repeat(6) {
            if (!isAllowedMapsUrl(current)) return Pair(current, null)
            val req = Request.Builder()
                .url(current)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
                .build()
            try {
                noRedirectClient.newCall(req).execute().use { resp ->
                    val location = resp.header("Location")
                    if (resp.code in 300..399 && !location.isNullOrBlank()) {
                        val nextUrl = resp.request.url.resolve(location)?.toString() ?: return Pair(current, null)
                        current = nextUrl.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
                        return@repeat
                    }
                    val body = if (resp.isSuccessful) {
                        resp.body?.string()?.take(262_144)
                    } else null
                    return Pair(current, body)
                }
            } catch (_: Exception) {
                return Pair(current, null)
            }
        }
        return Pair(current, null)
    }
}
