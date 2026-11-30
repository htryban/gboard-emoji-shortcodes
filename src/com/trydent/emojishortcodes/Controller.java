package com.trydent.emojishortcodes;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Per-IME-instance state: watches text before the cursor and drives the suggestion strip. */
final class Controller {
    /** ":name" or ":name:" right before the cursor, at start of text or after whitespace/opening bracket. */
    private static final Pattern TOKEN = Pattern.compile("(?:^|[\\s(\\[{\"'])(:([a-z0-9_+\\-]{2,40})(:?))$");
    private static final int MAX_RESULTS = 24;
    private static final int STRIP_DP = 46;

    private final InputMethodService ims;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable check = this::check;

    private PopupWindow popup;
    private LinearLayout row;
    private HorizontalScrollView scroller;
    /** Keyboard bounds in IME-window coordinates, from onComputeInsets. */
    private final android.graphics.Rect kb = new android.graphics.Rect();
    private final android.graphics.Rect lastLogged = new android.graphics.Rect();
    private String shownQuery;
    /** First suggestion while the strip is up: what Enter picks. Read from the InputConnection hook. */
    private volatile EmojiIndex.Entry enterPick;
    private boolean dark;

    Controller(InputMethodService ims) {
        this.ims = ims;
    }

    void onStartInputView() {
        try {
            Context dp = ims.createDeviceProtectedStorageContext();
            EmojiIndex.get().setUsagePrefs(dp.getSharedPreferences("emoji_shortcodes_usage", Context.MODE_PRIVATE));
        } catch (Throwable t) {
            Hook.log("usage prefs", t);
        }
        Hook.hookInputConnection(ims.getCurrentInputConnection());
        scheduleCheck();
    }

    /**
     * The keyboard is sending Enter (newline, key event or editor action). If the strip is up,
     * swallow it and insert the first suggestion instead. May be called off the main thread, and
     * mid-way through Gboard's own key handling, so the edit is posted to run after it.
     */
    boolean onEnter(final String via) {
        final EmojiIndex.Entry e = enterPick;
        if (e == null) return false;
        enterPick = null;
        main.post(() -> {
            hide();
            InputConnection ic = ims.getCurrentInputConnection();
            if (ic != null && commit(ic, e, true)) Hook.log("enter (" + via + ") -> :" + e.name + ":");
        });
        return true;
    }

    void onSelectionChanged(int selStart, int selEnd) {
        if (selStart != selEnd) {
            hide();
            return;
        }
        scheduleCheck();
    }

    void onInsets(InputMethodService.Insets insets) {
        // Docked: keyboard spans the width from contentTopInsets down. Floating/one-handed:
        // Gboard reports the keyboard's rectangle as the touchable region instead.
        android.graphics.Rect r = new android.graphics.Rect();
        View anchor = anchor();
        int w = anchor != null ? anchor.getWidth() : 0, h = anchor != null ? anchor.getHeight() : 0;
        if (insets.touchableInsets == InputMethodService.Insets.TOUCHABLE_INSETS_REGION
                && insets.touchableRegion != null && !insets.touchableRegion.isEmpty()) {
            r.set(insets.touchableRegion.getBounds());
        } else {
            r.set(0, Math.max(0, insets.contentTopInsets), w, h);
        }
        if (!r.equals(kb)) {
            kb.set(r);
            if (!r.equals(lastLogged)) {
                lastLogged.set(r);
                Hook.log("insets: touchable=" + insets.touchableInsets + " contentTop=" + insets.contentTopInsets
                        + " visibleTop=" + insets.visibleTopInsets + " region=" + insets.touchableRegion.getBounds()
                        + " window=" + w + "x" + h + " -> keyboard " + r);
            }
            if (popup != null && popup.isShowing()) place();
        }
    }

    /** Run after Gboard finishes handling the current event, coalescing bursts. */
    private void scheduleCheck() {
        main.removeCallbacks(check);
        main.post(check);
    }

    private void check() {
        InputConnection ic = ims.getCurrentInputConnection();
        if (ic == null || !eligible(ims.getCurrentInputEditorInfo())) {
            hide();
            return;
        }
        CharSequence before = ic.getTextBeforeCursor(48, 0);
        if (before == null) {
            hide();
            return;
        }
        Matcher m = TOKEN.matcher(before.toString().toLowerCase(java.util.Locale.ROOT));
        if (!m.find()) {
            hide();
            return;
        }
        String token = m.group(1), name = m.group(2);
        EmojiIndex idx = EmojiIndex.get();
        if (!m.group(3).isEmpty()) {
            // Closed ":name:" -> replace immediately if it's a real shortcode.
            EmojiIndex.Entry e = idx.exact(name);
            hide();
            if (e != null) commit(ic, e, false);
            return;
        }
        if (name.equals(shownQuery) && popup != null && popup.isShowing()) return;
        List<EmojiIndex.Entry> results = idx.search(name, MAX_RESULTS);
        if (results.isEmpty()) {
            hide();
            return;
        }
        show(name, results);
    }

    private static boolean eligible(EditorInfo ei) {
        if (ei == null) return false;
        int cls = ei.inputType & InputType.TYPE_MASK_CLASS;
        if (cls != InputType.TYPE_CLASS_TEXT) return false;
        int v = ei.inputType & InputType.TYPE_MASK_VARIATION;
        return v != InputType.TYPE_TEXT_VARIATION_PASSWORD
                && v != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                && v != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
    }

    /**
     * Replace the ":token" before the cursor with the emoji, plus a space when picked from the
     * strip (unless one already follows). The token is re-read now, so a stale tap can't delete
     * the wrong text, and an edit Gboard made in the meantime (e.g. autocorrect) is still replaced.
     */
    private boolean commit(InputConnection ic, EmojiIndex.Entry e, boolean space) {
        boolean done = false;
        ic.beginBatchEdit();
        try {
            ic.finishComposingText();
            CharSequence before = ic.getTextBeforeCursor(48, 0);
            Matcher m = before == null ? null
                    : TOKEN.matcher(before.toString().toLowerCase(java.util.Locale.ROOT));
            if (m != null && m.find()) {
                String text = e.emoji;
                if (space) {
                    CharSequence after = ic.getTextAfterCursor(1, 0);
                    if (after == null || after.length() == 0 || !Character.isWhitespace(after.charAt(0))) text += " ";
                }
                ic.deleteSurroundingText(m.group(1).length(), 0);
                ic.commitText(text, 1);
                EmojiIndex.get().recordUse(e);
                done = true;
            }
        } finally {
            ic.endBatchEdit();
        }
        return done;
    }

    // ---- UI -------------------------------------------------------------------------------

    private void show(String query, List<EmojiIndex.Entry> results) {
        View anchor = anchor();
        if (anchor == null || anchor.getWindowToken() == null) return;
        boolean nowDark = (ims.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (popup == null || nowDark != dark) {
            dark = nowDark;
            if (popup != null) popup.dismiss();
            build();
        }
        row.removeAllViews();
        for (EmojiIndex.Entry e : results) row.addView(chip(e));
        scroller.scrollTo(0, 0);
        shownQuery = query;
        enterPick = results.get(0);
        if (popup.isShowing()) place();
        else {
            int[] p = position(anchor);
            popup.setWidth(p[2]);
            popup.showAtLocation(anchor, Gravity.TOP | Gravity.START, p[0], p[1]);
        }
    }

    private void place() {
        View anchor = anchor();
        if (anchor == null) return;
        int[] p = position(anchor);
        popup.update(p[0], p[1], p[2], popup.getHeight());
    }

    /** Screen x, y and width for the strip: just above the keyboard, or below it if there's no room. */
    private int[] position(View anchor) {
        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        android.graphics.Rect r = kb.isEmpty()
                ? new android.graphics.Rect(0, 0, anchor.getWidth(), anchor.getHeight()) : kb;
        int strip = dp(STRIP_DP);
        int y = loc[1] + r.top - strip;
        if (y < loc[1]) y = loc[1] + r.bottom;
        return new int[] {loc[0] + r.left, y, r.width()};
    }

    void hide() {
        main.removeCallbacks(check);
        shownQuery = null;
        enterPick = null;
        if (popup != null && popup.isShowing()) {
            try { popup.dismiss(); } catch (Throwable ignored) { }
        }
    }

    private View anchor() {
        try {
            return ims.getWindow().getWindow().getDecorView();
        } catch (Throwable t) {
            return null;
        }
    }

    private void build() {
        Context c = ims;
        row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(6), 0, dp(6), 0);
        scroller = new HorizontalScrollView(c);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setBackgroundColor(color(dark ? android.R.color.system_neutral1_900 : android.R.color.system_neutral1_50));
        scroller.addView(row, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        popup = new PopupWindow(scroller, ViewGroup.LayoutParams.MATCH_PARENT, dp(STRIP_DP), false);
        popup.setTouchable(true);
        popup.setOutsideTouchable(false);
        popup.setClippingEnabled(false);
        popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setAnimationStyle(0);
    }

    private View chip(final EmojiIndex.Entry e) {
        TextView t = new TextView(ims);
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append(e.emoji);
        sb.setSpan(new RelativeSizeSpan(1.6f), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.append("  :").append(e.name).append(':');
        t.setText(sb);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setSingleLine(true);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setTextColor(color(dark ? android.R.color.system_neutral1_100 : android.R.color.system_neutral1_900));
        t.setPadding(dp(12), 0, dp(12), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(color(dark ? android.R.color.system_neutral2_800 : android.R.color.system_neutral1_10));
        t.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        lp.setMargins(dp(3), 0, dp(3), 0);
        t.setLayoutParams(lp);
        t.setOnClickListener(v -> {
            InputConnection ic = ims.getCurrentInputConnection();
            hide();
            if (ic != null) commit(ic, e, true);
        });
        return t;
    }

    private int color(int res) {
        return ims.getResources().getColor(res, null);
    }

    private int dp(int v) {
        return Math.round(v * ims.getResources().getDisplayMetrics().density);
    }
}
