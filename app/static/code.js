// The page where a one-time code is entered for the agent. When the keyboard puts a whole
// code in at once (its suggestion from a text message, or a paste), the form is sent without
// a second tap. A code typed by hand waits for the button.
(() => {
  for (const form of document.querySelectorAll("form[data-code-form]")) {
    const input = form.querySelector("input[name=code]");
    if (!input) continue;
    let before = input.value.replace(/\s/g, "").length;
    input.addEventListener("input", () => {
      const now = input.value.replace(/\s/g, "").length;
      if (now >= 4 && now - before >= 4) form.requestSubmit();
      before = now;
    });
  }

  // In the Android app: the app watches for the next text message with a code. Android shows
  // that message and asks the person; on Allow the app gives this page the code alone, and it
  // is sent like a pasted one. An older build of the app, an iPhone or a browser has no such
  // plugin: the call fails and the field stays for the keyboard's suggestion or for typing.
  const cap = window.Capacitor;
  const first = document.querySelector("form[data-code-form]");
  if (first && cap && cap.nativePromise && (!cap.getPlatform || cap.getPlatform() === "android")) {
    const input = first.querySelector("input[name=code]");
    cap.nativePromise("ChekiumSms", "listen", {}).then((out) => {
      const code = out && typeof out.code === "string" ? out.code : "";
      if (!input || input.value || !/^[0-9A-Za-z]{3,12}$/.test(code)) return;
      input.value = code;
      first.requestSubmit();
    }, () => {});
    // Entered another way: stop watching, so no consent prompt comes up afterwards.
    first.addEventListener("submit", () => { cap.nativePromise("ChekiumSms", "stop", {}).catch(() => {}); });
  }

  // Nothing is asked yet: look again soon, so a request shows up without a tap while the
  // person has this page open. Not in the background or offline. The looks are counted only
  // across the page's own reloads: opening the page, or coming back to the app, starts anew.
  // (Seen on a phone: a count kept for the whole visit ran out, and the page stopped for good.)
  const COUNT = "chekium:code-looks";
  const read = () => { try { return Number(sessionStorage.getItem(COUNT)) || 0; } catch (err) { return 0; } };
  const write = (n) => { try { n ? sessionStorage.setItem(COUNT, String(n)) : sessionStorage.removeItem(COUNT); } catch (err) {} };
  if (document.getElementById("code-poll")) {
    const looks = read();
    write(0); // only a reload made below carries the count on
    let timer = null;
    const again = (n) => {
      clearTimeout(timer);
      if (n >= 75) return;
      timer = setTimeout(() => {
        if (document.hidden || navigator.onLine === false) return again(n);
        write(n + 1);
        location.replace(location.pathname);
      }, location.search ? 9000 : 4000); // a line such as "Code sent" stays long enough to be read
    };
    again(looks);
    document.addEventListener("visibilitychange", () => { if (!document.hidden) again(0); });
  } else {
    write(0);
  }
})();
