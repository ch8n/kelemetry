![Kelemetry Banner](./system-design-canvas/banner.png?v=2)

# Kelemetry

Lightweight Kotlin/JVM telemetry & observability library (`:kelemetry-core`) with a **Compose Multiplatform Web (Wasm)** Bento dashboard (`:dashboard-web`), embedded **SQLite 30-day rolling retention**, **Grafana-style filtering**, and a built-in **Settings & Playground** tab for tracking AI agent actions, LLM calls, HTTP requests, tool executions, latencies, tokens, costs, and errors.

---

## System Design Diagrams

> Interactive HTML source artboards live in [`system-design-canvas/`](./system-design-canvas/).

### 1. Architecture & Sinks (SQLite WAL + Compose Wasm Bento UI)
![Kelemetry Architecture & Sinks](./system-design-canvas/01-observability-architecture-sinks.png?v=2)

### 2. Trace, Span & Action Lifecycle
![Trace, Span & Action Lifecycle](./system-design-canvas/02-trace-span-action-lifecycle.png?v=2)

### 3. Live Dashboard HTTP/SSE API & Controls
![Live Dashboard API & Controls](./system-design-canvas/03-live-dashboard-api-controls.png?v=2)

---

## Install from GitHub

### JitPack (Recommended — No Token Needed)

```kotlin
repositories {
    maven("https://jitpack.io")
}

dependencies {
    implementation("com.github.ch8n.kelemetry:kelemetry-core:v0.1.0")
}
```

### Published Package (GitHub Packages)

Package page: [github.com/ch8n/kelemetry/packages/3507817](https://github.com/ch8n/kelemetry/packages/3507817)

Unlike JitPack, GitHub Packages requires a GitHub Personal Access Token with `read:packages` scope in `~/.gradle/gradle.properties` (`gpr.user` / `gpr.key`):

```kotlin
repositories {
    maven {
        url = uri("https://maven.pkg.github.com/ch8n/kelemetry")
        credentials {
            username = findProperty("gpr.user") as String? ?: System.getenv("GITHUB_ACTOR")
            password = findProperty("gpr.key") as String? ?: System.getenv("GITHUB_TOKEN")
        }
    }
}

dependencies {
    implementation("io.kelemetry:kelemetry-core:0.1.0")
}
```

---

## Quick Usage (Timber-Style — No Wrappers Required)

```kotlin
import io.kelemetry.*

Kelemetry.init(
    KelemetryConfig(
        dbPath = "kelemetry.db",      // null disables SQLite
        retentionDays = 30,
        jsonlPath = "events.jsonl",   // optional
        dashboardPort = 8790,         // null disables embedded server
    )
)

// Flat one-line calls (just like Timber)
Kelemetry.i("agent.started", mapOf("user" to "chetan"))
Kelemetry.http("POST /v1/chat/completions", durationMs = 184, statusCode = 200)
Kelemetry.llm("gpt-4o-mini", promptTokens = 412, completionTokens = 168, durationMs = 940, costUsd = 0.0012)
Kelemetry.tool("search_docs", durationMs = 25, attrs = mapOf("query" to "OkHttp SSE"))
Kelemetry.e("rate_limit_hit", message = "HTTP 429: Retry-After=2s")

// Or pin a traceId / sessionId once without nesting blocks
val log = Kelemetry.tag(traceId = Kelemetry.newTraceId(), sessionId = "sess-1")
log.i("turn.start")
log.llm("gpt-4o-mini", promptTokens = 120, completionTokens = 64, durationMs = 420)
log.tool("fetch_weather", durationMs = 38)
```

---

## Modules

```text
kelemetry/
├── kelemetry-core/        # Kotlin/JVM library, SQLite 30-day sink & HTTP/SSE server
├── dashboard-web/         # Compose Multiplatform Web (Wasm) Bento UI + Playground
├── playground/            # Runnable demo seeding multi-step traces
├── system-design-canvas/  # HTML + PNG architecture diagrams & canvas.json
└── .github/workflows/     # CI & GitHub Packages publish workflow (on v* tags)
```

---

## Run Locally (Live Reload)

```bash
# Terminal 1 — API + SSE + SQLite server (:8790)
gradle :playground:run --args="--port=8790"

# Terminal 2 — Compose Web Wasm UI with live reload (:8080, proxies /api -> :8790)
gradle :dashboard-web:wasmJsBrowserDevelopmentRun --continuous

# Run unit & SQLite retention tests
gradle :kelemetry-core:test

# Smoke test (ephemeral port, prints summary, exits)
gradle :playground:run --args="--smoke"
```

---

## Querying & Filtering (Grafana-Style)

- **Time range presets:** `15m`, `1h`, `6h`, `24h`, `7d`, `30d` (queries SQLite via `GET /api/events?range=30d`).
- **Query bar operators (`AND`):** `model=gpt-4o-mini`, `trace=<id>`, `session=<id>`, `status=ERROR`, `type=LLM_CALL`, `dur>=200`, or free text.
- **API filters:** `GET /api/events?range=7d&type=LLM_CALL,TOOL_CALL&status=ERROR&traceId=...&sessionId=...&attr=model=gpt-4o-mini&minDurMs=200`.

---

## Release & Publish

The root `release` Gradle task runs tests, updates `CHANGELOG.md`, tags & pushes `v<version>`, creates/updates the **GitHub Release**, and logs the release event to your running Kelemetry dashboard:

```bash
gradle release -PreleaseVersion=0.2.0 --no-configuration-cache
```

Pushing a `v*` tag triggers `.github/workflows/publish.yml` to publish `io.kelemetry:kelemetry-core:<version>` to **GitHub Packages**.
