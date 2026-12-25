# porturl Android App

## Monitoring & Observability (Grafana Cloud)

This application uses the **OpenTelemetry Android Agent** for Real User Monitoring (RUM). It automatically captures crashes, ANRs, screen transitions, and network traces.

### Configuration

Monitoring is disabled by default if the authentication token is missing. To enable it, you must provide your Grafana Cloud OTLP credentials.

#### Using `local.properties` (Recommended for Local Dev)
Add the following to your `local.properties` file:
```properties
OTLP_ENDPOINT=https://otlp-gateway-prod-us-east-0.grafana.net/otlp
OTLP_AUTH=Basic <your_base64_auth_token>
```

#### Using Environment Variables (Recommended for CI/CD)
The build script also checks for these project properties:
- `OTLP_ENDPOINT`
- `OTLP_AUTH`

Example build command:
```bash
./gradlew assembleRelease -POTLP_AUTH="Basic <your_token>"
```

### Features
- **Privacy First:** Users can opt out of telemetry entirely via the app settings.
- **Distributed Tracing:** Traces are automatically propagated to the backend using W3C Trace Context.
- **Crash Reporting:** Uncaught exceptions and ANRs are sent to Grafana Cloud.
- **Auto-Instrumentation:** Screen changes and OkHttp network calls are automatically instrumented.

## Screenshots

Automated Demo Mode screenshots across phone, 7" tablet, 10" tablet, foldable, and desktop form factors (`en-US` and `de-DE`) are generated in CI with `aglose/apksim` and committed directly to `main`:

- **Phone & Tablet (Google Play Store / GPP):** [`app/src/main/play/listings/en-US/graphics/`](app/src/main/play/listings/en-US/graphics/) (`phone-screenshots/`, `tablet-screenshots/`, `large-tablet-screenshots/`)
- **Foldable & Desktop:** [`docs/screenshots/en-US/`](docs/screenshots/en-US/) (`foldable/`, `desktop/`)

| Phone (Dashboard) | Phone (Add App) | Desktop (Dashboard) |
| :---: | :---: | :---: |
| ![Phone Dashboard Light](app/src/main/play/listings/en-US/graphics/phone-screenshots/01-dashboard-light.png) | ![Phone Add Application](app/src/main/play/listings/en-US/graphics/phone-screenshots/04-add-application.png) | ![Desktop Dashboard Light](docs/screenshots/en-US/desktop/01-dashboard-light.png) |

See the full gallery (all 5 form factors + `en-US`/`de-DE` notes, local commands, and Play Console setup) in [`docs/screenshots/README.md`](docs/screenshots/README.md).
