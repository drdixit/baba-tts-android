# Stream Preview, overlay notification and header toggle fixes

Date: 2026-12-15 · Size: small change (short design) · No release: no version bump, tag or GitHub release.

## Intent

Four small things make the Android app feel broken or unfinished:

1. The inline Stream Preview camera looks stretched, and it drops to black when you scroll away and come back.
2. The Stream Preview card looks AI-generated: a navy "fake screen", decoration, and a lot of text.
3. The overlay's notification can be swiped away. Once it's gone, the only way to stop the overlay is to find and open the app.
4. The "Overlay on/off" pill in the top bar looks like a toggle but only switches tabs. When you're already on the Overlay tab it seems to do nothing.

## Goals

- **Camera never comes back from black while you scroll.** While the Go Live tab is showing, the app is in the foreground and the preview card is expanded, the preview camera stays open, even when the card is scrolled off screen. It closes when you leave the tab, collapse the card, background the app, or start capture (the existing capture handoff stays as it is). When it does reopen, for example after switching tabs, the last frame stays visible until the first new frame arrives, instead of showing a black box with "Starting camera…".
- **Camera is not stretched** in the inline preview at any PiP size or position, and not in fullscreen either.
- **Quiet card** (option A from the mockups):
  - The simulated screen is a plain neutral gray. Remove the navy gradient, the fake HUD tiles, the rule-of-thirds grid and the "Your screen" label.
  - The camera PiP border is a thin translucent white instead of cyan. The placeholder is neutral dark gray, not navy.
  - Header: title and fullscreen button only. Remove the long summary line.
  - Under the stage: one info line (`16:9 · 720p · Front cam · Mic on`) with a status tag on the right: NOT LIVE / STARTING / LIVE / REC / RECONNECTING. LIVE and REC are colored.
  - A Fit/Fill segmented control. It uses the same setting as the capture settings, and changing either one updates both.
  - Two quiet buttons: chat bubble mode (Show chat / Idle pill) and theme (a color swatch plus the theme name).
  - Remove the explanation text. Show a single amber line only when something is wrong (Fill crops the bubble, or the camera is busy).
  - Light and dark themes both use the app's existing color tokens.
- **The fullscreen preview gets the same cleanup**, so the two match.
- **Notification can't be lost.** If the user swipes the overlay notification away while the service runs, it is posted again immediately. Stop on the notification stays the way to end the overlay.
- **The header pill really toggles the overlay.** A tap starts or stops it through the same path as the main toggle button, including the overlay permission check and the start-pending state. No confirmation dialog. The capture pill keeps opening the Go Live tab. The content description and state description say it's a toggle.

## Non-goals

- Changing what the stream itself renders (the encoder-side PiP and bubble).
- Moving or removing the Fit/Fill control from the capture settings.
- Any release or version bump.

## Anti-goals

- The card must not come out looking "designed" again: no gradients, glows or decorative labels.
- Never keep the camera open while the app is backgrounded, and never in a way that delays or races the camera handoff to capture.

## Approaches considered

- **Camera on scroll.** (a) Keep it open while the Go Live tab is visible. This was chosen: it's the only option where scrolling never shows black. (b) Close it after it has been off screen for a few seconds and show the last frame on return. Rejected, because the user still sees the camera stop and restart. The cost of (a) is the green camera dot staying on while scrolled off within the tab, which is acceptable.
- **Card look.** (A) Quiet card, chosen. (B) Controls drawn on top of the picture.
- **Notification.** Re-post it from a delete intent. This is the standard fix on Android 14+, where ongoing foreground-service notifications can be dismissed. There's no real alternative short of a MediaStyle or call-style notification, which would misrepresent the service.

## Left to the builder

- Find the stretch's root cause on a device before fixing it. Suspect: `StreamCompositionView` lays `pipCardBox` out at 0×0 in the normal layout pass and then manually re-sizes it, so the TextureView transform can be computed for the wrong size.
- Exact spacing, icons and string wording within the quiet-card layout.
- Unit tests where the logic is pure (camera policy, header toggle decision). Verify with `./gradlew test`, `./gradlew lint` and `./gradlew assembleRelease`.
