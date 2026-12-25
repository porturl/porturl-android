# Automated App Screenshots

Screenshots for `porturl-android` are generated automatically in CI using [`aglose/apksim`](https://github.com/aglose/apksim) against the **unmodified signed release APK** running in offline **Demo Mode**, with theme-aware Android status bar and gesture navigation bar overlays composited cleanly via Pillow, and committed directly to `main`.

## Directory Layout

Because Gradle Play Publisher requires Play Store graphics under `app/src/main/play/`, Phone & Tablet screenshots live separately from Foldable & Desktop screenshots:

- **Google Play Developer API-managed (uploaded via `./gradlew :app:publishReleaseListing`):**
  - `app/src/main/play/listings/<locale>/graphics/phone-screenshots/` — `1080×1920` (9:16 portrait, `400dpi` / `432×768 dp`)
  - `app/src/main/play/listings/<locale>/graphics/tablet-screenshots/` — `1200×1920` (7" tablet, 10:16 portrait, `320dpi`)
  - `app/src/main/play/listings/<locale>/graphics/large-tablet-screenshots/` — `2560×1600` (10" tablet, 16:10 landscape, `320dpi`)
- **Play Console UI-only (bundled into `screenshots-<tag>.zip` on each GitHub Release):**
  - `docs/screenshots/<locale>/foldable/` — `1840×1840` (1:1 inner, `400dpi`), `2048×1536` (4:3 inner landscape, `320dpi`), and `1080×1728` (10:16 folded outer portrait, `480dpi`)
  - `docs/screenshots/<locale>/desktop/` — `1920×1080` (16:9 ChromeOS / Android Desktop, `240dpi`)

Supported locales: `en-US`, `de-DE`.

### Captured Screens (standard profiles: Phone, 7" Tablet, 10" Tablet, Desktop)

1. `01-dashboard-light.png` — Dashboard (Grid, Light)
2. `02-dashboard-dark.png` — Dashboard (Grid, Dark)
3. `03-dashboard-list.png` — Dashboard (List, Dark)
4. `04-add-application.png` — Add Application (Light, icon suggestions for `Portainer`)
5. `05-users-admin.png` — Manage Users (Light, Admin persona)
6. `06-settings.png` — Settings (Dark, Appearance & Color)
7. `07-login.png` — Login Screen (Light)

### Captured Screens (Foldable)

1. `01-unfolded-1x1-dashboard-light.png` — Dashboard Grid (Unfolded 1:1, Light)
2. `02-unfolded-1x1-add-application.png` — Add Application (Unfolded 1:1, Light)
3. `03-unfolded-4x3-dashboard-dark.png` — Dashboard Grid (Unfolded 4:3, Dark)
4. `04-unfolded-4x3-users-light.png` — Manage Users (Unfolded 4:3, Light)
5. `05-folded-10x16-dashboard-list.png` — Dashboard List (Folded 10:16, Dark)
6. `06-folded-10x16-login.png` — Login Screen (Folded 10:16, Light)

## Gallery (`en-US`)

### Phone (`app/src/main/play/listings/en-US/graphics/phone-screenshots/`)

| Dashboard (Light) | Dashboard (Dark) | List View | Add Application |
| :---: | :---: | :---: | :---: |
| ![Phone Dashboard Light](../../app/src/main/play/listings/en-US/graphics/phone-screenshots/01-dashboard-light.png) | ![Phone Dashboard Dark](../../app/src/main/play/listings/en-US/graphics/phone-screenshots/02-dashboard-dark.png) | ![Phone List View](../../app/src/main/play/listings/en-US/graphics/phone-screenshots/03-dashboard-list.png) | ![Phone Add Application](../../app/src/main/play/listings/en-US/graphics/phone-screenshots/04-add-application.png) |

| Manage Users | Settings | Login |
| :---: | :---: | :---: |
| ![Phone Manage Users](../../app/src/main/play/listings/en-US/graphics/phone-screenshots/05-users-admin.png) | ![Phone Settings](../../app/src/main/play/listings/en-US/graphics/phone-screenshots/06-settings.png) | ![Phone Login](../../app/src/main/play/listings/en-US/graphics/phone-screenshots/07-login.png) |

### 7" Tablet (`app/src/main/play/listings/en-US/graphics/tablet-screenshots/`)

| Dashboard (Light) | Dashboard (Dark) | List View | Add Application |
| :---: | :---: | :---: | :---: |
| ![7-inch Tablet Dashboard Light](../../app/src/main/play/listings/en-US/graphics/tablet-screenshots/01-dashboard-light.png) | ![7-inch Tablet Dashboard Dark](../../app/src/main/play/listings/en-US/graphics/tablet-screenshots/02-dashboard-dark.png) | ![7-inch Tablet List View](../../app/src/main/play/listings/en-US/graphics/tablet-screenshots/03-dashboard-list.png) | ![7-inch Tablet Add Application](../../app/src/main/play/listings/en-US/graphics/tablet-screenshots/04-add-application.png) |

### 10" Tablet (`app/src/main/play/listings/en-US/graphics/large-tablet-screenshots/`)

| Dashboard (Light) | Dashboard (Dark) |
| :---: | :---: |
| ![10-inch Tablet Dashboard Light](../../app/src/main/play/listings/en-US/graphics/large-tablet-screenshots/01-dashboard-light.png) | ![10-inch Tablet Dashboard Dark](../../app/src/main/play/listings/en-US/graphics/large-tablet-screenshots/02-dashboard-dark.png) |

| Add Application | Manage Users |
| :---: | :---: |
| ![10-inch Tablet Add Application](../../app/src/main/play/listings/en-US/graphics/large-tablet-screenshots/04-add-application.png) | ![10-inch Tablet Manage Users](../../app/src/main/play/listings/en-US/graphics/large-tablet-screenshots/05-users-admin.png) |

### Foldable (`docs/screenshots/en-US/foldable/`)

| Unfolded 1:1 Dashboard (Light) | Unfolded 1:1 Add App | Unfolded 4:3 Dashboard (Dark) |
| :---: | :---: | :---: |
| ![Foldable 1:1 Dashboard Light](./en-US/foldable/01-unfolded-1x1-dashboard-light.png) | ![Foldable 1:1 Add App](./en-US/foldable/02-unfolded-1x1-add-application.png) | ![Foldable 4:3 Dashboard Dark](./en-US/foldable/03-unfolded-4x3-dashboard-dark.png) |

| Unfolded 4:3 Manage Users | Folded 10:16 List View | Folded 10:16 Login |
| :---: | :---: | :---: |
| ![Foldable 4:3 Manage Users](./en-US/foldable/04-unfolded-4x3-users-light.png) | ![Foldable 10:16 List View](./en-US/foldable/05-folded-10x16-dashboard-list.png) | ![Foldable 10:16 Login](./en-US/foldable/06-folded-10x16-login.png) |

### Desktop (`docs/screenshots/en-US/desktop/`)

| Dashboard (Light) | Add Application |
| :---: | :---: |
| ![Desktop Dashboard Light](./en-US/desktop/01-dashboard-light.png) | ![Desktop Add Application](./en-US/desktop/04-add-application.png) |

*(German captures are available under the matching `de-DE` folders in both `app/src/main/play/listings/de-DE/graphics/` and `docs/screenshots/de-DE/`.)*

## Running Locally

Requirements: Docker, Python 3, and Pillow (`python3-pil` / `pip install pillow`).

```bash
# Generate all form factors and locales (with system bars)
python3 scripts/generate-screenshots.py --apk path/to/app-release.apk

# Generate a single profile and locale without system bar overlays
python3 scripts/generate-screenshots.py --apk path/to/app-release.apk --profiles phone --locales en-US --no-system-bars

# Validate strings.xml keys and existing screenshot directories (no Docker)
python3 scripts/generate-screenshots.py --validate-only
```

## CI & Google Play Publishing

- **Snapshot builds (`.github/workflows/build.yml`):**
  - The `screenshots` job runs after `build` on `main` pushes (skipping `chore(main): release ` and `chore(screenshots): ` commits) or via `workflow_dispatch` (`update_screenshots: true`).
  - Installs Pillow (`python3-pil`) and `oxipng` (best effort), clears stale PNGs before generating, and commits updates back to `main` (via `RELEASE_TOKEN`, or a rolling auto-merge PR on `chore/automated-screenshots` if ruleset-blocked) only when PNGs actually change.
  - The `release-snapshot` job publishes the `.aab` and generated release notes to Google Play's `internal` track using Gradle Play Publisher and Workload Identity Federation (`google-github-actions/auth`).
- **Release publishing (`.github/workflows/publish-release.yml`):**
  - Uploads the signed `.aab` and release notes to the `alpha` track via `./gradlew :app:publishReleaseBundle`.
  - Uploads changed Play-supported screenshots via `./gradlew :app:publishReleaseListing` (leaving text descriptions untouched).
  - Attaches `screenshots-<tag>.zip` (including `foldable` and `desktop` captures) to the GitHub Release.

### Required Play Console Permissions & Managed Publishing

- In **Play Console → Users and permissions**, grant the CI service account (`github-action-publish@august-apogee-487912-h3.iam.gserviceaccount.com`) **Manage store presence** in addition to release permissions.
- **Managed Publishing:** Store listing updates (including screenshots) affect the public Main Store Listing. With **Managed Publishing** enabled in Play Console (**Publishing overview**), Google still reviews uploads immediately, but holds approved changes in *"Changes ready to publish"* until you publish them manually. Without Managed Publishing, approved screenshot updates go live automatically after review.
