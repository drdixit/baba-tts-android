# Stream Preview, Overlay Notification and Header Toggle Fixes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Keep the inline preview camera alive while scrolling and remove the stretch. Restyle the Stream Preview card (inline and fullscreen) as the approved "quiet card". Make the overlay notification impossible to lose. Make the header "Overlay on/off" pill a real toggle.

**Architecture:** Decisions that can be pure (camera policy, feed state, info line, status tag, warning, toggle action) live in the existing pure objects (`PreviewCameraPolicy`, `CompositionMath`, `MainActivity` companion) and are unit-tested on the JVM. Views only map those results to layouts and strings. The notification fix is a delete-intent that re-posts the foreground notification.

**Tech Stack:** Kotlin, Android Views + Material 3, Camera2 via `PipCameraSession`/`TextureView`, JUnit 4 (no Robolectric).

**Spec:** `docs/superpowers/specs/2026-12-15-preview-notification-header-fixes-design.md`

## Global Constraints

- No release: no `versionCode`/`versionName` bump, tag or GitHub release.
- **No per-task commits.** `main` has the user's own uncommitted work in files this plan touches (`MainActivity.kt`, `FloatingOverlayService.kt`, `activity_main.xml`, `strings.xml`). `git add` would sweep it into these commits. Leave all changes uncommitted, and the user decides how to commit at the end.
- Never touch `keys/`, `*.jks`, `*.keystore`, `keystore.properties`, `local.properties`.
- Don't change what the stream itself renders (encoder PiP, bubble, `CameraPipFilterRender`).
- Card colors come from existing `@color/baba_*` tokens, so light and dark themes both work. No gradients, glows or decorative labels.
- Verification: `./gradlew test`, `./gradlew lint`, `./gradlew assembleRelease`.

## Review Focus

1. Camera kept open while scrolled off, then the app is backgrounded. It must close (policy `Paused` when `lifecycleStarted = false`). Test in Task 1.
2. Reopening shows a stale frame from the *other* camera after flipping front/back. It must show the "Starting camera…" placeholder instead. Test in Task 2.
3. Go Live is tapped while the preview camera is open but scrolled off screen. Capture must still get the camera (`InStream`/`CaptureLaunching` beat everything). Test in Task 1.
4. The header pill is double-tapped while the overlay start is still pending. The second tap is ignored, not a second start. Test in Task 7.
5. The notification is swiped right as Stop is pressed, or the service has died. The re-post must not bring the overlay back. Handled and manually checked in Task 6.

---

### Task 1: Camera stays on while the Go Live tab is showing

**Files:**
- Modify: `app/src/main/java/com/babatts/overlay/ui/preview/PreviewCameraPolicy.kt:39-41`
- Modify: `app/src/main/java/com/babatts/overlay/ui/preview/PreviewInputs.kt` (remove `inlineVisibleEnough`)
- Modify: `app/src/main/java/com/babatts/overlay/ui/preview/StreamPreviewController.kt` (remove `inlineVisibleEnough`, `scrollListener`, `computeInlineVisibleEnough`, `visibleRect`, the `scrollContainer` constructor param, and the `Host.buildPreviewInputs` param)
- Modify: `app/src/main/java/com/babatts/overlay/ui/MainActivity.kt:~4555-4625` (Host impl and `StreamPreviewController(...)` construction)
- Test: `app/src/test/java/com/babatts/overlay/PreviewCameraPolicyTest.kt`

**Interfaces:**
- Produces: `PreviewInputs` without `inlineVisibleEnough`. `StreamPreviewController(activity, cardBinding, overlayPrefs, host)`. `Host.buildPreviewInputs(inlineCollapsed: Boolean, fullscreenOpen: Boolean, bubbleShowMessage: Boolean, micLevel: Float): PreviewInputs`.

- [ ] **Step 1: Update tests.** Remove `inlineVisibleEnough` from `baseInputs` and existing calls. Add:

```kotlin
@Test
fun inlineRunsOnGoLiveTabRegardlessOfScrollPosition() {
    val onTab = baseInputs(tabGoLiveActive = true, inlineCollapsed = false, fullscreenOpen = false)
    assertEquals(PreviewCameraState.Run(CameraFacing.FRONT), PreviewCameraPolicy.decide(onTab))
    assertEquals(PreviewCameraState.Paused, PreviewCameraPolicy.decide(onTab.copy(lifecycleStarted = false)))
    assertEquals(PreviewCameraState.Paused, PreviewCameraPolicy.decide(onTab.copy(tabGoLiveActive = false)))
    assertEquals(PreviewCameraState.Paused, PreviewCameraPolicy.decide(onTab.copy(inlineCollapsed = true)))
    assertEquals(PreviewCameraState.CaptureLaunching, PreviewCameraPolicy.decide(onTab.copy(captureLaunchInFlight = true)))
}
```

(Use whatever facing `baseInputs` defaults to.)

- [ ] **Step 2: Run** `./gradlew testDebugUnitTest --tests "com.babatts.overlay.PreviewCameraPolicyTest"`. Expected: compile failure, because `inlineVisibleEnough` still exists in `PreviewInputs`.
- [ ] **Step 3: Implement.** The `visibleTarget` condition becomes `fullscreenOpen || (tabGoLiveActive && !inlineCollapsed)`. Delete the field and all the scroll-tracking code listed under Files.
- [ ] **Step 4: Run** the same command. Expected: PASS.

### Task 2: Keep the last frame while the camera reopens

**Files:**
- Modify: `app/src/main/java/com/babatts/overlay/ui/preview/PreviewCameraPolicy.kt` (add the pure feed-state function)
- Modify: `app/src/main/java/com/babatts/overlay/ui/preview/PreviewCameraController.kt` (`LiveFeedState`, `feedStateFor`, the surface listener)
- Modify: `app/src/main/java/com/babatts/overlay/ui/preview/StreamCompositionView.kt:511-544` (`updatePipCardVisibilityAndPlaceholder`)
- Test: `app/src/test/java/com/babatts/overlay/PreviewCameraPolicyTest.kt`

**Interfaces:**
- Produces: `enum class LiveFeedState { HIDDEN, CONNECTING, RESUMING, STREAMING, PREEMPTED }` (still nested in `PreviewCameraController`), and

```kotlin
fun PreviewCameraPolicy.feedState(
    policyState: PreviewCameraState,
    target: PreviewSurfaceTarget,
    activeKey: PreviewCameraKey?,
    sessionOpen: Boolean,
    hasFirstFrame: Boolean,
    blockedByError: Boolean,
    lastFramedKey: PreviewCameraKey?
): PreviewCameraController.LiveFeedState
```

- [ ] **Step 1: Write the failing test** `feedStateKeepsLastFrameOnlyForSameCameraAndSurface`. For `Run(FRONT)` and target `INLINE`, with `key = PreviewCameraKey(FRONT, INLINE)`:
  - Not `Run` → `HIDDEN`.
  - `blockedByError` → `PREEMPTED`.
  - `activeKey == key`, `sessionOpen`, `hasFirstFrame` → `STREAMING`.
  - Not streaming and `lastFramedKey == key` → `RESUMING`.
  - Not streaming and `lastFramedKey == PreviewCameraKey(BACK, INLINE)` → `CONNECTING`.
  - Not streaming and `lastFramedKey == PreviewCameraKey(FRONT, FULLSCREEN)` → `CONNECTING`.
  - Not streaming and `lastFramedKey == null` → `CONNECTING`.
- [ ] **Step 2: Run** `./gradlew testDebugUnitTest --tests "com.babatts.overlay.PreviewCameraPolicyTest"`. Expected: FAIL (unresolved `feedState`).
- [ ] **Step 3: Implement.** In `PreviewCameraController`:
  - Keep `lastFramedKey: PreviewCameraKey?`. Set it to the active key on the first `onSurfaceTextureUpdated`.
  - Clear it in `onSurfaceTextureDestroyed` when the destroyed surface is that target's.
  - Clear it when the facing changes.
  - `feedStateFor` delegates to `PreviewCameraPolicy.feedState`.

  In `StreamCompositionView`:
  - `RESUMING` keeps `cameraTextureView` VISIBLE (it still holds the last buffer) and the placeholder GONE.
  - `CONNECTING` behaves as today.
  - `cameraTextureView.visibility` stays VISIBLE for `Run`.
- [ ] **Step 4: Run** the same command. Expected: PASS.

### Task 3: Fix the stretched inline camera (needs a device)

**Files:**
- Modify (most likely): `app/src/main/java/com/babatts/overlay/ui/preview/StreamCompositionView.kt:155-235, 363-405`
- Possibly: `app/src/main/java/com/babatts/overlay/ui/preview/PreviewCameraController.kt:244-271`, `CompositionMath.kt:282-315`
- Test: `app/src/test/java/com/babatts/overlay/CompositionMathTest.kt` (only if the cause is in the math)

- [ ] **Step 1: Reproduce with REQUIRED SUB-SKILL superpowers:systematic-debugging.** Use a phone connected over `adb`, or ask the user to install the debug build. Temporarily log `view.width/height`, `bufferWidth/Height`, `sensorOrientation`, display rotation and the resulting `TextureTransform` in `applyActiveTransform`, and log every `onSurfaceTextureSizeChanged`. Leading suspect: `stageFrameBox`'s normal layout pass lays `pipCardBox` out at 0×0 (its `LayoutParams(0, 0)`), then `layoutPipCardOnly` resizes it, so the transform can be applied for a stale size.
- [ ] **Step 2: Fix the root cause found.** If the suspect is confirmed, make `pipCardBox` measured and laid out at `pipRect` size inside `stageFrameBox`'s own measure/layout (for example a `stageFrameBox` subclass that measures `pipCardBox` EXACTLY at the current `pipRect`), so it is never laid out at 0×0. Also call `applyActiveTransform` after any PiP size change. If the cause is in `cameraTextureTransform`, first add a failing `CompositionMathTest` case with the observed sizes.
- [ ] **Step 3: Verify on device.** A circle in front of the camera stays a circle in the inline preview at Small, Medium and Large PiP sizes, in 9:16 and 16:9, with the front and back cameras, and in fullscreen. Remove the temporary logs.

### Task 4: Pure labels for the quiet card

**Files:**
- Modify: `app/src/main/java/com/babatts/overlay/ui/preview/CompositionMath.kt:344-374` (replace `formatPreviewSummary`)
- Test: `app/src/test/java/com/babatts/overlay/CompositionMathTest.kt:235-262` (replace `formatPreviewSummaryReflectsIdleAndLiveStates`)

**Interfaces:**
- Produces:

```kotlin
enum class PreviewStatusTag { NOT_LIVE, STARTING, LIVE, LIVE_REC, REC, RECONNECTING }
enum class PreviewWarning { NONE, BUBBLE_CROPPED, CAMERA_BUSY }

fun CompositionMath.previewStatusTag(state: CaptureState, mode: CaptureMode): PreviewStatusTag
fun CompositionMath.formatPreviewInfoLine(
    orientation: CaptureOrientation, quality: CaptureQuality,
    cameraShown: Boolean, facing: CameraFacing,
    micEnabled: Boolean, micVolumePercent: Int
): String
fun CompositionMath.previewWarning(
    overlayVisible: Boolean, bubbleVisibleFraction: Float,
    feedState: PreviewCameraController.LiveFeedState
): PreviewWarning
```

- [ ] **Step 1: Write the failing tests:**
  - `previewStatusTag`: `IDLE` → `NOT_LIVE`, `ERROR` → `NOT_LIVE`, `PREPARING` → `STARTING`, `LIVE` with `CaptureMode.LIVE` → `LIVE`, `LIVE` with `CaptureMode.BOTH` → `LIVE_REC`, `RECORDING` → `REC`, `RECONNECTING` → `RECONNECTING`.
  - `formatPreviewInfoLine(VERTICAL, Q720P30, true, FRONT, true, 80)` == `"9:16 · 720p · Front cam · Mic on"`.
  - `(HORIZONTAL, Q1080P30, true, BACK, true, 0)` == `"16:9 · 1080p · Back cam · Mic muted"`.
  - `(VERTICAL, Q720P30, false, FRONT, false, 80)` == `"9:16 · 720p · Cam off · Mic off"`.
  - `previewWarning`: `(true, 0.90f, STREAMING)` → `BUBBLE_CROPPED`; `(false, 0.10f, STREAMING)` → `NONE`; `(true, 1f, PREEMPTED)` → `CAMERA_BUSY`; `(true, 0.96f, STREAMING)` → `NONE`.
- [ ] **Step 2: Run** `./gradlew testDebugUnitTest --tests "com.babatts.overlay.CompositionMathTest"`. Expected: FAIL (unresolved).
- [ ] **Step 3: Implement.**
  - The crop threshold stays `< 0.96f`, as in today's `hintLabel`.
  - `BUBBLE_CROPPED` wins over `CAMERA_BUSY`.
  - Delete `formatPreviewSummary`.
- [ ] **Step 4: Run** the same command. Expected: PASS.

### Task 5: Quiet card and quiet fullscreen

**Files:**
- Rewrite: `app/src/main/res/layout/view_stream_preview_card.xml`
- Rewrite: `app/src/main/res/layout/dialog_stream_preview_fullscreen.xml` (chrome panel)
- Modify: `app/src/main/java/com/babatts/overlay/ui/preview/StageBackdropView.kt` (simplify `onDraw`)
- Modify: `app/src/main/java/com/babatts/overlay/ui/preview/StreamCompositionView.kt:192-229` (placeholder colors)
- Modify: `app/src/main/java/com/babatts/overlay/ui/preview/StreamPreviewController.kt` (`bindUi`, `bindBadgesOnly`, remove `hintLabel`/`specBadgeLabel`/`cameraBadgeLabel`/`stateBadgeLabel`)
- Modify: `app/src/main/java/com/babatts/overlay/ui/preview/StreamPreviewFullscreenDialog.kt` (`bind` signature)
- Modify: `app/src/main/res/values/strings.xml` (remove unused `stream_preview_*` strings, add new ones)
- Create: `app/src/main/res/drawable/ic_chat_bubble.xml` (Material "chat_bubble_outline", 24dp)
- Create: `app/src/main/res/drawable/bg_theme_swatch.xml` (10dp oval)

**Interfaces:**
- Consumes: Task 4's `previewStatusTag`, `formatPreviewInfoLine`, `previewWarning`. Task 2's `LiveFeedState`.
- Produces: `StreamPreviewFullscreenDialog.bind(inputs, cameraState, feedState, statusTag: PreviewStatusTag, infoLine: String, warning: PreviewWarning)`.

**Card layout (top to bottom), matching mockup A:**
1. Header row: "Stream preview" (`CardTitle`) + the existing chevron toggle + the fullscreen button. No summary line.
2. Stage (`StreamCompositionView`), unchanged size rules.
3. Meta row: info line (12sp, `baba_text_secondary`) on the left. Status tag on the right (`MonoBadge`):
   - `NOT_LIVE`/`STARTING`/`RECONNECTING`: `baba_surface_inset` background, secondary text.
   - `LIVE`/`LIVE_REC`: `baba_live_soft`/`baba_live_text`.
   - `REC`: `baba_green_soft`/`baba_green_text`.
4. `MaterialButtonToggleGroup` `toggle_stream_preview_fit` with `btn_stream_preview_fit`/`btn_stream_preview_fill` (`Widget.BabaTTS.SegmentedButton`, single selection, `saveEnabled=false`). It calls `host.onPreviewPickFit` and is disabled at 0.55 alpha when `!inputs.fitUiEnabled`. While binding, set the checked state under an `isUpdatingControls` guard, exactly like `StreamPreviewFullscreenDialog`.
5. Two equal buttons, `Widget.Material3.Button.OutlinedButton`, 10dp corners, `baba_control_stroke` stroke, `baba_text_primary` text:
   - Bubble mode: `ic_chat_bubble` icon, text "Show chat" / "Idle pill".
   - Theme: `bg_theme_swatch` icon tinted with the theme's `baseMid`, text = the theme name only.
6. Warning line: GONE when `NONE`, otherwise `baba_warning_text`, 12sp. Text:
   - "Fill cuts off part of the chat bubble. Switch to Fit or move the bubble inward."
   - "Camera is busy in another app. Tap the camera box to retry."

Delete the five pills and the hint text.

**Stage drawing (`StageBackdropView`):**
- Keep the black frame.
- Draw the screen rect as a plain `#2A2D33` round rect with a 1dp `#FFFFFF` stroke at 12% alpha.
- Remove the gradient, status strip, HUD tiles, gesture pill, thirds grid, "Your screen" caption and the stage border.
- Delete the `stream_preview_screen_label` string.

**PiP:**
- Placeholder background `#E6202327`, text `#E5E7EB`.
- Keep the PiP border color as it is (`0xE000A2E8`). The encoder draws this same cyan border on the real stream (`CameraPipFilterRender.kt:154`), so the preview has to match what viewers see. This replaces the spec's "white border" item. See the handoff note.

**Fullscreen:**
- Same order on the dark theme:
  - Status tag + info line + close button.
  - Fit/Fill (already there).
  - The same two quiet buttons. Replace the `#154666` tonal theme button with an outlined one.
  - Warning line (GONE when `NONE`).
- Remove the hint text and the hard-coded slate colors in favor of white or `#E5E7EB` text with a `#3F3F46` stroke.

- [ ] **Step 1: Implement the layouts, drawables, strings and bindings above.**
- [ ] **Step 2: Run** `./gradlew testDebugUnitTest lintDebug`. Expected: tests pass, and there are no new lint errors (no unused-resource warnings for the deleted strings).
- [ ] **Step 3: Verify on device in light and dark themes:**
  - Fit shows gray screen + black bars. Fill shows a full gray stage.
  - Fit/Fill in the card and the Fit/Fill in the capture settings stay in sync both ways.
  - The amber line appears only when Fill crops the bubble.
  - Fullscreen matches the card.

### Task 6: Swiped notification comes back

**Files:**
- Modify: `app/src/main/java/com/babatts/overlay/service/FloatingOverlayService.kt:~115` (new action const), `~607` (`onStartCommand`), `1602-1639` (`startForegroundWithNotification`)

**Interfaces:**
- Produces: `const val ACTION_REPOST_NOTIFICATION = "com.babatts.overlay.REPOST_NOTIFICATION"`.

- [ ] **Step 1: Implement.**
  - Build a `PendingIntent.getService(this, 4, Intent(this, FloatingOverlayService::class.java).setAction(ACTION_REPOST_NOTIFICATION), FLAG_IMMUTABLE)` and pass it to `.setDeleteIntent(...)`.
  - In `onStartCommand`, handle `ACTION_REPOST_NOTIFICATION` *before* the general flow. If the overlay was already running (`isRunning` true and `overlayView != null`), call `startForegroundWithNotification()` and return `START_NOT_STICKY` (or the service's current sticky value).
  - Otherwise (the service was freshly created only by this intent), `stopSelf()` and return `START_NOT_STICKY`. This way a re-post can never bring a stopped overlay back.
  - Check where `isRunning` is set so that a fresh `onCreate` from the delete intent can be told apart. If `onCreate` sets it, add a separate `@Volatile var overlayActive` that is set only on `ACTION_START`.
- [ ] **Step 2: Run** `./gradlew assembleDebug`. Expected: BUILD SUCCESSFUL.
- [ ] **Step 3: Verify on an Android 14+ device:**
  - Start the overlay and swipe the notification. It reappears within a second.
  - Press Stop on the notification. The overlay ends and nothing reappears.
  - Swipe the notification, then immediately press Stop in the app. The overlay stays stopped.

### Task 7: Header pill toggles the overlay

**Files:**
- Modify: `app/src/main/java/com/babatts/overlay/ui/MainActivity.kt` (companion object near `resolveStreamKeyChatHint` (~line 149); `btnToggleOverlay` listener at 1538-1549; `btnHeaderOverlayStatus` listener at 2433-2435; content description at 1733-1734)
- Modify: `app/src/main/res/values/strings.xml:307` (`cd_header_overlay_pill`)
- Test: create `app/src/test/java/com/babatts/overlay/OverlayToggleActionTest.kt`

**Interfaces:**
- Produces: `internal enum class OverlayToggleAction { START, STOP, IGNORE }`, `internal fun overlayToggleAction(running: Boolean, startPending: Boolean): OverlayToggleAction` in the `MainActivity` companion, and `private fun toggleOverlayFromUi()` used by both buttons.

- [ ] **Step 1: Write the failing test.**
  - `(running = true, startPending = false)` → `STOP`.
  - `(false, false)` → `START`.
  - `(false, true)` → `IGNORE`.
  - `(true, true)` → `STOP`.
- [ ] **Step 2: Run** `./gradlew testDebugUnitTest --tests "com.babatts.overlay.OverlayToggleActionTest"`. Expected: FAIL (unresolved).
- [ ] **Step 3: Implement.**
  - `toggleOverlayFromUi()` is the body of today's `btnToggleOverlay` listener (permission check first), switched on `overlayToggleAction(FloatingOverlayService.isRunning, overlayStartPending)`.
  - Both `btnToggleOverlay` and `btnHeaderOverlayStatus` call it. The capture pill is unchanged.
  - `cd_header_overlay_pill` becomes `"%1$s. Double-tap to turn the overlay %2$s"` with "off"/"on". Also set `ViewCompat.setStateDescription` to the pill label.
- [ ] **Step 4: Run** the same command. Expected: PASS. Then on device: tap the pill on each tab. The overlay starts and stops, and the pill and main button update. Without overlay permission, the tap takes you to the permission flow.

### Task 8: Full verification

- [ ] **Step 1: Run** `./gradlew test`. Expected: BUILD SUCCESSFUL, all tests pass.
- [ ] **Step 2: Run** `./gradlew lint`. Expected: no new errors compared with before.
- [ ] **Step 3: Run** `./gradlew assembleRelease`. Expected: BUILD SUCCESSFUL. Confirm `versionCode`/`versionName` in `app/build.gradle.kts` are unchanged (`git diff app/build.gradle.kts` shows only the user's pre-existing edits).
- [ ] **Step 4: Device pass:** scroll the Go Live tab up and down repeatedly while the camera preview is on. It never blanks, and the camera image isn't stretched. Leave the changes uncommitted and report.
