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
- `platform/ShizukuPill.kt`
  - Writes `Settings.Global.hide_gesture_line` through a running Shizuku shell
    (`IShizukuService.newProcess` -> `settings put global hide_gesture_line 0/1`),
    because HyperOS hides its own "Hide full screen indicator" preference when a
    third-party launcher is the default home. Requests Shizuku permission on first
    toggle; falls back to the direct write when `WRITE_SECURE_SETTINGS` is granted.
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

`GestureFeedbackView` (inside `GestureNavigationService.kt`) draws gestures with the
water language from `docs/gesturesample/`: water colour from the launcher accent
colour, cubic tongue, detaching drop and 4 vapour circles. The frame loop is driven by
`SystemClock.uptimeMillis()` + `postOnAnimation` (no per-gesture `ValueAnimator`),
all `Paint`/`Path` preallocated, nothing drawn while idle.

Water colour follows **Settings -> Theme & Wallpaper -> Accent color**. The service
observes `launcher_settings` (Room) on a coroutine scope and resolves the seed with
`launcherThemeSeed(resources, useDynamicColors, themeColor)` — the same seed the UI
theme uses — then applies it to `waterPaint` (alpha forced to 255) for the wave,
tongue, drop and vapour. When Dynamic colors is on the system accent (`system_accent1_500`)
is used; otherwise the picked accent colour. Changes apply live while the service runs,
and the fallback before the first DB emission / on error is the launcher default accent
`#6750A4`.
The back chevron stays white; HyperOS's black wave colour is not used.

Reference space is 300 x 600 units, mapped to the screen at a fixed pixel scale
`s = min(width, height) / 300` (same raw-pixel measurement as the back gesture, so
the bottom feedback keeps the same physical size in portrait and landscape) and
centred horizontally. Timings use `fast_out_slow_in`. The pill (`pil`), the
white hold ring (`cincin`), the demo app cards and the `pindah_aplikasi` animation
are deliberately not drawn.

- **Bottom drag** (home / recents): the `air` tongue rises from the flat bottom
  edge. Height `h = 42 * progress` (progress = up / 120 dp). The path is the
  reference cubic profile: base x=40..260 at y=610, shoulders at `600 - 0.30h`,
  neck controls at `600 - 0.05h`, flat top at `600 - h` spanning x=139..161 with a
  concave cusp via `top - 0.348h`. Nothing is drawn at rest.
- **Hold (recents start)**: `GLOBAL_ACTION_RECENTS` fires immediately at the 80 ms
  hold (no ring, no extra feedback at that instant).
- **Hold (recents finish)**: 420 ms timeline. The tongue retracts over 224 ms. The
  drop (`tetes`, radius 11) detaches, rises 70 units over 336 ms, then shrinks to 0
  over 196 ms starting at +84 ms. Four `uap` vapour circles (radius 7, offsets
  `dx = -42/-14/16/44`, `dy = -40/-70/-52/-64`) appear at +140 ms, shrink to 20%
  and fade out over 364 ms.
- **Quick swipe home** (`gesture_home_v2.xml`): the drop (`tetes`, radius 11) lifts
  first `0 -> -36` over 196 ms (`decelerate_quad`), then falls to `+64` over 364 ms
  (`accelerate_quad`), no vapour. The drop is drawn torn and dynamic following
  `docs/gesturesample/TetesanJatuh.kt`: a 36-point outline with wobble
  (`0.10 * sin(d*120) * cos(2s) + 0.05 * sin(d*180+1) * cos(3s + d*40)`), a tail
  (`tarik = 0.45 * ekor * max(0, arah * sin(s))^6`, `x` clamped to `±r`) that
  stretches while rising (`ekor = 1.5a`) and while falling (`ekor = 0.4 + 1.1b`),
  plus one small fragment shedding off the tail for `0.02 < d < 0.09`. The tongue
  outline is one continuous curve: a `morph` value (0 before detach,
  `smoothstep(neckFall)` after) blends the crest height, neck half-width
  `11 -> 0`, shoulder drop `0.70h -> 0` and the top cap `0.348h -> 4/3*w`, so the
  connected tongue flows into the smooth no-neck hump without any shape switch.
  The neck falls faster than the body (130 ms vs 224 ms). Cancel suppresses the
  drop and only retracts the tongue (shape unchanged).
- **Back (left/right edge)**: mirrors the stock HyperOS 3 back gesture from
  `com.miui.home.recents.GestureBackArrowView` + `BackGestureUtils.convertOffset` +
  `GesturesBackTouchProcessor` (decompiled from MiuiHome). A full-screen wave
  (77 x 787 px, profile `sin(pi*t)^3.5`) enters from the edge, vertically centred
  at `touchY - 20 px`. Its width is `77 * friction(inwardPx / 360)` where
  `friction` is the HyperOS friction curve (linear until 0.8, then
  `0.8 + afterFriction(f - 0.8, 2) * 0.5`, max 1.133x); the wave is drawn 1:1 in
  pixels like HyperOS (no density scale). A white chevron (18 x 36 px, stroke
  5.6 px) fades in over 100 ms (`DecelerateInterpolator(1.5f)`) once the inward
  offset passes 180 px, fades out over 50 ms below that, and disappears on
  release. On finger lift/cancel the wave retracts from its current width to 0
  over 100 ms (`DecelerateInterpolator`). Colour follows the accent colour setting
  (HyperOS uses black at 80% alpha).
- **App switch**: no animation at all — the feedback view hides immediately.
- **Cost**: one `Path` fill per frame plus up to 4 circles for vapour; no bitmap,
  blur, gradient or shadow; the frame loop stops itself when no animation is active.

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
