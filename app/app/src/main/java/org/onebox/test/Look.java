package org.onebox.test;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The "Harbor" colors and the few building blocks the screens are made of. */
final class Look {
    final Context context;
    final boolean dark;
    final int bg, card, text, muted, line, soft, accent, on, wa, tg;
    private final float density;

    Look(Context context) {
        this.context = context;
        density = context.getResources().getDisplayMetrics().density;
        dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        bg = dark ? 0xFF0F141C : 0xFFFFFFFF;
        card = dark ? 0xFF1B222C : 0xFFFFFFFF;
        text = dark ? 0xFFEEF1F5 : 0xFF17202B;
        muted = dark ? 0xFFAAB3BF : 0xFF55606D;
        line = dark ? 0xFF2C3440 : 0xFFE3E7EC;
        soft = dark ? 0xFF1F2C45 : 0xFFE3ECFB;
        accent = dark ? 0xFF8AB4FF : 0xFF1D5FD1;
        on = dark ? 0xFF10151C : 0xFFFFFFFF;
        wa = dark ? 0xFF6FDC9B : 0xFF12703C;
        tg = dark ? 0xFF7FC4FF : 0xFF0B64A8;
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

    TextView label(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(context);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /** "WA" or "TG", with a different corner shape so color isn't the only cue. */
    TextView badge(String service) {
        boolean isWa = service.equals("WA");
        TextView t = label(service, 11, isWa ? wa : tg, true);
        GradientDrawable d = shape(0, isWa ? 10 : 3);
        d.setStroke(dp(1) + 1, isWa ? wa : tg);
        t.setBackground(d);
        t.setPadding(dp(6), dp(1), dp(6), dp(1));
        return t;
    }

    TextView avatar(String title, int sizeDp) {
        StringBuilder initials = new StringBuilder();
        for (String word : title.split("\\s+")) {
            if (!word.isEmpty() && initials.length() < 3) {
                initials.appendCodePoint(Character.toUpperCase(word.codePointAt(0)));
            }
        }
        TextView t = label(initials.toString(), 15, text, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(shape(soft, sizeDp / 2));
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return t;
    }

    Button button(String label, boolean primary, Runnable action) {
        Button b = new Button(context);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(primary ? on : text);
        b.setBackground(shape(primary ? accent : soft, 24));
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
        GradientDrawable d = shape(card, 14);
        d.setStroke(dp(1), line);
        e.setBackground(d);
        e.setPadding(dp(16), dp(12), dp(16), dp(12));
        e.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
        return e;
    }
}
