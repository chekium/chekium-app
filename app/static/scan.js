// "Scan a code" on the app's More page (docs/17-mobile-app.md): asks the app's scanner for
// one QR code and follows it only when it is a Chekium sign-in code of this very site.
// Anything else a code may say is shown as not ours and goes nowhere.
(function () {
  "use strict";
  var button = document.getElementById("scan-code");
  if (!button) return;
  var state = document.getElementById("scan-state");
  var cap = window.Capacitor;
  var native = cap && cap.nativePromise ? function () { return cap.nativePromise("ChekiumScan", "scan", {}); } : null;
  var busy = false;

  function say(text) {
    state.textContent = text;
    state.hidden = !text;
  }

  /** The address to open, or null: https, this host, no port or login of its own, a sign-in code path. */
  function signInCode(text) {
    var url;
    try {
      url = new URL(String(text).trim());
    } catch (err) {
      return null;
    }
    if (url.protocol !== "https:" || url.host !== location.host || url.username || url.password) return null;
    if (!/^\/signin\/qr\/[A-Za-z0-9_-]{20,100}$/.test(url.pathname)) return null;
    return url.origin + url.pathname;
  }

  button.addEventListener("click", function () {
    if (busy) return;
    if (!native) return say("Scanning works in the Chekium app on your phone.");
    busy = true;
    say("");
    native().then(function (result) {
      busy = false;
      var to = signInCode(result && result.text);
      if (!to) return say("This is not a Chekium sign-in code.");
      location.assign(to);
    }, function (err) {
      busy = false;
      var message = String((err && err.message) || err);
      // Closing the scanner is not an error worth a line.
      say(/cancel/i.test(message) ? "" : message);
    });
  });
})();
