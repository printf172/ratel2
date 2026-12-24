package com.ratel.manager;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/** hacker/终端风格：暗底 + 等宽字体 + 绿色文字 + 细边框卡片。 */
final class Ui {

    static final int BG = 0xFF0A0F0D;
    static final int CARD = 0xFF0E1512;
    static final int CARD_HI = 0xFF11201A;
    static final int BORDER = 0xFF1F3A2C;
    static final int TEXT = 0xFF8FFFC0;
    static final int DIM = 0xFF4E7A63;
    static final int ACCENT = 0xFF00FF88;
    static final int ON_ACCENT = 0xFF04120A;
    static final int WARN = 0xFFFFB86B;
    static final int ERR = 0xFFFF6B6B;

    private Ui() {
    }

    static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable rounded(Context c, int fill, int stroke, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        if (stroke != 0) {
            g.setStroke(Math.max(1, dp(c, 1)), stroke);
        }
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    static TextView tv(Context c, String text, int color, float size, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        t.setTypeface(Typeface.MONOSPACE, bold ? Typeface.BOLD : Typeface.NORMAL);
        return t;
    }

    static TextView section(Context c, String title) {
        TextView t = tv(c, "## " + title, ACCENT, 12, true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 16);
        lp.bottomMargin = dp(c, 6);
        t.setLayoutParams(lp);
        return t;
    }

    static Button btn(Context c, String text, boolean primary, android.view.View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTextColor(primary ? ON_ACCENT : ACCENT);
        b.setBackground(rounded(c, primary ? ACCENT : CARD, primary ? 0 : BORDER, 6));
        b.setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        b.setOnClickListener(l);
        return b;
    }

    static Button smallBtn(Context c, String text, android.view.View.OnClickListener l) {
        Button b = btn(c, text, false, l);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setPadding(dp(c, 8), dp(c, 3), dp(c, 8), dp(c, 3));
        return b;
    }

    static LinearLayout card(Context c, boolean highlight) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(rounded(c, highlight ? CARD_HI : CARD, BORDER, 10));
        int p = dp(c, 10);
        l.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 8);
        l.setLayoutParams(lp);
        return l;
    }

    static Switch sw(Context c, String text) {
        Switch s = new Switch(c);
        s.setText(text);
        s.setTextColor(TEXT);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        s.setTypeface(Typeface.MONOSPACE);
        s.setButtonTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{ACCENT, DIM}));
        s.setThumbTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{ACCENT, DIM}));
        s.setTrackTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{0x5500FF88, BORDER}));
        return s;
    }

    static EditText input(Context c) {
        EditText e = new EditText(c);
        e.setTypeface(Typeface.MONOSPACE);
        e.setTextColor(TEXT);
        e.setHintTextColor(DIM);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setBackground(rounded(c, 0xFF0B120F, BORDER, 6));
        int p = dp(c, 10);
        e.setPadding(p, p, p, p);
        return e;
    }
}
