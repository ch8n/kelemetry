# Kelemetry

Lightweight Kotlin/JVM telemetry & observability library (`:kelemetry-core`) with a **Compose Multiplatform Web (Wasm)** dashboard (`:dashboard-web`) for tracking AI agent actions, LLM calls, HTTP requests, tool executions, latencies, tokens, costs, and errors.

System design diagrams live in [`system-design-canvas/`](./system-design-canvas/).

## Modules

```text
kelemetry/
├── kelemetry-core/        # Kotlin/JVM library + embedded HTTP/SSE server (publishable artifact)
├── dashboard-web/         # Compose Multiplatform Web (Wasm) telemetry dashboard UI
├── playground/            # Runnable demo seeding multi-step agent traces
├── system-design-canvas/  # HTML artboards + canvas.json architecture diagrams
└── .github/workflows/     # CI & GitHub Packages publish workflow (on v* tags)
```

## Run Locally

```bash
# Run core tests
gradle :kelemetry-core:test

# Build Compose Web (Wasm) dashboard bundle
gradle :dashboard-web:wasmJsBrowserDistribution

# Run playground (serves Compose Wasm dashboard when built)
gradle :playground:run --args="--port=8790"

# Smoke test (ephemeral port, prints summary, exits)
gradle :playground:run --args="--smoke"
```

## Publishing via GitHub

### Option 1 — GitHub Packages (built-in workflow)
`.github/workflows/publish.yml` automatically tests and publishes `:kelemetry-core` whenever you push a `v*` tag:

```bash
git tag v0.1.0
git push origin v0.1.0
```

Consumers add the repository and dependency:
```kotlin
repositories {
    maven {
        url = uri("https://maven.pkg.github.com/ch8n/kelemetry")
        credentials {
            username = project.findProperty("gpr.user") as String? ?: System.getenv("GITHUB_ACTOR")
            password = project.findProperty("gpr.key") as String? ?: System.getenv("GITHUB_TOKEN")
        }
    }
}

dependencies {
    implementation("io.kelemetry:kelemetry-core:0.1.0")
}
```

### Option 2 — JitPack (zero-auth for public repos)
Visit `https://jitpack.io/#ch8n/kelemetry`, trigger a build for your tag (e.g. `v0.1.0`), then consumers use:
```kotlin
repositories {
    maven("https://jitpack.io")
}
dependencies {
    implementation("com.github.ch8n.kelemetry:kelemetry-core:v0.1.0")
}
```
