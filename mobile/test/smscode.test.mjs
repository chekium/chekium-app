// The code the Android app takes out of a text message (ChekiumSmsCode), which is all of the
// message the page gets. The same source the app is built from, compiled and run here.
// Run: node --test mobile/test/smscode.test.mjs
// What it needs, and what happens without it: native.mjs.
import { test } from "node:test";
import assert from "node:assert/strict";
import { java } from "./native.mjs";

const run = java("SmsCodeCheck");

const CASES = [
  ["Your Chekium verification code is 481516", "481516"],
  ["481516 is your verification code.", "481516"],
  ["G-739104 is your Google verification code.", "739104"],
  ["Use code 123 456 to sign in. Never share it.", "123456"],
  ["Your one-time passcode: 123-456", "123456"],
  ["Revolut: 5521 is your code. Do not share it with anyone, even if they claim to be from Revolut.", "5521"],
  // A payment message: the amount, the card's last digits and the date are not the code.
  ["Purchase of EUR 149.90 at SHOP on card *4417, 30/12/2026 16:21. Code: 30771", "30771"],
  ["Card 4417: enter 904412 to confirm the payment of 1,200.00 EUR", "904412"],
  ["Payment with your card ending in 4417. 447210", "447210"],
  ["Карта *4417. Никому не сообщайте код 5530", "5530"],
  ["Ваш код подтверждения: 8841. Никому его не сообщайте.", "8841"],
  ["Κωδικός επιβεβαίωσης 660213", "660213"],
  ["КАРТА 4417, КОД 771204", "771204"],
  // A code bound to a site (the last line): still the code.
  ["Your code is 246810\n\n@bank.example #246810", "246810"],
  ["Your sign-in code is K7Q2M9", "K7Q2M9"],
  // Nothing that is a code.
  ["Your parcel arrives tomorrow between 10:00 and 12:00.", "-"],
  ["Call us on 80012345678 about your order", "-"],
  ["Happy New Year 2027!", "-"],
  ["", "-"],
];

test("the code is found in a text message, and an amount, a date or a phone number is not taken for it", { skip: !run && "no JDK or no Gradle cache with BouncyCastle" }, () => {
  for (const [message, code] of CASES) assert.equal(run(message)[0], code, message);
});
