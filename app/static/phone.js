// Pages that deal with the master secret inside the Chekium app (docs/17-mobile-app.md):
// Home and Approvals answer a waiting login, Master secret also sets the secret up.
// The secret is in the phone's keychain; this script only asks the app to make it, show its
// recovery code or use it for one request, and the phone asks the person each time.
// In an ordinary browser there is no app to ask: Decline still works, the rest stays off.
(function () {
  "use strict";
  var root = document.getElementById("phone");
  if (!root) return;
  var state = document.getElementById("phone-state");
  var cap = window.Capacitor;
  var native = cap && cap.nativePromise ? function (method, options) { return cap.nativePromise("ChekiumKey", method, options || {}); } : null;
  var forms = Array.prototype.slice.call(document.querySelectorAll("form.key-answer"));
  var waiting = Number(root.getAttribute("data-waiting")) > 0;
  var manage = root.hasAttribute("data-manage");
  var busy = false;
  var canTransfer = true;
  var $ = function (id) { return document.getElementById(id); };

  function say(text) {
    if (!state) return;
    state.textContent = text;
    state.hidden = !text;
  }
  function failed(err) {
    busy = false;
    say(String((err && err.message) || err));
  }

  // Loads the page again, but not into a dead connection: a phone that is offline or an app
  // in the background waits, or the app would show its "cannot be reached" screen.
  function reload() {
    if ((typeof navigator !== "undefined" && navigator.onLine === false) || document.hidden) return setTimeout(reload, 1500);
    // The page comes back where the person was reading it (site.js puts the scroll back).
    try { sessionStorage.setItem("chekium:scroll", location.pathname + " " + Math.round(window.scrollY || 0)); } catch (err) {}
    location.replace(location.pathname);
  }

  // Nothing to answer: look again soon, unless the person is in the middle of something.
  // With a request on screen the page stays as it is.
  // A transfer in progress looks again sooner (see transfer() below).
  var transferId = manage ? root.getAttribute("data-transfer-id") : null;
  if (native && !waiting && !transferId) {
    if (manage) {
      // Master secret is a page to read and to act on: it is not reloaded under the person's
      // hands. It looks again when the app comes back to the screen. Requests are answered
      // on Home and Approvals, which do look again by themselves.
      if (document.addEventListener) document.addEventListener("visibilitychange", function () { if (!document.hidden && !busy) reload(); });
    } else {
      setTimeout(function () { if (!busy) reload(); }, 8000);
    }
  }

  // Declining needs no secret, so it works anywhere.
  forms.forEach(function (form) {
    form.addEventListener("click", function (event) {
      var button = event.target.closest ? event.target.closest("button[data-grant]") : null;
      if (!button) return;
      form.elements.grant.value = button.getAttribute("data-grant");
      if (form.elements.grant.value === "deny" || form.elements.sealed.value) return;
      event.preventDefault();
      if (!native) return;
      native("answer", Object.assign({
        purpose: form.getAttribute("data-purpose"),
        // What an app that checks requests by itself goes by; an older one ignores these.
        request: form.getAttribute("data-signed"),
        signature: form.getAttribute("data-signature"),
        // The term the person tapped: the app names it in its own prompt and binds the answer to it.
        grant: form.elements.grant.value
      }, JSON.parse(form.getAttribute("data-request")))).then(function (answer) {
        form.elements.sealed.value = answer.sealed;
        form.submit();
      }, failed);
    });
  });

  if (!native) {
    if (manage) say("This page could not reach the app. Close the app and open it again.");
    return;
  }

  function show(id, on) {
    var el = $(id);
    if (el) el.hidden = !on;
  }
  function tag(text, tone) {
    var el = $("ms-tag");
    if (!el) return;
    el.textContent = text;
    el.className = "tag" + (tone ? " " + tone : "");
  }
  function register(phone) {
    var form = $("phone-register");
    form.elements.public_key.value = phone.public_key;
    return form;
  }

  /** Draws what the phone holds against what the account expects. */
  function render(phone) {
    var account = root.getAttribute("data-account-key");
    var match = phone.exists && account === phone.fingerprint;
    if (match) {
      forms.forEach(function (form) {
        Array.prototype.forEach.call(form.querySelectorAll("button[disabled]"), function (b) { b.disabled = false; });
      });
    }
    if (!manage) {
      if (waiting && !match) say(phone.exists ? "This phone holds another master secret than your account uses. Open the Master secret tab." : "This phone has no master secret yet. Open the Master secret tab.");
      return;
    }
    ["ms-create", "ms-transfer", "ms-transfer-box", "ms-recover", "ms-code", "ms-note", "ms-facts", "ms-danger", "phone-register"].forEach(function (id) { show(id, false); });
    if (phone.exists) {
      $("ms-print").textContent = phone.fingerprint;
      $("ms-protect").textContent = phone.protection === "none" ? "Your confirmation" : phone.protection;
      show("ms-facts", true);
      show("ms-code", true);
      show("ms-note", true);
      show("ms-danger", true);
    }
    if (match) {
      tag("Ready", "");
      say("This phone holds your master secret. Each use asks you first.");
    } else if (phone.exists && !account) {
      tag("Not linked", "wait");
      say("This phone holds a master secret, and your account does not use one yet.");
      register(phone);
      show("phone-register", true);
    } else if (phone.exists) {
      tag("Another secret", "danger");
      say("Your account uses another master secret (" + account + "). Remove the one on this phone, then bring yours back with its recovery code.");
    } else if (account) {
      tag("Not on this phone", "wait");
      say("Your account has a master secret (" + account + "), and it is not on this phone. Bring it here from the computer that holds it, or with its recovery code.");
      show("ms-transfer", canTransfer);
      show("ms-recover", true);
    } else {
      tag("Not set up", "wait");
      say("It is made on this phone and never leaves it. Chekium keeps only its public half.");
      show("ms-create", true);
      show("ms-recover", true);
    }
  }

  // --- bringing the master secret from the computer that holds it (app/src/keytransfer.ts).
  // The app makes a one-time key and keeps it; this page only carries public values between
  // the app and the server, by forms and by loading itself again. The code the person
  // compares with the computer is worked out and shown by the app, not by this page.

  function submit(id, fields) {
    var form = $(id);
    Object.keys(fields).forEach(function (name) { form.elements[name].value = fields[name]; });
    form.submit();
  }
  function endTransfer(result) {
    busy = true;
    return native("transferCancel").then(null, function () {}).then(function () {
      submit("ms-transfer-end", { id: transferId || "", result: result });
    });
  }
  function lookAgain() {
    setTimeout(reload, 2000);
  }

  /** One step of a transfer this phone began; false when there is none to go on with. */
  function transfer(phone, mine) {
    if (!mine.pending) return false;
    var account = root.getAttribute("data-account-key");
    if (phone.exists || !account) {
      native("transferCancel");
      return false;
    }
    if (!transferId || root.getAttribute("data-transfer-commitment") !== mine.commitment) {
      // Ran out of time, stopped on the computer, or another device began one after this phone.
      native("transferCancel");
      render(phone);
      say("The transfer was stopped or ran out of time. Nothing was stored on this phone. You can start again.");
      return true;
    }
    busy = true;
    render(phone);
    show("ms-transfer", false);
    show("ms-recover", false);
    show("ms-transfer-box", true);
    tag("Waiting for your computer", "wait");
    var nonce = root.getAttribute("data-transfer-nonce");
    var sealed = root.getAttribute("data-transfer-sealed");
    if (mine.code) {
      $("ms-transfer-code").textContent = mine.code;
      show("ms-transfer-facts", true);
    }
    if (sealed) {
      say("Storing the master secret on this phone.");
      native("transferFinish", { id: transferId, sealed: sealed, fingerprint: account }).then(
        function () { submit("ms-transfer-end", { id: transferId, result: "done" }); },
        function () { submit("ms-transfer-end", { id: transferId, result: "failed" }); }
      );
    } else if (root.getAttribute("data-transfer-revealed")) {
      say("Check that your computer shows the code below, then type yes there.");
      lookAgain();
    } else if (nonce) {
      // The computer has joined: the app shows the code, then this phone's one-time key goes out.
      say("Your computer has answered.");
      native("transferCode", { nonce: nonce }).then(function (out) {
        submit("ms-transfer-reveal", { id: transferId, public_key: out.public_key, nonce: out.nonce });
      }, function () { endTransfer("stopped"); });
    } else {
      say("Waiting for the command below to be run on your computer.");
      lookAgain();
    }
    return true;
  }

  function refresh() {
    return native("status").then(function (phone) {
      // An app from before transfers has no such method: the page works as it did.
      return native("transferPending").then(null, function () { return { pending: false, old: true }; }).then(function (mine) {
        if (mine.old) canTransfer = false;
        if (transfer(phone, mine)) return phone;
        busy = false;
        render(phone);
        if (transferId) setTimeout(function () { if (!busy) reload(); }, 4000);
        return phone;
      });
    });
  }

  function on(id, run) {
    var el = $(id);
    if (!el) return;
    el.addEventListener("click", function () {
      busy = true;
      run(el).then(null, failed);
    });
  }
  // A new secret: the app shows its recovery code itself; then it becomes the account's.
  on("ms-create", function () {
    return native("create")
      .then(function () { return native("status"); })
      .then(function (phone) { register(phone).submit(); });
  });
  // A secret brought by its recovery code: the account's own one needs nothing more.
  on("ms-recover", function () {
    return native("recover").then(function () { return native("status"); }).then(function (phone) {
      if (!root.getAttribute("data-account-key")) return register(phone).submit();
      busy = false;
      render(phone);
    });
  });
  // The app makes a one-time key and gives out only a commitment to it; the server learns the key later.
  on("ms-transfer", function () {
    return native("transferBegin").then(function (out) { submit("ms-transfer-begin", { commitment: out.commitment }); });
  });
  on("ms-transfer-cancel", function () { return endTransfer("stopped"); });
  on("ms-code", function () { return native("showRecoveryCode").then(refresh); });
  on("ms-remove", function (button) {
    if (!button.hasAttribute("data-sure")) {
      button.setAttribute("data-sure", "1");
      button.textContent = "Tap again to remove it from this phone";
      busy = false;
      return Promise.resolve();
    }
    return native("remove").then(function () { location.replace(location.pathname); });
  });

  refresh().then(null, failed);
})();
