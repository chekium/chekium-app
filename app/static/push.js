// Push messages in the Chekium app (docs/17-mobile-app.md). The server sends one when a
// payment or a saved login waits for the person's answer; it says only that, and which page
// has the buttons. This script, on every page of the app:
//   - opens that page when a notification is tapped (only a path of the dashboard);
//   - shows a strip at the top when a message arrives while the app is on screen;
//   - on Home asks once for the permission to notify, with the phone's own question;
//   - tells the server this phone's address at the push service, at most once a day;
//   - takes the address back when the person signs out.
// Everything goes by forms: the page makes no requests of its own (the CSP allows none).
// The server draws #push only when it can send to phones at all.
(function () {
  "use strict";
  var root = document.getElementById("push");
  var cap = window.Capacitor;
  if (!root || !cap || !cap.nativePromise || !cap.addListener) return;
  var MARK = "chekium.push";
  var ASKED = "chekium.push.asked";
  var LEAVING = "chekium.push.leaving";
  var user = root.getAttribute("data-user");
  var platform = cap.getPlatform ? cap.getPlatform() : "";
  var signOut = document.querySelector('form[action="/signout"]');

  function native(method) {
    return cap.nativePromise("PushNotifications", method, {});
  }
  /** What this phone last told the server: {user, day, platform, token}, or null. */
  function mark() {
    try {
      var value = JSON.parse(localStorage.getItem(MARK) || "null");
      return value && typeof value.token === "string" ? value : null;
    } catch (err) {
      return null;
    }
  }
  function post(id, device) {
    var form = document.getElementById(id);
    form.elements.platform.value = device.platform;
    form.elements.token.value = device.token;
    form.submit();
  }

  // The second half of signing out (see below): the address is taken back, now the session ends.
  if (sessionStorage.getItem(LEAVING)) {
    sessionStorage.removeItem(LEAVING);
    if (signOut) return signOut.submit();
  }

  // A tap on a notification opens the page it names. Nothing but a plain dashboard path is followed.
  cap.addListener("PushNotifications", "pushNotificationActionPerformed", function (action) {
    var data = action && action.notification && action.notification.data;
    var path = data && data.path;
    if (typeof path === "string" && /^\/app(\/[a-z0-9-]+)*$/.test(path)) location.assign(path);
  });

  // A message that arrives while the app is on screen: the phone may show nothing of its own
  // then, so the page shows a strip at the top. It says what the message says and leads to
  // the page the message names; it leaves by itself after a while.
  var banner = document.getElementById("push-banner");
  var bannerTimer = null;
  cap.addListener("PushNotifications", "pushNotificationReceived", function (notification) {
    if (!banner || !notification) return;
    var path = notification.data && notification.data.path;
    banner.setAttribute("href", typeof path === "string" && /^\/app(\/[a-z0-9-]+)*$/.test(path) ? path : "/app");
    document.getElementById("push-banner-text").textContent = String(notification.body || notification.title || "Something waits for your answer").slice(0, 120);
    banner.hidden = false;
    clearTimeout(bannerTimer);
    bannerTimer = setTimeout(function () { banner.hidden = true; }, 12000);
  });

  // Signing out: first this phone stops being the account's, then the usual sign-out.
  if (signOut) {
    signOut.addEventListener("submit", function (event) {
      var told = mark();
      if (!told) return;
      event.preventDefault();
      localStorage.removeItem(MARK);
      sessionStorage.setItem(LEAVING, "1");
      post("push-unregister", told);
    });
  }

  if ((" " + root.getAttribute("data-platforms") + " ").indexOf(" " + platform + " ") < 0) return;
  var today = Math.floor(Date.now() / 86400000);
  var told = mark();
  // Told today, for this account: nothing to do on this page.
  if (told && told.user === user && told.day === today) return;

  cap.addListener("PushNotifications", "registration", function (result) {
    var token = result && result.value;
    if (typeof token !== "string" || !token) return;
    var device = { user: user, day: today, platform: platform, token: token };
    localStorage.setItem(MARK, JSON.stringify(device));
    // The server answers with no page, so this one stays as it is.
    post("push-register", device);
  });

  /** An Android build without the Firebase settings cannot register, and must not try. */
  function able() {
    if (platform !== "android") return Promise.resolve(true);
    return cap.nativePromise("ChekiumPush", "available", {}).then(function (out) { return !!(out && out.available); }, function () { return false; });
  }

  able().then(function (ok) {
    if (!ok) return;
    return native("checkPermissions").then(function (state) {
      if (state && state.receive === "granted") return native("register");
      // Asked once, on Home, and never again after a no: the phone's settings are the way back.
      if (!state || state.receive === "denied" || !root.hasAttribute("data-ask") || localStorage.getItem(ASKED)) return;
      localStorage.setItem(ASKED, "1");
      return native("requestPermissions").then(function (answer) {
        if (answer && answer.receive === "granted") return native("register");
      });
    });
  }).then(null, function () {});
})();
