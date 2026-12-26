// What the app is asked by the server, and how it checks that by itself: the signature, the
// fields, the words shown next to the fingerprint prompt, and what the answer is bound to.
// The same ChekiumRequest sources the Android and iOS apps are built from, compiled and
// run here.
// Run: node --test mobile/test/request.test.mjs
// What each side needs, and what happens without it: native.mjs.
// The keys that sign here are made on the spot and thrown away.
import { test } from "node:test";
import assert from "node:assert/strict";
import { generateKeyPairSync, sign } from "node:crypto";
import { existsSync, readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { java, swift } from "./native.mjs";

const here = dirname(fileURLToPath(import.meta.url));
// The keys the published apps trust; the server shows the one in use at
// https://chekium.dev/.well-known/chekium-request-keys.json
const PINNED = ["lVACZVbZC7R7NdHt3dyJvC3yiE7xStOE+0NpOIgKJ+A=", "NOuX7Y3VaCY+uMJ9SzO8x2ItK3GmOSgpJfsBwX5axsE="];

/** A server for the test: signs the way app/src/signing.ts does. */
function server() {
  const pair = generateKeyPairSync("ed25519");
  const publicKey = pair.publicKey.export({ format: "der", type: "spki" }).subarray(-32).toString("base64");
  const signText = (request, prefix = "chekium:v1:request:") => ({ request, signature: sign(null, Buffer.from(prefix + request), pair.privateKey).toString("base64") });
  return { publicKey, signText, sign: (fields) => signText(JSON.stringify({ v: 1, ...fields })) };
}

const NOW = 1_800_000_000;
const KEY32 = Buffer.alloc(32, 9).toString("base64");
const CARD_ID = "5d0c1a52-77aa-4c0e-9d0a-2f8a51c3b7e4";
const card = (over = {}) => ({ kind: "card", id: "0f8fad5b-d9cb-469f-a165-70867728950e", user: 7, card: CARD_ID, last4: "5556", amount: "84.30 EUR", host: "shop.example.com", server_key: KEY32, expires: NOW + 600, ...over });
const login = (over = {}) => ({ kind: "key", id: "7c9e6679-7425-40de-944b-e07fc1f90ae7", user: 7, key: "ab12 cd34", aad: "key:secret:7:u-1", wrapped: "d3JhcHBlZA==", name: "shop", host: "shop.example.com", server_key: KEY32, expires: NOW + 120, ...over });

for (const [name, make] of [["Java (Android)", () => java("RequestCheck")], ["Swift (iOS)", () => swift("RequestCheck")]]) {
  test(`${name}: a signed payment request gives the app its own words and binding`, (t) => {
    const run = make();
    if (!run) return t.skip("the compiler or its library is not on this machine");
    const s = server();
    const ask = (signed, label = "Travel", now = NOW, key = s.publicKey) => run("card", signed.request, signed.signature, String(now), key, label);

    assert.deepEqual(ask(s.sign(card())), ["Pay 84.30 EUR at shop.example.com with Travel \u2022\u2022 5556", "chekium:v1:user:7:card:0f8fad5b-d9cb-469f-a165-70867728950e", CARD_ID]);
    const { amount, host, ...kept } = card({ kind: "card-session" });
    assert.equal(ask(s.sign(kept))[0], "Keep Travel \u2022\u2022 5556 ready for this browser session");
    assert.equal(ask(s.sign(card({ amount: "", host: "" })))[0], "Pay with Travel \u2022\u2022 5556");
    // Whatever got into the text, the person reads one printable line.
    assert.equal(ask(s.sign(card({ host: 'a"b\\c\u202e.example' })), "My\ncard")[0], 'Pay 84.30 EUR at a"b\\c.example with Mycard \u2022\u2022 5556');

    const refused = (signed, ...rest) => assert.match(ask(signed, ...rest)[0], /^refused: /);
    const good = s.sign(card());
    // Not the server's: another key, a changed field, a signature made for something else.
    refused(good, "Travel", NOW, server().publicKey);
    refused({ ...good, request: good.request.replace("84.30", "4.30") });
    refused({ ...good, request: good.request.replace("shop.example.com", "evil.example.com") });
    refused({ ...good, request: good.request.replace(KEY32, Buffer.alloc(32, 1).toString("base64")) });
    refused(s.signText(good.request, ""));
    refused({ ...good, signature: "" });
    // The server's, but not to be acted on.
    refused(good, "Travel", NOW + 600 + 301);
    refused(s.sign(card({ expires: NOW + 3600 })));
    assert.equal(ask(good, "Travel", NOW + 600 + 200)[0].startsWith("Pay "), true, "a clock a few minutes off is fine");
    refused(s.signText(JSON.stringify({ ...card(), v: 2 })));
    refused(s.sign(card({ kind: "wire" })));
    refused(s.sign(card({ last4: "55x6" })));
    refused(s.sign(card({ card: "../../x" })));
    refused(s.sign(card({ server_key: "c2hvcnQ=" })));
    refused(s.sign(card({ user: 0 })));
    const { server_key, ...keyless } = card();
    refused(s.sign(keyless));
    refused(s.sign(card({ amount: { nested: "x" } })));
    refused(s.sign(login()), "Travel");
  });

  test(`${name}: a signed request for a login's key names the login, the site and the term`, (t) => {
    const run = make();
    if (!run) return t.skip("the compiler or its library is not on this machine");
    const s = server();
    const ask = (signed, grant) => run("key", signed.request, signed.signature, String(NOW), s.publicKey, grant);
    const good = s.sign(login());

    assert.deepEqual(ask(good, "once"), ["Let your agent use the login \u201cshop\u201d on shop.example.com for 5 minutes", "answer:7c9e6679-7425-40de-944b-e07fc1f90ae7:once", "ab12 cd34"]);
    assert.deepEqual(ask(good, "day").slice(0, 2), ["Let your agent use the login \u201cshop\u201d on shop.example.com for 24 hours", "answer:7c9e6679-7425-40de-944b-e07fc1f90ae7:day"]);
    assert.equal(ask(s.sign(login({ host: "" })), "once")[0], "Let your agent use the login \u201cshop\u201d for 5 minutes");
    // A term the app has no words for is not agreed to.
    for (const grant of ["week", "forever", ""]) assert.match(ask(good, grant)[0], /^refused: /);
    assert.match(ask({ ...good, request: good.request.replace("shop.example.com", "evil.example.com") }, "once")[0], /^refused: /);
    assert.match(ask(s.sign(card()), "once")[0], /^refused: /);
  });

  test(`${name}: the keys built into the app, and one answer per request`, (t) => {
    const run = make();
    if (!run) return t.skip("the compiler or its library is not on this machine");
    assert.deepEqual(run("pinned"), PINNED);
    assert.deepEqual(run("answered", "0f8fad5b-d9cb-469f-a165-70867728950e"), ["false", "true"]);
  });

  // In our own repository the service's signer is next door: what it signs, the app accepts.
  const signerPath = join(here, "../../app/src/signing.ts");
  test(`${name}: what the service signs, the app accepts`, async (t) => {
    if (!existsSync(signerPath)) return t.skip("the service's sources are not in this copy");
    const run = make();
    if (!run) return t.skip("the compiler or its library is not on this machine");
    const { RequestSigner } = await import(signerPath);
    const signer = new RequestSigner(Buffer.alloc(32, 5));
    const signed = signer.sign(card());
    assert.equal(run("card", signed.request, signed.signature, String(NOW), signer.publicKey, "Travel")[0], "Pay 84.30 EUR at shop.example.com with Travel \u2022\u2022 5556");
  });
}

test("both apps and this test name the same keys", () => {
  for (const path of ["../android/app/src/main/java/dev/chekium/app/ChekiumRequest.java", "../ios/App/App/ChekiumRequest.swift"]) {
    const source = readFileSync(join(here, path), "utf8");
    for (const key of PINNED) assert.ok(source.includes(`"${key}"`), `${path} has ${key}`);
  }
});
