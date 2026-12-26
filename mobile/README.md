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
| QR scanner for sign-in | `ChekiumScanPlugin.java` | `ChekiumScan.swift` |
| Push messages | `ChekiumPushPlugin.java` | `AppDelegate.swift` |

A card number is typed into the app's own native screen, never into a page. A page can ask
the app to list cards (name and last four digits), to add one, and to hand one over for an
approved payment; the hand-over is sealed to a one-time key of the server.

So a build from this folder shows what the app itself does with cards and keys. It does
not show what the server's pages do: for that, read `app/static/` in the same repository.
Pinning the pages to the published source is not done yet.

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
with `adb install`, or copy it to the phone and open it.

## Build for iOS

You need a Mac with Xcode 26 or newer and an Apple ID.

```bash
cd mobile
npm ci
npx cap sync ios
open ios/App/App.xcodeproj
```

In Xcode, under Signing & Capabilities:

1. Choose your own team.
2. Change the bundle identifier to one of your own (for example `com.example.chekium`).
3. Remove the Push Notifications capability, unless your team has a paid membership and
   you set push up for your identifier.

Then run it on your phone.

## What your own build cannot do

A build of your own is signed with your key, not ours. That changes four things.

| | Android | iOS |
|---|---|---|
| Push messages | None: `google-services.json` is not in the repository. While the app is open it re-reads waiting requests every few seconds, so approving still works. | None: push is tied to our app id and team. |
| Sign-in links from an email | Open in the browser, not in the app: the site vouches only for our signature. Sign in by scanning the QR code from the dashboard, or with a password. | Same. |
| Installing beside the store app | Not possible: same app id, different signature. Remove the store app first. | Possible, since your bundle identifier differs. |
| How long it runs | No limit. | 7 days with a free Apple ID, a year with a paid membership. |

Cards and the key do not move between the store app and your build: each keeps them in its
own protected storage, and removing an app removes what it kept. Write down the recovery
code of your key and re-add your cards after switching.

## Checking that the store app is built from this code

Not available yet.

- **Android:** the plan is a reproducible build: build from a tagged commit, pull the
  installed app from a phone and compare the two with the signature set aside. The pinned
  toolchain and the instruction for it are not written, and it has not been tried.
- **iOS:** Apple encrypts and re-signs what the App Store delivers, so the comparison is
  only possible on a jailbroken phone.

## Tests

```bash
node --test mobile/test/*.test.mjs
```

They compile and run the same card-check and sealing sources the apps are built from.
A side whose tools are missing (a JDK, `swiftc`) is skipped, not passed.
