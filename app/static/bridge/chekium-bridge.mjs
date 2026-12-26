#!/usr/bin/env node
// Chekium bridge: connects an AI agent to chekium.dev and keeps the user's key.
//
// To the agent's app this is an ordinary local MCP server (stdio). Everything is passed on
// to https://chekium.dev/mcp. One thing is answered here: when a saved login is protected
// by the user's key, the service cannot open it alone and asks for the key of that one
// record. The bridge unwraps it with the private key kept on this computer, wraps it for
// that single request, and repeats the call. The agent sees one call, as before; neither
// the request nor the answer reaches the model. The private key never leaves this computer.
//
// The agent's app starts it with one command and nothing else to set up:
//
//   npx -y @chekium/mcp@latest
//
// The first start opens chekium.dev in the browser to sign in, and makes a key for this
// computer. The agent then asks the user once whether to keep saved logins under that key
// (the bridge's own tool protect_logins records the answer).
//
//   (no arguments)     run as the MCP server
//   login              sign in now, in the browser
//   status             what this computer and the account know about the key
//   recovery           print the recovery code of this computer's key
//   transfer           send this computer's key to the Chekium app on your phone
//   init --recover     put a key on this computer from its recovery code
//   init               make a key by hand and print its recovery code
//
// With CHEKIUM_TOKEN set to an access token from the dashboard, that token is used and
// nobody is sent to the browser. No dependencies; Node 18 or newer.
import { createCipheriv, createDecipheriv, createHash, createPrivateKey, createPublicKey, diffieHellman, generateKeyPairSync, hkdfSync, randomBytes } from "node:crypto";
import { spawn } from "node:child_process";
import { chmodSync, existsSync, mkdirSync, readFileSync, realpathSync, renameSync, rmdirSync, statSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { homedir, hostname } from "node:os";
import { join } from "node:path";
import { createInterface } from "node:readline";
import { pathToFileURL } from "node:url";

export const VERSION = "0.3.1";
const SPKI_PREFIX = Buffer.from("302a300506032b656e032100", "hex");
const PKCS8_PREFIX = Buffer.from("302e020100300506032b656e04220420", "hex");

// --- the same sealing as the service uses (app/src/userkey.ts)

const publicKeyFrom = (raw) => createPublicKey({ key: Buffer.concat([SPKI_PREFIX, raw]), format: "der", type: "spki" });
const privateKeyFrom = (raw) => createPrivateKey({ key: Buffer.concat([PKCS8_PREFIX, raw]), format: "der", type: "pkcs8" });
const rawPublic = (key) => key.export({ format: "der", type: "spki" }).subarray(SPKI_PREFIX.length);
const rawPrivate = (key) => key.export({ format: "der", type: "pkcs8" }).subarray(PKCS8_PREFIX.length);
const derive = (shared, ephemeral, recipient, aad) => Buffer.from(hkdfSync("sha256", shared, Buffer.concat([ephemeral, recipient]), `chekium:v1:ecies:${aad}`, 32));

export function sealTo(publicKey, aad, plaintext) {
  const recipient = Buffer.from(publicKey, "base64");
  const eph = generateKeyPairSync("x25519");
  const ephRaw = rawPublic(eph.publicKey);
  const key = derive(diffieHellman({ privateKey: eph.privateKey, publicKey: publicKeyFrom(recipient) }), ephRaw, recipient, aad);
  const iv = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", key, iv);
  cipher.setAAD(Buffer.from(aad));
  const ct = Buffer.concat([cipher.update(plaintext), cipher.final()]);
  return Buffer.concat([ephRaw, iv, cipher.getAuthTag(), ct]).toString("base64");
}

export function openWith(privateKey, aad, sealed) {
  const raw = Buffer.from(sealed, "base64");
  if (raw.length < 60) throw new Error("too short");
  const ephRaw = raw.subarray(0, 32);
  const key = derive(diffieHellman({ privateKey, publicKey: publicKeyFrom(ephRaw) }), ephRaw, rawPublic(createPublicKey(privateKey)), aad);
  const decipher = createDecipheriv("aes-256-gcm", key, raw.subarray(32, 44));
  decipher.setAAD(Buffer.from(aad));
  decipher.setAuthTag(raw.subarray(44, 60));
  return Buffer.concat([decipher.update(raw.subarray(60)), decipher.final()]);
}

export function fingerprint(publicKey) {
  const hex = createHash("sha256").update(Buffer.from(publicKey, "base64")).digest("hex").slice(0, 16);
  return hex.match(/.{4}/g).join(" ");
}

/** A new key: the private half as it is stored and written down, and the public half the service gets. */
export function newKey() {
  const pair = generateKeyPairSync("x25519");
  return { secret: rawPrivate(pair.privateKey).toString("base64url"), publicKey: rawPublic(pair.publicKey).toString("base64") };
}

/** The key object and public half of a stored private key; throws when it is not one. */
export function loadKey(secret) {
  const raw = Buffer.from(String(secret).trim(), "base64url");
  if (raw.length !== 32) throw new Error("This is not a Chekium key: it should be 43 letters, digits, - and _.");
  const privateKey = privateKeyFrom(raw);
  return { privateKey, publicKey: rawPublic(createPublicKey(privateKey)).toString("base64") };
}

/** The answer to a request for one record's key: unwrap with the user's key, wrap for this request only. */
export function answerRequest(privateKey, request) {
  const dataKey = openWith(privateKey, request.aad, request.wrapped);
  return { id: request.id, sealed: sealTo(request.server_key, `answer:${request.id}`, dataKey) };
}

// --- sending the key to the phone app (app/src/keytransfer.ts on the service)
//
// The service only passes messages on, and is not trusted to pass the phone's one-time
// public key on honestly. So both sides show a short code and the person compares them.
// The phone first sends a commitment to its key, this computer then picks a random value,
// and only then the phone shows its key: neither side can choose its part after seeing
// the other's, so a swapped key gives a different code however hard the swapper tries.

/** What the phone is bound to before this computer picks its random value. */
export function transferCommitment(publicKey, nonce) {
  return createHash("sha256").update("chekium:v1:transfer-commit").update(Buffer.from(publicKey, "base64")).update(Buffer.from(nonce, "base64")).digest("base64");
}

/** The code both sides show: six digits from the phone's key and both random values. */
export function transferCode(publicKey, nonce, computerNonce) {
  const hash = createHash("sha256").update("chekium:v1:transfer-code").update(Buffer.from(publicKey, "base64")).update(Buffer.from(nonce, "base64")).update(Buffer.from(computerNonce, "base64")).digest();
  const digits = String(hash.readUInt32BE(0) % 1000000).padStart(6, "0");
  return `${digits.slice(0, 3)} ${digits.slice(3)}`;
}

/** This computer's key sealed to the phone's one-time key, for this transfer and this key only. */
export function sealKeyForTransfer(key, id, phonePublicKey) {
  const raw = Buffer.from(rawPrivate(key.privateKey));
  try {
    return sealTo(phonePublicKey, `transfer:${id}:${fingerprint(key.publicKey)}`, raw);
  } finally {
    raw.fill(0);
  }
}

const is32 = (value) => typeof value === "string" && Buffer.from(value, "base64").length === 32;

/**
 * The computer's side of a transfer. `call` talks to the service, `confirm(code)` asks the
 * person whether the phone shows the same code, `say` prints. Returns true when the key
 * was sent. Nothing leaves this computer before the person has confirmed.
 */
export async function runTransfer({ key, call, confirm, say, wait = sleep, waitForPhoneMs = 120_000, onJoined = () => {} }) {
  const mine = { public_key: key.publicKey };
  let first = await call("chekium/transfer", mine);
  if (first.waiting && first.joined) {
    // Left over from a run of this command that was stopped half-way: the phone still waits
    // for that run. Only the holder of the key can clear it, so this run does.
    const stale = openWith(key.privateKey, `transfer-proof:${first.id}`, first.challenge).toString("base64");
    await call("chekium/transfer_cancel", { ...mine, id: first.id, proof: stale });
    say("An earlier attempt was left unfinished and is now cancelled.");
    first = { waiting: false };
  }
  if (!first.waiting) {
    say('Waiting for your phone. In the Chekium app open Master secret and tap "Bring it from my computer".');
    for (const until = Date.now() + waitForPhoneMs; !first.waiting && Date.now() < until; ) {
      await wait(2000);
      first = await call("chekium/transfer", mine);
    }
    if (!first.waiting) throw new Error("the phone did not ask for the key. Start on the phone, then run this again.");
  }
  if (first.joined) throw new Error("another computer has answered this transfer. Start again on the phone.");
  if (!is32(first.commitment)) throw new Error("the service sent something that is not a transfer.");
  // Shows the service that this computer holds the account's key; says nothing about the key.
  const proof = openWith(key.privateKey, `transfer-proof:${first.id}`, first.challenge).toString("base64");
  const nonce = randomBytes(32).toString("base64");
  await call("chekium/transfer_join", { ...mine, id: first.id, proof, nonce });
  // From here the phone waits for this run: if it is stopped, the phone is told.
  onJoined(() => call("chekium/transfer_cancel", { ...mine, id: first.id, proof }).catch(() => {}));
  say("The phone is asking. Open the Chekium app on the Master secret tab: it will show a code.");
  let reveal = null;
  for (const until = Date.now() + (Number(first.expires_in) || 300) * 1000; !reveal && Date.now() < until; ) {
    await wait(1500);
    const now = await call("chekium/transfer", mine);
    if (!now.waiting || now.id !== first.id) throw new Error("the transfer was stopped on the phone. Nothing was sent.");
    reveal = now.reveal;
  }
  if (!reveal) throw new Error("the phone did not answer in time. Nothing was sent.");
  if (!is32(reveal.public_key) || !is32(reveal.nonce) || transferCommitment(reveal.public_key, reveal.nonce) !== first.commitment) {
    throw new Error("the key that arrived is not the one the phone first promised. Nothing was sent.");
  }
  const code = transferCode(reveal.public_key, reveal.nonce, nonce);
  if (!(await confirm(code))) {
    await call("chekium/transfer_cancel", { ...mine, id: first.id, proof }).catch(() => {});
    return false;
  }
  await call("chekium/transfer_answer", { ...mine, id: first.id, proof, sealed: sealKeyForTransfer(key, first.id, reveal.public_key) });
  return true;
}

// --- where things live on this computer

const DIR = process.env.CHEKIUM_HOME || join(process.env.APPDATA || process.env.XDG_CONFIG_HOME || join(homedir(), ".config"), "chekium");
const KEY_FILE = join(DIR, "key");
const PENDING_KEY_FILE = join(DIR, "key.new");
const AUTH_FILE = join(DIR, "auth.json");
const URL_ = (process.env.CHEKIUM_URL || "https://chekium.dev").replace(/\/+$/, "");
/** How the user starts this program: named in what the agent is told to tell them. */
const COMMAND = URL_ === "https://chekium.dev" ? "npx -y @chekium/mcp@latest" : `npx -y ${URL_}/bridge.tgz`;
const LABEL = hostname().slice(0, 60);

function writePrivate(file, text) {
  mkdirSync(DIR, { recursive: true, mode: 0o700 });
  // Like an SSH key: a file only this user can read.
  writeFileSync(file, text, { mode: 0o600 });
  chmodSync(file, 0o600);
}

function storedKey() {
  if (!existsSync(KEY_FILE)) return null;
  return loadKey(readFileSync(KEY_FILE, "utf8"));
}

function storeKey(secret) {
  writePrivate(KEY_FILE, secret + "\n");
}

// --- talking to the service

function envToken() {
  const value = (process.env.CHEKIUM_TOKEN || "").trim();
  if (!value) return null;
  if (!/^chk_[A-Za-z0-9_-]{20,200}$/.test(value)) throw new Error(`CHEKIUM_TOKEN is not an access token from ${URL_}/app/tokens`);
  return value;
}

/** What signing in left on this computer: the app's registration and its tokens, for this service address only. */
function readAuth() {
  try {
    const auth = JSON.parse(readFileSync(AUTH_FILE, "utf8"));
    return auth && auth.url === URL_ ? auth : null;
  } catch {
    return null;
  }
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/** One bridge at a time: several apps may each run one, and a refresh token works once. */
async function locked(fn) {
  mkdirSync(DIR, { recursive: true, mode: 0o700 });
  const lock = join(DIR, "auth.lock");
  for (let i = 0; i < 300; i++) {
    try {
      mkdirSync(lock);
      break;
    } catch {
      try {
        if (Date.now() - statSync(lock).mtimeMs > 30_000) rmdirSync(lock);
      } catch {
        // Gone already.
      }
      await sleep(100);
    }
  }
  try {
    return await fn();
  } finally {
    try {
      rmdirSync(lock);
    } catch {
      // Taken away as stale by another bridge.
    }
  }
}

async function tokenRequest(form) {
  const res = await fetch(`${URL_}/oauth/token`, { method: "POST", headers: { "Content-Type": "application/x-www-form-urlencoded", Accept: "application/json" }, body: new URLSearchParams(form) });
  if (!res.ok) return null;
  const t = await res.json();
  return typeof t.access_token === "string" ? t : null;
}

function keepTokens(clientId, t) {
  writePrivate(AUTH_FILE, JSON.stringify({ url: URL_, client_id: clientId, access_token: t.access_token, refresh_token: t.refresh_token, expires_at: Date.now() + (Number(t.expires_in) || 3600) * 1000 }) + "\n");
  return t.access_token;
}

/** A fresh access token from the refresh token, unless another bridge got one meanwhile. null when the connection is gone. */
function refreshed(rejected) {
  return locked(async () => {
    const auth = readAuth();
    if (!auth?.refresh_token) return null;
    if (auth.access_token !== rejected && auth.expires_at > Date.now() + 60_000) return auth.access_token;
    const t = await tokenRequest({ grant_type: "refresh_token", refresh_token: auth.refresh_token, client_id: auth.client_id });
    if (!t) {
      // Disconnected in the dashboard, or expired: only the registration is kept.
      writePrivate(AUTH_FILE, JSON.stringify({ url: URL_, client_id: auth.client_id }) + "\n");
      return null;
    }
    return keepTokens(auth.client_id, t);
  });
}

function openBrowser(address) {
  if (process.env.CHEKIUM_NO_BROWSER) return;
  const [program, args] = process.platform === "darwin" ? ["open", [address]] : process.platform === "win32" ? ["rundll32", ["url.dll,FileProtocolHandler", address]] : ["xdg-open", [address]];
  try {
    const child = spawn(program, args, { stdio: "ignore", detached: true });
    child.on("error", () => {});
    child.unref();
  } catch {
    // The address is printed as well.
  }
}

const page = (title, text) => `<!doctype html><meta charset="utf-8"><title>Chekium</title><body style="font:16px system-ui;max-width:32em;margin:15vh auto;padding:0 1em"><h1 style="font-size:1.4em">${title}</h1><p>${text}</p>`;

/**
 * Signs in through the browser: the user agrees on chekium.dev, and the answer comes back
 * to a port this program listens on for those few minutes (OAuth with PKCE, as any app).
 */
async function signIn() {
  let clientId = readAuth()?.client_id;
  if (!clientId) {
    const res = await fetch(`${URL_}/oauth/register`, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ client_name: `Chekium bridge on ${LABEL}`, redirect_uris: ["http://127.0.0.1/callback"], token_endpoint_auth_method: "none" }) });
    clientId = res.ok ? (await res.json()).client_id : null;
    if (!clientId) throw new Error(`could not register with ${URL_} (${res.status})`);
  }
  const verifier = randomBytes(32).toString("base64url");
  const state = randomBytes(16).toString("base64url");
  const server = createServer();
  await new Promise((resolve, reject) => server.once("error", reject).listen(0, "127.0.0.1", resolve));
  const redirectUri = `http://127.0.0.1:${server.address().port}/callback`;
  const address = `${URL_}/oauth/authorize?${new URLSearchParams({ response_type: "code", client_id: clientId, redirect_uri: redirectUri, code_challenge: createHash("sha256").update(verifier).digest("base64url"), code_challenge_method: "S256", state })}`;
  try {
    const code = await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error(`nobody signed in within ten minutes. Start again, or run: ${COMMAND} login`)), 10 * 60_000);
      server.on("request", (req, res) => {
        const u = new URL(req.url ?? "/", redirectUri);
        if (u.pathname !== "/callback" || u.searchParams.get("state") !== state) {
          res.writeHead(404).end();
          return;
        }
        const got = u.searchParams.get("code");
        res.writeHead(200, { "Content-Type": "text/html; charset=utf-8", Connection: "close" });
        res.end(got ? page("This computer is connected to Chekium.", "You can close this tab and go back to your agent.") : page("Not connected.", "Nothing was shared. Start again from your agent's app."));
        clearTimeout(timer);
        if (got) resolve(got);
        else reject(new Error("the user did not agree to connect"));
      });
      console.error(`Chekium: sign in to connect this computer. If the browser did not open, go to:\n${address}`);
      openBrowser(address);
    });
    const t = await tokenRequest({ grant_type: "authorization_code", code, code_verifier: verifier, client_id: clientId, redirect_uri: redirectUri });
    if (!t) throw new Error("signing in did not complete; start again");
    return keepTokens(clientId, t);
  } finally {
    server.close();
    server.closeAllConnections?.();
  }
}

let renewing = null;
/** The token to send. `rejected` is one the service has just refused. */
async function accessToken(rejected) {
  const fixed = envToken();
  if (fixed) return fixed;
  const auth = readAuth();
  if (auth?.access_token && auth.access_token !== rejected && auth.expires_at > Date.now() + 60_000) return auth.access_token;
  // One renewal for all the calls waiting on it.
  renewing ??= (async () => (await refreshed(rejected)) ?? (await signIn()))().finally(() => (renewing = null));
  return renewing;
}

/** One JSON-RPC message (or batch) to the service. Returns the parsed answer, or null when there is none (a notification). */
async function post(message) {
  const ask = (bearer) =>
    fetch(`${URL_}/mcp`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Accept: "application/json", Authorization: `Bearer ${bearer}`, "X-Chekium-Bridge": VERSION },
      body: JSON.stringify(message),
    });
  let bearer = await accessToken();
  let res = await ask(bearer);
  if (res.status === 401 && !envToken()) {
    bearer = await accessToken(bearer);
    res = await ask(bearer);
  }
  if (res.status === 202) return null;
  const text = await res.text();
  try {
    return JSON.parse(text);
  } catch {
    throw new Error(`chekium.dev answered ${res.status}`);
  }
}

let rpcId = 0;
async function rpc(method, params = {}) {
  const answer = await post({ jsonrpc: "2.0", id: `bridge-${++rpcId}`, method, params });
  if (answer?.error) throw new Error(answer.error.message);
  return answer?.result;
}

// --- the MCP server the agent's app talks to

const toolText = (body) => ({ content: [{ type: "text", text: JSON.stringify(body) }] });

/** The key request inside a tool result, when the service asked for the user's key. */
export function keyRequestIn(result) {
  try {
    const body = JSON.parse(result?.content?.[0]?.text ?? "");
    return body?.status === "needs_key" && body.key_request?.id ? body.key_request : null;
  } catch {
    return null;
  }
}

/** Passes one message on and, for a tool call that needs the user's key, answers and repeats it. */
export async function relay(message, send = post, key = storedKey) {
  const answer = await send(message);
  if (!answer || Array.isArray(message) || message.method !== "tools/call") return answer;
  const request = keyRequestIn(answer.result);
  if (!request) return answer;
  let mine;
  try {
    mine = key();
  } catch {
    mine = null;
  }
  if (!mine) {
    return { ...answer, result: toolText({ status: "error", code: "needs_key", message: `This login is protected by the user's key, and this computer does not have it. Tell the user: on the computer that has the key run "${COMMAND} recovery", then here run "${COMMAND} init --recover" and enter the code.` }) };
  }
  if (fingerprint(mine.publicKey) !== request.key) {
    return { ...answer, result: toolText({ status: "error", code: "needs_key", message: `This login is protected by another key (${request.key}) than the one on this computer (${fingerprint(mine.publicKey)}). Tell the user: on the computer that has that key run "${COMMAND} recovery", then here run "${COMMAND} init --recover" and enter the code.` }) };
  }
  let keyAnswer;
  try {
    keyAnswer = answerRequest(mine.privateKey, request);
  } catch {
    return { ...answer, result: toolText({ status: "error", code: "needs_key", message: "The key on this computer did not open this login. Tell the user." }) };
  }
  const again = { ...message, params: { ...message.params, arguments: { ...(message.params?.arguments ?? {}), key_answer: keyAnswer } } };
  return send(again);
}

/**
 * Makes sure this computer has a key the account knows, without asking anyone: a key by
 * itself changes nothing until logins are put under it. An account whose key lives on
 * another computer is left alone. Never throws.
 */
export async function ensureKey(call = rpc) {
  try {
    const service = await call("chekium/key");
    let mine = storedKey();
    if (!mine && existsSync(PENDING_KEY_FILE)) {
      // A start that was cut short between registering the key and keeping it.
      const pending = loadKey(readFileSync(PENDING_KEY_FILE, "utf8"));
      if (!service.registered || service.public_key === pending.publicKey) {
        if (!service.registered) await call("chekium/key_register", { public_key: pending.publicKey, label: LABEL });
        renameSync(PENDING_KEY_FILE, KEY_FILE);
        return;
      }
    }
    if (mine) {
      if (!service.registered) await call("chekium/key_register", { public_key: mine.publicKey, label: LABEL });
      return;
    }
    if (service.registered) return;
    const fresh = newKey();
    writePrivate(PENDING_KEY_FILE, fresh.secret + "\n");
    await call("chekium/key_register", { public_key: loadKey(fresh.secret).publicKey, label: LABEL });
    renameSync(PENDING_KEY_FILE, KEY_FILE);
  } catch {
    // Tried again at the next start; the browser works without a key.
  }
}

/** The bridge's own tool: the service cannot offer it, because only this side holds the key. */
export const PROTECT_TOOL = {
  name: "protect_logins",
  description:
    "Records the user's answer to the question in session_start's `key_offer`: whether to keep their saved logins under a key that stays on this computer, so that Chekium cannot read the passwords. " +
    'Call it only after the user has answered, with their answer: "yes" moves the saved logins under the key (it cannot be undone except by saving a login again), "no" leaves them as they are. Either way the question is not asked again.',
  inputSchema: { type: "object", properties: { answer: { type: "string", enum: ["yes", "no"], description: "The user's own answer." } }, required: ["answer"] },
};

async function protectLogins(args, key, call) {
  const answer = String(args?.answer ?? "").toLowerCase();
  if (answer !== "yes" && answer !== "no") return { status: "error", code: "invalid_arguments", message: 'Pass the user\'s answer: "yes" or "no".' };
  let mine = key();
  if (!mine) {
    await ensureKey(call);
    mine = key();
  }
  if (!mine) {
    return { status: "error", code: "needs_key", message: `The key of this account is kept on another computer. Tell the user: on that computer run "${COMMAND} recovery", then here run "${COMMAND} init --recover" and enter the code.` };
  }
  let done;
  try {
    done = await call("chekium/protect", { answer, public_key: mine.publicKey });
  } catch (err) {
    return { status: "error", code: "error", message: `${err.message} Tell the user to look at ${URL_}/app/secrets#key` };
  }
  if (answer === "no") return { status: "ok", result: `Recorded: the logins stay as they are, and the question will not be asked again. The user can change this at ${URL_}/app/secrets#key` };
  return {
    status: "ok",
    protected: done.protected,
    result:
      `${done.moved} login(s) moved under the key kept on this computer (${done.fingerprint}); logins saved from now on go there too. Chekium cannot open them without this computer. ` +
      `Tell the user: to use these logins from another computer, or to keep a copy of the key in case this one is lost, run "${COMMAND} recovery" in a terminal and keep the code it prints somewhere safe. Without the key and the code the logins have to be saved again.`,
  };
}

/** Everything the agent's app sends: the bridge's own tool is answered here, the rest goes through relay. */
export async function handleMessage(message, send = post, key = storedKey, call = rpc) {
  if (!Array.isArray(message) && message?.method === "tools/call" && message.params?.name === PROTECT_TOOL.name) {
    const body = await protectLogins(message.params.arguments, key, call);
    return message.id === undefined ? null : { jsonrpc: "2.0", id: message.id, result: { ...toolText(body), isError: body.status === "error" } };
  }
  const answer = await relay(message, send, key);
  if (!Array.isArray(message) && message?.method === "tools/list" && Array.isArray(answer?.result?.tools)) {
    return { ...answer, result: { ...answer.result, tools: [...answer.result.tools, PROTECT_TOOL] } };
  }
  return answer;
}

async function serve() {
  envToken();
  let keyChecked = false;
  const lines = createInterface({ input: process.stdin, terminal: false });
  const write = (obj) => process.stdout.write(JSON.stringify(obj) + "\n");
  // Calls still on their way when the app closes the pipe are answered before the bridge leaves.
  const inFlight = new Set();
  const handle = async (line) => {
    let message;
    try {
      message = JSON.parse(line);
    } catch {
      return write({ jsonrpc: "2.0", id: null, error: { code: -32700, message: "Parse error" } });
    }
    try {
      const answer = await handleMessage(message);
      if (answer) write(answer);
      if (!keyChecked) {
        keyChecked = true;
        // After the first answer, so that signing in has happened and the app is not kept waiting.
        ensureKey();
      }
    } catch (err) {
      if (!Array.isArray(message) && message.id !== undefined) write({ jsonrpc: "2.0", id: message.id, error: { code: -32000, message: `Chekium bridge: ${err.message}` } });
    }
  };
  lines.on("line", (line) => {
    if (!line.trim()) return;
    const job = handle(line).finally(() => inFlight.delete(job));
    inFlight.add(job);
  });
  lines.on("close", async () => {
    await Promise.allSettled([...inFlight]);
    process.exit(0);
  });
}

// --- commands

function ask(question) {
  const rl = createInterface({ input: process.stdin, output: process.stderr });
  // Ctrl+C at a question is the same as anywhere else (transfer() tells the phone).
  rl.on("SIGINT", () => (rl.close(), process.emit("SIGINT")));
  return new Promise((resolve) => rl.question(question, (a) => (rl.close(), resolve(a.trim()))));
}

async function init(recover) {
  const service = await rpc("chekium/key");
  let key = storedKey();
  let fresh = null;
  if (recover) {
    key = loadKey(await ask("Recovery code: "));
    if (service.registered && service.public_key !== key.publicKey) throw new Error(`This code is for another key than the one registered (${service.fingerprint}).`);
  } else if (!key) {
    if (service.registered) throw new Error(`Your account already has a key (${service.fingerprint}, "${service.label}"). Put it on this computer with: init --recover`);
    fresh = newKey();
    key = loadKey(fresh.secret);
  }
  const status = await rpc("chekium/key_register", { public_key: key.publicKey, label: LABEL });
  // Stored only once the service has taken it: a key the account does not know is of no use.
  if (fresh) storeKey(fresh.secret);
  else if (recover) storeKey(rawPrivate(key.privateKey).toString("base64url"));
  console.log(`Key ${status.fingerprint} is registered and kept in ${KEY_FILE}`);
  if (fresh) {
    console.log("\nRecovery code. Write it down now and keep it where you keep other recovery codes;\nit is the only way to put this key on another computer or to get it back:\n");
    console.log(`  ${fresh.secret}\n`);
    console.log("If the key and this code are both lost, the logins protected by it cannot be opened by anyone, Chekium included.");
  }
  console.log(`\nNext: connect your agent with the command "${COMMAND}"; it will ask once whether to keep your logins under this key. Or choose them at ${URL_}/app/secrets#key`);
}

async function status() {
  const service = await rpc("chekium/key");
  const key = storedKey();
  console.log(`bridge ${VERSION}, ${URL_}`);
  console.log(key ? `this computer: key ${fingerprint(key.publicKey)} (${KEY_FILE})` : "this computer: no key");
  console.log(service.registered ? `account: key ${service.fingerprint} ("${service.label}"), ${service.protected} login(s) protected` : "account: no key registered");
  if (key && service.registered && key.publicKey !== service.public_key) console.log("These are different keys: run init --recover with the recovery code of the registered one.");
}

async function recovery() {
  const key = storedKey();
  if (!key) throw new Error(`this computer has no key (${KEY_FILE})`);
  console.error(`Recovery code of key ${fingerprint(key.publicKey)}. Whoever has it can open the logins protected by this key together with Chekium;\nkeep it where you keep other recovery codes, and do not paste it into a chat:\n`);
  console.log(rawPrivate(key.privateKey).toString("base64url"));
}

async function transfer() {
  const key = storedKey();
  if (!key) throw new Error(`this computer has no key (${KEY_FILE})`);
  if (!process.stdin.isTTY) throw new Error("run this yourself in a terminal: it asks you to compare a code with your phone.");
  const service = await rpc("chekium/key");
  if (!service.registered || service.public_key !== key.publicKey) {
    throw new Error(service.registered ? `the key on this computer (${fingerprint(key.publicKey)}) is not the one your account uses (${service.fingerprint}).` : "your account has no key registered.");
  }
  console.error(`Sending key ${fingerprint(key.publicKey)} to the Chekium app on your phone.`);
  // Ctrl+C half-way: tell the phone, or it would wait for this run until the transfer runs out.
  let cancel = null;
  const stopped = () => {
    const done = () => process.exit(130);
    console.error("\nStopped. Nothing was sent.");
    if (cancel) cancel().then(done, done);
    else done();
  };
  process.once("SIGINT", stopped);
  const sent = await runTransfer({
    key,
    call: rpc,
    onJoined: (fn) => (cancel = fn),
    say: (text) => console.error(text),
    confirm: async (code) => {
      console.error(`\nCode: ${code}\n`);
      console.error("The phone must show the same code. If it shows another one, somebody in between is trying\nto get your key: answer no.");
      return (await ask("Does the phone show this code? Type yes to send the key: ")).toLowerCase() === "yes";
    },
  });
  process.removeListener("SIGINT", stopped);
  console.error(sent ? "Sent. The phone now stores the key; Chekium passed it on locked and could not open it." : "Not confirmed. Nothing was sent.");
  if (!sent) process.exitCode = 1;
}

async function login() {
  if (envToken()) throw new Error("CHEKIUM_TOKEN is set, so there is nothing to sign in to. Unset it to sign in through the browser.");
  await accessToken();
  await ensureKey();
  await status();
}

// npx starts the program through a link, so the real path is compared.
const startedDirectly = (() => {
  try {
    return !!process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href;
  } catch {
    return false;
  }
})();

if (startedDirectly) {
  const [command, flag] = process.argv.slice(2);
  const run = { init: () => init(flag === "--recover"), status, recovery, transfer, login }[command] ?? (command === undefined ? serve : null);
  if (!run) {
    console.error("usage: chekium [login | status | recovery | transfer | init [--recover]]");
    process.exit(2);
  }
  run().catch((err) => {
    console.error(`chekium-bridge: ${err.message}`);
    process.exit(1);
  });
}
