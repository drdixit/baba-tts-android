# Website download button (short design)

**Intent.** Visitors to babatts.pages.dev should be able to download the latest Android APK in one tap, without the link breaking when a new release replaces the old one. Old releases are deleted on every release, so any link with a version number in it 404s after the next release.

**Approaches considered**
- **Fixed asset name + `releases/latest/download/` (picked).** Every release also carries the APK as `baba-tts-android.apk`. The button points to `https://github.com/drdixit/baba-tts-android/releases/latest/download/baba-tts-android.apk`, which GitHub redirects to the newest release's asset. The site never needs editing for a release.
- **Versioned URL** (`…/download/v0.1.0-beta/baba-tts-android-v0.1.0-beta.apk`). Works today. Breaks at every release until the site is edited and redeployed. Rejected.

**Design**
- `index.html`: a download link styled as a button, placed right under the `.meta` line. Below it, a muted line: "Android 8.0 or newer · Release notes" (linking to `/releases/latest`). The line has no version number or file size, so it never goes stale. (Builder's call: drop the version and size shown in the sketch, for that reason.)
- `styles.css`: one `.download` class: dark solid button, white text, 48px tall touch target, a visible focus ring, matching the site's plain style.
- Current release `v0.1.0-beta`: upload the same APK again as `baba-tts-android.apk`, and regenerate `SHA256SUMS.txt` to list both files.
- README "Publishing a release": document the fixed-name asset. Also remove the stale line saying the in-app updater needs both assets (that updater was removed). README quota note: stream start costs under 20 units at current costs, not 100–200; chat reading costs up to 3,600 units per streamer-hour.

**Non-goals.** No JavaScript, no version lookup from the GitHub API, no Play Store badge yet.
