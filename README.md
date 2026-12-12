# Muse Web Wrapper

A tiny personal iOS app that wraps the Muse web app (https://muse.ai/) in a
full-screen WKWebView, for devices that cannot install the official app
(e.g. iOS 16.6). This is an original, unofficial wrapper — it contains no
code or assets from the official app.

## Features

- Full-screen WKWebView with a persistent data store (login session is kept)
- Mobile Safari user agent (some login flows reject the default web view UA)
- Microphone/camera permission grants for voice input and attachments
- New-window links open in the same view; non-web links go to the system
- Undisplayable responses are downloaded and offered via the share sheet
- Pull to refresh, back/forward swipe gestures, loading progress bar

## Build

The app is built unsigned by GitHub Actions (macOS runner):

1. `icon-1024.png.b64` (base64 of the 1024x1024 app icon) is decoded into the
   asset catalog.
2. XcodeGen generates the Xcode project from `project.yml`.
3. `xcodebuild` builds with code signing disabled.
4. The `.app` is zipped into `MuseWrapper.ipa` and attached to a GitHub
   Release named `build-<run number>` together with `build.log`.

## Install

Download `MuseWrapper.ipa` from the Releases page and install it with
TrollStore. Requires iOS 16.0 or later.

## Notes

- Push notifications and other native integrations of the official app are
  not available in a web wrapper.
- If a sign-in provider blocks embedded web views, sign in with the email
  option or report the exact screen; the user agent can be adjusted.
