// What leaves the phone: a card sealed to the key of one payment, and the answer to a
// request for a login's key. The same ChekiumCrypto sources the Android and iOS apps are
// built from, compiled and run here, and opened by the bridge's code, which is the
// sealing the service uses.
// Run: node --test mobile/test/seal.test.mjs
// What each side needs, and what happens without it: native.mjs.
// Every key is made on the spot and thrown away; the card is made up.
import { test } from "node:test";
import assert from "node:assert/strict";
import * as bridge from "../../app/static/bridge/chekium-bridge.mjs";
import { java, swift } from "./native.mjs";

const b64 = (value) => Buffer.from(value).toString("base64");
const raw = (secret) => Buffer.from(secret, "base64url").toString("base64");
const CARD = JSON.stringify({ number: "4242424242424242", exp_month: "12", exp_year: "2031", cvc: "123", name: "TEST CARD" });

for (const [name, make] of [["Java (Android)", () => java("SealCheck")], ["Swift (iOS)", () => swift("SealCheck")]]) {
  test(`${name}: a sealed card opens only with the key it was sealed to, for the same request`, (t) => {
    const run = make();
    if (!run) return t.skip("the compiler or its library is not on this machine");
    const payment = bridge.newKey();
    const key = bridge.loadKey(payment.secret).privateKey;
    const aad = "card:5f0c2f6e-0000-4000-8000-000000000002";

    const [sealed] = run("seal", payment.publicKey, aad, b64(CARD));
    assert.equal(bridge.openWith(key, aad, sealed).toString(), CARD);
    // The card is not readable in what leaves the phone, and no two sealings are the same.
    assert.ok(!Buffer.from(sealed, "base64").toString("latin1").includes("4242424242424242"));
    assert.notEqual(run("seal", payment.publicKey, aad, b64(CARD))[0], sealed);

    // Another key, another request, a damaged blob: none opens.
    assert.throws(() => bridge.openWith(bridge.loadKey(bridge.newKey().secret).privateKey, aad, sealed));
    assert.throws(() => bridge.openWith(key, "card:another-request", sealed));
    const damaged = Buffer.from(sealed, "base64");
    damaged[damaged.length - 1] ^= 1;
    assert.throws(() => bridge.openWith(key, aad, damaged.toString("base64")));

    // A recipient that is not a key is refused, not sealed to.
    assert.deepEqual(run("seal", b64("short"), aad, b64(CARD)), ["refused"]);
  });

  test(`${name}: the answer to a key request opens only for that request and the agreed term`, (t) => {
    const run = make();
    if (!run) return t.skip("the compiler or its library is not on this machine");
    const user = bridge.newKey();
    const request = bridge.newKey();
    const requestKey = bridge.loadKey(request.secret).privateKey;
    const id = "5f0c2f6e-0000-4000-8000-000000000003";
    const aad = "record:42";
    const dataKey = Buffer.alloc(32, 7);
    const wrapped = bridge.sealTo(user.publicKey, aad, dataKey);

    // What the app binds its answer to: the request and the term (ChekiumRequest.answerAad).
    const bound = `answer:${id}:once`;
    const [sealed] = run("answer", raw(user.secret), bound, aad, wrapped, request.publicKey);
    assert.deepEqual(bridge.openWith(requestKey, bound, sealed), dataKey);
    // The bridge answers the same request the same way.
    const fromBridge = bridge.answerRequest(bridge.loadKey(user.secret).privateKey, { id, aad, wrapped, server_key: request.publicKey });
    assert.deepEqual(bridge.openWith(requestKey, `answer:${id}`, fromBridge.sealed), dataKey);

    // The answer is tied to its request.
    assert.throws(() => bridge.openWith(requestKey, "answer:another-request", sealed));
    // And to the term the person agreed to: a longer one, or none, does not open it.
    assert.throws(() => bridge.openWith(requestKey, `answer:${id}:day`, sealed));
    assert.throws(() => bridge.openWith(requestKey, `answer:${id}`, sealed));
    // Another user's key, a record sealed under another name, something that is not a
    // 32-byte data key, a server key that is not a key: refused.
    assert.deepEqual(run("answer", raw(bridge.newKey().secret), bound, aad, wrapped, request.publicKey), ["refused"]);
    assert.deepEqual(run("answer", raw(user.secret), bound, "record:43", wrapped, request.publicKey), ["refused"]);
    assert.deepEqual(run("answer", raw(user.secret), bound, aad, bridge.sealTo(user.publicKey, aad, Buffer.alloc(16, 7)), request.publicKey), ["refused"]);
    assert.deepEqual(run("answer", raw(user.secret), bound, aad, wrapped, b64("short")), ["refused"]);
  });
}
