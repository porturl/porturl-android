# Automated App Screenshots

Screenshots for `porturl-android` are generated automatically in CI using [`aglose/apksim`](https://github.com/aglose/apksim) against the **unmodified signed release APK** running in offline **Demo Mode**, and committed directly to `main` so they can be reused for Google Play, READMEs, and the website.

## Directory Layout

Google Play Developer API-supported screenshot sets live in [Gradle Play Publisher](https://github.com/Triple-T/gradle-play-publisher)'s standard layout and are uploaded automatically on release by `./gradlew :app:publishReleaseListing`:

- `app/src/main/play/listings/<locale>/graphics/phone-screenshots/` — `1080×1920` (9:16 portrait)
- `app/src/main/play/listings/<locale>/graphics/tablet-screenshots/` — `1200×1920` (7" tablet, 10:16 portrait)
- `app/src/main/play/listings/<locale>/graphics/large-tablet-screenshots/` — `2560×1600` (10" tablet, 16:10 landscape)

Additional form factors that Google Play's Developer API does **not** yet expose an `AppImageType` enum for are stored under `docs/screenshots/` and bundled into `screenshots-<tag>.zip` on each GitHub Release for manual upload in Play Console:

- `docs/screenshots/<locale>/foldable/` — `1840×1840` (1:1 inner), `2048×1536` (4:3 inner landscape), and `1080×1728` (10:16 folded outer portrait)
- `docs/screenshots/<locale>/desktop/` — `1920×1080` (16:9 ChromeOS / Android Desktop)

Supported locales: `en-US`, `de-DE`.

### Captured Screens (per standard profile)

1. `01-dashboard-light.png` — Dashboard (Grid, Light, default Indigo palette)
2. `02-dashboard-dark.png` — Dashboard (Grid, Dark, default Indigo palette)
3. `03-dashboard-list-ocean.png` — Dashboard (List, Dark, Ocean palette)
4. `04-dashboard-forest-light.png` — Dashboard (Grid, Light, Forest palette)
5. `05-settings-theme.png` — Settings / Appearance & Color Picker (Dark, Ocean palette)
6. `06-users-admin.png` — Manage Users (Light, Admin persona)

### Captured Screens (foldable)

1. `01-unfolded-1x1-dashboard-light.png`
2. `02-unfolded-1x1-dashboard-dark.png`
3. `03-unfolded-4x3-dashboard-dark-ocean.png`
4. `04-unfolded-4x3-users-light.png`
5. `05-folded-10x16-dashboard-light.png`
6. `06-folded-10x16-dashboard-dark-list.png`

## Running Locally

Requirements: Docker and Python 3.

```bash
# Generate all form factors and locales
python3 scripts/generate-screenshots.py --apk path/to/app-release.apk

# Generate a single profile and locale
python3 scripts/generate-screenshots.py --apk path/to/app-release.apk --profiles phone --locales en-US

# Validate strings.xml keys and existing screenshot directories (no Docker)
python3 scripts/generate-screenshots.py --validate-only
```

## CI & Google Play Publishing

- **Snapshot builds (`.github/workflows/build.yml`):**
  - The `screenshots` job runs after `build` on `main` pushes (skipping `chore(main): release ` and `chore(screenshots): ` commits) or via `workflow_dispatch` (`update_screenshots: true`).
  - Screenshots are optimized with `oxipng` when available and committed back to `main` with `[skip ci]` only when files actually change.
  - The `release-snapshot` job publishes the `.aab` and generated release notes to Google Play's `internal` track using Gradle Play Publisher and Workload Identity Federation (`google-github-actions/auth`).
- **Release publishing (`.github/workflows/publish-release.yml`):**
  - Uploads the signed `.aab` and release notes to the `alpha` track via `./gradlew :app:publishReleaseBundle`.
  - Uploads changed Play-supported screenshots via `./gradlew :app:publishReleaseListing` (leaving text descriptions untouched).
  - Attaches `screenshots-<tag>.zip` (including `foldable` and `desktop` captures) to the GitHub Release.

### Required Play Console Permissions & Managed Publishing

- In **Play Console → Users and permissions**, grant the CI service account (`github-action-publish@august-apogee-487912-h3.iam.gserviceaccount.com`) **Manage store presence** in addition to release permissions.
- **Managed Publishing:** Store listing updates (including screenshots) affect the public Main Store Listing. With **Managed Publishing** enabled in Play Console (**Publishing overview**), Google still reviews uploads immediately, but holds approved changes in *"Changes ready to publish"* until you publish them manually. Without Managed Publishing, approved screenshot updates go live automatically after review.
