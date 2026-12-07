# Agent Instructions & Guidelines for Baba TTS Android

## 1. Release Policy & Versioning Rule (MANDATORY)

> [!IMPORTANT]
> **Every release is a beta release by default.**  
> Unless the user explicitly and specifically asks for a "stable release", all releases and version bumps must be formatted as beta releases (e.g. `v0.0.13-beta`, `v0.0.14-beta`).
> - Never publish a stable tag (e.g. `v1.0.0`) or release without explicit user confirmation.
> - Ensure Git tags and GitHub prereleases match `vX.Y.Z-beta` (and bump `versionCode` on every release so the in-app updater accepts it).
> - Historical tags should not accumulate obsolete versions unless explicitly desired.

---

## 2. Signing Keys & Secrets (MANDATORY)

> [!IMPORTANT]
> **The Android release signing key lives in `keys/` and must never be committed, pushed, uploaded or shared.**
> - `keys/` holds `baba-tts-release.jks` and `keystore.properties` (passwords), or an external file referenced by `BABA_TTS_KEYSTORE_PROPERTIES`. It is git-ignored in `.gitignore`; never remove those ignore rules, never `git add -f` anything inside it, and never move the key to a tracked path.
> - Before every commit or push, check that nothing from `keys/`, no `*.jks` / `*.keystore`, no `keystore.properties`, and no `local.properties` is staged (`git status`, `git diff --cached --name-only`). If one is, unstage it and tell the user.
> - Never print the passwords or the key in chat, logs, commit messages, release notes, issues, PRs or delegate/subagent tasks. Only the certificate fingerprints (SHA-1 / SHA-256) are public and may be shared.
> - Never attach the key to a GitHub release or any other upload. Releases carry only `baba-tts-android-vX.Y.Z-beta.apk` and `SHA256SUMS.txt`.
> - Never create, replace or rotate the key unless the user explicitly asks: every installed copy depends on it for updates.

---

## 3. Build & Verification

- **Requirements:** JDK 17+, Android SDK (`compileSdk = 36`, `minSdk = 26`), NDK `28.2.13676358`, CMake `4.1.2` (for bundled RNNoise JNI).
- **Standard Verification:**
  - Unit tests: `./gradlew test`
  - Lint: `./gradlew lint`
  - Release APK build: `./gradlew assembleRelease`
