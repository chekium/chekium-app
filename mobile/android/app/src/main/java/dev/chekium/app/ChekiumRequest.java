package dev.chekium.app;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;

import org.bouncycastle.math.ec.rfc8032.Ed25519;

/**
 * A request of the Chekium server, checked by the app itself.
 *
 * The app's screens are pages of chekium.dev, and a page could hand this code anything.
 * So what matters when a card or a login's key is handed over comes signed by the server:
 * whom it is sealed to, which card or login it is, and what the person is told. The page
 * only carries the signed bytes. This class checks the signature against the keys built in
 * below, reads the fields, and builds from them both the words shown next to the
 * fingerprint prompt and what the answer is bound to. Nothing here comes from the page
 * unsigned except the term of a login's grant, and that is bound into the answer.
 *
 * No Android classes on purpose: the tests in mobile/test compile and run this file as it is.
 */
final class ChekiumRequest {
    /**
     * Public halves of the keys the server signs requests with: the one in use and the
     * next. The server shows the one in use at
     * https://chekium.dev/.well-known/chekium-request-keys.json
     */
    static final String[] KEYS = {
        "lVACZVbZC7R7NdHt3dyJvC3yiE7xStOE+0NpOIgKJ+A=",
        "NOuX7Y3VaCY+uMJ9SzO8x2ItK3GmOSgpJfsBwX5axsE=",
    };

    /** Goes in front of the signed bytes on both sides. */
    private static final String DOMAIN = "chekium:v1:request:";
    /** A phone's clock may be off by this much either way, in seconds. */
    private static final long CLOCK_SLACK = 5 * 60;
    /** No request lives longer than this, in seconds. */
    private static final long LONGEST = 10 * 60;

    /** Why a request is not acted on; the message is fit to show. */
    static final class Refused extends Exception {
        Refused(String message) { super(message); }
    }

    final String kind;
    final String id;
    final long user;
    final long expires;
    final String serverKey;
    private final Map<String, Object> fields;

    private ChekiumRequest(Map<String, Object> fields) throws Refused {
        this.fields = fields;
        if (number("v") != 1) throw new Refused("This request needs a newer version of the app. Update Chekium.");
        kind = text("kind");
        id = text("id");
        user = number("user");
        expires = number("expires");
        serverKey = text("server_key");
        if (!id.matches("[A-Za-z0-9-]{8,64}") || user <= 0) throw new Refused("Not a request of Chekium.");
        if (key32(serverKey) == null) throw new Refused("Not a request of Chekium.");
        switch (kind) {
            case "card":
                text("amount");
                text("host");
                // fall through
            case "card-session":
                if (!text("card").matches("[A-Za-z0-9-]{8,64}") || !text("last4").matches("[0-9]{4}")) throw new Refused("Not a request of Chekium.");
                break;
            case "key":
                text("key");
                text("aad");
                text("wrapped");
                text("name");
                text("host");
                break;
            default:
                throw new Refused("This request needs a newer version of the app. Update Chekium.");
        }
    }

    /** The request, when the server signed these very bytes and it is still good at `nowSec`. */
    static ChekiumRequest open(String request, String signature, long nowSec) throws Refused {
        return open(request, signature, nowSec, KEYS);
    }

    static ChekiumRequest open(String request, String signature, long nowSec, String[] keys) throws Refused {
        if (request == null || signature == null || request.length() > 8000) throw new Refused("Not a request of Chekium. Update the app if this keeps happening.");
        byte[] signed = (DOMAIN + request).getBytes(StandardCharsets.UTF_8);
        byte[] sig;
        try {
            sig = Base64.getDecoder().decode(signature);
        } catch (IllegalArgumentException e) {
            throw new Refused("Not a request of Chekium.");
        }
        boolean ours = false;
        for (String key : keys) {
            byte[] pub = key32(key);
            if (pub != null && sig.length == 64 && Ed25519.verify(sig, 0, pub, 0, signed, 0, signed.length)) ours = true;
        }
        if (!ours) throw new Refused("Not a request of Chekium.");
        ChekiumRequest out = new ChekiumRequest(parse(request));
        if (out.expires + CLOCK_SLACK < nowSec || out.expires > nowSec + LONGEST + CLOCK_SLACK) throw new Refused("This request is out of date. Ask again.");
        return out;
    }

    String text(String name) throws Refused {
        Object value = fields.get(name);
        if (!(value instanceof String)) throw new Refused("Not a request of Chekium.");
        return (String) value;
    }

    private long number(String name) throws Refused {
        Object value = fields.get(name);
        if (!(value instanceof Long)) throw new Refused("Not a request of Chekium.");
        return (Long) value;
    }

    /** The key of the server this one answer is sealed to. */
    byte[] server() {
        return key32(serverKey);
    }

    // --- a card for a payment

    boolean isCard() {
        return kind.equals("card") || kind.equals("card-session");
    }

    /** What the sealed card is bound to; the server opens it with the same words (handoffAad in app/src/phonecards.ts). */
    String cardAad() {
        return "chekium:v1:user:" + user + ":card:" + id;
    }

    /** What the person reads before agreeing. `label` is this phone's own name for the card. */
    String cardWords(String label) throws Refused {
        String card = line(label, 40) + " \u2022\u2022 " + text("last4");
        if (kind.equals("card-session")) return "Keep " + card + " ready for this browser session";
        String amount = line(text("amount"), 40), host = line(text("host"), 80);
        return "Pay" + (amount.isEmpty() ? "" : " " + amount) + (host.isEmpty() ? "" : " at " + host) + " with " + card;
    }

    // --- the key of a saved login

    /** How long the person lets the login be used: the words for it, or null for a term this app does not know. */
    static String termWords(String grant) {
        if ("once".equals(grant)) return "for 5 minutes";
        if ("day".equals(grant)) return "for 24 hours";
        return null;
    }

    String keyWords(String grant) throws Refused {
        String term = termWords(grant);
        if (term == null) throw new Refused("Not a request of Chekium.");
        String name = line(text("name"), 60), host = line(text("host"), 80);
        return "Let your agent use the login \u201c" + name + "\u201d" + (host.isEmpty() ? "" : " on " + host) + " " + term;
    }

    /** What the answer is bound to: the request and the term the person agreed to (app/src/userkey.ts). */
    String answerAad(String grant) {
        return "answer:" + id + ":" + grant;
    }

    // --- one answer per request

    private static final LinkedHashSet<String> ANSWERED = new LinkedHashSet<>();

    static synchronized boolean answered(String id) {
        return ANSWERED.contains(id);
    }

    static synchronized void markAnswered(String id) {
        ANSWERED.add(id);
        if (ANSWERED.size() > 50) ANSWERED.remove(ANSWERED.iterator().next());
    }

    // --- reading

    private static byte[] key32(String base64) {
        try {
            byte[] raw = Base64.getDecoder().decode(base64);
            return raw.length == 32 ? raw : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** One printable line, however the text came. */
    static String line(String value, int max) {
        StringBuilder out = new StringBuilder();
        for (char c : value.toCharArray()) {
            if (c >= 0x20 && c <= 0x7e) out.append(c);
        }
        String s = out.toString().trim();
        return s.length() > max ? s.substring(0, max) : s;
    }

    /**
     * The fields of a request: one JSON object of strings and whole numbers, written without
     * spaces, as the server writes it. Anything else is refused. Called only on signed bytes.
     */
    private static Map<String, Object> parse(String json) throws Refused {
        Refused bad = new Refused("Not a request of Chekium.");
        Map<String, Object> out = new HashMap<>();
        int n = json.length(), i = 0;
        if (n < 2 || json.charAt(i++) != '{') throw bad;
        if (json.charAt(i) == '}') {
            if (i + 1 != n) throw bad;
            return out;
        }
        while (true) {
            StringBuilder name = new StringBuilder();
            i = string(json, i, name, bad);
            if (i >= n || json.charAt(i++) != ':' || i >= n) throw bad;
            if (json.charAt(i) == '"') {
                StringBuilder value = new StringBuilder();
                i = string(json, i, value, bad);
                if (out.put(name.toString(), value.toString()) != null) throw bad;
            } else {
                int start = i;
                while (i < n && json.charAt(i) >= '0' && json.charAt(i) <= '9') i++;
                if (i == start || i - start > 15 || (json.charAt(start) == '0' && i - start > 1)) throw bad;
                if (out.put(name.toString(), Long.parseLong(json.substring(start, i))) != null) throw bad;
            }
            if (i >= n) throw bad;
            char next = json.charAt(i++);
            if (next == '}') break;
            if (next != ',') throw bad;
        }
        if (i != n) throw bad;
        return out;
    }

    /** Reads the JSON string that starts at `i` into `out`; answers where it ends. */
    private static int string(String json, int i, StringBuilder out, Refused bad) throws Refused {
        int n = json.length();
        if (i >= n || json.charAt(i++) != '"') throw bad;
        while (true) {
            if (i >= n) throw bad;
            char c = json.charAt(i++);
            if (c == '"') return i;
            if (c < 0x20) throw bad;
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (i >= n) throw bad;
            char e = json.charAt(i++);
            switch (e) {
                case '"': out.append('"'); break;
                case '\\': out.append('\\'); break;
                case '/': out.append('/'); break;
                case 'b': out.append('\b'); break;
                case 'f': out.append('\f'); break;
                case 'n': out.append('\n'); break;
                case 'r': out.append('\r'); break;
                case 't': out.append('\t'); break;
                case 'u':
                    if (i + 4 > n) throw bad;
                    try {
                        out.append((char) Integer.parseInt(json.substring(i, i + 4), 16));
                    } catch (NumberFormatException x) {
                        throw bad;
                    }
                    i += 4;
                    break;
                default: throw bad;
            }
        }
    }
}
