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

class EgyDead : MainAPI() {
    override var mainUrl = "https://egydead.media"
    override var name = "EgyDead"
    override val hasMainPage = true
    override var lang = "ar"
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries,
        TvType.Anime
    )

    private val cfKiller = CloudflareKiller()

    override val mainPage = mainPageOf(
        "$mainUrl/page/movies?page=" to "أفلام",
        "$mainUrl/episode/?page=" to "أحدث الحلقات",
        "$mainUrl/category/arabic-movies/?page=" to "أفلام عربية",
        "$mainUrl/category/anime-movie/?page=" to "أفلام انمي"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val document = ArabicProviderUtils.safeGet(request.data + page, mainUrl, cfKiller).document
        val home = document.select("div.Block--Item, article.MovieBlock, .blockItem").mapNotNull {
            it.toSearchResult()
        }
        return newHomePageResponse(request.name, home, hasNext = home.isNotEmpty())
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val anchor = selectFirst("a") ?: return null
        val rawTitle = selectFirst("h3, .title")?.text()?.trim()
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
            href.contains("/series/", ignoreCase = true) ||
                href.contains("/season/", ignoreCase = true) ||
                href.contains("/episode/", ignoreCase = true) ||
                href.contains("مسلسل") -> TvType.TvSeries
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
        return document.select("div.Block--Item, article.MovieBlock, .blockItem").mapNotNull {
            it.toSearchResult()
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val document = ArabicProviderUtils.safeGet(url, mainUrl, cfKiller).document

        val rawTitle = document.selectFirst("h1.Title, .post-title h1, h1")?.text()?.trim()
            ?: return null
        val poster = ArabicProviderUtils.extractPoster(
            document.selectFirst(".poster img, .Poster img, img.Poster"),
            mainUrl
        )
        val description = document.selectFirst(".story p, .Description, .synopsis, .plot")?.text()?.trim()
        val year = ArabicProviderUtils.extractYear(
            document.selectFirst(".year, .Year")?.text()
        ) ?: ArabicProviderUtils.extractYear(rawTitle)
        val title = ArabicProviderUtils.cleanArabicTitle(rawTitle, year)
        val tags = document.select(".genres a, .category a")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }

        val seasonElements = document.select(".Seasons a, .seasons-list a")
        val episodes = mutableListOf<Episode>()

        // Fetch seasons first in parallel; only fall back to direct episode list if none found
        if (seasonElements.isNotEmpty()) {
            val fetched = coroutineScope {
                seasonElements.mapIndexed { idx, season ->
                    async {
                        val seasonHref = ArabicProviderUtils.normalizeUrl(season.attr("href"), mainUrl)
                            ?: return@async emptyList<Episode>()
                        val seasonNum = ArabicProviderUtils.extractSeasonNumber(season.text()) ?: (idx + 1)
                        try {
                            val seasonDoc = ArabicProviderUtils.safeGet(seasonHref, mainUrl, cfKiller).document
                            seasonDoc.select(".EpsList a, .episodes-list a, a.episode").mapNotNull { ep ->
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
            document.select(".EpsList a, .episodes-list a, a.episode").forEach { ep ->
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
            serverSelectors = ".WatchServers a, .serversList a, .servers a, li[data-link], li[data-url]",
            downloadSelectors = ".DownloadLinks a, .downloads a, a.download",
            subtitleCallback = subtitleCallback,
            callback = callback
        )
    }
}
