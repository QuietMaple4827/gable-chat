package io.github.quietmaple4827.gable;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The "Paper" look: its colors and the few building blocks the screens are made of. */
final class Look {
    final Context context;
    final boolean dark;
    final int bg, card, text, muted, line, soft, accent, on, wa, tg, edge;
    private final int[] stamps;
    private final float density;

    /** Figtree (SIL Open Font License), built in; other scripts fall back to the phone's fonts. */
    final Typeface plain, strong;

    Look(Context context) {
        plain = context.getResources().getFont(R.font.figtree);
        strong = Typeface.create(plain, 600, false);
        this.context = context;
        density = context.getResources().getDisplayMetrics().density;
        dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        bg = dark ? 0xFF1F1A16 : 0xFFF4ECDD;
        card = dark ? 0xFF2C241E : 0xFFFFFAF0;
        text = dark ? 0xFFEFE6D4 : 0xFF2B2420;
        muted = dark ? 0xFFC9BBA6 : 0xFF4D433B;
        line = dark ? 0xFF46392E : 0xFFD9CCB4;
        edge = dark ? 0xFF8B7A66 : 0xFF2B2420;
        soft = card;
        accent = dark ? 0xFFD9794E : 0xFFA84C25;
        on = dark ? 0xFF1F1A16 : 0xFFFFF7EA;
        wa = dark ? 0xFF8FCF9A : 0xFF3F7A4A;
        tg = dark ? 0xFF8AB8E0 : 0xFF2F6690;
        stamps = dark
                ? new int[]{0xFFD9794E, 0xFF8FAE8F, 0xFFDCB45C, 0xFF8AB8E0, 0xFFBDB76B, 0xFF6FBDB5,
                        0xFFF0964F, 0xFFE08C8C, 0xFFA9BCCD, 0xFFE59AAC, 0xFFC9A07A, 0xFF6CC3DB}
                : new int[]{0xFFA84C25, 0xFF4F6B52, 0xFFC99A3B, 0xFF2F6690, 0xFF77702C, 0xFF1F6F6A,
                        0xFFD2691E, 0xFF8C3B3B, 0xFF4A5A6A, 0xFFB5566B, 0xFF7A5235, 0xFF157A96};
    }

    int dp(int v) {
        return Math.round(v * density);
    }

    GradientDrawable shape(int fill, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    /** A box with its own radius for each corner, clockwise from top left, and an optional outline. */
    GradientDrawable box(int fill, int outline, int topLeft, int topRight, int bottomRight, int bottomLeft) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadii(new float[]{dp(topLeft), dp(topLeft), dp(topRight), dp(topRight),
                dp(bottomRight), dp(bottomRight), dp(bottomLeft), dp(bottomLeft)});
        if (outline != 0) d.setStroke(dp(1), outline);
        return d;
    }

    TextView heading(String s, int sp, int color) {
        return label(s, sp, color, true);
    }

    /** A person's or group's name: not bold, so a list of them stays light. */
    TextView name(String s, float sp) {
        TextView t = label(s, 16, text, false);
        t.setTextSize(sp);
        return t;
    }

    TextView label(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(context);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(bold ? strong : plain);
        return t;
    }

    /** "WA" or "TG", with a different corner shape so color isn't the only cue. */
    TextView badge(String service) {
        boolean isWa = service.equals("WA");
        int ink = isWa ? wa : service.equals("SMS") ? muted : tg;
        TextView t = label(service, 11, ink, true);
        GradientDrawable d = shape(0, isWa ? 10 : 3);
        d.setStroke(dp(1) + 1, ink);
        t.setBackground(d);
        t.setPadding(dp(6), dp(1), dp(6), dp(1));
        return t;
    }

    /** Each person or group keeps one color, on their stamp and inside their chat. */
    int color(String title) {
        return stamps[Math.floorMod(title.hashCode(), stamps.length)];
    }

    /** What to write in on that color. */
    int inkOn(String title) {
        return !dark && Math.floorMod(title.hashCode(), stamps.length) == 2 ? text : on;
    }

    TextView avatar(String title, int sizeDp) {
        StringBuilder initials = new StringBuilder();
        for (String word : title.split("\\s+")) {
            if (!word.isEmpty() && initials.length() < 3) {
                initials.appendCodePoint(Character.toUpperCase(word.codePointAt(0)));
            }
        }
        TextView t = heading(initials.toString(),
                initials.codePointCount(0, initials.length()) > 2 ? 12 : 15, inkOn(title));
        t.setGravity(Gravity.CENTER);
        t.setBackground(box(color(title), 0,
                sizeDp / 2, sizeDp / 2, 4, 4));
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return t;
    }

    Button button(String label, boolean primary, Runnable action) {
        Button b = new Button(context);
        b.setText(label);
        b.setTypeface(strong);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(primary ? on : text);
        b.setBackground(primary ? shape(accent, 8) : box(card, edge, 8, 8, 8, 8));
        b.setStateListAnimator(null);
        b.setMinHeight(dp(48));
        b.setMinimumWidth(dp(48));
        b.setMinWidth(dp(48));
        b.setPadding(dp(16), 0, dp(16), 0);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    EditText field(String hint, int inputType) {
        EditText e = new EditText(context);
        e.setHint(hint);
        e.setContentDescription(hint);
        e.setInputType(inputType);
        e.setTextSize(16);
        e.setTextColor(text);
        e.setHintTextColor(muted);
        GradientDrawable d = shape(card, 6);
        d.setStroke(dp(1), edge);
        e.setBackground(d);
        e.setPadding(dp(16), dp(12), dp(16), dp(12));
        e.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
        return e;
    }
}
