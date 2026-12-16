# Website Download Button Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a download button to babatts.pages.dev that always serves the newest APK.

**Architecture:** Each GitHub release also carries the APK under the fixed name `baba-tts-android.apk`. The site links to GitHub's `releases/latest/download/` redirect, so no site edit is needed at release time. Static HTML and CSS only.

**Tech Stack:** Static HTML/CSS (Cloudflare Pages), `gh` CLI.

**Spec:** `docs/superpowers/specs/2026-12-16-website-download-button-design.md`

## Global Constraints

- Download URL, exactly: `https://github.com/drdixit/baba-tts-android/releases/latest/download/baba-tts-android.apk`
- Release notes URL: `https://github.com/drdixit/baba-tts-android/releases/latest`
- No version number or file size on the site. No JavaScript.
- Never touch `keys/`. The versioned asset `baba-tts-android-v0.1.0-beta.apk` stays on the release.

## Review Focus

- The fixed-name asset is missing, so the button 404s. Task 1 checks the redirect returns 200 before the site changes.
- `SHA256SUMS.txt` lists only one file, so the fixed-name APK can't be checked. Task 1 checks both lines are present and both hashes match.
- A keyboard user can't see focus on the button. Task 2 adds `:focus-visible`.
- On a 320px-wide phone the button overflows. Task 2 uses `max-width: 100%` with text that wraps.
- The README still tells release makers about the removed in-app updater. Task 3 replaces that line.

---

### Task 1: Fixed-name asset on the current release

**Files:** none in the repo (GitHub release `v0.1.0-beta` only).

- [ ] **Step 1: Confirm the redirect is missing now.** Run `curl -sIL -o /dev/null -w "%{http_code}" <download URL>`. Expected: `404`.
- [ ] **Step 2: Download the release's existing `baba-tts-android-v0.1.0-beta.apk` into the scratchpad. Copy it to `baba-tts-android.apk`, write `SHA256SUMS.txt` with `sha256sum` lines for both files, and upload with `gh release upload v0.1.0-beta baba-tts-android.apk SHA256SUMS.txt --clobber`.**
- [ ] **Step 3: Verify.** The same curl returns `200`. `gh release view` shows 3 assets. The downloaded fixed-name file's sha256 equals the versioned asset's (`f755a858…`).

### Task 2: Download button on the home page

**Files:**
- Modify: `baba-tts-website/index.html` (after the `<p class="meta">` line)
- Modify: `baba-tts-website/styles.css` (append)

- [ ] **Step 1: Insert after `.meta`:**

```html
<p class="download-block">
    <a class="download" href="https://github.com/drdixit/baba-tts-android/releases/latest/download/baba-tts-android.apk">Download for Android (APK)</a><br />
    <span class="meta">Android 8.0 or newer · <a href="https://github.com/drdixit/baba-tts-android/releases/latest" rel="noopener noreferrer">Release notes</a></span>
</p>
```

- [ ] **Step 2: Add the `.download` class:** `display:inline-block`, `min-height:48px`, `line-height:48px`, `padding:0 22px`, background `#222`, color `#fff`, bold, no underline, `border-radius:6px`, `max-width:100%`, `box-sizing:border-box`. Hover background `#000`. `:focus-visible` gets `outline: 3px solid #1a73e8; outline-offset: 2px`. `.download-block` gets `margin: 20px 0 24px`.
- [ ] **Step 3: Verify.** `grep -c "releases/latest/download/baba-tts-android.apk" baba-tts-website/index.html` prints `1`. Render the page at 375px and 1280px wide: the button fits, and the focus ring shows on Tab.
- [ ] **Step 4: Commit** `website: add a download button for the latest APK`.

### Task 3: README release and quota notes

**Files:**
- Modify: `README.md`: "Publishing a release" paragraph and "Quota Notes" bullets.

- [ ] **Step 1: Rewrite the Publishing paragraph:** attach the APK twice, as `baba-tts-android-vX.Y.Z-beta.apk` and as `baba-tts-android.apk`, plus `SHA256SUMS.txt` covering both. The website's button depends on the fixed name. Delete the in-app-updater sentence.
- [ ] **Step 2: Replace the stream-start bullet:** starting a stream costs under 20 units; chat reading (`liveChatMessages.list`, 5 units, at most every 5 s) costs up to 3,600 units per streamer-hour, so the default 10,000/day lasts about 2.8 stream-hours across all users.
- [ ] **Step 3: Verify.** `grep -n "in-app updater refuses" README.md` prints nothing.
- [ ] **Step 4: Commit** together with the spec and plan: `docs: release asset naming, quota notes, download button design`.
