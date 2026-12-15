package com.arabic.common

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.*
import com.lagradost.nicehttp.NiceResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

object ArabicProviderUtils {

    const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val CF_MARKERS = listOf(
        "Just a moment...",
        "cf-browser-verification",
        "challenge-platform",
        "Attention Required! | Cloudflare",
        "لحظة من فضلك"
    )

    private val ARABIC_BOILERPLATE_REGEX = Regex(
        """(مشاهدة|تحميل|فيلم|مسلسل|انمي|أنمي|مترجم|مترجمة|مدبلج|مدبلجة|اون لاين|أون لاين|اونلاين|كامل|كاملة|بجودة عالية|HD|WEB-DL|BluRay)""",
        RegexOption.IGNORE_CASE
    )

    private val YEAR_REGEX = Regex("""\b(19\d{2}|20\d{2})\b""")
    private val EPISODE_KEYWORD_REGEX = Regex(
        """(?:الحلقة|حلقة|ح|episode|ep\.?)\s*[:#\-]?\s*(\d+)""",
        RegexOption.IGNORE_CASE
    )
    private val SEASON_KEYWORD_REGEX = Regex(
        """(?:الموسم|موسم|الجزء|جزء|season|s)\s*[:#\-]?\s*(\d+)""",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_NUMBER_REGEX = Regex("""(\d+)\s*$""")
    private val ANY_NUMBER_REGEX = Regex("""(\d+)""")
    private val M3U8_SCRIPT_REGEX = Regex("""["'](https?://[^"'\s]+\.m3u8[^"'\s]*)["']""")
    private val MP4_SCRIPT_REGEX = Regex("""["'](https?://[^"'\s]+\.mp4[^"'\s]*)["']""")

    fun defaultHeaders(mainUrl: String): Map<String, String> = mapOf(
        "User-Agent" to DEFAULT_USER_AGENT,
        "Referer" to "${mainUrl.trimEnd('/')}/",
        "Accept-Language" to "ar,en-US;q=0.9,en;q=0.8"
    )

    fun isCloudflareBlocked(response: NiceResponse): Boolean {
        if (response.code == 403 || response.code == 503 || response.code == 429) return true
        val body = response.text
        return CF_MARKERS.any { body.contains(it, ignoreCase = true) }
    }

    /**
     * Fetches a URL with proper status-code & Cloudflare challenge detection,
     * falling back to CloudflareKiller instead of silently ignoring HTTP 403/503.
     * Never swallows coroutine CancellationException.
     */
    suspend fun safeGet(
        url: String,
        mainUrl: String,
        cfKiller: CloudflareKiller,
        headers: Map<String, String> = emptyMap(),
        fallbackUrl: String? = null,
        timeout: Long = 30L
    ): NiceResponse {
        val mergedHeaders = defaultHeaders(mainUrl) + headers
        val firstResponse = try {
            app.get(url, headers = mergedHeaders, timeout = timeout)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        if (firstResponse != null && !isCloudflareBlocked(firstResponse) && firstResponse.code in 200..399) {
            return firstResponse
        }

        delay(400)
        val retryUrl = fallbackUrl ?: url
        val retryHeaders = mergedHeaders + mapOf(
            "Cache-Control" to "no-cache",
            "Pragma" to "no-cache"
        )
        return app.get(
            retryUrl,
            headers = retryHeaders,
            interceptor = cfKiller,
            timeout = maxOf(timeout, 60L)
        )
    }

    fun normalizeUrl(rawUrl: String?, baseUrl: String): String? {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotBlank() } ?: return null
        if (trimmed.startsWith("javascript:", ignoreCase = true) || trimmed == "#") return null
        val cleanBase = baseUrl.trimEnd('/')
        return when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("/") -> "$cleanBase$trimmed"
            else -> "$cleanBase/$trimmed"
        }
    }

    fun extractPoster(element: Element?, baseUrl: String): String? {
        if (element == null) return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "data-image", "src")
            .firstNotNullOfOrNull { attr ->
                element.attr(attr).trim().takeIf { it.isNotBlank() && !it.startsWith("data:image") }
            }
            ?: Regex("""url\(["']?([^"')]+)["']?\)""")
                .find(element.attr("style"))
                ?.groupValues?.getOrNull(1)
        return normalizeUrl(raw, baseUrl)
    }

    fun normalizeArabicDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '\u0660'..'\u0669' -> sb.append('0' + (ch - '\u0660'))
                in '\u06F0'..'\u06F9' -> sb.append('0' + (ch - '\u06F0'))
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun extractYear(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val normalized = normalizeArabicDigits(text)
        return YEAR_REGEX.find(normalized)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    fun extractEpisodeNumber(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val normalized = normalizeArabicDigits(text)
        EPISODE_KEYWORD_REGEX.find(normalized)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        val withoutYear = YEAR_REGEX.replace(normalized, "").trim()
        TRAILING_NUMBER_REGEX.find(withoutYear)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        return ANY_NUMBER_REGEX.find(withoutYear)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    fun extractSeasonNumber(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val normalized = normalizeArabicDigits(text)
        SEASON_KEYWORD_REGEX.find(normalized)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        val withoutYear = YEAR_REGEX.replace(normalized, "").trim()
        return ANY_NUMBER_REGEX.find(withoutYear)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    fun cleanArabicTitle(rawTitle: String, year: Int? = null): String {
        var cleaned = rawTitle
        if (year != null) {
            cleaned = cleaned.replace(year.toString(), "")
        }
        cleaned = ARABIC_BOILERPLATE_REGEX.replace(cleaned, "")
            .replace(Regex("""[\(\[\{]\s*[\)\]\}]"""), "")
            .replace(Regex("""\s{2,}"""), " ")
            .trim(' ', '-', '|', ':', '–', '—')
        return cleaned.ifBlank { rawTitle.trim() }
    }

    fun parseSearchQuality(quality: String?): SearchQuality? {
        if (quality.isNullOrBlank()) return null
        val q = quality.trim()
        return when {
            q.contains("2160", ignoreCase = true) || q.contains("4K", ignoreCase = true) -> SearchQuality.UHD
            q.contains("BLURAY", ignoreCase = true) || q.contains("BD", ignoreCase = true) -> SearchQuality.BlueRay
            q.contains("WEB", ignoreCase = true) -> SearchQuality.WebRip
            q.contains("HDCAM", ignoreCase = true) -> SearchQuality.HdCam
            q.contains("CAM", ignoreCase = true) -> SearchQuality.Cam
            q.contains("1080", ignoreCase = true) || q.contains("720", ignoreCase = true) ||
                q.contains("HD", ignoreCase = true) -> SearchQuality.HD
            else -> getQualityFromString(q)
        }
    }

    fun inferVideoQuality(text: String): Int = when {
        text.contains("2160", ignoreCase = true) || text.contains("4k", ignoreCase = true) -> Qualities.P2160.value
        text.contains("1080") -> Qualities.P1080.value
        text.contains("720") -> Qualities.P720.value
        text.contains("480") -> Qualities.P480.value
        text.contains("360") -> Qualities.P360.value
        else -> Qualities.Unknown.value
    }

    fun sortAndDeduplicateEpisodes(episodes: List<Episode>): List<Episode> {
        return episodes
            .distinctBy { it.data }
            .sortedWith(compareBy<Episode>({ it.season ?: 1 }, { it.episode ?: Int.MAX_VALUE }))
    }

    /**
     * Unified parallel, deduplicated media link extraction across watch buttons,
     * server tabs, iframes, HTML5 video sources, download links, and inline scripts.
     */
    suspend fun extractMediaLinks(
        document: Document,
        providerName: String,
        mainUrl: String,
        cfKiller: CloudflareKiller,
        serverSelectors: String,
        downloadSelectors: String = ".DownloadLinks a, .downloads a, .download a, a.download, a.dl",
        watchButtonSelectors: String = "a.watchBtn, a.WatchBtn, a.watch-btn, a[href*='/watch']",
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val seenUrls = ConcurrentHashMap.newKeySet<String>()
        val foundAny = AtomicBoolean(false)

        val wrappedCallback: (ExtractorLink) -> Unit = { link ->
            if (seenUrls.add("link:${link.url}")) {
                foundAny.set(true)
                callback.invoke(link)
            }
        }

        val docsToScan = mutableListOf(document)

        // Follow dedicated /watch/ subpage if present and distinct
        val watchHref = document.selectFirst(watchButtonSelectors)
            ?.attr("href")
            ?.let { normalizeUrl(it, mainUrl) }
        if (!watchHref.isNullOrBlank() && watchHref != document.location() && seenUrls.add("doc:$watchHref")) {
            try {
                docsToScan.add(safeGet(watchHref, mainUrl, cfKiller).document)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep scanning primary document
            }
        }

        val extractorTargets = LinkedHashSet<String>()
        val directStreams = LinkedHashSet<Pair<String, String>>() // url to label

        for (doc in docsToScan) {
            // 1. Server tabs/buttons
            doc.select(serverSelectors).forEach { el ->
                val raw = listOf("data-url", "data-link", "data-embed", "data-src", "href")
                    .firstNotNullOfOrNull { attr -> el.attr(attr).trim().takeIf { it.isNotBlank() } }
                normalizeUrl(raw, mainUrl)?.let { extractorTargets.add(it) }
            }

            // 2. Embedded iframes
            doc.select("iframe").forEach { iframe ->
                val raw = iframe.attr("src").ifBlank { iframe.attr("data-src") }
                normalizeUrl(raw, mainUrl)?.let { extractorTargets.add(it) }
            }

            // 3. Direct HTML5 <video><source> tags
            doc.select("video source, source").forEach { source ->
                val src = normalizeUrl(source.attr("src"), mainUrl)
                if (!src.isNullOrBlank() && (src.contains(".mp4", true) || src.contains(".m3u8", true))) {
                    directStreams.add(src to providerName)
                }
            }

            // 4. Direct download links
            doc.select(downloadSelectors).forEach { dl ->
                val dlUrl = normalizeUrl(dl.attr("href"), mainUrl)
                if (!dlUrl.isNullOrBlank() && (dlUrl.contains(".mp4", true) || dlUrl.contains(".m3u8", true))) {
                    val label = dl.text().trim().ifBlank { "Direct" }
                    directStreams.add(dlUrl to "$providerName - $label")
                }
            }

            // 5. Inline <script> HLS / MP4 URLs
            doc.select("script").forEach { script ->
                val scriptData = script.data()
                if (scriptData.isBlank()) return@forEach
                M3U8_SCRIPT_REGEX.findAll(scriptData).forEach { m ->
                    directStreams.add(m.groupValues[1] to "$providerName - HLS")
                }
                MP4_SCRIPT_REGEX.findAll(scriptData).forEach { m ->
                    directStreams.add(m.groupValues[1] to "$providerName - MP4")
                }
            }
        }

        coroutineScope {
            val extractorJobs = extractorTargets.map { targetUrl ->
                async {
                    if (!seenUrls.add("ext:$targetUrl")) return@async
                    try {
                        if (loadExtractor(targetUrl, mainUrl, subtitleCallback, wrappedCallback)) {
                            foundAny.set(true)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Individual extractor failure should not abort sibling servers
                    }
                }
            }

            val directJobs = directStreams.map { (streamUrl, label) ->
                async {
                    if (!seenUrls.add("direct:$streamUrl")) return@async
                    try {
                        if (streamUrl.contains(".m3u8", ignoreCase = true)) {
                            val generated = M3u8Helper.generateM3u8(
                                source = providerName,
                                streamUrl = streamUrl,
                                referer = mainUrl
                            )
                            if (generated.isNotEmpty()) {
                                generated.forEach(wrappedCallback)
                            } else {
                                wrappedCallback(
                                    newExtractorLink(
                                        source = providerName,
                                        name = label,
                                        url = streamUrl,
                                        type = ExtractorLinkType.M3U8
                                    ) {
                                        this.referer = mainUrl
                                        this.quality = inferVideoQuality("$label $streamUrl")
                                    }
                                )
                            }
                        } else {
                            wrappedCallback(
                                newExtractorLink(
                                    source = providerName,
                                    name = label,
                                    url = streamUrl,
                                    type = ExtractorLinkType.VIDEO
                                ) {
                                    this.referer = mainUrl
                                    this.quality = inferVideoQuality("$label $streamUrl")
                                }
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Skip broken direct stream
                    }
                }
            }

            (extractorJobs + directJobs).awaitAll()
        }

        return foundAny.get()
    }
}
