# Changelog

## GraceLauncherEx 1.3.2-1

Grace Launcher Ex release based on upstream Grace Launcher **1.3.2**
(https://github.com/Galaxy-rio/GraceLauncher/). The upstream version used in
earlier fork labels (1.4.0) was incorrect; 1.3.2 is the actual upstream release
this fork is based on.

### Gesture navigation

- Added non-root system-wide gesture navigation for HyperOS: swipe from the screen edges for back, swipe up for home, swipe up and hold for recent apps, and swipe along the bottom to switch apps.
- Added HyperOS 3 style water feedback animations for the back wave with chevron, home and recents tongues, drops and vapour, plus a torn dynamic home drop.
- Gesture animation colors now follow Settings → Theme & Wallpaper → Accent color, including dynamic colors.
- Moved gesture navigation settings under Device Specific → Hyper OS 3 Gesture Navigation.
- Guarded Enable gesture navigation behind the accessibility service and Switch apps along the bottom edge behind Usage Access.
- Added a Hide gesture pill toggle using `hide_gesture_line`. Writes directly with `WRITE_SECURE_SETTINGS` (ADB), or through Shizuku when that permission is not granted.
- Gestures stay active while the keyboard is open and keep typing in edge and bottom strip areas usable.
- Keeps gesture overlays ready across screen, configuration, and navigation mode changes.

## 1.4.0

### Gesture navigation

- Added non-root system-wide gesture navigation for HyperOS: swipe from the screen edges for back, swipe up for home, swipe up and hold for recent apps, and swipe along the bottom to switch apps.
- Added a Gesture navigation settings page with accessibility setup, edge and haptic options, app switching, and a shortcut to the system navigation mode settings.
- Added lightweight gesture feedback animations for back and bottom gestures.
- Gestures stay active while the keyboard is open and keep typing in edge and bottom strip areas usable.
- Keeps gesture overlays ready across screen, configuration, and navigation mode changes.

## 1.3.2

- Reworked the Settings pages.
- Added initial layout support for foldable devices and tablets.
- Made small improvements to App Stack display.
- Fixed minor color issues, including text colors in Pop-ups when using custom fonts.
- Fixed a crash when removing duplicate app package names.

## 1.3.1

- Added more home screen notification styles and new notification indicators.
- The search box can now search shortcuts and perform calculations.
- Added an option to apply Icon Designer only to icons not covered by icon packs.
- Added adjustable opacity for icon trays.
- Fixed various minor bugs and UI issues.

## 1.3.0

### Appearance

- Expanded text shadow customization, including harder-edged shadows.

### Features

- Added support for Widget Stacks.
- Refined Private Space locking so private app processes keep running when the related option is disabled in Settings.
- Added notification replies and other notification action buttons directly on the home screen.
- Added more actions for app list swipe-left, swipe-right and double-tap gestures, such as clearing notifications.
- Added support for notifications with progress indicators.
- Added an option to remember the home screen position or always return to the first page after the screen turns off.
- Added an option to hide archived apps.
- Added backup support.
- Added an option to lock home screen scrolling.

### App list

- Added an option to align the app list height with the home screen.
- Added an option to hide symbols.

### Grace Widgets

- Fixed weather updates not refreshing promptly.
- Added separate font size controls for clock hours, minutes and seconds.
- Improved center alignment.
- Agenda entries can now show relative times instead of absolute times.
- Added an option to show overdue tasks.
- Added more actions for tapping or long-pressing the date.

## 1.2.4

- Added Tasks.org integration.
- Agenda Page now displays more details in hourly weather forecasts.
- Added support for placing one widget on Agenda Page.
- Added per-app language selection on Android 13 and later.
- Fixed minor UI issues, including home screen clock margins and font colors across Settings pages.
- Fixed animations in right-to-left (RTL) layouts.

## 1.2.3

- Added more customization options for clock widgets.
- Added more styles for the music widget.
- Added more app list customization options.
- Added Gadgetbridge weather protocol support for apps such as Weather Master.
- Added an adjustable touch area for the A-Z list.
- Added other small features and fixed UI issues.

## 1.2.2

### Bug fixes

- Fixed bugs that prevented some widgets from being added or edited.
- Fixed stuttering caused by reloading apps when returning to the home screen.
- Attempted to fix cloned apps not appearing (untested).

### Improvements

- Reorganized Settings and reserved entry points for future features.
- Added centralized font color management, allowing different text colors for different UI elements.
- Added App Categories to show selected apps on the home screen or in the app list under specific conditions.
- Added color customization for clock widgets.
- Added customization options for more UI details.

## 1.2.1

- Icon Designer now applies global changes to options that have not been explicitly customized for an individual icon. For example, an icon with a custom symbol still inherits global color changes while keeping its symbol.
- Added an opt-in setting to automatically apply Icon Designer settings to shortcuts.
- Home screen apps can now display notifications from multiple apps in their Pop-ups.
- Updated how widgets are added and apps are launched to improve compatibility with widgets and apps that previously could not be added or opened.
- Added a home screen layout lock to prevent accidental movement.
- Added app usage time display.
- Refined interactions and animations, with related settings available in Lab.

## 1.2.0

- Added Widget Screen to the right of the home screen. Open it by swiping on empty space or using a Grace Button gesture, and arrange widgets in a traditional grid.
- Added App Stack for arranging apps horizontally.
- Improved home screen sorting, with support for more widgets and Private Space and Work Profile folders.
- Improved widget usability and added resizing support.
- Expanded the A-Z list gesture trigger area.
- Added double-tap actions to the A-Z list, including locking the screen.
- Adjusted Pop-up trigger sensitivity, with further customization available in Lab.
- Added animations to the home screen and app list.
- Improved performance.

## 1.1.9

- Updated the app icon. I hope you like the new design!
- Grace Button can now be moved, with separate visibility settings for Favorites and App List.
- Major Icon Designer update: show icons as dots or hide them, and recolor icons using their own colors.
- Added more theme palette styles.
- Made Hide Apps and Edit Favorites easier to use.

## 1.1.8

- Urgent fix: Fixed a crash when scrolling to Hide Apps in Settings while using Spanish (and possibly other languages besides English and Chinese).
- Urgent fix: Fixed display errors with the default A-Z list settings.
- Fixed Grace Button color and shadow issues on some devices.

## 1.1.7

- Swipe down to close the search box.
- Further fixes for double-tap conflicts with Pop-ups.
- Added immersive navigation bar support.
- Improved Icon Designer support for non-standard icons.
- Improved folder settings; swipe left to open the first item.
- Grace Button can now open folders.
- Dim Wallpaper now supports custom overlay colors.
- Added more A-Z list customization options.
- Added Spanish and Galician translations. Thanks @liliuminterspinas22!

## 1.1.6

- Fixed a conflict between double-tap actions and expanding app shortcuts.
- Adjusted default animation durations and gesture responsiveness, with experimental controls in Settings > Advanced > Lab.
- Added support for PWAs and widgets created by apps.
- Added a font manager and fixed the inability to delete added fonts.
- Added a Favorites & App List editor with more customization, including left-side A-Z swipe navigation.

## 1.1.5

- Redesigned Grace Button with more button gestures, actions and cute animations.
- Added home screen gestures: swipe up, swipe down and double-tap.
- Added icon rotation to Icon Designer.
- Added Work Profile support.
- Added Italian translations.

## 1.1.4

- Built-in default widgets can now be disabled, including the clock, agenda, music controls and Grace Button.
- Made it easier to add folders and app shortcuts to favorites and reorder them.
- Updated the display logic for all lists.
- Fixed home screen layout shifts when showing or hiding the status bar.
- Made minor UI adjustments.

## 1.1.3

- Improved Private Space with support for more modes.
- Added search engine selection to the search component.
- Added a Launcher category at the bottom of the app list for recently installed apps and settings.
- Added home screen app actions to copy package names and choose which store page to open.
- Added German translations by @dev-inside and partial Greek translations by @iByteABit256.

## 1.1.2

- Updated Icon Designer with support for adjusting home screen icon sizes.
- Added a new search component for apps and contacts, with fuzzy search support.
- Fixed minor UI issues and bugs.

## 1.1.1

- Added Private Space support.
- Fixed a bug where hiding apps from the app list also hide them elsewhere.
- Added quick search to all app pickers.
- Fixed minor UI issues.

## 1.1.0

- Added icon pack support and Icon Designer.
- Added app shortcuts.
- Added widget support.
- Added experimental support for some system animations.
- Added new clock styles.

## 1.0.0

First release of Grace Launcher.

- List-based home screen with favorite apps and alphabetical browsing.
- Calendar agenda, notification previews and music controls.
- Material You colors, icon packs, folders and hidden apps.
- Optional weather integration with Breezy Weather.
