package dev.chekium.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.method.DigitsKeyListener;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.autofill.AutofillManager;
import android.view.autofill.AutofillValue;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.getcapacitor.JSObject;

import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/**
 * The app's own screen for a new card (docs/17-mobile-app.md): full screen, in the colours of
 * the dashboard, dark or light as the phone is. The number is grouped in fours as it is typed,
 * the expiry gets its slash, and what is wrong is said under the field it concerns. The fields
 * tell the phone's autofill what they are, so a card saved with Google can be offered. The
 * window is kept out of screenshots and the recent-apps picture.
 */
final class ChekiumCardForm {
    /** Stores a checked card; called off the main thread, as the Keystore can take its time. */
    interface Saver {
        JSObject save(ChekiumCardCheck.Card card, String label) throws Exception;
    }

    interface Done {
        void saved(JSObject card);

        void cancelled();

        void failed();
    }

    /** The dashboard's palette (app/static/app.css), the tokens this screen needs. */
    private static final class Palette {
        final int page, surface, controlBorder, text, text2, text3, accent, onAccent, danger;

        Palette(boolean dark) {
            page = Color.parseColor(dark ? "#0f1413" : "#f5f4ef");
            surface = Color.parseColor(dark ? "#161c1b" : "#ffffff");
            controlBorder = Color.parseColor(dark ? "#66716e" : "#8c887e");
            text = Color.parseColor(dark ? "#ecefec" : "#15181b");
            text2 = Color.parseColor(dark ? "#a3ada9" : "#545a5f");
            text3 = Color.parseColor(dark ? "#85908c" : "#62676b");
            accent = Color.parseColor(dark ? "#5cc2a6" : "#1e6b5c");
            onAccent = Color.parseColor(dark ? "#0b1412" : "#ffffff");
            danger = Color.parseColor(dark ? "#f08a80" : "#b3261e");
        }
    }

    /** One field: its name above, what is wrong with it below. */
    private static final class Field {
        final LinearLayout box;
        final EditText input;
        final TextView error;

        Field(LinearLayout box, EditText input, TextView error) {
            this.box = box;
            this.input = input;
            this.error = error;
        }
    }

    /** The expiry field: a service that fills a date as a date, not as text, is understood too. */
    private static final class ExpiryInput extends EditText {
        ExpiryInput(Activity activity) {
            super(activity);
        }

        @Override
        public void autofill(AutofillValue value) {
            if (value != null && value.isDate()) {
                Calendar date = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
                date.setTimeInMillis(value.getDateValue());
                setText(String.format(Locale.US, "%02d/%02d", date.get(Calendar.MONTH) + 1, date.get(Calendar.YEAR) % 100));
                return;
            }
            super.autofill(value);
        }
    }

    private final Activity activity;
    private final boolean dark;
    private final Palette c;
    private final float density;

    private ChekiumCardForm(Activity activity) {
        this.activity = activity;
        this.dark = (activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        this.c = new Palette(dark);
        this.density = activity.getResources().getDisplayMetrics().density;
    }

    /** Call on the main thread. Exactly one method of `done` is called, on the main thread. */
    static void show(Activity activity, Saver saver, Done done) {
        new ChekiumCardForm(activity).open(saver, done);
    }

    private int dp(float value) {
        return Math.round(value * density);
    }

    private GradientDrawable outline(int stroke, int width) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(c.surface);
        shape.setCornerRadius(dp(10));
        shape.setStroke(dp(width), stroke);
        return shape;
    }

    private void frame(EditText input, boolean wrong) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] { android.R.attr.state_focused }, outline(wrong ? c.danger : c.accent, 2));
        states.addState(new int[0], outline(wrong ? c.danger : c.controlBorder, 1));
        int side = input.getPaddingLeft(), top = input.getPaddingTop();
        input.setBackground(states);
        input.setPadding(side, top, side, top);
    }

    private TextView text(String value, float sp, int color) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        return view;
    }

    private Field field(EditText input, String name, String hint, int maxLength, String... autofill) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView label = text(name, 13, c.text2);
        label.setPadding(0, 0, 0, dp(6));
        input.setId(View.generateViewId());
        label.setLabelFor(input.getId());
        input.setHint(hint);
        input.setHintTextColor(c.text3);
        input.setTextColor(c.text);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        input.setSingleLine(true);
        input.setMinHeight(dp(52));
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        input.setHighlightColor((c.accent & 0x00ffffff) | 0x55000000);
        input.setFilters(new InputFilter[] { new InputFilter.LengthFilter(maxLength) });
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            GradientDrawable cursor = new GradientDrawable();
            cursor.setColor(c.accent);
            cursor.setSize(dp(2), dp(22));
            input.setTextCursorDrawable(cursor);
        }
        frame(input, false);
        // What the field is, for the phone's autofill; a field with nothing to offer stays out of it.
        if (autofill.length > 0) {
            input.setAutofillHints(autofill);
            input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_YES);
        } else {
            input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        }
        TextView error = text("", 13, c.danger);
        error.setPadding(0, dp(6), 0, 0);
        error.setVisibility(View.GONE);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        box.addView(label);
        box.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(error);
        Field made = new Field(box, input, error);
        // What was wrong is taken back as soon as the field is touched again.
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                if (made.error.getVisibility() == View.VISIBLE) wrong(made, null);
            }
        });
        return made;
    }

    private void wrong(Field field, String message) {
        field.error.setText(message == null ? "" : message);
        field.error.setVisibility(message == null ? View.GONE : View.VISIBLE);
        frame(field.input, message != null);
    }

    /** Rewrites the field as it is typed; `deleting` tells a removed character from an added one. */
    private interface Shape {
        String of(String raw, boolean deleting);
    }

    private static void shape(EditText input, Shape shape) {
        input.addTextChangedListener(new TextWatcher() {
            private boolean busy, deleting;

            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                deleting = after < count;
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                if (busy) return;
                String raw = s.toString();
                String want = shape.of(raw, deleting);
                if (want.equals(raw)) return;
                // The cursor stays after the same digit it was after.
                int digits = 0, at = Math.max(0, Math.min(input.getSelectionStart(), raw.length()));
                for (int i = 0; i < at; i++) if (Character.isDigit(raw.charAt(i))) digits++;
                boolean atEnd = at == raw.length();
                busy = true;
                s.replace(0, s.length(), want);
                busy = false;
                String now = s.toString();
                int cursor = now.length();
                if (!atEnd) {
                    cursor = 0;
                    for (int seen = 0; cursor < now.length() && seen < digits; cursor++) if (Character.isDigit(now.charAt(cursor))) seen++;
                }
                input.setSelection(Math.min(cursor, now.length()));
            }
        });
    }

    private Button button(String label, boolean primary) {
        Button button = new Button(activity);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        button.setTypeface(Typeface.DEFAULT, primary ? Typeface.BOLD : Typeface.NORMAL);
        button.setTextColor(primary ? c.onAccent : c.text2);
        button.setMinHeight(dp(52));
        button.setStateListAnimator(null);
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(10));
        shape.setColor(primary ? c.accent : Color.TRANSPARENT);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(10));
        mask.setColor(Color.WHITE);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf((c.text & 0x00ffffff) | 0x33000000), shape, mask));
        return button;
    }

    private static LinearLayout.LayoutParams below(int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = top;
        return params;
    }

    private void open(Saver saver, Done done) {
        Dialog dialog = new Dialog(activity, dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);

        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(24), dp(20), dp(24));

        TextView title = text("Add a card", 26, c.text);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        form.addView(title);
        TextView note = text("Stored on this phone, behind your screen lock. Chekium keeps only its name and last four digits. When you approve a payment, the card is sent for it and not kept.", 15, c.text2);
        note.setLineSpacing(dp(3), 1f);
        form.addView(note, below(dp(8)));

        int plain = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        Field number = field(new EditText(activity), "Card number", "1234 5678 9012 3456", 23, View.AUTOFILL_HINT_CREDIT_CARD_NUMBER);
        number.input.setKeyListener(DigitsKeyListener.getInstance("0123456789 "));
        number.input.setFontFeatureSettings("tnum");
        shape(number.input, (raw, deleting) -> ChekiumCardCheck.groups(raw));
        Field expiry = field(new ExpiryInput(activity), "Expiry date", "MM/YY", 7, View.AUTOFILL_HINT_CREDIT_CARD_EXPIRATION_DATE);
        expiry.input.setKeyListener(DigitsKeyListener.getInstance("0123456789/"));
        shape(expiry.input, ChekiumCardCheck::expiryText);
        Field cvc = field(new EditText(activity), "Security code", "CVC", 4, View.AUTOFILL_HINT_CREDIT_CARD_SECURITY_CODE);
        cvc.input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        Field name = field(new EditText(activity), "Name on card", "As printed on the card", 100, "personName", View.AUTOFILL_HINT_NAME);
        name.input.setInputType(plain | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        Field label = field(new EditText(activity), "A name for yourself", "For example, Travel", 40);
        label.input.setInputType(plain | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        label.input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        TextView labelNote = text("Your agent asks for the card by this name.", 13, c.text3);
        labelNote.setPadding(0, dp(6), 0, 0);
        label.box.addView(labelNote);

        form.addView(number.box, below(dp(24)));
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        left.setMarginEnd(dp(12));
        row.addView(expiry.box, left);
        row.addView(cvc.box, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        form.addView(row, below(dp(18)));
        form.addView(name.box, below(dp(18)));
        form.addView(label.box, below(dp(18)));

        Button save = button("Save card", true);
        Button cancel = button("Cancel", false);
        form.addView(save, below(dp(28)));
        form.addView(cancel, below(dp(8)));

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(c.page);
        scroll.addView(form, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dialog.setContentView(scroll);

        android.view.Window window = dialog.getWindow();
        if (window != null) {
            // The card number must not land in a screenshot or the recent-apps picture.
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            window.setBackgroundDrawable(new ColorDrawable(c.page));
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.setGravity(Gravity.FILL);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
            // The form draws under the system bars and keeps clear of them and of the keyboard itself.
            WindowCompat.setDecorFitsSystemWindows(window, false);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            WindowCompat.getInsetsController(window, scroll).setAppearanceLightStatusBars(!dark);
            WindowCompat.getInsetsController(window, scroll).setAppearanceLightNavigationBars(!dark);
            ViewCompat.setOnApplyWindowInsetsListener(scroll, (view, insets) -> {
                Insets in = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
                view.setPadding(in.left, in.top, in.right, in.bottom);
                return WindowInsetsCompat.CONSUMED;
            });
        }

        // Closing by any road ends the autofill session, so the phone does not offer to keep the card elsewhere.
        Runnable close = () -> {
            number.input.setText("");
            cvc.input.setText("");
            AutofillManager autofill = activity.getSystemService(AutofillManager.class);
            if (autofill != null) autofill.cancel();
            dialog.dismiss();
        };
        dialog.setOnCancelListener(d -> {
            close.run();
            done.cancelled();
        });
        cancel.setOnClickListener(v -> dialog.cancel());
        save.setOnClickListener(v -> {
            for (Field each : new Field[] { number, expiry, cvc, name }) wrong(each, null);
            Calendar now = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            ChekiumCardCheck.Card card;
            try {
                card = ChekiumCardCheck.check(number.input.getText().toString(), expiry.input.getText().toString(), cvc.input.getText().toString(), name.input.getText().toString(), now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1);
            } catch (ChekiumCardCheck.Invalid e) {
                Field at = "expiry".equals(e.field) ? expiry : "cvc".equals(e.field) ? cvc : "name".equals(e.field) ? name : number;
                wrong(at, e.getMessage());
                at.input.requestFocus();
                return;
            }
            String named = ChekiumCardCheck.cleanLabel(label.input.getText().toString(), card.last4());
            save.setEnabled(false);
            save.setAlpha(0.6f);
            save.setText("Saving…");
            cancel.setEnabled(false);
            dialog.setCancelable(false);
            new Thread(() -> {
                JSObject saved = null;
                try {
                    saved = saver.save(card, named);
                } catch (Exception e) {
                    // Answered below as "could not be saved".
                }
                JSObject result = saved;
                activity.runOnUiThread(() -> {
                    close.run();
                    if (result != null) done.saved(result);
                    else done.failed();
                });
            }, "chekium-card-save").start();
        });

        dialog.show();
        number.input.requestFocus();
    }
}
