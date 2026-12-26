package dev.chekium.app;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the app's own form for a card checks before the card is stored, and the shape the
 * card leaves the phone in (sealed) for one payment. The same rules as normalizeCard in
 * app/src/vault.ts. Plain Java, so that it runs in a test on a computer as well as on the phone.
 */
final class ChekiumCardCheck {
    private static final Pattern EXPIRY = Pattern.compile("^\\s*(\\d{1,2})\\s*[/.\\- ]\\s*(\\d{2}|\\d{4})\\s*$");

    private ChekiumCardCheck() {}

    /** What the person typed into the form, checked. */
    static final class Card {
        final String number, month, year, cvc, name;

        Card(String number, String month, String year, String cvc, String name) {
            this.number = number;
            this.month = month;
            this.year = year;
            this.cvc = cvc;
            this.name = name;
        }

        String last4() {
            return number.substring(number.length() - 4);
        }

        /** The card as the server's typing path takes it. */
        byte[] json() {
            String out = "{\"number\":" + quote(number) + ",\"exp_month\":" + quote(month) + ",\"exp_year\":" + quote(year) + ",\"cvc\":" + quote(cvc) + ",\"name\":" + quote(name) + "}";
            return out.getBytes(StandardCharsets.UTF_8);
        }
    }

    /** Thrown with what to tell the person about the form, and the field it is about: number, expiry, cvc or name. */
    static final class Invalid extends Exception {
        final String field;

        Invalid(String field, String message) {
            super(message);
            this.field = field;
        }
    }

    /** The card number as the form shows it while it is typed: digits only, in groups of four. */
    static String groups(String raw) {
        String digits = raw.replaceAll("[^0-9]", "");
        if (digits.length() > 19) digits = digits.substring(0, 19);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < digits.length(); i++) {
            if (i > 0 && i % 4 == 0) out.append(' ');
            out.append(digits.charAt(i));
        }
        return out.toString();
    }

    private static final Pattern ISO_MONTH = Pattern.compile("^\\s*(\\d{4})-(\\d{1,2})\\s*$");

    /**
     * The expiry as the form shows it while it is typed: MM/YY, the slash put in by the form.
     * A date that arrives whole (pasted, or filled in by the phone) may be MM/YYYY, MMYY,
     * MMYYYY or YYYY-MM. `deleting`: the last change removed a character, so no slash is added back.
     */
    static String expiryText(String raw, boolean deleting) {
        Matcher iso = ISO_MONTH.matcher(raw);
        if (iso.matches()) raw = iso.group(2) + "/" + iso.group(1);
        Matcher whole = EXPIRY.matcher(raw);
        String month, year;
        boolean slash;
        if (whole.matches()) {
            month = whole.group(1);
            year = whole.group(2);
            if (year.length() == 4) year = year.substring(2);
            slash = true;
        } else {
            int cut = -1;
            for (int i = 0; i < raw.length() && cut < 0; i++) if (!Character.isDigit(raw.charAt(i))) cut = i;
            String digits = raw.replaceAll("[^0-9]", "");
            if (cut < 0) {
                // A first digit above 1 can only be a month of one digit.
                if (!digits.isEmpty() && digits.charAt(0) > '1') digits = "0" + digits;
                if (digits.length() >= 6) digits = digits.substring(0, 2) + digits.substring(4, 6);
                month = digits.length() > 2 ? digits.substring(0, 2) : digits;
                year = digits.length() > 2 ? digits.substring(2) : "";
                slash = digits.length() > 2 || (digits.length() == 2 && !deleting);
            } else {
                month = raw.substring(0, cut).replaceAll("[^0-9]", "");
                year = raw.substring(cut).replaceAll("[^0-9]", "");
                if (month.isEmpty()) return "";
                if (month.length() > 2) month = month.substring(0, 2);
                slash = true;
            }
        }
        if (slash && month.length() == 1) month = "0" + month;
        if (year.length() > 2) year = year.substring(0, 2);
        return slash ? month + "/" + year : month;
    }

    /** A JSON string: everything outside printable ASCII goes as an escape. */
    static String quote(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c < 0x20 || c > 0x7e) out.append(String.format("\\u%04x", (int) c));
            else out.append(c);
        }
        return out.append('"').toString();
    }

    static boolean luhn(String digits) {
        int sum = 0;
        boolean twice = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (twice) {
                d *= 2;
                if (d > 9) d -= 9;
            }
            sum += d;
            twice = !twice;
        }
        return sum % 10 == 0;
    }

    /** `expiry` is MM/YY or MM/YYYY. */
    static Card check(String number, String expiry, String cvc, String name, int nowYear, int nowMonth) throws Invalid {
        String digits = number.replaceAll("[\\s-]", "");
        if (!digits.matches("[0-9]{12,19}") || !luhn(digits)) throw new Invalid("number", "Check the card number.");
        Matcher m = EXPIRY.matcher(expiry);
        if (!m.matches()) throw new Invalid("expiry", "Enter the expiry date as MM/YY.");
        int month = Integer.parseInt(m.group(1));
        int year = Integer.parseInt(m.group(2));
        if (year < 100) year += 2000;
        if (month < 1 || month > 12) throw new Invalid("expiry", "Expiry month should be 1 to 12.");
        if (year > nowYear + 25 || year < nowYear || (year == nowYear && month < nowMonth)) throw new Invalid("expiry", "This card has expired, or the expiry date is wrong.");
        String code = cvc.trim();
        if (!code.matches("[0-9]{3,4}")) throw new Invalid("cvc", "The security code is 3 or 4 digits.");
        String holder = name.trim();
        if (holder.isEmpty() || holder.length() > 100) throw new Invalid("name", "Enter the name on the card.");
        return new Card(digits, String.format("%02d", month), String.valueOf(year), code, holder);
    }

    /** A label as the account shows it: printable, short, and never something that reads as a card number. */
    static String cleanLabel(String raw, String last4) {
        String label = raw.replaceAll("[^\\x20-\\x7e]", "").replaceAll("[<>\"'&`\\\\]", "").replaceAll("\\s+", " ").trim();
        if (label.length() > 40) label = label.substring(0, 40).trim();
        if (label.isEmpty() || Pattern.compile("([0-9][ -]?){7,}").matcher(label).find()) return "Card " + last4;
        return label;
    }
}
