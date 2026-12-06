# TrendWatch

GitHub Actions collects trending data every 3 hours -> `docs/feed.json` in your repo ->
the Android app reads it. GitHub also builds the APK for you, so no Android Studio is needed.

## One-time setup (repo must be PUBLIC, so the app can read feed.json)
1. Create a new public GitHub repo (default branch `main`).
2. Push this folder to it. Pushing starts two workflows automatically:
   - `collect` gathers data and commits `docs/feed.json`
   - `build-apk` builds the app and publishes `TrendWatch.apk` under Releases ("latest")
3. Optional API keys: Settings -> Secrets and variables -> Actions -> New repository secret:
   `YOUTUBE_API_KEY`, `PRODUCTHUNT_TOKEN`, `REDDIT_CLIENT_ID`, `REDDIT_CLIENT_SECRET`.
   Without keys those sources are skipped. After adding any, run `collect` again.
4. On your phone, open the repo -> Releases -> latest -> download `TrendWatch.apk` and install it
   (allow "install unknown apps" for your browser when asked).

## Updating
Edit anything and push; the APK is rebuilt and the same Release is updated. The app is signed with a
fixed key, so new versions install over the old one.

## Customizing
- Regions: `GEOS` in `.github/workflows/collect.yml`
- Subreddits: `SUBS` in `collector/collect.py`
- Alert sensitivity and feed URL: in the app, Settings
