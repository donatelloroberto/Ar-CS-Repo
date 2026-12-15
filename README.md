# Arabic Nuvio Providers

Nuvio-compatible local JavaScript scraper repository for Arabic streaming providers:
**FaselHD**, **MyCima**, **CimaLeek**, **EgyBest**, **EgyDead**, and **ArabSeed**.

## Install in Nuvio

1. Push this repo to a **public** GitHub repository (or deploy directly to Vercel).
2. Open **Nuvio → Settings → Plugins → Add Repository**.
3. Paste either:
   - **GitHub Raw:** `https://raw.githubusercontent.com/donatelloroberto/<repo-name>/refs/heads/main/manifest.json`
   - **Vercel:** `https://<your-project>.vercel.app/manifest.json`

## Local Testing (Node 18+)

```powershell
node test.js faselhd 872585 movie
node test.js mycima 1396 tv 1 1
```
