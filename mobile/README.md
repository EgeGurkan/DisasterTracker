# Disaster Tracker — iOS and Android app (Expo)

Uses the same server API and the `../shared` rules. Status: TypeScript checks and the iOS/Android JS bundles
(`npx expo export`) pass; a signed build requires the accounts listed below.

## Requirements
- **Android**: Firebase project → Android app `tr.afettakip.app` → put the `google-services.json` file in this folder.
  On the server: `FCM_SERVICE_ACCOUNT=<service-account.json>`.
- **iOS**: Apple Developer Program, bundle id `tr.afettakip.app`, Push Notifications capability, APNs `.p8` key.
  On the server: `APNS_KEY_PATH`, `APNS_KEY_ID`, `APNS_TEAM_ID`, `APNS_BUNDLE_ID=tr.afettakip.app` (`APNS_SANDBOX=1` for development builds).
  Once Apple grants the critical-alerts entitlement: `APNS_CRITICAL=1`.
- `app.json` → `extra.apiBase`: the server's https address.

## Build
```powershell
npm install
```
```powershell
npx expo prebuild
```
```powershell
npx expo run:android
```
The iOS build requires macOS + Xcode or EAS Build (`npx eas build -p ios`).

The GitHub Actions workflow (`.github/workflows/android-apk.yml`) produces a single file, `DisasterTracker.apk`.

## Scope
Earthquakes (list, detail, "why did I get this"), Map (switch to the web map; text alternative for the list), Emergency (whistle, I'm safe / I'm in danger SMS and WhatsApp, 112, no calls during drills), Alerts, Settings (notification permission and test, active location, saved locations, worldwide threshold, emergency contacts, drill).
Android channels: `deprem`, `deprem-sessiz`, `erken-uyari` (siren, request to bypass Do Not Disturb), `erken-uyari-uzak`, `test`.

## Next native modules
- iOS Notification Service Extension: display receipt while the app is closed.
- Android `FirebaseMessagingService`: receipt while closed and checks for the Android 14 full-screen (`USE_FULL_SCREEN_INTENT`) conditions.
- Headphone detection (safe exit before the whistle).

## Disclaimer
This app is not an official warning channel and is provided "as is", without warranty of any kind. See the main [README](../README.md) for the full disclaimer and license.
