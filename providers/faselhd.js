// Nuvio Local Scraper Plugin: FaselHD
// Self-contained Promise-chain implementation compatible with QuickJS (Nuvio Desktop) & Hermes (Nuvio Mobile)

var PROVIDER_NAME = "FaselHD";
var MAIN_URL = "https://www.faselhds.biz";
var ALT_URL = "https://faselhd.club";
var SEARCH_PATH = "/?s=";
var USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

function getHeaders(referer) {
  return {
    "User-Agent": USER_AGENT,
    "Referer": referer || (MAIN_URL + "/"),
    "Accept-Language": "ar,en-US;q=0.9,en;q=0.8"
  };
}

function normalizeUrl(rawUrl, baseUrl) {
  if (!rawUrl) return null;
  var u = String(rawUrl).trim();
  if (!u || u === "#" || u.indexOf("javascript:") === 0) return null;
  var base = (baseUrl || MAIN_URL).replace(/\/+$/, "");
  if (u.indexOf("http://") === 0 || u.indexOf("https://") === 0) return u;
  if (u.indexOf("//") === 0) return "https:" + u;
  if (u.indexOf("/") === 0) return base + u;
  return base + "/" + u;
}

function normalizeArabicDigits(str) {
  return String(str || "")
    .replace(/[\u0660-\u0669]/g, function (d) { return String(d.charCodeAt(0) - 0x0660); })
    .replace(/[\u06F0-\u06F9]/g, function (d) { return String(d.charCodeAt(0) - 0x06F0); });
}

function inferQuality(text) {
  var s = String(text || "").toLowerCase();
  if (s.indexOf("2160") !== -1 || s.indexOf("4k") !== -1) return "4K";
  if (s.indexOf("1080") !== -1) return "1080p";
  if (s.indexOf("720") !== -1) return "720p";
  if (s.indexOf("480") !== -1) return "480p";
  if (s.indexOf("360") !== -1) return "360p";
  return "Auto";
}

function fetchText(url, referer) {
  return fetch(url, { headers: getHeaders(referer) })
    .then(function (res) {
      if (!res || !res.ok) {
        if (ALT_URL && url.indexOf(MAIN_URL) === 0) {
          var fallback = url.replace(MAIN_URL, ALT_URL);
          return fetch(fallback, { headers: getHeaders(ALT_URL + "/") })
            .then(function (r2) { return r2 && r2.ok ? r2.text() : ""; });
        }
        return "";
      }
      return res.text();
    })
    .catch(function () { return ""; });
}

// Resolve TMDB or IMDb ID to { title, year } for site search
function resolveMetadata(tmdbId, mediaType, userConfig) {
  var idStr = String(tmdbId || "").trim();
  var isTv = mediaType === "tv" || mediaType === "series";
  var cinemetaType = isTv ? "series" : "movie";

  // Direct IMDb ID via Cinemeta
  if (idStr.indexOf("tt") === 0) {
    return fetch("https://v3-cinemeta.strem.io/meta/" + cinemetaType + "/" + idStr + ".json")
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (data) {
        var meta = data && data.meta;
        if (!meta || !meta.name) return null;
        return { title: meta.name, year: meta.year ? String(meta.year).slice(0, 4) : "" };
      })
      .catch(function () { return null; });
  }

  // Numeric TMDB ID (uses optional userConfig.tmdbApiKey or public TMDB-to-Cinemeta bridge)
  var apiKey = userConfig && userConfig.tmdbApiKey ? userConfig.tmdbApiKey : "";
  if (apiKey) {
    var tmdbType = isTv ? "tv" : "movie";
    return fetch("https://api.themoviedb.org/3/" + tmdbType + "/" + idStr + "?api_key=" + encodeURIComponent(apiKey))
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (data) {
        if (!data) return null;
        var title = data.title || data.name || data.original_title || data.original_name || "";
        var date = data.release_date || data.first_air_date || "";
        return title ? { title: title, year: date.slice(0, 4) } : null;
      })
      .catch(function () { return null; });
  }

  // Fallback: Cinemeta / TMDB addon public metadata endpoint
  return fetch("https://94c8cb9f702d-tmdb-addon.baby-beamup.club/meta/" + cinemetaType + "/tmdb:" + idStr + ".json")
    .then(function (r) { return r.ok ? r.json() : null; })
    .then(function (data) {
      var meta = data && data.meta;
      if (!meta || !meta.name) return null;
      return { title: meta.name, year: meta.year ? String(meta.year).slice(0, 4) : "" };
    })
    .catch(function () { return null; });
}

function extractAnchors(html) {
  var results = [];
  var re = /<a\b[^>]*href=["']([^"']+)["'][^>]*>([\s\S]*?)<\/a>/gi;
  var m;
  while ((m = re.exec(html)) !== null) {
    var href = normalizeUrl(m[1], MAIN_URL);
    if (!href) continue;
    var text = m[2].replace(/<[^>]+>/g, " ").replace(/\s+/g, " ").trim();
    results.push({ href: href, text: text });
  }
  return results;
}

function pickBestSearchMatch(html, title, year, isTv) {
  var anchors = extractAnchors(html);
  var needle = title.toLowerCase().replace(/[^a-z0-9\u0600-\u06FF]+/g, " ").trim();
  var words = needle.split(" ").filter(function (w) { return w.length > 2; });
  var best = null;
  var bestScore = 0;

  for (var i = 0; i < anchors.length; i++) {
    var a = anchors[i];
    if (a.href.indexOf(MAIN_URL) !== 0 && (!ALT_URL || a.href.indexOf(ALT_URL) !== 0)) continue;
    if (a.href.indexOf("/category/") !== -1 || a.href.indexOf("/tag/") !== -1 || a.href.indexOf("?s=") !== -1) continue;

    var hay = (a.text + " " + decodeURIComponent(a.href)).toLowerCase();
    var score = 0;
    for (var j = 0; j < words.length; j++) {
      if (hay.indexOf(words[j]) !== -1) score += 2;
    }
    if (year && hay.indexOf(year) !== -1) score += 3;
    if (isTv && (hay.indexOf("series") !== -1 || hay.indexOf("season") !== -1 || hay.indexOf("مسلسل") !== -1)) score += 2;
    if (!isTv && (hay.indexOf("movie") !== -1 || hay.indexOf("film") !== -1 || hay.indexOf("فيلم") !== -1)) score += 1;

    if (score > bestScore) {
      bestScore = score;
      best = a.href;
    }
  }
  return best;
}

function findEpisodeUrl(html, season, episode) {
  var anchors = extractAnchors(html);
  var epNum = String(episode);
  var epRegex = new RegExp("(?:الحلقة|حلقة|episode|ep\\.?)\\s*[:#-]?\\s*0?" + epNum + "(?:\\D|$)", "i");
  for (var i = 0; i < anchors.length; i++) {
    var text = normalizeArabicDigits(anchors[i].text);
    if (epRegex.test(text)) return anchors[i].href;
  }
  return null;
}

function extractDirectStreams(html, pageUrl) {
  var seen = {};
  var streams = [];

  function addStream(rawUrl, formatLabel) {
    var url = normalizeUrl(rawUrl, pageUrl || MAIN_URL);
    if (!url || seen[url]) return;
    seen[url] = true;
    var quality = inferQuality(url);
    streams.push({
      name: PROVIDER_NAME,
      title: PROVIDER_NAME + " • " + quality + " (" + formatLabel + ")",
      url: url,
      quality: quality,
      headers: getHeaders(pageUrl || (MAIN_URL + "/"))
    });
  }

  var m3u8Re = /["'](https?:\/\/[^"'\s]+\.m3u8[^"'\s]*)["']/gi;
  var mp4Re = /["'](https?:\/\/[^"'\s]+\.mp4[^"'\s]*)["']/gi;
  var m;
  while ((m = m3u8Re.exec(html)) !== null) addStream(m[1], "HLS");
  while ((m = mp4Re.exec(html)) !== null) addStream(m[1], "MP4");

  return streams;
}

function extractEmbedUrls(html, pageUrl) {
  var urls = [];
  var seen = {};
  var patterns = [
    /<iframe\b[^>]+(?:src|data-src)=["']([^"']+)["']/gi,
    /data-(?:url|link|embed|src)=["']([^"']+)["']/gi,
    /changeIframe\(["']([^"']+)["']\)/gi
  ];

  for (var p = 0; p < patterns.length; p++) {
    var re = patterns[p];
    var m;
    while ((m = re.exec(html)) !== null) {
      var u = normalizeUrl(m[1], pageUrl || MAIN_URL);
      if (u && !seen[u]) {
        seen[u] = true;
        urls.push(u);
      }
    }
  }
  return urls.slice(0, 6);
}

function getStreams(tmdbId, mediaType, season, episode, userConfig) {
  var isTv = mediaType === "tv" || mediaType === "series";
  return resolveMetadata(tmdbId, mediaType, userConfig)
    .then(function (meta) {
      if (!meta || !meta.title) return [];
      var searchUrl = MAIN_URL + SEARCH_PATH + encodeURIComponent(meta.title);
      return fetchText(searchUrl, MAIN_URL + "/").then(function (searchHtml) {
        if (!searchHtml) return [];
        var itemUrl = pickBestSearchMatch(searchHtml, meta.title, meta.year, isTv);
        if (!itemUrl) return [];
        return fetchText(itemUrl, searchUrl).then(function (itemHtml) {
          if (!itemHtml) return [];
          var targetPromise = Promise.resolve({ url: itemUrl, html: itemHtml });

          if (isTv && episode) {
            var epUrl = findEpisodeUrl(itemHtml, season || 1, episode);
            if (epUrl) {
              targetPromise = fetchText(epUrl, itemUrl).then(function (epHtml) {
                return { url: epUrl, html: epHtml || itemHtml };
              });
            }
          }

          return targetPromise.then(function (page) {
            var direct = extractDirectStreams(page.html, page.url);
            if (direct.length > 0) return direct;

            var embeds = extractEmbedUrls(page.html, page.url);
            if (embeds.length === 0) return [];

            return Promise.all(
              embeds.map(function (embedUrl) {
                return fetchText(embedUrl, page.url).then(function (embedHtml) {
                  return extractDirectStreams(embedHtml, embedUrl);
                });
              })
            ).then(function (nested) {
              var merged = [];
              var dedup = {};
              for (var i = 0; i < nested.length; i++) {
                for (var j = 0; j < nested[i].length; j++) {
                  var s = nested[i][j];
                  if (!dedup[s.url]) {
                    dedup[s.url] = true;
                    merged.push(s);
                  }
                }
              }
              return merged;
            });
          });
        });
      });
    })
    .catch(function () { return []; });
}

if (typeof module !== "undefined" && module.exports) {
  module.exports = { getStreams: getStreams };
}
if (typeof globalThis !== "undefined") {
  globalThis.getStreams = getStreams;
}
