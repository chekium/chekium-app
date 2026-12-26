// Pages that deal with cards kept in the Chekium app (docs/17-mobile-app.md): Home and
// Approvals approve a payment, Home and Cards add a card, Cards removes one.
// The card is on the phone. This script never sees it: it asks the app to show its own form
// for a new card, and to seal a card for one approved payment; what comes back is a name and
// four digits, or bytes only the server can open. The phone asks the person each time.
// In an ordinary browser there is no app to ask: Decline still works, the rest stays off.
(function () {
  "use strict";
  var cap = window.Capacitor;
  var native = cap && cap.nativePromise ? function (method, options) { return cap.nativePromise("ChekiumCards", method, options || {}); } : null;
  var approvals = Array.prototype.slice.call(document.querySelectorAll("form.card-approve"));
  var root = document.getElementById("cards");
  var state = document.getElementById("cards-state");
  var busy = false;

  function message(err) {
    return String((err && err.message) || err);
  }
  function say(el, text) {
    if (!el) return;
    el.textContent = text;
    el.hidden = !text;
  }
  /** The line under one payment card. */
  function note(form) {
    var section = form.closest ? form.closest("section") : null;
    return section ? section.querySelector(".card-state") : null;
  }

  if (!native) {
    if (root && root.hasAttribute("data-app")) say(state, "This page could not reach the app. Close the app and open it again.");
    return;
  }

  // Nothing to answer on this page: look again soon. There are no push messages yet.
  // Not while the app's form is open or a card is on its way: the look is put off, not dropped.
  if (document.getElementById("cards-poll")) {
    (function again() {
      setTimeout(function () {
        // Not into a dead connection either: offline or in the background the look waits.
        if (busy || (typeof navigator !== "undefined" && navigator.onLine === false) || document.hidden) again();
        else {
          try { sessionStorage.setItem("chekium:scroll", location.pathname + " " + Math.round(window.scrollY || 0)); } catch (err) {}
          location.replace(location.pathname);
        }
      }, 8000);
    })();
  }

  // --- approving a payment: the app seals the card for this one approval

  approvals.forEach(function (form) {
    form.addEventListener("submit", function (event) {
      if (form.elements.sealed.value) return;
      event.preventDefault();
      if (busy) return;
      busy = true;
      native("seal", {
        id: form.getAttribute("data-card"),
        server_key: form.getAttribute("data-server-key"),
        aad: form.getAttribute("data-aad"),
        purpose: form.getAttribute("data-purpose"),
        // What an app that checks requests by itself goes by; an older one ignores these.
        request: form.getAttribute("data-signed"),
        signature: form.getAttribute("data-signature")
      }).then(function (answer) {
        form.elements.sealed.value = answer.sealed;
        form.submit();
      }, function (err) {
        busy = false;
        say(note(form), message(err));
      });
    });
  });

  function known(list, id) {
    return list.some(function (card) { return card.id === id; });
  }

  native("list").then(function (answer) {
    var onPhone = (answer && answer.cards) || [];
    approvals.forEach(function (form) {
      if (known(onPhone, form.getAttribute("data-card"))) {
        Array.prototype.forEach.call(form.querySelectorAll("button[disabled]"), function (b) { b.disabled = false; });
      } else {
        say(note(form), "This card is not on this phone. Approve the payment on the phone that has it, or decline.");
      }
    });
    if (root) manage(onPhone);
  }, function (err) {
    say(state, message(err));
    approvals.forEach(function (form) { say(note(form), message(err)); });
  });

  // --- the Cards page

  function manage(onPhone) {
    var account = JSON.parse(root.getAttribute("data-cards") || "[]");
    var register = document.getElementById("cards-register");
    var add = document.getElementById("cards-add");
    var fresh = document.getElementById("cards-fresh");
    var none = document.getElementById("cards-none");

    /** The card is on the phone already: it is on the page at once, before the account has answered. */
    function show(card) {
      if (!fresh) return;
      var row = document.createElement("li");
      var name = document.createElement("span");
      name.className = "card-name";
      name.textContent = card.label;
      var digits = document.createElement("span");
      digits.className = "mono";
      digits.textContent = "\u2022\u2022 " + card.last4;
      var saving = document.createElement("span");
      saving.className = "card-saving";
      saving.textContent = "Saving";
      row.appendChild(name);
      row.appendChild(digits);
      row.appendChild(saving);
      fresh.appendChild(row);
      fresh.hidden = false;
      if (none) none.hidden = true;
    }

    function link(card) {
      show(card);
      if (add) add.disabled = true;
      register.elements.device_id.value = card.id;
      register.elements.label.value = card.label;
      register.elements.last4.value = card.last4;
      register.submit();
    }

    Array.prototype.forEach.call(document.querySelectorAll(".card-here"), function (el) {
      el.textContent = known(onPhone, el.getAttribute("data-card")) ? "On this phone" : "On another phone";
    });

    // The app shows its own form; the page learns the name and the last digits, then tells the account.
    if (add) {
      add.disabled = false;
      add.addEventListener("click", function () {
        if (busy) return;
        busy = true;
        say(state, "");
        native("add").then(link, function (err) {
          busy = false;
          say(state, message(err) === "Cancelled." ? "" : message(err));
        });
      });
    }

    // A card that is on the phone and not in the account: added before, and the last step did not happen.
    var unlinked = onPhone.filter(function (card) {
      return !account.some(function (row) { return row.device_id === card.id; });
    });
    var box = document.getElementById("cards-unlinked");
    var list = document.getElementById("cards-unlinked-list");
    if (box && list && unlinked.length) {
      unlinked.forEach(function (card) {
        var button = document.createElement("button");
        button.type = "button";
        button.className = "button md ghost block";
        button.textContent = "Add " + card.label + " •• " + card.last4 + " to my account";
        button.addEventListener("click", function () { link(card); });
        list.appendChild(button);
      });
      box.hidden = false;
    }

    // Removing: from this phone first, then from the account. The page has already asked "sure?".
    Array.prototype.forEach.call(document.querySelectorAll('form[action^="/app/cards/"][action$="/delete"]'), function (form) {
      var id = Number((/\/app\/cards\/(\d+)\/delete$/.exec(form.getAttribute("action")) || [])[1]);
      var row = account.filter(function (r) { return r.id === id; })[0];
      if (!row || !known(onPhone, row.device_id)) return;
      var removed = false;
      form.addEventListener("submit", function (event) {
        if (removed) return;
        event.preventDefault();
        if (busy) return;
        busy = true;
        native("remove", { id: row.device_id }).then(function () {
          removed = true;
          form.submit();
        }, function (err) {
          busy = false;
          say(state, message(err) === "Cancelled." ? "" : message(err));
        });
      });
    });
  }
})();
