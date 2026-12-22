# Gesture navigation (non-root, HyperOS)

GraceLauncherEx adds a non-root edge-gesture engine so a third-party launcher can
navigate HyperOS like the stock launcher: edge swipe back, swipe up home, swipe up
and hold recents, and swipe along the bottom to switch apps.

This document is the engineering notes: what HyperOS actually does, why the stock
system gesture engine cannot be reused without root, what we built instead, and
the pitfalls found on device (Xiaomi 17 Ultra / `nezha`, HyperOS OS3.0.305,
Android 16, API 36, ReSukiSU root used only for probing).

## TL;DR of what HyperOS does

- Gesture navigation is implemented **inside `com.miui.home`**, not SystemUI/AOSP.
  `TouchInteractionService` (the `QUICKSTEP_SERVICE` host) creates the overlay
  windows `GestureStubHome`, `GestureStubLeft`, `GestureStubRight`.
- SystemUI hardcodes that host: `LauncherProxyService` binds
  `com.miui.home/.recents.TouchInteractionService` via
  `R.string.data_usage_limit_body`. In the framework
  `config_recentsComponentName` is `com.miui.home/com.miui.home.recents.RecentsActivity`.
- The gate is `com.miui.home.recents.BaseRecentsImpl.mIsUseMiuiHomeAsDefaultHome`
  (plus `force_fsg_nav_bar`). It is derived from
  `BuildConfigUtils.getCurrentDefaultHome()` -> `IPackageManager.getHomeActivities()`.
  When the default home changes away from MiuiHome, `OverviewComponentObserver`
  sets `mIsHomeAndOverviewSame=false`, resets `use_gesture_version_three=0`,
  `force_fsg_nav_bar=0`, `navigation_mode=0`, and removes the gesture windows.
- The SystemUI AOSP path (`EdgeBackGestureHandler`) is stubbed by MIUI:
  `mAllowGesture=false` is final; its dump hardcodes `mIsEnabled=false` and
  `mIsGestureHandlingEnabled=false`. No fallback there.
- `STATUS_BAR_SERVICE` and `INTERNAL_SYSTEM_WINDOW` are `signature|recents`
  protected; Android 16's `PROTECTION_FLAG_RECENTS` is only granted to the
  framework's recents component (MiuiHome). An app cannot bind or impersonate it.
- Result: there is **no vendor tag/key surface** for gestures (unlike Camera2
  vendor tags). The only settings that exist are global `force_fsg_nav_bar`,
  `navigation_mode`, `use_gesture_version_three`, `hide_gesture_line`, and they
  are not sufficient on their own (tested: forcing them still leaves zero
  `GestureStub*` windows and broken swipes). Writing them needs
  `WRITE_SECURE_SETTINGS`.

## What we built (the non-root route)

An `AccessibilityService` called `GestureNavigationService` that draws thin
`TYPE_ACCESSIBILITY_OVERLAY` strips on the left/right/bottom edges and turns
swipes into system actions. No root, no LSPosed, no `SYSTEM_ALERT_WINDOW`.

### Components

- `platform/GestureNavigationService.kt`
  - Accessibility service + `GestureNavigationController`.
  - Overlay strips: left/right (back) + bottom (home/recents/app switch).
  - Actions: `performGlobalAction(GLOBAL_ACTION_BACK/HOME/RECENTS)`; app switch
    resolves the previous app from `UsageStatsManager` (needs usage access).
  - `GestureFeedbackView`: one non-touchable full-screen overlay that draws the
    gesture feedback (back chip, and the water-drop metaphor for bottom).
- `data/GestureNavigationSettings.kt` + `ui/settings/GestureNavigationSettings.kt`
  - SharedPreferences-backed settings (enabled, backEdges, bottomEdge,
    appSwitching, haptics) and the Settings page.
- `platform/GestureDiag.kt`
  - Diagnostics: logcat tag `GraceGesture` always; rolling file
    `files/gesture_debug.log` in debuggable builds.
- `res/xml/gesture_navigation_service.xml` — service metadata.

### Gesture behaviour

- Back: swipe inward from left/right edge (~36 dp threshold), with a chip that
  follows the finger and fades/scales out.
- Home: swipe up from the bottom strip (~48 dp).
- Recents: swipe up and **hold 80 ms**; fires `GLOBAL_ACTION_RECENTS` on the
  hold, without waiting for finger-up.
- App switch: horizontal swipe along the bottom (> 64 dp, flatter than vertical).
- Tap inside a strip is replayed to the app/keyboard with `dispatchGesture`
  (see pitfalls).

### Water-drop animation

`GestureFeedbackView.kt` (split out of the service) draws the feedback as one flat
neutral fill (`argb(215, 244, 244, 244)`) — same colour as the old pill — with no
outline, highlight, gradient, blur or bitmap. Model follows `docs/tetesan-air.html`:
a flat water surface at the bottom edge, a column with a wide base, thin neck and
round head, and a detaching drop on hold.

Geometry uses `u = min(width / 600, density)` so it matches the reference viewBox on
phones and caps on tablets. `surfaceY = height + 10u` (body extends 20u below it).

- **Bottom drag**: `rise = smoothstep(upPx / 96dp)`; column height `150u*rise`, base
  half-width `210u*min(1, rise*1.6)`, neck half-width `(30-19*rise)u`, head radius
  `28u*min(1, height/70u)`. Sides are the reference cubic profile (wide flare at the
  surface, steep narrow neck). `cx = clamp(downX + dx*0.18, 80dp, width-80dp)`.
- **Hold (recents)**: 420 ms timeline. The column collapses over the first 26%
  (`turun = 1-(1-t/0.26)^3`); the head becomes a detached drop (`r = 26u` shrinking
  to 0 by t=0.32) flying up `240u*rise` with `(1-(1-s)^2)` easing; 7 vapour circles
  spread and fade between t=0.17..0.30. `GLOBAL_ACTION_RECENTS` still fires at the
  80 ms hold, before the animation.
- **Home / cancel**: no detach — `turun = 1-(1-t/0.85)^3` retracts height, base, neck
  and head over 220 ms / 160 ms.
- **Back (left/right edge)**: same column rotated 90° from the edge, no detach and no
  particles. `length = min(inwardPx, 150u)`, `rise = smoothstep(length/150u)`, base
  half-width `210u*...`, neck `(30-19*rise)u`, head radius `28u*min(1, length/70u)`,
  clamped vertically to 56dp..height-88dp. On trigger/cancel it retracts over 150/130
  ms.
- **App switch**: a bottom cone ("contong") leaning in the swipe direction. Base
  half-width `90dp + min(|dx|,160dp)*0.25`, height `6dp + 46dp*smoothstep(|dx|/120dp)`,
  apex leans `dx*0.42` (clamped), concave cubic sides flare at the surface and narrow
  steeply at the apex. On trigger it shifts `80dp` in the swipe direction, shrinks
  and fades over 220 ms.
- **Cost**: one `Path` fill (+ circle draws for head/drop/vapour); all `Paint`/`Path`
  preallocated; `ValueAnimator` only while finishing; nothing drawn while idle.
  `Settings.Global.ANIMATOR_DURATION_SCALE == 0` skips the animation (finish hides
  immediately).

### Keeping gestures alive

- Overlays rebuild on configuration changes, screen on, user present, and
  `navigation_mode` changes (debounced 80 ms), and self-heal if a window is
  detached unexpectedly.
- Exception hardening: touch handlers, rebuild, feedback draw, recents trigger,
  prefs callback and haptic are wrapped so a failure cannot kill the service.
- Accessibility events are off (`eventTypes = 0`); the service only uses a
  short IME watchdog while the keyboard is visible.

### Keyboard handling

- The keyboard shows over the bottom strip. We do **not** disable the strip.
  Instead:
  - Side back strips shrink to stop above the keyboard and expand again when it
    hides.
  - Taps in the strip are replayed to the keyboard/app via `dispatchGesture`.
- IME visibility has no public callback for accessibility overlays; we detect it
  from `WindowManager.currentWindowMetrics.windowInsets.isVisible(ime)` on touch
  (`WATCH_OUTSIDE_TOUCH`) and after global actions, plus a 160 ms watchdog that
  only runs while the IME is visible. No polling at idle.

## Pitfalls found on device (important)

### 1. OneKeyClean kills the process and disables accessibility

Symptom: gesture navigation dies "suddenly" after clearing Recents.

Log evidence (`logcat`, Android 16 / HyperOS 3):
```
ProcessSceneCleaner: OneKeyClean: kill procName=com.galaxyrio.gracelauncher.debug
ActivityManager: Killing 9597:com.galaxyrio.gracelauncher.debug (adj 200): OneKeyClean
```
Then `AccessibilityServiceConnection.binderDied()` marks the service
`crashed`, `AccessibilityManagerService` sets `accessibility_enabled=0`, and
because crashed services are skipped on the next scan the service stays dead
until the accessibility toggle is cycled.

Fix (non-root), from decompiled `miui-services.jar`:
- `ProcessPolicy.updateDynamicWhiteList()` puts an enabled accessibility service
  in `sDynamicWhiteList` (which is part of the OneKeyClean policy white list)
  only if `(feedbackType & 7) != 0` (spoken=1, haptic=2, audible=4).
- `feedbackGeneric` is bit 4 (`16`), so our service was not whitelisted.
- Changing `android:accessibilityFeedbackType` to
  `feedbackHaptic|feedbackGeneric` puts the package in the whitelist:
  ```
  ProcessManager: update DY:[..., com.galaxyrio.gracelauncher.debug, ...]
  ```
  Verified by pressing Clear all Recents: 38 other processes were killed, Grace
  survived (same pid, service still bound, overlay windows intact).

Note: the accessibility feedback types have no user-visible effect here; we
never emit accessibility feedback.

### 2. `dispatchGesture` tap replay loop (crash)

Replaying a tap with `dispatchGesture` re-entered our own overlay strip (the
injected touch hits the strip at the same coordinates), which triggered another
replay -> unbounded recursive taps until the process died.

Fix: before dispatching, temporarily set `FLAG_NOT_TOUCHABLE` on all strips;
restore after the gesture callback (or after a 160 ms timeout).

### 3. Keyboard hides the bottom strip

Earlier designs disabled the bottom strip when the IME was visible, but there
is no reliable IME-hide callback for accessibility overlays (only IME show was
observed), so hiding the keyboard with BACK could leave the strip disabled
forever. Current design keeps the strip always active and uses tap replay.

### 4. Accessibility service crashes

`onServiceConnected`, `rebuild`, touch handlers, feedback `onDraw`, the recents
runnable, preference callbacks, haptics and tap replay are wrapped in
`runCatching` / `try` and logged via `GestureDiag` so one failure cannot take
the service down.

## Debug build

- `debug` build type now uses `applicationIdSuffix = ".debug"` and
  `versionNameSuffix = "-debug"`:
  - `com.galaxyrio.gracelauncher.debug`, label "Grace Launcher Debug".
  - Coexists with the release `com.galaxyrio.gracelauncher`.
- `GestureDiag` writes a rolling log (256 KB, one rotation) to
  `files/gesture_debug.log` in debug builds only.
- The accessibility service component is
  `com.galaxyrio.gracelauncher.debug/com.galaxyrio.gracelauncher.platform.GestureNavigationService`
  (service class name is unchanged because the namespace is unchanged).

## Verifying on device

```bash
# device via wireless adb
adb connect <phone-ip>:<port>

# install and enable the debug service
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell settings put secure enabled_accessibility_services \
  com.galaxyrio.gracelauncher.debug/com.galaxyrio.gracelauncher.platform.GestureNavigationService
adb shell settings put secure accessibility_enabled 1
adb shell cmd package set-home-activity --user 0 \
  com.galaxyrio.gracelauncher.debug/com.galaxyrio.gracelauncher.MainActivity
adb shell settings put secure navigation_mode 2
adb shell settings put global force_fsg_nav_bar 1
adb shell settings put global use_gesture_version_three 1

# logs
adb shell run-as com.galaxyrio.gracelauncher.debug cat files/gesture_debug.log
adb logcat -s GraceGesture
```

If the service entry becomes `null`/crashed, cycle
`enabled_accessibility_services` off/on and set `accessibility_enabled=1`
again.

## Notes and limitations

- Recents UI is the stock MIUI `RecentsActivity` (reachable from a third-party
  home), but the open/close animations are not the stock MiuiHome spring
  animations; those require hooking MiuiHome (root/LSPosed, e.g. HyperLauncher).
- HyperOS resets `navigation_mode` to buttons when the default home changes;
  the Settings page links to the system navigation screen, and the gesture
  engine still works with the nav bar (strips sit above the bar), just with less
  space.
- No vendor tag/key exists for gestures; there is no HAL or metadata surface to
  exploit like Camera2 vendor tags.
- Tested on Xiaomi 17 Ultra (`nezha`, `2512BPNDAG`), HyperOS OS3.0.305.0.WPAIDXM,
  Android 16.
