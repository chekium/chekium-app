// The sign-in page with a QR code (docs/17-mobile-app.md): waits for the answer given in
// the Chekium app and, once approved, asks the server for the session. The browser is
// known to the server by a cookie this script cannot read; no token is in the address.
// Without this file the page's button does the same by hand.
(function () {
  "use strict";
  var root = document.getElementById("qr-signin");
  var form = document.getElementById("qr-collect");
  if (!root || !form || !window.fetch) return;
  var state = document.getElementById("qr-state");
  var again = document.getElementById("qr-again");
  var url = root.getAttribute("data-status");
  var started = Date.now();
  var timer = null;

  form.hidden = true;

  function say(text) {
    state.textContent = text;
    state.hidden = !text;
  }
  function end(text) {
    clearInterval(timer);
    root.classList.add("ended");
    say(text);
    again.hidden = false;
  }
  function check() {
    // A page left open stops asking; a code lives two minutes.
    if (Date.now() - started > 150000) return end("This code has expired.");
    fetch(url, { credentials: "same-origin", cache: "no-store", headers: { Accept: "application/json" } })
      .then(function (res) { return res.ok ? res.json() : null; })
      .then(function (answer) {
        if (!answer || answer.status === "waiting") return;
        if (answer.status === "approved") {
          clearInterval(timer);
          say("Approved on your phone. Signing in…");
          form.submit();
        } else if (answer.status === "declined") {
          end("The sign-in was declined in the app.");
        } else {
          end("This code has expired.");
        }
      })
      .catch(function () {});
  }
  timer = setInterval(check, 2000);
})();
