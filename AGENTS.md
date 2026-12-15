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

- Never commit, push, upload, or print anything in `keys/`, `*.jks`, `*.keystore`, `keystore.properties`, or `local.properties`.
- Keep them git-ignored in `.gitignore`, and never `git add -f` or move the signing key to a tracked path.
- Never create, replace, or rotate the key unless explicitly asked; installed copies depend on it for updates.

---

## 3. Build & Verification

- **Requirements:** JDK 17+, Android SDK (`compileSdk = 36`, `minSdk = 26`), NDK `28.2.13676358`, CMake `4.1.2` (for bundled RNNoise JNI).
- **Standard Verification:**
  - Unit tests: `./gradlew test`
  - Lint: `./gradlew lint`
  - Release APK build: `./gradlew assembleRelease`
