# Open-source licences & Terms/Privacy accuracy — design

Date: 2026-12-15 · Size: small change · Approach: A (picked by the user)

## Intent

The app is heading to the Play Store and to Google's YouTube API review. What ships must say only
true things and credit everyone whose work is inside the APK. Settings already has
**Terms & privacy** and **Open-source licences**; the licences screen is incomplete and partly
mislabelled (see gaps below), so it gets rebuilt. Terms & privacy gets a line-by-line accuracy check.

## Gaps found (release build, `releaseRuntimeClasspath`, 100 modules)

1. Google Play In-App Updates (`com.google.android.play:app-update(-ktx)`, `core-common`,
   `com.google.android.gms:play-services-basement`, `play-services-tasks`) are not credited, and are
   not Apache-licensed (Play Core SDK Terms of Service / Android SDK License, per their POMs).
2. Ktor, kotlinx-io, kotlinx-serialization, Error Prone annotations, Guava `listenablefuture`,
   JetBrains annotations: Apache 2.0, not named.
3. Bouncy Castle is labelled "MIT"; its POM licence is the *Bouncy Castle Licence*.
4. Six bundled fonts (DM Sans, Inter, JetBrains Mono, Nunito, Plus Jakarta Sans, Space Grotesk),
   all SIL OFL 1.1, have no credit and no OFL text.
5. Material Icons vectors (e.g. `ic_vpn_key`) — Apache 2.0, Google — not credited.

## Goals

- Every third-party component in the release APK is listed: Maven libraries, the bundled RNNoise
  C sources, the fonts, and the Material icons.
- Each entry shows name, copyright holder / author, licence name, and project link. Copyright lines
  come from the component's own LICENSE/NOTICE/POM/font metadata, never guessed.
- Full licence text is available in-app for each licence whose terms require it to travel with the
  binary (Apache 2.0, BSD-3 for RNNoise, MIT for SLF4J, Bouncy Castle Licence, SIL OFL 1.1).
  Google's proprietary SDK terms are linked, not bundled.
- The build fails if the release dependency set changes and the credits list wasn't updated.
- Every sentence in the in-app Terms & privacy summary matches what the code does.

## Non-goals

- No change to the website policies unless the in-app check finds them wrong.
- No release / version bump.
- No new runtime dependency.

## Anti-goals

- Crediting something under the wrong licence or with an invented copyright line.
- Listing libraries that are not in the release build (test-only deps like JUnit, MockWebServer,
  org.json stay out).

## Approaches considered

- **A. Hand-checked credits file + build guard (chosen).** One data file, every entry verified
  against its source; a Gradle check compares it with the resolved release classpath. No new
  dependency; covers non-Maven components naturally.
- B. Google `oss-licenses` plugin: automatic, but adds a Play Services dependency, dated UI, and
  still misses fonts, RNNoise and icons.
- C. AboutLibraries plugin: nicer auto UI, but adds a third-party UI library and relies on POM
  metadata where copyright lines are often absent.

## Design

- **Data:** `app/src/main/res/raw/credits.json` — list of entries
  `{ name, copyright, licence, url, modules: [group:artifact, …] }`. `modules` is empty for
  non-Maven entries (RNNoise, fonts, icons). Related artifacts are grouped into one entry
  (e.g. all `androidx.*` under "AndroidX", all `io.ktor:*` under "Ktor").
- **Licence texts:** `res/raw/` keeps `apache_license.txt` and `rnnoise_license.txt`; adds
  `ofl_license.txt`, `bouncy_castle_license.txt`, `slf4j_license.txt`. `mit_licenses.txt` goes away.
- **Screen:** the existing *Open-source licences* row opens a dialog listing entries grouped by
  licence (name, copyright, licence). Tapping an entry opens its full licence text, or for Google
  SDK terms, the terms URL. Built with the same `MaterialAlertDialogBuilder` pattern and app
  colours/fonts as the current dialogs.
- **Guard:** a Gradle task resolves `releaseRuntimeClasspath`, collects every `group:artifact`,
  and fails with the missing/stale list if any module isn't covered by `credits.json` (wildcard
  `group:*` allowed) or an entry names a module no longer present. Runs before release builds and
  in `check`.
- **Unit test:** `credits.json` parses, every entry has a known licence with an existing text
  resource or URL, no empty copyright.
- **Terms & privacy:** re-verify each claim in `terms_privacy_body` against the code; fix only what
  is wrong or materially missing.

## Left to the builder

Exact copyright line per component (from its source files), grouping granularity beyond the
examples above, dialog layout details within the existing style, task naming.
