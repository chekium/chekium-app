# Chekium phone app

The app for iPhone and Android that keeps a user's payment cards and their key for
protected logins on the phone, and where they approve what their AI agent asks for.
App id on both platforms: `dev.chekium.app`.

This folder is everything the app is built from. You can read it, build it yourself and
install your own build.

## What is in the app, and what is not

The app is a native shell around the Chekium dashboard.

- **Loaded from the server at run time:** the pages (Home, Secrets, Cards, Approvals, More).
  They come from `https://chekium.dev/app` (`capacitor.config.json`), so they are not part
  of the installed app and a build of this folder does not fix them.
- **Built into the app, in this folder:**

| What | Android (`android/app/src/main/java/dev/chekium/app/`) | iOS (`ios/App/App/`) |
|---|---|---|
| Cards kept on the phone | `ChekiumCardsPlugin.java` | `ChekiumCards.swift` |
| The app's own screen for typing a new card | `ChekiumCardForm.java`, `ChekiumCardCheck.java` | `ChekiumCards.swift`, `ChekiumCardCheck.swift` |
| The user's key for protected logins | `ChekiumKeyPlugin.java` | `ChekiumKey.swift` |
| Sealing a card or a login to a one-time key | `ChekiumCrypto.java` | `ChekiumCrypto.swift` |
| QR scanner: a signed-in app signs a browser in | `ChekiumScanPlugin.java` | `ChekiumScan.swift` |
| Push messages | `ChekiumPushPlugin.java` | `AppDelegate.swift` |
| A one-time code from one text message, after the system's consent prompt | `ChekiumSmsPlugin.java`, `ChekiumSmsCode.java` | none: the keyboard suggests the code |

A card number is typed into the app's own native screen, never into a page. A page can ask
the app to list cards (name and last four digits), to add one, and to hand one over for an
approved payment; the hand-over is sealed to a one-time key of the server.

The Android app holds no permission to read text messages. When a page asks for a one-time
code, the app asks Google Play services to watch for the next message that carries one;
Android shows that message and asks you; only on Allow does the app get it, and the page
gets the code alone (`ChekiumSmsCode.java` picks it out; `app/static/code.js` puts it in the
field).

### What a page cannot do

The pages are not published, so the app does not take their word for anything that matters
(`ChekiumRequest.java`, `ChekiumRequest.swift`; builds after 518136 on Android and 518133
on iOS):

- A card or a login's key is handed over only on a request signed by the Chekium server.
  The app checks the signature against two public keys built into it (`KEYS` in those
  files). The server shows the one in use at
  `https://chekium.dev/.well-known/chekium-request-keys.json`.
- The key the card is sealed to, the card, the site and the amount come from that signed
  request. The words next to the fingerprint or Face ID prompt are put together by the app
  from them, and so is what the answer is bound to. A page only carries the signed bytes.
- How long a login may be used (5 minutes or 24 hours) is named in the app's prompt and
  bound into the answer: the server cannot be asked for a longer term than you agreed to.
- A card is removed from the phone only after you agree in the app's own dialog.

What this does not prove: what the server does with a card once it has it. A card is handed
to the server for the one payment you approved, and the server types it into the shop's
form. The amount in the prompt is the one your agent named; the server does not know what
the shop will charge.

You need a Chekium account to use any build, and Chekium is in a closed beta: the site
takes requests for access.

## Build for Android

Checked on macOS with the versions below, from a clean copy of this folder with no keys.

You need:

- Node.js 22 or newer
- JDK 21
- Android SDK with platform `android-36` and build-tools `36.0.0`

```bash
cd mobile
npm ci
npx cap sync android
cd android
JAVA_HOME=/path/to/jdk-21 ANDROID_HOME=/path/to/android-sdk ./gradlew assembleDebug
```

The app is `android/app/build/outputs/apk/debug/app-debug.apk` (about 9 MB). Install it
with `adb install`, or copy it to the phone and open it. The first build downloads about
1 GB of build tools and libraries.

This is a debug build: it is signed with the debug key of your machine, and its pages can
be inspected from a computer over USB debugging. Treat it as a test build. For a release
build run `./gradlew assembleRelease` and sign the result with a key of your own
(`apksigner`); our signing settings are not in the repository.

The app needs Android 8 or newer, and its QR scanner needs Google Play services.

## Build for iOS

You need a Mac with Xcode 26 or newer and an Apple ID. The app needs iOS 15 or newer.

```bash
cd mobile
npm ci
npx cap sync ios
open ios/App/App.xcodeproj
```

In Xcode, under Signing & Capabilities:

1. Choose your own team.
2. Change the bundle identifier to one of your own (for example `com.example.chekium`).
3. Remove the Push Notifications capability: push messages are sent to our app only.

Then run it on your phone.

## What your own build cannot do

A build of your own is signed with your key, not ours. That changes these things.

| | Android | iOS |
|---|---|---|
| Push messages | None: `google-services.json` is not in the repository. While the app is open it re-reads waiting requests every few seconds, so approving still works. | None: push is tied to our app id and team. |
| Signing in | A sign-in link from an email opens in the browser, not in the app: the site vouches only for the signatures it lists. Sign in with a password; set one first in the dashboard in a browser (More, then Set a password). | The same: the site lists only our app. Sign in with a password, set the same way. |
| Installing beside the store app | Not possible: same app id, different signature. Remove the store app first. | Possible, since your bundle identifier differs. |
| How long it runs | No limit. | 7 days with a free Apple ID, a year with a paid membership. |

Cards and the key do not move between the store app and your build: each keeps them in its
own protected storage. Write down the recovery code of your key and re-add your cards
after switching.

Removing the Android app removes what it kept, and nothing it keeps goes into a backup
or a transfer to a new phone (`data_extraction_rules.xml`). Builds up to 518121 allowed
backups: the names of the cards, their last four digits and the encrypted card records
could be in the phone's backup, without the key that opens them. On iOS keychain items can
stay on the phone after the app is removed; they are bound to that phone and are not in
its backups.

## Checking that the store app is built from this code

Not available yet.

- **Android:** the plan is a reproducible build: build from a tagged commit, pull the
  installed app from a phone and compare the two with the signature set aside. The pinned
  toolchain and the instruction for it are not written, and it has not been tried.
- **iOS:** Apple encrypts and re-signs what the App Store delivers, so the comparison is
  only possible on a jailbroken phone.

## Tests

Run them from the top of the repository, not from `mobile/`:

```bash
node --test mobile/test/*.test.mjs
```

They compile and run the same sources the apps are built from: the check of a typed card;
the check of a server request (signature, fields, the words shown, what the answer is
bound to, and which requests are refused); sealing a card to the key of one payment and
answering a request for a login's key, both opened by the bridge's code; and opening a key
moved from a computer together with its transfer code, compared with the bridge.

A side whose tools are missing is skipped, not passed: Java needs a JDK and the
BouncyCastle library that the Android build downloads (so build Android first), Swift
needs `swiftc` on a Mac.
