# OneUI Live Notification (Backport)

A lightweight, launcher-less Android overlay app that backports Samsung One UI 7's interactable Live Notification media pill & floating card to older Android versions (Android 8.0+ / SDK 26+).

## Features
- **Status-bar Live Pill**: Sits in the top-left status bar, dynamically tinted from album art, showing the active media app icon and track title.
- **Expanded Floating Card**: Blurred album-art background, output device badge, animated squiggly/wavy seekbar with touch-to-seek, and transport/shuffle/like controls.
- **Auto-Hide**: Automatically hides when the Quick Panel / Notification Shade is open or when a fullscreen app hides the status bar.
- **No Home Screen Icon**: Runs purely as a system-bound service with no launcher icon.

## Required Settings
1. **Notification access**: `Settings → Notifications → Notification access → OneUI Live Notification`
2. **Appear on top**: `Settings → Apps → ⋮ → Special access → Appear on top → Live Media Bar`
3. **Accessibility** *(for tapping the pill inside the status bar)*: `Settings → Accessibility → Installed apps → OneUI Live Notification`
