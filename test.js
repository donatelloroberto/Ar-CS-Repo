// Local Node.js 18+ test runner for Nuvio providers
// Usage: node test.js faselhd 872585 movie
//        node test.js mycima 1396 tv 1 1

const path = require("path");

const [,, slug = "faselhd", tmdbId = "872585", mediaType = "movie", season, episode] = process.argv;
const providerPath = path.resolve(__dirname, "providers", `${slug}.js`);
const { getStreams } = require(providerPath);

console.log(`Testing ${slug} -> ${mediaType} ${tmdbId}${season ? ` S${season}E${episode}` : ""}...`);
getStreams(tmdbId, mediaType, season ? Number(season) : undefined, episode ? Number(episode) : undefined)
  .then((streams) => {
    console.log(`Found ${streams.length} stream(s):`);
    console.log(JSON.stringify(streams, null, 2));
  })
  .catch((err) => {
    console.error("Error:", err);
    process.exit(1);
  });
