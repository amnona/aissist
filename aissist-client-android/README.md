# aissist for Android

The phone side of aissist. It shows each day's digest from `aissist-server`, takes 👍/👎, reasons and comments, and quietly reports what you looked at. All of that goes back to the server and shapes the next day's picks.

Kotlin, Jetpack Compose (Material 3, dynamic color), Room, WorkManager, Retrofit. minSdk 26.

## Build and install

```sh
cd aissist-client-android
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Or open the folder in Android Studio and press Run.

## Connecting to your server

1. On the server machine, run `aissist user create <name> --tz <zone>`. It prints a token and a QR code holding `aissist://setup?url=…&token=…`.
2. Scan the QR code with the phone camera. The app opens and asks you to confirm the server. You can also paste the URL and token on the setup screen.

The phone needs to reach the server. With Tailscale (`tailscale serve --bg 8000` on the server), the URL is `https://<machine>.<tailnet>.ts.net`. Release builds accept HTTPS only. Debug builds also allow plain HTTP, so `http://10.0.2.2:8000` works from the emulator against a server on your computer.

## What's where

| Screen | |
|---|---|
| **Today** | Headline, weather, and the day's items in a random order that stays the same all day. Swipe a card right for 👍 or left for 👎. Tap it for the detail view, then swipe left/right to page through the other items; when you close it, the list is at the item you were last reading. **Filter** in the bottom bar narrows the list to one interest (a red dot shows a filter is on); the red *Stop filter* pill at the top clears it. Pull to refresh. |
| **Archive** | Every past digest, with search and filters (liked, category). Works offline. |
| **Detail view** | Summary, why it was picked, and any extras your requests asked for (an abstract, a YouTube video, tickets). Reason chips, a comment, and *Ask aissist to add something to items like this*, which saves a standing request. |
| **Settings** | *Your interests* (what aissist looks for: add, edit, reorder, switch off; **Preview** shows what an interest would find today), about you (free text the LLM reads), location, daily digest time, language, notifications, *What aissist knows about me* (the taste profile learned from your feedback), and *Your requests* (turn standing requests on or off, add or remove them). |

## How feedback gets to the server

- A rating, chip or comment is saved on the phone first and queued in a Room outbox. It is sent right away when the phone is online, and otherwise by WorkManager once there is a network. Nothing is lost offline.
- Passive signals: a card counts as *seen* after it has been at least 60% on screen for 1.5 s. In the detail view, an item that stays on screen for 3 s or more counts as *opened*, with the time spent; a shorter look while paging counts as *seen*. Tapping a link and "Not interested" are also recorded.
- `SyncWorker` runs about every 3 hours, and again 20 minutes after your digest time. It flushes the outbox, fetches new items, and posts one notification when today's digest arrives.

## Code map (`app/src/main/java/com/aissist/app/`)

- `data/`: `SettingsStore` (DataStore), `api/` (Retrofit models, setup-link parsing), `db/` (Room: items, digests, outbox), `Repository` (sync, local-first feedback).
- `sync/`: `SyncWorker`, notifications.
- `ui/`: `AissistRoot` (navigation), `digest/`, `archive/`, `interests/`, `settings/`, `common/` (styles, formatting, impression tracking), `theme/`.

## Tests

`./gradlew testDebugUnitTest` runs the JVM tests: date and time formatting, impression tracking, setup-link parsing, interest-form ↔ `source_config` mapping, and decoding of real server JSON. That JSON (`app/src/test/resources/server_sample.json`) is generated from the server's own models. After changing the server's response schemas, regenerate it with `conda run -n aissist-server python aissist-server/scripts/export_client_fixture.py`.

## Version pins

`gradle/libs.versions.toml` pins Compose BOM 2026.09.00 and Coil 3.6.3. Newer releases need compileSdk 37.1, and only the android-37.0 platform is installed. Install the SDK Platform 37.1 in Android Studio before bumping them.
