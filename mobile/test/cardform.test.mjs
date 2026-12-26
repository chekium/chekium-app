// What the app's own form for a card does to the text typed into it, and which field a
// failed check points at: the same ChekiumCardCheck sources the Android and iOS apps are
// built from, compiled and run here.
// Run: node --test mobile/test/cardform.test.mjs
// Java needs a JDK; Swift needs swiftc on a Mac. A side whose tools are missing is skipped,
// not passed. The card numbers are the well-known test ones.
import { test } from "node:test";
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { copyFileSync, existsSync, mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const out = mkdtempSync(join(tmpdir(), "chekium-cardform-"));
const answer = (text) => text.replace(/\r?\n$/, "").replace(/^=/, "");

function java() {
  const home = process.env.JAVA_HOME || "/opt/homebrew/opt/openjdk@21";
  const bin = (name) => (existsSync(join(home, "bin", name)) ? join(home, "bin", name) : name);
  try {
    execFileSync(bin("javac"), ["-d", join(out, "java"), join(here, "../android/app/src/main/java/dev/chekium/app/ChekiumCardCheck.java"), join(here, "CardFormCheck.java")], { stdio: "pipe" });
  } catch (err) {
    if (err.code === "ENOENT") return null;
    throw new Error(`javac: ${err.stderr}`);
  }
  return (...args) => answer(execFileSync(bin("java"), ["-cp", join(out, "java"), "dev.chekium.app.CardFormCheck", ...args], { encoding: "utf8" }));
}

function swift() {
  if (process.platform !== "darwin") return null;
  const main = join(out, "main.swift");
  copyFileSync(join(here, "CardFormCheck.swift"), main);
  try {
    execFileSync("swiftc", [join(here, "../ios/App/App/ChekiumCardCheck.swift"), main, "-o", join(out, "cardform-swift")], { stdio: "pipe" });
  } catch (err) {
    if (err.code === "ENOENT") return null;
    throw new Error(`swiftc: ${err.stderr}`);
  }
  return (...args) => answer(execFileSync(join(out, "cardform-swift"), args, { encoding: "utf8" }));
}

const GROUPS = [
  ["", ""],
  ["4242", "4242"],
  ["42424", "4242 4"],
  ["4242424242424242", "4242 4242 4242 4242"],
  ["4242-4242 4242x4242", "4242 4242 4242 4242"],
  ["42424242424242424242424", "4242 4242 4242 4242 424"],
];
// A date that arrives whole: pasted, or filled in by the phone.
const WHOLE = [
  ["12/27", "12/27"],
  ["12/2027", "12/27"],
  ["1227", "12/27"],
  ["122027", "12/27"],
  ["2027-12", "12/27"],
  ["3/27", "03/27"],
  ["12 / 27", "12/27"],
  ["", ""],
];
// Keys one by one; "<" is backspace.
const TYPED = [
  ["1", "1"],
  ["12", "12/"],
  ["1227", "12/27"],
  ["12273", "12/27"],
  ["3", "03/"],
  ["327", "03/27"],
  ["1/", "01/"],
  ["12<", "12"],
  ["12<<", "1"],
  ["12<3", "12/3"],
  ["1227<<", "12/"],
  ["1227<<<", "12"],
  ["/", ""],
];
const CHECKS = [
  [["4242 4242 4242 4242", "12/27", "123", "A PERSON"], "ok 12 2027 4242"],
  [["4242 4242 4242 4241", "12/27", "123", "A PERSON"], "number"],
  [["4242 4242 4242 4242", "12/", "123", "A PERSON"], "expiry"],
  [["4242 4242 4242 4242", "13/27", "123", "A PERSON"], "expiry"],
  [["4242 4242 4242 4242", "11/26", "123", "A PERSON"], "expiry"],
  [["4242 4242 4242 4242", "12/27", "12", "A PERSON"], "cvc"],
  [["4242 4242 4242 4242", "12/27", "123", " "], "name"],
];

for (const [side, make] of [["Android", java], ["iOS", swift]]) {
  test(`card form, ${side}: the number in fours, the expiry with its slash, the field a failed check is about`, (t) => {
    const run = make();
    if (!run) return t.skip("no tools for this side");
    for (const [raw, want] of GROUPS) assert.equal(run("groups", raw), want, `groups ${JSON.stringify(raw)}`);
    for (const [raw, want] of WHOLE) assert.equal(run("expiry", raw), want, `expiry ${JSON.stringify(raw)}`);
    for (const [keys, want] of TYPED) assert.equal(run("type", keys), want, `typed ${JSON.stringify(keys)}`);
    for (const [card, want] of CHECKS) assert.equal(run("check", ...card), want, `check ${JSON.stringify(card)}`);
  });
}
