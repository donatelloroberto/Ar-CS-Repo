# Ar-CS-Repo — Arabic CloudStream Extensions

A collection of Arabic content providers for [CloudStream](https://github.com/recloudstream/cloudstream).

## Providers

| Provider | Version | Content Types |
|----------|---------|---------------|
| **FaselHD** | 13 | Movies, TV Series, Anime, Asian Drama |
| **MyCima** | 7 | Movies, TV Series |
| **CimaLeek** | 7 | Movies, TV Series, Anime, Asian Drama |
| **EgyBest** | 7 | Movies, TV Series |
| **EgyDead** | 7 | Movies, TV Series, Anime |
| **ArabSeed** | 7 | Movies, TV Series |

## Installation

1. Open CloudStream
2. Go to **Settings → Extensions → Add Repository**
3. Enter the repository URL:
   `https://raw.githubusercontent.com/donatelloroberto/Ar-CS-Repo/builds/repo.json`
4. Install the providers you want

## Building Locally

```bash
# Build all .cs3 plugins and generate build/plugins.json
./gradlew make makePluginsJson

# Build a specific provider
./gradlew :FaselHD:make
```

## Automated Deployment (GitHub Actions)

Enable **Settings → Actions → General → Workflow permissions → Read and write permissions** on GitHub.
Every push to `main`/`master` (or manual workflow run) compiles all `.cs3` plugins, generates `plugins.json`, and publishes them to the `builds` branch automatically.
