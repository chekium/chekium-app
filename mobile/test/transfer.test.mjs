// The key transfer between the bridge (JavaScript) and the app's native code: the same
// ChekiumCrypto sources the Android and iOS apps are built from, compiled and run here.
// Run: node --test mobile/test/transfer.test.mjs
// Java needs a JDK and the BouncyCastle jar Gradle has downloaded (build the app once);
// Swift needs swiftc on a Mac. A side whose tools are missing is skipped, not passed.
// Every key is made on the spot and thrown away.
import { test } from "node:test";
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { copyFileSync, existsSync, mkdtempSync, readdirSync, statSync } from "node:fs";
import { homedir, tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import * as bridge from "../../app/static/bridge/chekium-bridge.mjs";

const here = dirname(fileURLToPath(import.meta.url));
const out = mkdtempSync(join(tmpdir(), "chekium-transfer-"));

function findJar(dir, depth = 0) {
  if (!existsSync(dir) || depth > 6) return null;
  for (const name of readdirSync(dir)) {
    const path = join(dir, name);
    if (/^bcprov-jdk18on-.*\.jar$/.test(name)) return path;
    if (statSync(path).isDirectory()) {
      const found = findJar(path, depth + 1);
      if (found) return found;
    }
  }
  return null;
}

function java() {
  const home = process.env.JAVA_HOME || "/opt/homebrew/opt/openjdk@21";
  const bin = (name) => (existsSync(join(home, "bin", name)) ? join(home, "bin", name) : name);
  const jar = findJar(join(homedir(), ".gradle/caches/modules-2/files-2.1/org.bouncycastle"));
  if (!jar) return null;
  try {
    execFileSync(bin("javac"), ["-cp", jar, "-d", join(out, "java"), join(here, "../android/app/src/main/java/dev/chekium/app/ChekiumCrypto.java"), join(here, "TransferCheck.java")], { stdio: "pipe" });
  } catch (err) {
    if (err.code === "ENOENT") return null;
    throw new Error(`javac: ${err.stderr}`);
  }
  return (...args) => execFileSync(bin("java"), ["-cp", `${join(out, "java")}:${jar}`, "dev.chekium.app.TransferCheck", ...args], { encoding: "utf8" }).trim().split("\n");
}

function swift() {
  if (process.platform !== "darwin") return null;
  const main = join(out, "main.swift");
  copyFileSync(join(here, "TransferCheck.swift"), main);
  try {
    execFileSync("swiftc", ["-O", join(here, "../ios/App/App/ChekiumCrypto.swift"), main, "-o", join(out, "transfer-swift")], { stdio: "pipe" });
  } catch (err) {
    if (err.code === "ENOENT") return null;
    throw new Error(`swiftc: ${err.stderr}`);
  }
  return (...args) => execFileSync(join(out, "transfer-swift"), args, { encoding: "utf8" }).trim().split("\n");
}

const bytes = (start) => Buffer.from(Array.from({ length: 32 }, (_, i) => (start + i) & 0xff)).toString("base64");
// The first vector is the one in app/test/keytransfer.test.ts.
const VECTORS = [
  [bytes(1), bytes(101), bytes(201), "fe1nqJ7WxngqOelkeXxFgmwJJ68puRc1sAoSjquxVLc=", "349 370"],
  [bytes(0), bytes(0), bytes(0)],
  [bytes(255), bytes(7), bytes(130)],
];

for (const [name, make] of [["Java (Android)", java], ["Swift (iOS)", swift]]) {
  test(`${name}: the commitment and the code match the bridge for fixed vectors`, (t) => {
    const run = make();
    if (!run) return t.skip("the compiler or its library is not on this machine");
    for (const [pk, nonce, computer, commitment, code] of VECTORS) {
      const [gotCommitment, gotCode] = run("vector", pk, nonce, computer);
      assert.equal(gotCommitment, bridge.transferCommitment(pk, nonce));
      assert.equal(gotCode, bridge.transferCode(pk, nonce, computer));
      if (commitment) assert.deepEqual([gotCommitment, gotCode], [commitment, code]);
    }
    // Codes with a leading zero keep it on every side.
    let n = 0;
    while (!bridge.transferCode(bytes(1), bytes(101), bytes(n)).startsWith("0")) n++;
    assert.equal(run("vector", bytes(1), bytes(101), bytes(n))[1], bridge.transferCode(bytes(1), bytes(101), bytes(n)));
  });

  test(`${name}: opens the key the bridge sealed, and nothing else`, async (t) => {
    const run = make();
    if (!run) return t.skip("the compiler or its library is not on this machine");
    const key = bridge.loadKey(bridge.newKey().secret);
    const print = bridge.fingerprint(key.publicKey);
    const [oneTime, publicKey, nonce, commitment] = run("begin");
    assert.equal(commitment, bridge.transferCommitment(publicKey, nonce));

    // The bridge's side, whole, against a stand-in for the service that passes values on.
    const id = "5f0c2f6e-0000-4000-8000-000000000001";
    const proofBytes = Buffer.alloc(32, 9);
    const state = { joined: null, sealed: null };
    const call = async (method, params) => {
      assert.equal(params.public_key, key.publicKey);
      if (method === "chekium/transfer_join") state.joined = params.nonce;
      if (method === "chekium/transfer_answer") state.sealed = params.sealed;
      if (method !== "chekium/transfer") assert.equal(params.proof, proofBytes.toString("base64"));
      return { waiting: true, id, commitment, challenge: bridge.sealTo(key.publicKey, `transfer-proof:${id}`, proofBytes), joined: false, reveal: state.joined ? { public_key: publicKey, nonce } : null, expires_in: 300 };
    };
    let shown = "";
    const sent = await bridge.runTransfer({ key, call, say: () => {}, wait: async () => {}, confirm: async (code) => ((shown = code), true) });
    assert.equal(sent, true);
    assert.equal(run("vector", publicKey, nonce, state.joined)[1], shown, "the phone shows the code the computer shows");

    assert.deepEqual(run("finish", oneTime, id, print, state.sealed), [`ok ${print}`]);
    // Another transfer, another account key, another phone, a damaged blob: refused.
    assert.deepEqual(run("finish", oneTime, "another-transfer", print, state.sealed), ["refused"]);
    assert.deepEqual(run("finish", oneTime, id, "0000 0000 0000 0000", state.sealed), ["refused"]);
    assert.deepEqual(run("finish", run("begin")[0], id, print, state.sealed), ["refused"]);
    const damaged = Buffer.from(state.sealed, "base64");
    damaged[damaged.length - 1] ^= 1;
    assert.deepEqual(run("finish", oneTime, id, print, damaged.toString("base64")), ["refused"]);
    // A well-sealed key that is not the account's is refused by its fingerprint.
    const stranger = bridge.loadKey(bridge.newKey().secret);
    const wrong = bridge.sealTo(publicKey, `transfer:${id}:${print}`, Buffer.from(bridge.newKey().secret, "base64url"));
    assert.deepEqual(run("finish", oneTime, id, print, wrong), ["refused"]);
    assert.notEqual(bridge.fingerprint(stranger.publicKey), print);
  });
}
