# Contributing to Nexora AI

Thanks for taking the time to improve Nexora AI. This project is an actively developed, local-first Android application; small, focused changes with clear reasoning are easier to review than broad rewrites.

## Before You Start

- Read [README.md](README.md) for architecture and build details.
- Check existing issues and the roadmap before starting a large feature. LiteRT hybrid inference, the curated Model Store, and the UI/UX redesign are planned milestones; please discuss design before implementing them.
- Security issues must follow [SECURITY.md](SECURITY.md), not the public issue tracker.
- Keep unrelated runtime logic, inference pipelines, and Compose screens out of focused fixes unless the issue explicitly calls for a change.

## Build

Prerequisites: JDK 17+, Android SDK Platform 36, Build Tools 36.0.0, Android NDK, and CMake 3.22.1+.

```bash
export ANDROID_HOME="$HOME/Android/Sdk"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
echo "sdk.dir=$ANDROID_HOME" > local.properties

./gradlew :app:assembleDebug
```

The first native configure may download `ggml-org/llama.cpp` tag `b12931` unless `app/src/main/cpp/third_party/llama.cpp` is already present. See README for the offline-source layout.

## Tests and Checks

Run these before opening a pull request:

```bash
./gradlew testDebugUnitTest
./gradlew lintDebug
```

Add or update tests for behavior changes. Unit tests run on the JVM/Robolectric; native inference and device-specific GPU behavior still need validation on a physical ARM64 device. In your pull request, describe what you tested and on which device/Android version.

## Issues and Pull Requests

- Use GitHub Issues for reproducible bugs and scoped feature requests.
- Include app version/commit, device model, Android version, backend (CPU/Vulkan), model format, and relevant logs with secrets removed.
- Keep pull requests focused. Explain the problem, the approach, and any trade-offs or follow-up work.
- Do not commit keystores, `.env` files, `google-services.json`, model weights, `local.properties`, or generated build output. The repository `.gitignore` covers the expected local artifacts.
- Be respectful and constructive. This is a volunteer-maintained project.

## License and Contribution Terms

Nexora AI is licensed under the **GNU Affero General Public License v3.0 (AGPL-3.0)**. By submitting a contribution (code, documentation, tests, or other material), you agree that:

1. Your contribution is licensed under AGPL-3.0, without additional restrictions.
2. You have the right to submit the material and it does not knowingly infringe third-party rights.

No copyright assignment or separate CLA is required. If you are contributing on behalf of an employer, make sure you have permission to do so. Third-party code and assets must retain their original licenses and attribution.
