# aissist (phone-only)

Your daily heads-up, prepared entirely on the phone. Each morning aissist reads your sources, asks a model through OpenRouter to pick the few things worth knowing today, and shows them in the app. Your 👍/👎, comments, and what you open or skip shape the next day's picks.

No server is needed. The fetching (RSS, arXiv, PubMed, Open-Meteo, OpenRouter web search), the model calls, the growing context, and the storage all run on the phone. Optional **cloud sync** keeps several phones in step through Firebase. It is end-to-end encrypted: Google stores only ciphertext it can't read.

This replaces `aissist-server` + `aissist-client-android`; both folders are left as they were. Data from the server version can be imported (see below).

Kotlin, Jetpack Compose (Material 3), Room, WorkManager, OkHttp, Firebase Auth + Firestore. minSdk 26.

## Build and install

```sh
cd aissist
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The app id is `com.aissist.local`, so it installs next to the old server-based app.

Without `app/google-services.json` the app builds and works fully, but cloud sync shows "not set up in this build".

## First run

1. **OpenRouter key.** Paste an API key from <https://openrouter.ai/keys>. The app checks it with OpenRouter, then stores it encrypted with an Android Keystore key.
2. **Interests.** Settings → *Your interests* → *Add interest*. You can also import them (step 3).
3. **Optional: import from the server version.** Use *Import from server* on the setup screen or in Settings, or scan the old `aissist://setup` QR code. Enter the server address and token, as the old app used them. The import copies your profile, interests, standing requests, taste profile, and every past item with its feedback. It changes nothing on the server, and you can run it again without creating duplicates.

The digest is prepared every day at your digest time (Settings → *Daily digest at*). An hourly check also catches up if the phone was off. *Refresh suggestions now* (Settings) runs one right away: a progress card on Today and the Settings row show each interest as it finishes, and a notification says when it's done, even if you already got one today. The new suggestions replace Today's, and the replaced ones move to the Archive.

## Add to calendar

Items with a date (a gig, a seminar, a garden task's week) have a calendar button on the card and *Add to calendar* in the detail view. The first time, Android asks for calendar access.

Events go straight into your Google calendar named **aissist** if you have one. Create it once in Google Calendar on the web: *Other calendars* → **+** → *Create new calendar*, and name it `aissist` (the Android Calendar app can't create calendars). It reaches the phone with the next calendar sync, and aissist uses it from then on; Google syncs the events to your account like any others. Until it exists, aissist asks which calendar to use (tick *Use it from now on* to keep that choice), or you can pick the Calendar app's own form. Settings → *Calendar for events* changes the choice.

- Timed events get a reminder an hour before. An event without an end time is taken to last two hours (music, events) or one hour (anything else). An item with only a date becomes an all-day event.
- *Undo* in the message takes the event out again. Once it's added, the button opens the event in Calendar; if you delete it there, the button offers to add it again.
- Adding an item to the calendar counts as strong positive feedback, as strong as a 👍.

## Costs

You pay OpenRouter directly. A typical day is one curation call per interest, one ordering/headline call, about $0.01 per web search, and an occasional taste-profile rewrite. That usually comes to a few cents a day with the default models. Settings → *OpenRouter* shows what the key has used and what digests cost this month, and lets you change the three model ids.

## Cloud sync (optional, end-to-end encrypted)

### How it works
- When you turn sync on, you choose a **sync passphrase**. The phone makes a random 256-bit data key. PBKDF2-HMAC-SHA256 (600,000 iterations, random salt) turns the passphrase into a wrapping key, and that key wraps the data key with AES-GCM. Only the wrapped key is stored in Firestore, at `users/{uid}`.
- Every record (profile, interest, item with its feedback, run, request, taste profile, and the OpenRouter key) is encrypted on the phone with AES-256-GCM, using a fresh nonce each time. It is stored at `users/{uid}/records/{id}`. The document id is an HMAC of the record's type and id, so it reveals neither. The id is also bound into the ciphertext.
- On a new phone: sign in with the same Google account and enter the passphrase. The phone unwraps the data key and downloads everything.
- Changes upload about 15 seconds after you make them, and the hourly job also syncs. If two phones change the same record, the newer change wins. Item feedback is merged field by field, so a 👍 on one phone and an *opened* on the other both survive.
- **What Google can see:** your Google account, how many records you have, their sizes, and when they change. It can't see what any record is or says.
- **If you forget the passphrase**, nobody can read the cloud copy, not you and not Google. *Forgot it?* erases the cloud copy, and your phone's data stays. Then turn sync on again with a new passphrase.

### Setting up Firebase (once)
1. Create a project at <https://console.firebase.google.com> (Analytics not needed).
2. **Add an Android app** with package name `com.aissist.local`. Add your debug signing SHA-1:
   ```sh
   keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android | grep SHA1
   ```
   Add the SHA-1 of your release key too if you sign release builds.
3. **Authentication** → Sign-in method → enable **Google**.
4. **Firestore Database** → Create database (production mode, any region).
5. **Firestore rules:** paste [`firestore.rules`](firestore.rules) in the console and publish. Or use `firebase deploy --only firestore:rules` with the Firebase CLI. The rules let each account read and write only its own documents.
6. Project settings → your Android app → download **`google-services.json`** into `aissist/app/`. Download it *after* enabling Google sign-in, so it includes the web client id the sign-in needs. It is git-ignored.
7. Rebuild and reinstall. Then go to Settings → *Cloud sync* → *Sign in with Google* → choose a passphrase.

## What's where

| Screen | |
|---|---|
| **Today** | The newest refresh. At the top, a summary card shows when it ran, whether it was automatic or triggered by you, and each interest's result: how many items it added, nothing new (and why), or failed (and why). Tap an interest there to see only its items; tap the card's header to fold it. Below are the headline, weather, and the items in a random order that stays the same for the refresh. Swipe right for 👍 or left for 👎. Tap an item for details, then swipe left/right to page through the others; when you close it, the list is at the item you were last reading. **Filter** in the bottom bar narrows the list to one interest. If the whole refresh failed, the summary card says why and offers *Try again*. Pull to refresh syncs with the cloud copy. |
| **Archive** | Every earlier refresh (one card each: when, automatic or triggered, item count, failed interests), with search and filters over all items. |
| **Detail view** | Summary, why it was picked, and extras your requests asked for (an abstract, a video, tickets). *Add to calendar* for items with a date. Reason chips, a comment, and *Ask aissist to add something to items like this*. |
| **Settings** | Your interests, *What aissist knows about me* (taste profile), your requests, about you, location, digest time, language. Also *OpenRouter* (key, spend, models), *Cloud sync*, notifications, *Refresh suggestions now* (with live status and the last refresh's result), *Calendar for events*, and *Import from an aissist server*. |

## Code map (`app/src/main/java/com/aissist/`)

- `engine/`: the port of the server's logic, with no Android dependencies, so it is unit-tested on the JVM.
  - `OpenRouter`: strict JSON-schema output, Responses API web search with a fallback to the web plugin, retries.
  - `Pipeline`: fetch → dedupe → curate → URL guard → order and headline → enrich → og:image → store.
  - `Prompts`: the bounded growing context (taste profile, feedback examples, reading behaviour, already shown).
  - `Enrich` (standing requests), `Profile` (taste profile), `Schedule` (when a digest is due).
  - `sources/`: RSS/Atom, arXiv, PubMed, Open-Meteo, web search.
- `data/`: Room entities and DAOs, `RoomStore` (the engine's storage, marks changes for sync), `Repository` (what the screens use), `SettingsStore` (device settings; the OpenRouter key is sealed by `SecretBox` with the Android Keystore), `ServerImport`, and *Add to calendar*: `CalendarEvents` (item → event, which calendar; unit-tested) and `DeviceCalendar` (Android's calendar store).
- `sync/`: `SyncCrypto`/`SyncKeys` (PBKDF2, AES-GCM, HMAC ids), `CloudSync` (Firestore push/pull, merge, tombstones), `GoogleSignIn` (Credential Manager).
- `work/`: `DigestWorker` (morning run + hourly safety net, foreground while running), `SyncWorker` (debounced upload), notifications.
- `ui/`: Compose screens.

## Tests

`./gradlew testDebugUnitTest` runs the JVM tests:
- the source parsers, against the server's fixtures;
- the OpenRouter client (strict schema, retries, web search and its fallback);
- the pipeline end to end, with fake HTTP: the URL guard, dedupe across runs, failing sources, og:image, standing requests;
- calendar events: times, all-day dates, default lengths, and picking the calendar;
- the schedule rules, the sync crypto (wrong passphrase, tampering, ids bound to records), and the merge rules;
- UI logic.
