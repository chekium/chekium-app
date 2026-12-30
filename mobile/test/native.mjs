// Compiles the app's own ChekiumCrypto and ChekiumRequest with a small harness and returns a function that
// runs it, for the tests here. Java needs a JDK and the BouncyCastle jar Gradle has
// downloaded (build the Android app once); Swift needs swiftc on a Mac. When the tools
// are missing the answer is null, and the test skips: a skipped side is not a passed one.
import { execFileSync } from "node:child_process";
import { copyFileSync, existsSync, mkdtempSync, readdirSync, statSync } from "node:fs";
import { homedir, tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));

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

/** `harness` is the class and file name without its extension, e.g. "TransferCheck". */
export function java(harness) {
  const out = mkdtempSync(join(tmpdir(), "chekium-java-"));
  const home = process.env.JAVA_HOME || "/opt/homebrew/opt/openjdk@21";
  const bin = (name) => (existsSync(join(home, "bin", name)) ? join(home, "bin", name) : name);
  const jar = findJar(join(homedir(), ".gradle/caches/modules-2/files-2.1/org.bouncycastle"));
  if (!jar) return null;
  try {
    execFileSync(bin("javac"), ["-cp", jar, "-d", out, join(here, "../android/app/src/main/java/dev/chekium/app/ChekiumCrypto.java"), join(here, "../android/app/src/main/java/dev/chekium/app/ChekiumRequest.java"), join(here, "../android/app/src/main/java/dev/chekium/app/ChekiumSmsCode.java"), join(here, `${harness}.java`)], { stdio: "pipe" });
  } catch (err) {
    if (err.code === "ENOENT") return null;
    throw new Error(`javac: ${err.stderr}`);
  }
  return (...args) => execFileSync(bin("java"), ["-Dstdout.encoding=UTF-8", "-cp", `${out}:${jar}`, `dev.chekium.app.${harness}`, ...args], { encoding: "utf8" }).trim().split("\n");
}

export function swift(harness) {
  if (process.platform !== "darwin") return null;
  const out = mkdtempSync(join(tmpdir(), "chekium-swift-"));
  const main = join(out, "main.swift");
  copyFileSync(join(here, `${harness}.swift`), main);
  try {
    execFileSync("swiftc", ["-O", join(here, "../ios/App/App/ChekiumCrypto.swift"), join(here, "../ios/App/App/ChekiumRequest.swift"), main, "-o", join(out, "harness")], { stdio: "pipe" });
  } catch (err) {
    if (err.code === "ENOENT") return null;
    throw new Error(`swiftc: ${err.stderr}`);
  }
  return (...args) => execFileSync(join(out, "harness"), args, { encoding: "utf8" }).trim().split("\n");
}
