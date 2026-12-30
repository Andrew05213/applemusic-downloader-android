# Offline M1 device beta (0.1.0-beta.1)

This is a UI preview, not the full downloader. The mobile module has synthetic
catalog entries, a simulated progress indicator and no network or storage
permission. It plays no audio and does not require an account. The release
keystore is not used. No SAF/file import, native backend or live media requests
are part of this beta.

## Install

Download the **AMDL-M1** artifact from the **Android M1** workflow
(`android-m1-preview.yml`). For a local build, run
`gradle -Pm1Preview=true :mobile:assembleDebug` in `android/`; the APK is
in `mobile-m1/build/outputs/apk/debug/`. Without this flag,
`:mobile` builds M3, not the offline beta. Both use the same app ID, so use
a separate device or emulator if you already have M3 installed.

Extract the CI artifact, verify the APK against SHA256SUMS, and install the debug
APK on Android 8.0 (API 26) or newer. App ID: `dev.amdl.mobile.preview`.
A previous preview built by a different CI runner may have a different debug
certificate. Android will reject an in-place update in that case. If you want
to replace that preview, uninstalling **that app only** erases its preview data.
Do not bypass signature verification. This is not a publicly signed release.

## What to test on your phone

- Home → next demo item → expand player → favorite. It should be clear which
  item is selected and whether the next favorite action adds or removes it.
- Rotate portrait → landscape → portrait or increase system font to 130%.
  The player should stay open with the same selection and favorite.
- Fully stop and relaunch: home starts paused at the beginning of the last
  selected item. Favorites survive. Page, theme override and playback position
  are not permanent library settings. Rotation is not a force-stop test.
- Check search, library, dock navigation, theme switching, and back navigation
  at your usual phone font/display size. Restore any system setting you changed.

Report the beta version, Android version, screen/font scale, expected and actual
screen state. Do not include private media, accounts or credentials.

## CI acceptance

Navigation and layout each get a fresh CI emulator, targeting only the preview
package. Observations have timeouts; at most one transport reconnect is allowed
per phase. An input/tap is never retried after ambiguous delivery. Each phase
uploads a timeline (current step + last successful step) with the captured UI
evidence. An incomplete phase is a failure rather than a successful screenshot.
The host harness tests run without Android, third-party services or credentials.
