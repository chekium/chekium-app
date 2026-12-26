# Chekium app

The source of the Chekium app for iPhone and Android.

[Chekium](https://chekium.dev) is a cloud browser for AI agents: your agent signs in,
fills forms and pays on websites for you. The app is where you keep your payment cards
and the key for your protected logins, and where you approve what the agent asks for.
This repository is here so that you can read what the app does with them, and build it
yourself.

## What is here

| Path | What |
|---|---|
| `mobile/` | The app: Android and iOS projects, its tests, and [how to build it](mobile/README.md) |
| `app/static/cards.js`, `phone.js`, `push.js`, `scan.js`, `qr-signin.js` | The scripts through which the dashboard's pages talk to the app: asking for a card, answering a waiting login, push messages, signing a browser in by QR code |
| `app/static/bridge/chekium-bridge.mjs` | The bridge that keeps the same key on a computer instead of a phone; the app's tests check what the phone seals, and its side of moving a key, against it |

The paths are the same as in our own repository, so the tests run as they are.

## What is not here

- The Chekium service (the dashboard's pages, the MCP server, the storage of secrets).
- The browser.

The app loads the dashboard's pages from the service at run time. What is in this
repository is what stays on your phone: where a card and a key are kept, how a card is
typed in, how the app checks by itself that a request to hand one over was signed by the
Chekium server, and how each is sealed before it leaves the phone.
[mobile/README.md](mobile/README.md) says exactly which parts are built into the app.

Comments in the code refer to `docs/...`: these are our design documents, and they are
not published.

## Building it and what your own build cannot do

See [mobile/README.md](mobile/README.md): the steps for Android and iOS, and the limits of
a build signed with your own key (no push messages, sign-in by password only).

A ready-made Android app is on the [Releases](https://github.com/chekium/chekium-app/releases)
page. It is signed with our own key, not with the Google Play one, so it does not install
over the app from the store; each release says how to check the file.

Checking that the app in the stores is built from this code is not available yet; the
same file says where that stands.

## How this repository is updated

It is a copy, made by `mobile/tools/export-open.sh` from our own repository when the app
changes, without its history. Each commit here names the commit it was copied from.

## Reporting a problem

Write to support@chekium.dev. For a security problem, please write there before making
it public.

## License

[MIT](LICENSE). The name Chekium and its logo are not covered by the license.
