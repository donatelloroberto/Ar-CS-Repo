package com.arabic

import com.arabic.common.ArabicProviderUtils
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*
import com.lagradost.nicehttp.requestCreator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class FaselHD : MainAPI() {
    override var mainUrl = "https://www.faselhds.biz"
    private val alternativeUrl = "https://faselhd.club"
    override var name = "FaselHD"
    override val hasMainPage = true
    override var lang = "ar"
    override val usesWebView = true
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries,
        TvType.Anime,
        TvType.AsianDrama
    )

    private val cfKiller = CloudflareKiller()

    private fun String.getIntFromText(): Int? {
        return Regex("""\d+""").find(ArabicProviderUtils.normalizeArabicDigits(this))
            ?.groupValues?.firstOrNull()?.toIntOrNull()
    }

    override val mainPage = mainPageOf(
        "$mainUrl/all-movies/page/" to "جميع الافلام",
        "$mainUrl/movies_top_views/page/" to "الافلام الاعلي مشاهدة",
        "$mainUrl/dubbed-movies/page/" to "الأفلام المدبلجة",
        "$mainUrl/movies_top_imdb/page/" to "الافلام الاعلي تقييما IMDB",
        "$mainUrl/series/page/" to "مسلسلات",
        "$mainUrl/recent_series/page/" to "المضاف حديثا",
        "$mainUrl/anime/page/" to "الأنمي"
    )

    private fun Element.toSearchResult(): SearchResponse? {
        val anchor = selectFirst("div.postDiv a, a") ?: return null
        val url = ArabicProviderUtils.normalizeUrl(anchor.attr("href"), mainUrl) ?: return null
        val img = selectFirst("div.postDiv img, img")
        val posterUrl = ArabicProviderUtils.extractPoster(img, mainUrl)
        val rawTitle = img?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
            ?: selectFirst(".h1, h3, .title")?.text()?.trim()
            ?: anchor.attr("title").trim()
        if (rawTitle.isBlank()) return null

        val qualityText = selectFirst(".quality")?.text()?.replace(Regex("""1080p\s*|-"""), "")
        val year = ArabicProviderUtils.extractYear(rawTitle)
        val cleanTitle = ArabicProviderUtils.cleanArabicTitle(rawTitle, year)
        val headers = cfKiller.getCookieHeaders(mainUrl).toMap()

        val type = when {
            rawTitle.contains("انمي") || rawTitle.contains("أنمي") || url.contains("/anime/") -> TvType.Anime
            rawTitle.contains("فيلم") || url.contains("/movies/") -> TvType.Movie
            else -> TvType.TvSeries
        }

        return if (type == TvType.Movie) {
            newMovieSearchResponse(cleanTitle, url, TvType.Movie) {
                this.posterUrl = posterUrl
                this.year = year
                this.quality = ArabicProviderUtils.parseSearchQuality(qualityText)
                this.posterHeaders = headers
            }
        } else {
            newTvSeriesSearchResponse(cleanTitle, url, type) {
                this.posterUrl = posterUrl
                this.year = year
                this.quality = ArabicProviderUtils.parseSearchQuality(qualityText)
                this.posterHeaders = headers
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val targetUrl = request.data + page
        val fallbackUrl = targetUrl.replace(mainUrl, alternativeUrl)
        val doc = ArabicProviderUtils.safeGet(
            url = targetUrl,
            mainUrl = mainUrl,
            cfKiller = cfKiller,
            fallbackUrl = fallbackUrl,
            timeout = 60L
        ).document

        val list = doc.select("div#postList div.postDiv").mapNotNull { it.toSearchResult() }
        return newHomePageResponse(request.name, list, hasNext = list.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val doc = ArabicProviderUtils.safeGet(
            url = "$mainUrl/?s=$q",
            mainUrl = mainUrl,
            cfKiller = cfKiller,
            fallbackUrl = "$alternativeUrl/?s=$q",
            timeout = 60L
        ).document

        return doc.select("div#postList div.postDiv").mapNotNull { it.toSearchResult() }
    }

    override suspend fun load(url: String): LoadResponse? {
        val fallbackUrl = url.replace(mainUrl, alternativeUrl)
        val doc = ArabicProviderUtils.safeGet(
            url = url,
            mainUrl = mainUrl,
            cfKiller = cfKiller,
            fallbackUrl = fallbackUrl,
            timeout = 60L
        ).document

        val rawTitle = doc.selectFirst("h1, title")?.text()
            ?.replace(" - فاصل إعلاني", "")
            ?.trim()
            ?: return null

        val isMovie = doc.select("div.epAll a").isEmpty() && doc.select("div#seasonList div.seasonDiv").isEmpty()
        val posterUrl = ArabicProviderUtils.extractPoster(
            doc.selectFirst("div.posterImg img") ?: doc.selectFirst("div.seasonDiv.active img"),
            mainUrl
        )

        val infoItems = doc.select("div#singleList > div")
        val year = infoItems.firstOrNull { it.text().contains(Regex("سنة|موعد")) }
            ?.text()?.let { ArabicProviderUtils.extractYear(it) }
            ?: ArabicProviderUtils.extractYear(rawTitle)

        val title = ArabicProviderUtils.cleanArabicTitle(rawTitle, year)

        val duration = infoItems.firstOrNull { it.text().contains(Regex("مدة|توقيت")) }
            ?.text()?.getIntFromText()

        val tags = doc.select("div#singleList div:contains(تصنيف) a")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }

        val recommendations = doc.select("div#postList div.postDiv").mapNotNull { it.toSearchResult() }
        val synopsis = doc.selectFirst("div.singleDesc p, div.singleDesc")?.text()?.trim()
        val headers = cfKiller.getCookieHeaders(mainUrl).toMap()

        return if (isMovie) {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = posterUrl
                this.year = year
                this.plot = synopsis
                this.duration = duration
                this.tags = tags
                this.recommendations = recommendations
                this.posterHeaders = headers
            }
        } else {
            val activeSeasonNum = ArabicProviderUtils.extractSeasonNumber(
                doc.selectFirst("div.seasonDiv.active div.title")?.text()
            ) ?: 1

            val episodes = mutableListOf<Episode>()
            doc.select("div.epAll a").forEach { ep ->
                val epHref = ArabicProviderUtils.normalizeUrl(ep.attr("href"), mainUrl) ?: return@forEach
                val epText = ep.text().trim()
                episodes.add(
                    newEpisode(epHref) {
                        this.name = epText
                        this.season = activeSeasonNum
                        this.episode = ArabicProviderUtils.extractEpisodeNumber(epText)
                    }
                )
            }

            val otherSeasonEpisodes = coroutineScope {
                doc.select("div#seasonList div.seasonDiv")
                    .not(".active")
                    .map { seasonElement ->
                        async {
                            try {
                                val onclick = seasonElement.attr("onclick")
                                val id = Regex("""[?&]p=(\d+)""").find(onclick)?.groupValues?.getOrNull(1)
                                    ?: return@async emptyList<Episode>()
                                val seasonDoc = ArabicProviderUtils.safeGet(
                                    url = "$mainUrl/?p=$id",
                                    mainUrl = mainUrl,
                                    cfKiller = cfKiller,
                                    fallbackUrl = "$alternativeUrl/?p=$id",
                                    timeout = 45L
                                ).document
                                val seasonNum = ArabicProviderUtils.extractSeasonNumber(
                                    seasonDoc.selectFirst("div.seasonDiv.active div.title")?.text()
                                        ?: seasonElement.text()
                                ) ?: 1
                                seasonDoc.select("div.epAll a").mapNotNull { ep ->
                                    val epHref = ArabicProviderUtils.normalizeUrl(ep.attr("href"), mainUrl)
                                        ?: return@mapNotNull null
                                    val epText = ep.text().trim()
                                    newEpisode(epHref) {
                                        this.name = epText
                                        this.season = seasonNum
                                        this.episode = ArabicProviderUtils.extractEpisodeNumber(epText)
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }
                    }.awaitAll().flatten()
            }

            episodes.addAll(otherSeasonEpisodes)
            val sortedEpisodes = ArabicProviderUtils.sortAndDeduplicateEpisodes(episodes)

            newTvSeriesLoadResponse(title, url, TvType.TvSeries, sortedEpisodes) {
                this.duration = duration
                this.posterUrl = posterUrl
                this.year = year
                this.plot = synopsis
                this.tags = tags
                this.recommendations = recommendations
                this.posterHeaders = headers
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = ArabicProviderUtils.safeGet(
            url = data,
            mainUrl = mainUrl,
            cfKiller = cfKiller,
            fallbackUrl = data.replace(mainUrl, alternativeUrl),
            timeout = 60L
        ).document

        val seen = ConcurrentHashMap.newKeySet<String>()
        val foundAny = AtomicBoolean(false)

        val emitLink: (ExtractorLink) -> Unit = { link ->
            if (seen.add(link.url)) {
                foundAny.set(true)
                callback.invoke(link)
            }
        }

        // Collect iframe + server tab URLs (including onclick="player_iframe.location.href = '...'")
        val iframeUrls = LinkedHashSet<String>()
        doc.select("iframe[name='player_iframe'], iframe").forEach { iframe ->
            val src = iframe.attr("src").ifBlank { iframe.attr("data-src") }
            ArabicProviderUtils.normalizeUrl(src, mainUrl)?.let { iframeUrls.add(it) }
        }
        doc.select(".tabs-ul li[onclick], ul.tabs-ul li[onclick]").forEach { tab ->
            val onclick = tab.attr("onclick")
            Regex("""['"](https?://[^'"]+)['"]""").find(onclick)?.groupValues?.getOrNull(1)?.let {
                iframeUrls.add(it)
            }
        }

        val downloadUrl = ArabicProviderUtils.normalizeUrl(
            doc.selectFirst(".downloadLinks a")?.attr("href"),
            mainUrl
        )

        coroutineScope {
            val jobs = mutableListOf<kotlinx.coroutines.Deferred<Unit>>()

            if (!downloadUrl.isNullOrBlank()) {
                jobs += async {
                    try {
                        val player = app.post(
                            downloadUrl,
                            interceptor = cfKiller,
                            referer = mainUrl,
                            timeout = 60L
                        ).document
                        val directLink = ArabicProviderUtils.normalizeUrl(
                            player.selectFirst("div.dl-link a")?.attr("href"),
                            mainUrl
                        )
                        if (!directLink.isNullOrBlank()) {
                            emitLink(
                                newExtractorLink(
                                    source = this@FaselHD.name,
                                    name = "${this@FaselHD.name} Download",
                                    url = directLink,
                                    type = ExtractorLinkType.VIDEO
                                ) {
                                    this.referer = this@FaselHD.mainUrl
                                    this.quality = ArabicProviderUtils.inferVideoQuality(directLink)
                                }
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Ignore download source failure
                    }
                }
            }

            iframeUrls.forEach { embedUrl ->
                jobs += async {
                    try {
                        val resolved = WebViewResolver(
                            Regex("""\.m3u8""")
                        ).resolveUsingWebView(
                            requestCreator("GET", embedUrl, referer = mainUrl)
                        ).first

                        val m3u8Url = resolved?.url?.toString()
                        if (!m3u8Url.isNullOrBlank()) {
                            val generated = M3u8Helper.generateM3u8(
                                this@FaselHD.name,
                                m3u8Url,
                                referer = mainUrl
                            )
                            if (generated.isNotEmpty()) {
                                generated.forEach(emitLink)
                            } else {
                                emitLink(
                                    newExtractorLink(
                                        source = this@FaselHD.name,
                                        name = "${this@FaselHD.name} HLS",
                                        url = m3u8Url,
                                        type = ExtractorLinkType.M3U8
                                    ) {
                                        this.referer = this@FaselHD.mainUrl
                                    }
                                )
                            }
                        } else {
                            if (loadExtractor(embedUrl, mainUrl, subtitleCallback, emitLink)) {
                                foundAny.set(true)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Ignore single embed failure
                    }
                }
            }

            jobs.awaitAll()
        }

        return foundAny.get()
    }
}
