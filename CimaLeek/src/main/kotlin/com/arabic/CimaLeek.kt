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

class CimaLeek : MainAPI() {
    override var mainUrl = "https://cimaleek.to"
    override var name = "CimaLeek"
    override val hasMainPage = true
    override var lang = "ar"
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries,
        TvType.Anime,
        TvType.AsianDrama
    )

    private val cfKiller = CloudflareKiller()

    override val mainPage = mainPageOf(
        "$mainUrl/movies-list/?page=" to "أفلام",
        "$mainUrl/series-list/?page=" to "مسلسلات",
        "$mainUrl/category/anime-movies/?page=" to "أفلام انمي",
        "$mainUrl/category/anime-series/?page=" to "مسلسلات انمي",
        "$mainUrl/category/asian-aflam/?page=" to "أفلام آسيوية",
        "$mainUrl/category/asian-series/?page=" to "مسلسلات آسيوية"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val document = ArabicProviderUtils.safeGet(request.data + page, mainUrl, cfKiller).document
        val home = document.select(".MovieBlock, .movie-card, article").mapNotNull {
            it.toSearchResult()
        }
        return newHomePageResponse(request.name, home, hasNext = home.isNotEmpty())
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val anchor = selectFirst("a") ?: return null
        val rawTitle = selectFirst("h3, .title, span.title")?.text()?.trim()
            ?: anchor.attr("title").ifBlank { anchor.text() }.trim()
        if (rawTitle.isBlank()) return null

        val href = ArabicProviderUtils.normalizeUrl(anchor.attr("href"), mainUrl) ?: return null
        val posterUrl = ArabicProviderUtils.extractPoster(selectFirst("img"), mainUrl)
        val year = ArabicProviderUtils.extractYear(rawTitle)
        val title = ArabicProviderUtils.cleanArabicTitle(rawTitle, year)
        val quality = selectFirst(".quality, .ql")?.text()

        val type = when {
            href.contains("anime", ignoreCase = true) || rawTitle.contains("انمي") || rawTitle.contains("أنمي") ->
                TvType.Anime
            href.contains("asian", ignoreCase = true) -> TvType.AsianDrama
            href.contains("/series/", ignoreCase = true) ||
                href.contains("/seasons/", ignoreCase = true) ||
                href.contains("/episodes/", ignoreCase = true) ||
                rawTitle.contains("مسلسل") -> TvType.TvSeries
            else -> TvType.Movie
        }

        return if (type == TvType.Movie) {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = posterUrl
                this.year = year
                this.quality = ArabicProviderUtils.parseSearchQuality(quality)
            }
        } else {
            newTvSeriesSearchResponse(title, href, type) {
                this.posterUrl = posterUrl
                this.year = year
                this.quality = ArabicProviderUtils.parseSearchQuality(quality)
            }
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encodedQuery = URLEncoder.encode(query, "UTF-8")
        val document = ArabicProviderUtils.safeGet("$mainUrl/?s=$encodedQuery", mainUrl, cfKiller).document
        return document.select(".MovieBlock, .movie-card, article").mapNotNull {
            it.toSearchResult()
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val document = ArabicProviderUtils.safeGet(url, mainUrl, cfKiller).document

        val rawTitle = document.selectFirst("h1.Title, h1.title, .post-title h1, h1")?.text()?.trim()
            ?: return null
        val poster = ArabicProviderUtils.extractPoster(
            document.selectFirst(".poster img, .Poster img, img.poster"),
            mainUrl
        )
        val description = document.selectFirst(".story, .description, .plot, .synopsis")?.text()?.trim()
        val year = ArabicProviderUtils.extractYear(
            document.selectFirst(".year, span.year")?.text()
        ) ?: ArabicProviderUtils.extractYear(rawTitle)
        val title = ArabicProviderUtils.cleanArabicTitle(rawTitle, year)
        val tags = document.select(".genres a, .genre a, .category a")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
        val duration = document.selectFirst(".runtime, .duration")?.text()?.let {
            Regex("""(\d+)""").find(ArabicProviderUtils.normalizeArabicDigits(it))?.groupValues?.getOrNull(1)?.toIntOrNull()
        }

        val seasonElements = document.select(".seasons-list a, .Seasons a, a.season")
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
                            seasonDoc.select(".episodes-list a, .EpsList a, a.episode").mapNotNull { ep ->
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
            document.select(".episodes-list a, .EpsList a, a.episode").forEach { ep ->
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
                this.duration = duration
            }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = poster
                this.plot = description
                this.year = year
                this.tags = tags
                this.duration = duration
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
            serverSelectors = ".servers a, .serversList li, li[data-url], button[data-url]",
            subtitleCallback = subtitleCallback,
            callback = callback
        )
    }
}
