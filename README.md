# AI Web Wrapper (Muse / ChatGPT / Claude / Gemini)

A tiny personal app that wraps four AI web apps — Muse
(https://muse.ai/), ChatGPT (https://chatgpt.com/), Claude
(https://claude.ai/) and Gemini (https://gemini.google.com/) — in
WebViews, one tab per service, for devices that cannot install the
official apps (e.g. iOS 16.6). This is an original, unofficial
wrapper — it contains no code or assets from the official apps.

Switching tabs does not reload the page: each tab keeps its own
WebView alive, so scroll position, drafts and login sessions are kept.

A Settings tab (always present, always last) lets the user show or
hide each service tab and change the tab order. The choices are
saved (UserDefaults on iOS, settings.json on Windows) and apply
immediately; hiding or reordering never destroys a loaded page.
At least one service tab always stays visible.

## iOS

- Full-screen WKWebView per tab with a persistent data store
  (login sessions are kept; cookies stay partitioned by domain)
- Mobile Safari user agent (some login flows reject the default
  web view UA)
- Microphone/camera permission grants for voice input and attachments
- New-window links open in the default browser; non-web links go to
  the system
- Undisplayable responses are downloaded and offered via the share
  sheet (http(s) downloads are handed to the default browser)
- Pull to refresh, back/forward swipe gestures, loading progress bar,
  pinch zoom (the sites' zoom lock is relaxed without touching their
  other viewport settings)
- Tabs other than the first are loaded lazily, on first selection

### Build (iOS)

The app is built unsigned by GitHub Actions (macOS runner):

1. `icon-1024.png.b64` (base64 of the 1024x1024 app icon) is decoded
   into the asset catalog.
2. XcodeGen generates the Xcode project from `project.yml`.
3. `xcodebuild` builds with code signing disabled.
4. The `.app` is zipped into `MuseWrapper.ipa`. One combined
   GitHub Actions workflow builds all three platforms and attaches
   the IPA, the Android APK and the Windows zip to a single GitHub
   Release named `release-<run number>` (older releases used
   per-platform tags).

The bundle ID is unchanged from the Muse-only version, so installing
the new IPA replaces the old app in place and keeps its Muse login.

### Install (iOS)

Download `MuseWrapper.ipa` from the Releases page and install it
with TrollStore. Requires iOS 16.0 or later.

## Windows

`Windows/` contains a WebView2 version with the same four tabs
and the same Settings tab.
Each service gets its own persistent profile folder under
`%LOCALAPPDATA%\MuseWrapper\WebView2\` — the Muse tab keeps using
the folder of the previous single-service version, so its sign-in
survives. Built by GitHub Actions into `MuseWrapper-Windows.zip`
(combined Release `release-<run number>`).

## Android

`Android/` contains a plain-Java WebView version (framework widgets
only, no AndroidX) with the same four tabs and Settings tab, and the
same image-only pinch zoom rule. Built by GitHub Actions into
`AIWrapper.apk` (combined Release `release-<run number>`), Android 8.0+.
The APK is signed with a fixed key kept in repository secrets, so
new builds install over the old one without losing sign-ins.

## Notes

- Push notifications and other native integrations of the official
  apps are not available in a web wrapper.
- If a sign-in provider blocks embedded web views (some OAuth flows
  do), sign in with the email option of that service or report the
  exact screen; the user agent can be adjusted.
