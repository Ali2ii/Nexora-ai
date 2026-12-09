<p align="center">
  <img src="docs/banners/nexora-v1-cover.png" alt="Nexora AI v1.0.0" width="100%" />
</p>

# Nexora AI

**A local-first AI workstation for Android.** Nexora AI runs GGUF language models directly on the device, builds an on-device retrieval index over your documents, and exposes an authenticated OpenAI-compatible API to other machines on your local network. Prompts, documents, embeddings, API keys, and inference stay on the phone.

> **Project status: initial working release (v1.0.0), Open-Core under AGPL-3.0.**
> This is an actively developed engineering portfolio project, not a finished consumer product. Expect internal APIs, database schema, and UI details to change between releases. Feedback, bug reports, and carefully scoped pull requests are welcome.

## Project Status & Roadmap

The v1.0.0 release is a working end-to-end baseline: native and Kotlin inference, real hardware diagnostics, local RAG, and a LAN API server. The following milestones are planned and are **not** implemented yet:

| Milestone | Status | Scope |
| --- | --- | --- |
| **LiteRT hybrid inference** | Planned | Route supported models/workloads through LiteRT while retaining llama.cpp and the Kotlin GGUF fallback. |
| **Curated Model Store & recommender** | Planned | Device-aware model recommendations, richer catalog metadata, and in-app store UX. The current build only ships a small static catalog and manual/URL downloads. |
| **UI/UX redesign** | Planned | Full Compose design pass for navigation, onboarding, model management, and diagnostics readability. |

Near-term hardening work also includes broader device coverage, more instrumentation tests, and continued Vulkan/driver compatibility validation. Milestone work is intentionally kept separate from the current release so the baseline stays reviewable.

## What's Next: v2.0.0 Preview

<p align="center">
  <img src="docs/banners/nexora-v2-coming-cover.png" alt="Nexora AI v2.0.0 — A New Look Is Coming" width="100%" />
</p>

Nexora AI **v2.0.0** is actively in design and development — introducing a tactile minimal UI/UX redesign, hybrid **GGUF + LiteRT** inference, and a device-aware **Model Store**.

| Dashboard | Chat Workspace |
| :---: | :---: |
| <img src="docs/screenshots/v2-preview/v2-Dashboard.png" alt="v2 Dashboard" width="260" /> | <img src="docs/screenshots/v2-preview/v2-Chat.png" alt="v2 Chat" width="260" /> |

| Model Store | Docs & Local RAG |
| :---: | :---: |
| <img src="docs/screenshots/v2-preview/v2-Models.png" alt="v2 Model Store" width="260" /> | <img src="docs/screenshots/v2-preview/v2-Docs.png" alt="v2 Docs & RAG" width="260" /> |

| LAN Server | Hardware Diagnostics |
| :---: | :---: |
| <img src="docs/screenshots/v2-preview/v2-Local%20Server.png" alt="v2 LAN Server" width="260" /> | <img src="docs/screenshots/v2-preview/v2-Diagnostics.png" alt="v2 Diagnostics" width="260" /> |

| Settings | Theme Settings |
| :---: | :---: |
| <img src="docs/screenshots/v2-preview/v2-Settings.png" alt="v2 Settings" width="260" /> | <img src="docs/screenshots/v2-preview/v2-theme-settings.png" alt="v2 Theme Settings" width="260" /> |

## Core Architecture

### Native inference: llama.cpp, Vulkan, and a Kotlin fallback

- `app/src/main/cpp/nexora_llama_jni.cpp` is the JNI bridge to a statically linked `llama.cpp` / `ggml` build.
- `app/src/main/cpp/CMakeLists.txt` forces `-O3 -DNDEBUG` for ggml/llama/JNI targets even in debug APKs, and targets `arm64-v8a` with `-march=armv8.2-a+fp16+dotprod+i8mm` (NEON, FP16, dotprod, i8mm). The app is ARM64-only in this release.
- The CMake build enables the Vulkan backend when the NDK Vulkan loader, `glslc`, and SPIR-V headers are available. GPU layers are requested explicitly, and the runtime reports the actual offloaded layer count instead of assuming Vulkan succeeded.
- When native loading or Vulkan execution fails, the backend registry falls back to llama.cpp on CPU. A pure-Kotlin `KotlinGgufCpuEngine` is also available as a no-native-library fallback.
- Model files are GGUF. The app does not bundle model weights; models are downloaded or imported by the user.

### Hardware, GPU, and thermal diagnostics

- `app/src/main/cpp/nexora_gpu_probe.cpp` enumerates Vulkan physical devices, OpenCL platforms, and NNAPI accelerators, and can submit a small Vulkan compute-queue workload with host readback.
- `GlesComputeValidator.kt` creates an offscreen GLES 3.1 context, runs a compute-shader SSBO FMA workload, and verifies the readback. A passing compute test proves shader execution on the device; it does not guarantee that every llama.cpp model or layer will offload successfully.
- `HardwareDiagnosticsProvider.kt` reports memory, CPU, battery, thermal status/headroom, GPU detection, graphics API state, GPU compute state, and AI-offload state as separate, honest signals. Unsupported or unverified capabilities are surfaced as unavailable rather than guessed.
- Diagnostics are read-only with respect to inference; they do not fabricate GPU utilization or NPU usage numbers.

### On-device RAG pipeline

- **Extraction:** Apache PDFBox for selectable-text PDFs (`DocumentExtractor.kt`), plus plain-text indexing from the API.
- **Chunking:** configurable character chunks with overlap (`LocalRagEngine.chunkText`).
- **Embeddings:** a native GGUF embedding model can be assigned through llama.cpp embedding mode. When no embedding model is assigned, the app uses a deterministic 384-dimensional feature-hashed TF-IDF embedder (`local-hashed-tfidf-384d`), so RAG works fully offline without an extra model.
- **Retrieval:** embeddings, chunks, and documents are stored in Room/SQLite. Search uses cosine similarity with a small exact-keyword overlap boost and returns source/page citations. Retrieval is local; no document content leaves the device.

### Authenticated LAN API server

- `LocalHttpServer.kt` implements a small HTTP/1.1 server with SSE streaming. It binds to `127.0.0.1` by default; `Allow Wi-Fi LAN Access (0.0.0.0)` is an explicit opt-in.
- API keys are generated with `SecureRandom`, stored as SHA-256 hashes for verification, and the plaintext secret is encrypted at rest with AES-256-GCM via `AndroidKeyStore` (`KeystoreCrypto.kt`). Authentication uses Bearer tokens or `X-API-Key`.
- The embedded dashboard (`app/src/main/assets/dashboard/index.html`) is served by the app. The UI can display the dashboard URL as a QR code for pairing; the QR intentionally contains only the URL, not the API key.
- Request handling includes a 2 MB body cap, per-IP rate limiting, prompt logging disabled by default, and a 15-second socket timeout to limit slow-loris style connection exhaustion.
- OpenAI-compatible surface: `GET /v1/models`, `POST /v1/chat/completions` (including `stream: true` SSE), plus Nexora endpoints for metrics, model load/unload, collections, document upload, RAG queries, and logs.

## Feature Overview

- Run GGUF chat models locally with CPU or Vulkan-backed native inference.
- Download models from the built-in catalog or provide a model URL/file.
- Inspect device memory, thermal headroom, GPU capabilities, and verified compute results.
- Import PDFs/text, index them locally, and ask grounded questions with citations.
- Serve an OpenAI-compatible endpoint to a laptop or another device on the same network.
- Manage API keys and server settings from the Compose UI.
- No cloud inference SDK, Firebase, analytics, or telemetry in this release.

## Hardware Optimization & Device Compatibility

- **Primary Tested & Tuned Device:** **POCO X6 Pro** (**MediaTek Dimensity 8300-Ultra** — ARMv9 Cortex-A715/A510 with `NEON + FP16 + dotprod + i8mm` and **Arm Mali-G615 MC6** GPU on Vulkan 1.3.247).
- **What Is Specifically Tuned:**
  - `CMakeLists.txt` compiles `llama.cpp` with `-O3` and `-march=armv8.2-a+fp16+dotprod+i8mm` for `arm64-v8a`.
  - `nexora_llama_jni.cpp` configures Vulkan compute/storage support specifically around **Mali-G615** driver capabilities (avoiding unsupported desktop/NVIDIA `coopmat2` extensions).
- **Other Devices:** Any `arm64-v8a` Android device using the **Arm Mali-G615** GPU (or compatible ARMv8.2-a+ CPU with `fp16/dotprod/i8mm`) will directly benefit from these optimizations. Other SoCs and GPUs (such as Qualcomm Adreno) have **not been physically tested yet** in `v1.0.0`; if Vulkan offloading fails on an untested driver, Nexora AI automatically and safely falls back to native CPU inference.

## Build Prerequisites

- **JDK 17+** (CI uses Temurin 17; the project has also been built locally with JDK 21).
- **Android SDK Platform 36** (the build's `compileSdk` uses the 36.1 minor platform) and Build Tools 36.0.0.
- **Android NDK** (tested with `28.2.13676358`).
- **CMake 3.22.1+** and Ninja (install through Android SDK Manager).
- **Internet access on the first native configure.** If `app/src/main/cpp/third_party/llama.cpp` is absent or incomplete, CMake downloads `ggml-org/llama.cpp` tag `b12931` into the CMake build cache. To build offline, place a complete llama.cpp source tree at `app/src/main/cpp/third_party/llama.cpp` (it must contain `CMakeLists.txt` and `ggml/src/ggml-version.h.in`).
- A physical ARM64 Android device is recommended for native inference. Unit tests run on the JVM and do not need a device.

## Build & Run

```bash
# Point Gradle at your SDK (local.properties is git-ignored).
export ANDROID_HOME="$HOME/Android/Sdk"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
echo "sdk.dir=$ANDROID_HOME" > local.properties

# Debug build (first run may download llama.cpp and native dependencies).
./gradlew :app:assembleDebug

# Install on a connected ARM64 device.
./gradlew :app:installDebug
```

The app builds only `arm64-v8a` in this release (`abiFilters` in `app/build.gradle.kts`). `compileSdk`/`targetSdk` are 36 and `minSdk` is 24. Vulkan is enabled automatically when the NDK shader toolchain is found; otherwise the native build falls back to CPU-only and the app reports that state.

### Optional release signing

Release signing is read exclusively from environment variables. When all four are present, the `release` signing config is created; otherwise the release build is left unsigned. No keystore path or password is hardcoded.

```bash
export KEYSTORE_PATH=/absolute/path/to/release-keystore.jks
export STORE_PASSWORD='...'
export KEY_ALIAS='...'
export KEY_PASSWORD='...'
./gradlew :app:assembleRelease
```

`.env.example` documents the same variable names. Real keystores, `.env` files, and signing secrets must never be committed.

## Tests and Static Checks

```bash
# JVM/Robolectric unit tests.
./gradlew testDebugUnitTest

# Android lint.
./gradlew lintDebug
```

The GitHub Actions workflow runs `testDebugUnitTest` and `lintDebug` on pushes and pull requests to `main`. It intentionally skips native `assembleDebug` to keep CI fast and avoid downloading the full NDK and llama.cpp toolchain on every run.

## Project Layout

```text
app/
  src/main/java/com/nexora/ai/        Kotlin app, Compose UI, data, RAG, server
  src/main/cpp/                       JNI bridge, GPU probe, CMake build
  src/main/assets/dashboard/          Embedded web dashboard
  src/test/                           JVM and Robolectric tests
  src/androidTest/                    Instrumented tests
gradle/libs.versions.toml             Version catalog
.github/workflows/ci.yml              Unit test + lint CI
LICENSE                               GNU AGPL-3.0
SECURITY.md                           Vulnerability reporting and LAN threat model
CONTRIBUTING.md                       Build, test, and contribution terms
```

## API Quick Reference

All functional endpoints require the generated Bearer token unless authentication is explicitly disabled in the app. `GET /`, `GET /dashboard`, and `GET /health` are public.

```bash
curl -H "Authorization: Bearer $NEXORA_API_KEY" http://PHONE_IP:11435/v1/models
curl -H "Authorization: Bearer $NEXORA_API_KEY" \
  -H "Content-Type: application/json" \
  -d '{"model":"local","messages":[{"role":"user","content":"Hello"}],"stream":true}' \
  http://PHONE_IP:11435/v1/chat/completions
```

## Security

Nexora AI is designed for a trusted local network. If LAN access is enabled, HTTP traffic (including Bearer tokens and prompts) is **not encrypted in transit** in this release. Read [SECURITY.md](SECURITY.md) before enabling `0.0.0.0`, and report vulnerabilities through GitHub Private Vulnerability Reporting rather than a public issue.

## License

Nexora AI is free software licensed under the **GNU Affero General Public License v3.0 (AGPL-3.0)**. See [LICENSE](LICENSE) for the full text.

The public core is open source. For proprietary integrations, closed-source distribution, or hosted services that cannot comply with the AGPL, commercial licensing inquiries are welcome: open a GitHub issue or discussion in this repository to start the conversation.
