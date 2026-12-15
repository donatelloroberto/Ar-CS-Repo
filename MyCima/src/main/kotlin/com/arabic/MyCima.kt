package com.arabic

import com.arabic.common.ArabicProviderUtils
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jsoup.nodes.Element
import java.net.URLEncoder

class MyCima : MainAPI() {
    override var mainUrl = "https://my-cima.video"
    override var name = "MyCima"
    override val hasMainPage = true
    override var lang = "ar"
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries
    )

    private val cfKiller = CloudflareKiller()

    override val mainPage = mainPageOf(
        "$mainUrl/category/movies/page/" to "أفلام",
        "$mainUrl/category/series/page/" to "مسلسلات",
        "$mainUrl/category/arabic-movies/page/" to "أفلام عربية",
        "$mainUrl/category/arabic-series/page/" to "مسلسلات عربية"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val document = ArabicProviderUtils.safeGet(request.data + page, mainUrl, cfKiller).document
        val home = document.select(".GridItem, .Thumb--GridItem, .post-item, .movie-item, article.item")
            .mapNotNull { it.toSearchResult() }
        return newHomePageResponse(request.name, home, hasNext = home.isNotEmpty())
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val anchor = selectFirst("a") ?: return null
        val rawTitle = selectFirst("strong, h3, .title, h2")?.text()?.trim()
            ?: anchor.attr("title").trim()
        if (rawTitle.isBlank()) return null

        val href = ArabicProviderUtils.normalizeUrl(anchor.attr("href"), mainUrl) ?: return null
        val posterUrl = ArabicProviderUtils.extractPoster(
            selectFirst("img, span.BG--GridItem"),
            mainUrl
        )
        val year = ArabicProviderUtils.extractYear(rawTitle)
        val title = ArabicProviderUtils.cleanArabicTitle(rawTitle, year)
        val quality = selectFirst(".quality, .ql")?.text()

        val isSeries = href.contains("series", ignoreCase = true) ||
            href.contains("مسلسل") ||
            href.contains("season", ignoreCase = true) ||
            href.contains("episode", ignoreCase = true)

        return if (isSeries) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = posterUrl
                this.year = year
                this.quality = ArabicProviderUtils.parseSearchQuality(quality)
            }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = posterUrl
                this.year = year
                this.quality = ArabicProviderUtils.parseSearchQuality(quality)
            }
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encodedQuery = URLEncoder.encode(query, "UTF-8")
        val document = ArabicProviderUtils.safeGet("$mainUrl/?s=$encodedQuery", mainUrl, cfKiller).document
        return document.select(".GridItem, .Thumb--GridItem, .post-item, .movie-item, article.item, .search-result")
            .mapNotNull { it.toSearchResult() }
    }

    override suspend fun load(url: String): LoadResponse? {
        val document = ArabicProviderUtils.safeGet(url, mainUrl, cfKiller).document

        val rawTitle = document.selectFirst("h1.title, h1, .post-title")?.text()?.trim()
            ?: return null
        val poster = ArabicProviderUtils.extractPoster(
            document.selectFirst(".Poster--Single-begin span, .poster img, img.poster, .thumbnail img"),
            mainUrl
        )
        val description = document.selectFirst(".StoryMovieContent, .description, .story, .plot, .synopsis, p.content")
            ?.text()?.trim()
        val year = ArabicProviderUtils.extractYear(
            document.selectFirst(".year, span.year")?.text()
        ) ?: ArabicProviderUtils.extractYear(rawTitle)
        val title = ArabicProviderUtils.cleanArabicTitle(rawTitle, year)
        val tags = document.select(".genre a, .genres a, .tags a")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }

        val seasonElements = document.select(".List--Seasons--Episodes a, .seasons a, .season-list a, a.season")
        val episodes = mutableListOf<Episode>()

        if (seasonElements.isNotEmpty()) {
            val fetched = coroutineScope {
                seasonElements.mapIndexed { idx, season ->
                    async {
                        val seasonHref = ArabicProviderUtils.normalizeUrl(season.attr("href"), mainUrl)
                            ?: return@async emptyList<Episode>()
                        val seasonNum = ArabicProviderUtils.extractSeasonNumber(season.text()) ?: (idx + 1)
                        try {
                            val seasonDoc = ArabicProviderUtils.safeGet(seasonHref, mainUrl, cfKiller).document
                            seasonDoc.select(".Episodes--Seasons--Episodes a, .episodes a, .episode-list a, a.episode")
                                .mapNotNull { ep ->
                                    val epHref = ArabicProviderUtils.normalizeUrl(ep.attr("href"), mainUrl)
                                        ?: return@mapNotNull null
                                    val epTitle = ep.text().trim()
                                    newEpisode(epHref) {
                                        this.name = epTitle
                                        this.season = seasonNum
                                        this.episode = ArabicProviderUtils.extractEpisodeNumber(epTitle)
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
            episodes.addAll(fetched)
        }

        if (episodes.isEmpty()) {
            document.select(".Episodes--Seasons--Episodes a, .episodes a, .episode-list a, a.episode").forEach { ep ->
                val epHref = ArabicProviderUtils.normalizeUrl(ep.attr("href"), mainUrl) ?: return@forEach
                val epTitle = ep.text().trim()
                episodes.add(
                    newEpisode(epHref) {
                        this.name = epTitle
                        this.season = 1
                        this.episode = ArabicProviderUtils.extractEpisodeNumber(epTitle)
                    }
                )
            }
        }

        val sortedEpisodes = ArabicProviderUtils.sortAndDeduplicateEpisodes(episodes)

        return if (sortedEpisodes.isNotEmpty()) {
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, sortedEpisodes) {
                this.posterUrl = poster
                this.plot = description
                this.year = year
                this.tags = tags
            }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = poster
                this.plot = description
                this.year = year
                this.tags = tags
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = ArabicProviderUtils.safeGet(data, mainUrl, cfKiller).document
        return ArabicProviderUtils.extractMediaLinks(
            document = document,
            providerName = name,
            mainUrl = mainUrl,
            cfKiller = cfKiller,
            serverSelectors = ".WatchServersList li, .servers a, .server-list a, button[data-url], li[data-url]",
            subtitleCallback = subtitleCallback,
            callback = callback
        )
    }
}
