package com.shikra.ring;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Notification;
import android.content.res.ColorStateList;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.session.MediaController;
import android.text.InputType;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.OvershootInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/** The card that drops from the hole when the ring is tapped. Built in code: no layouts, no libraries. */
final class PopupView extends LinearLayout {

    private final OverlayService svc;
    private final float d;
    private String boundKey;
    private int boundList;
    /** Notification picked from the list; null: the newest. */
    private String pick;
    private LinearLayout listBox; // rebuilt alone when only the list changed, so a half-typed reply survives
    private TextView valueView;
    private ProgressBar bar;
    private TextView playBtn;
    private boolean locked;
    private ValueAnimator revealAnim;
    private float revealK = 1f, pivotX, capW, capH; // the outline between capsule (0) and card (1)
    private float swipeY0 = -1; // where a touch on the header started; -1: not on the header

    PopupView(OverlayService svc) {
        super(svc);
        this.svc = svc;
        d = getResources().getDisplayMetrics().density;
        setOrientation(VERTICAL);
        int p = dp(16);
        setPadding(p, p, p, p);
        setBackground(round(0xFF0C0E12, 26, 0xFF262C35));
        setElevation(dp(10));
    }

    private int dp(float v) { return Math.round(v * d); }

    private GradientDrawable round(int color, float radiusDp, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusDp * d);
        if (stroke != 0) g.setStroke(Math.max(1, dp(1)), stroke);
        return g;
    }

    private TextView tv(CharSequence s, float sp, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private TextView button(String label, int bg, int fg) {
        TextView b = tv(label, 13, fg, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(round(bg, 20, 0));
        b.setMinHeight(dp(42));
        b.setPadding(dp(14), 0, dp(14), 0);
        return b;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(getContext());
        r.setOrientation(HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private static LayoutParams wrap() { return new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT); }

    private LayoutParams weight(int leftMarginDp) {
        LayoutParams lp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(leftMarginDp);
        return lp;
    }

    private LayoutParams top(int dpMargin) {
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(dpMargin);
        return lp;
    }

    /** Header: colour chip, app name, close button. */
    private void header(int color, String pkg, String app, String sub) {
        LinearLayout h = row();
        // the app's own icon; a colour chip only if it has none
        android.graphics.Bitmap bm = pkg == null ? null : rowIcon(pkg);
        View chip;
        if (bm != null) { ImageView iv = new ImageView(getContext()); iv.setImageBitmap(bm); chip = iv; }
        else { chip = new View(getContext()); chip.setBackground(round(color, 6, 0)); }
        h.addView(chip, new LayoutParams(dp(20), dp(20)));
        TextView name = tv(app, 12, 0xFFC9D2DB, true);
        LayoutParams nl = wrap();
        nl.leftMargin = dp(8);
        h.addView(name, nl);
        h.addView(tv("  ·  " + sub, 12, 0xFF9AA3AE, false), new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        // Samsung's own notification panel: every app's real notification, with its own buttons
        TextView all = tv("☰  All", 12, 0xFFC9D2DB, true);
        all.setGravity(Gravity.CENTER);
        all.setPadding(dp(10), 0, dp(10), 0);
        all.setBackground(round(0xFF23272E, 16, 0));
        all.setContentDescription("Show all in notification panel");
        all.setOnClickListener(v -> {
            svc.hidePopup();
            svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS);
        });
        LayoutParams al = new LayoutParams(LayoutParams.WRAP_CONTENT, dp(32));
        al.rightMargin = dp(6);
        h.addView(all, al);
        TextView close = tv("✕", 14, 0xFFC9D2DB, false);
        close.setGravity(Gravity.CENTER);
        close.setBackground(round(0xFF23272E, 16, 0));
        close.setContentDescription("Close");
        close.setOnClickListener(v -> svc.closePopup());
        h.addView(close, new LayoutParams(dp(32), dp(32)));
        addView(h, top(0));
    }

    /** Rebuilds only when what it shows changed, so typing a reply is never interrupted. */

    void bind(boolean force) {
        if (force) pick = null; // a fresh open starts at the newest
        Hub.Live lv = Hub.currentLive();
        if (lv != null && lv.type == Hub.SYSTEM) lv = null; // a system flash (sound, DND, torch…) is only for the capsule
        Hub.Item it = null;
        for (Hub.Item i : Hub.items) if (i.key.equals(pick)) it = i;
        // live activity first (call, timer, charging), unless a notification was picked from the list
        if (it == null && lv == null) it = Hub.top();
        locked = svc.locked();
        String key = (locked ? "L" : "") + (it != null ? "n:" + it.key : (lv != null ? "l:" + lv.type + ":" + lv.key + ":" + lv.label : ""));
        StringBuilder sig = new StringBuilder();
        for (Hub.Item i : Hub.items) sig.append(i.key).append(i.when).append(i.text);
        int list = sig.toString().hashCode();
        if (!force && key.equals(boundKey)) {
            if (list != boundList) {
                boundList = list;
                removeView(listBox);
                bindList(it);
            }
            tick();
            return;
        }
        boundKey = key;
        boundList = list;
        removeAllViews();
        valueView = null;
        bar = null;
        playBtn = null;
        if (it != null) bindItem(it);
        else if (lv != null) bindLive(lv);
        if (it != null && lv != null) {
            // a notification picked from the list hides the call or charging card: one tap back to it
            TextView back = tv("‹  " + Hub.kindLabel(lv), 12.5f, lv.color, true);
            back.setPadding(0, 0, 0, dp(10));
            back.setOnClickListener(v -> { pick = null; bind(false); });
            addView(back, 0, top(0));
        }
        bindList(it);
    }

    // each app's icon drawn once into a small picture: an adaptive icon renders its layers again
    // on the first draw of every copy, which made the card's first frame ~40 ms slower
    private final java.util.Map<String, android.graphics.Bitmap> rowIcons = new java.util.HashMap<>();

    void clearIcons() { rowIcons.clear(); }

    private android.graphics.Bitmap rowIcon(String pkg) {
        if (rowIcons.containsKey(pkg)) return rowIcons.get(pkg);
        android.graphics.Bitmap bm = null;
        android.graphics.drawable.Drawable d = svc.ring.icon(pkg);
        if (d != null) {
            int s = dp(30);
            bm = android.graphics.Bitmap.createBitmap(s, s, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(bm);
            android.graphics.Rect old = d.copyBounds();
            int a = d.getAlpha();
            d.setAlpha(255);
            d.setBounds(0, 0, s, s);
            d.draw(c);
            d.setBounds(old); // shared with the ring and the island, which set their own before drawing
            d.setAlpha(a);
        }
        rowIcons.put(pkg, bm);
        return bm;
    }

    /** The other notifications, newest first; a tap shows that one in the card above, with its reply box. */
    private void bindList(Hub.Item shown) {
        LinearLayout list = new LinearLayout(getContext());
        list.setOrientation(VERTICAL);
        long now = System.currentTimeMillis();
        for (int k = Hub.items.size() - 1; k >= 0; k--) {
            Hub.Item i = Hub.items.get(k);
            if (i == shown) continue;
            LinearLayout r = row();
            r.setPadding(dp(10), dp(8), dp(10), dp(8));
            r.setBackground(round(0xFF161A20, 16, 0));
            ImageView ic = new ImageView(getContext());
            android.graphics.drawable.Drawable ph = locked || i.photo == null ? null : svc.ring.photo(i);
            if (ph != null) ic.setImageDrawable(ph.getConstantState().newDrawable());
            else {
                android.graphics.Bitmap bm = rowIcon(i.pkg);
                if (bm != null) ic.setImageBitmap(bm);
            }
            r.addView(ic, new LayoutParams(dp(30), dp(30)));
            LinearLayout txt = new LinearLayout(getContext());
            txt.setOrientation(VERTICAL);
            TextView t = tv(locked ? i.app : i.title, 13.5f, 0xFFF1F3F5, true);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            TextView b = tv(locked ? "New message" : i.text, 12.5f, 0xFF9AA3AE, false);
            b.setSingleLine(true);
            b.setEllipsize(TextUtils.TruncateAt.END);
            txt.addView(t);
            txt.addView(b);
            r.addView(txt, weight(10));
            TextView when = tv(now - i.when < DateUtils.MINUTE_IN_MILLIS ? "now"
                    : DateUtils.getRelativeTimeSpanString(i.when, now, DateUtils.MINUTE_IN_MILLIS,
                    DateUtils.FORMAT_ABBREV_RELATIVE), 11, 0xFF7D8590, false);
            LayoutParams wl = wrap();
            wl.leftMargin = dp(8);
            r.addView(when, wl);
            if (!locked && i.msgCount > 1) {
                // how many messages wait in this chat
                TextView n = tv(String.valueOf(i.msgCount), 11, 0xFF06080B, true);
                n.setGravity(Gravity.CENTER);
                n.setMinWidth(dp(18));
                n.setPadding(dp(5), 0, dp(5), 0);
                n.setBackground(round(i.color, 9, 0));
                LayoutParams nl = new LayoutParams(LayoutParams.WRAP_CONTENT, dp(18));
                nl.leftMargin = dp(6);
                r.addView(n, nl);
            }
            r.setOnClickListener(v -> { pick = i.key; bind(false); });
            list.addView(r, top(list.getChildCount() == 0 ? 0 : 6));
        }
        listBox = new LinearLayout(getContext());
        listBox.setOrientation(VERTICAL);
        addView(listBox, top(0));
        int n = list.getChildCount();
        if (n == 0) return;
        // under a call or charging card these are all the notifications, not "more" of the same
        String head = shown == null ? "Notifications" : (n == 1 ? "1 more" : n + " more");
        listBox.addView(tv(head, 12, 0xFF9AA3AE, true), top(14));
        // past four rows the list scrolls, so the card never runs off the screen
        ScrollView sv = new ScrollView(getContext());
        sv.addView(list);
        listBox.addView(sv, new LayoutParams(LayoutParams.MATCH_PARENT, n > 4 ? dp(4.5f * 52) : LayoutParams.WRAP_CONTENT));
        ((LayoutParams) sv.getLayoutParams()).topMargin = dp(6);
    }

    private void bindItem(Hub.Item it) {
        header(it.color, it.pkg, it.app, Hub.items.size() > 1 ? Hub.items.size() + " new" : "now");

        LinearLayout who = row();
        String title = locked ? it.app : it.title; // the sender is private too, like Samsung's lock screen
        android.graphics.drawable.Drawable ph = locked || it.photo == null ? null : svc.ring.photo(it);
        if (ph != null) {
            // the sender's or group's picture
            ImageView av = new ImageView(getContext());
            av.setImageDrawable(ph.getConstantState().newDrawable());
            who.addView(av, new LayoutParams(dp(38), dp(38)));
        } else {
            TextView av = tv(title.isEmpty() ? "?" : title.substring(0, 1).toUpperCase(), 15, 0xFF06080B, true);
            av.setGravity(Gravity.CENTER);
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(it.color);
            av.setBackground(circle);
            who.addView(av, new LayoutParams(dp(38), dp(38)));
        }
        TextView t = tv(title, 15, 0xFFF1F3F5, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        who.addView(t, weight(10));
        addView(who, top(12));

        final LinearLayout chat = new LinearLayout(getContext());
        chat.setOrientation(VERTICAL);
        List<String> mine = locked ? null : svc.sent.get(it.key);
        if (locked || it.msgs.isEmpty()) addBubble(chat, locked ? "Unlock to read" : it.text, false);
        else for (String[] m : it.msgs) {
            // a voice message: plays right here
            if (m[2] != null && m[3] != null && m[3].startsWith("audio/")) { addVoice(chat, it, m); continue; }
            // a chat: its last messages; in a group each names its sender; null sender = the user's own
            if (m[0] == null) { addBubble(chat, m[1], true); if (mine != null) mine.remove(m[1]); continue; }
            if (!it.group || m[0].isEmpty()) { addBubble(chat, m[1], false); continue; }
            android.text.SpannableString s = new android.text.SpannableString(m[0] + "\n" + m[1]);
            s.setSpan(new android.text.style.ForegroundColorSpan(RingView.lighten(it.color)), 0, m[0].length(), 0);
            s.setSpan(new android.text.style.RelativeSizeSpan(0.8f), 0, m[0].length(), 0);
            addBubble(chat, s, false);
        }
        // replies sent from here that the app has not yet put into its own messages
        if (mine != null) for (String s : mine) addBubble(chat, s, true);
        addView(chat, top(10));

        if (it.otp != null && !locked) {
            // a verification code: big, with one tap to copy (marked sensitive, so the clipboard preview hides it)
            LinearLayout r = row();
            TextView code = tv(it.otp, 26, 0xFFF1F3F5, true);
            code.setLetterSpacing(0.15f);
            code.setFontFeatureSettings("tnum");
            r.addView(code, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            TextView copy = button("Copy", it.color, 0xFF06080B);
            copy.setOnClickListener(v -> { svc.copyCode(it.otp); copy.setText("Copied ✓"); });
            r.addView(copy, new LayoutParams(LayoutParams.WRAP_CONTENT, dp(42)));
            addView(r, top(12));
        }

        if (it.reply != null && !locked) {
            LinearLayout r = row();
            final EditText in = new EditText(getContext());
            in.setHint("Reply…");
            in.setHintTextColor(0xFF7D8590);
            in.setTextColor(0xFFF1F3F5);
            in.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            in.setSingleLine(true);
            in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            in.setImeOptions(EditorInfo.IME_ACTION_SEND);
            in.setBackground(round(0xFF161A20, 20, 0xFF2E3540));
            in.setPadding(dp(14), dp(8), dp(14), dp(8));
            r.addView(in, new LayoutParams(0, dp(42), 1f));
            TextView send = button("Send", it.color, 0xFF06080B);
            LayoutParams sl = new LayoutParams(LayoutParams.WRAP_CONTENT, dp(42));
            sl.leftMargin = dp(8);
            r.addView(send, sl);
            Runnable doSend = () -> {
                String s = in.getText().toString().trim();
                if (s.isEmpty()) return;
                if (svc.reply(it, s)) {
                    addBubble(chat, s, true);
                    in.setText("");
                } else {
                    in.setError("Could not send");
                }
            };
            send.setOnClickListener(v -> doSend.run());
            in.setOnEditorActionListener((v, actionId, e) -> {
                if (actionId == EditorInfo.IME_ACTION_SEND) { doSend.run(); return true; }
                return false;
            });
            addView(r, top(12));
        }

        LinearLayout acts = row();
        int n = 0;
        for (Notification.Action a : it.actions) {
            if (locked || n == 2 || a.title == null) break;
            TextView b = button(a.title.toString(), 0xFF2E3136, 0xFFF1F3F5);
            b.setSingleLine(true);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.setOnClickListener(v -> { svc.runAction(a); svc.hidePopup(); });
            LayoutParams bl = weight(n == 0 ? 0 : 8);
            bl.height = dp(42); // single-line resets the min height: all buttons the same height
            acts.addView(b, bl);
            n++;
        }
        TextView dismiss = button("Dismiss", 0xFF2E3136, 0xFFF1F3F5);
        dismiss.setOnClickListener(v -> { svc.dismiss(it); svc.closePopup(); });
        LayoutParams dl = weight(n == 0 ? 0 : 8);
        dl.height = dp(42);
        acts.addView(dismiss, dl);
        addView(acts, top(10));

        TextView open = tv("Open in " + it.app, 12, 0xFF8A9199, false);
        open.setGravity(Gravity.CENTER);
        open.setPadding(0, dp(10), 0, dp(2));
        open.setOnClickListener(v -> svc.open(it.content, it.pkg));
        addView(open, top(4));
    }

    /** A voice message: "▶ Voice message · 0:09"; a tap plays it here, another stops it. */
    private void addVoice(LinearLayout chat, Hub.Item it, String[] m) {
        java.util.regex.Matcher dm = java.util.regex.Pattern.compile("\\((\\d+:\\d\\d)\\)").matcher(m[1]);
        String base = "Voice message" + (dm.find() ? "  ·  " + dm.group(1) : "");
        if (it.group && m[0] != null && !m[0].isEmpty()) base = m[0] + "  ·  " + base;
        final String label = base;
        addBubble(chat, "\u25B6  " + label, m[0] == null);
        TextView b = (TextView) chat.getChildAt(chat.getChildCount() - 1);
        b.setTextColor(RingView.lighten(it.color));
        b.setOnClickListener(v -> svc.playVoice(m[2], it, playing ->
                b.setText((playing ? "\u23F8  " : "\u25B6  ") + label + (m[0] == null ? "  \u2713\u2713" : ""))));
    }

    private void addBubble(LinearLayout chat, CharSequence text, boolean mine) {
        if (text == null || text.length() == 0) return;
        TextView b = tv(mine ? text + "  ✓✓" : text, 14, 0xFFE8EAED, false);
        b.setMaxLines(mine ? 3 : 6);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable g = new GradientDrawable();
        g.setColor(mine ? 0xFF1E4D36 : 0xFF1F242C);
        float r = 14 * d, s = 4 * d;
        g.setCornerRadii(mine ? new float[]{r, r, s, s, r, r, r, r} : new float[]{s, s, r, r, r, r, r, r});
        b.setBackground(g);
        LayoutParams lp = wrap();
        lp.gravity = mine ? Gravity.END : Gravity.START;
        lp.topMargin = dp(6);
        chat.addView(b, lp);
    }

    private void bindLive(Hub.Live lv) {
        header(lv.color, lv.pkg, lv.app != null ? lv.app : Hub.kindLabel(lv), Hub.kindLabel(lv));

        LinearLayout main = row();
        TextView label = tv(lv.label == null ? "" : lv.label, 17, 0xFFF1F3F5, true);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        main.addView(label, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        valueView = tv(Hub.rightText(lv), 22, lv.color, true);
        valueView.setFontFeatureSettings("tnum");
        LayoutParams vl = wrap();
        vl.leftMargin = dp(10);
        main.addView(valueView, vl);
        addView(main, top(12));

        if (lv.type == Hub.MEDIA || lv.type == Hub.PROGRESS || lv.type == Hub.CHARGING) {
            bar = new ProgressBar(getContext(), null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            bar.setProgressTintList(ColorStateList.valueOf(lv.type == Hub.MEDIA ? 0xFFF1F3F5 : lv.color));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF2E3136));
            addView(bar, top(10));
        }

        LinearLayout acts = row();
        if (lv.type == Hub.MEDIA && lv.mc != null) {
            final MediaController.TransportControls tc = lv.mc.getTransportControls();
            TextView prev = button("⏮", 0xFF2E3136, 0xFFF1F3F5);
            prev.setContentDescription("Previous");
            prev.setOnClickListener(v -> tc.skipToPrevious());
            playBtn = button(Hub.mediaPlaying(lv.mc) ? "Pause" : "Play", 0xFFF1F3F5, 0xFF06080B);
            playBtn.setOnClickListener(v -> {
                if (Hub.mediaPlaying(lv.mc)) tc.pause(); else tc.play();
            });
            TextView next = button("⏭", 0xFF2E3136, 0xFFF1F3F5);
            next.setContentDescription("Next");
            next.setOnClickListener(v -> tc.skipToNext());
            acts.addView(prev, weight(0));
            acts.addView(playBtn, weight(8));
            acts.addView(next, weight(8));
        } else {
            int n = 0;
            for (Notification.Action a : lv.actions) {
                if (n == 2 || a.title == null) break;
                boolean danger = a.title.toString().toLowerCase().matches(".*(end|hang|decline|cancel|stop).*");
                TextView b = button(a.title.toString(), danger ? 0xFFEF4444 : 0xFF2E3136, 0xFFFFFFFF);
                b.setSingleLine(true);
                b.setEllipsize(TextUtils.TruncateAt.END);
                b.setOnClickListener(v -> svc.runAction(a));
                acts.addView(b, weight(n == 0 ? 0 : 8));
                n++;
            }
        }
        if (lv.type != Hub.CHARGING) {
            TextView open = button("Open", 0xFF2E3136, 0xFFF1F3F5);
            open.setOnClickListener(v -> svc.open(lv.content, lv.pkg));
            acts.addView(open, weight(acts.getChildCount() == 0 ? 0 : 8));
        }
        if (acts.getChildCount() > 0) addView(acts, top(14));
        tick();
    }

    /** Called once a second while a call, timer or song is running and the card is open. */
    void tick() {
        Hub.Live lv = Hub.currentLive();
        if (lv == null) return;
        if (valueView != null) valueView.setText(Hub.rightText(lv));
        if (bar != null) {
            float p = Hub.ringProgress(lv);
            bar.setProgress(p < 0 ? 0 : Math.round(p * 1000));
        }
        if (playBtn != null) playBtn.setText(Hub.mediaPlaying(lv.mc) ? "Pause" : "Play");
    }

    /**
     * Opens like the island: the card's outline starts as the capsule (pivotX wide, capH tall, at the top)
     * and springs out to the full card. Content is clipped, never scaled, so text does not squash.
     */
    void reveal(float pivotX, float capW, float capH) {
        this.pivotX = pivotX;
        this.capW = capW;
        this.capH = capH;
        shapedOutline();
        revealK = 0f;
        setAlpha(0f);
        if (revealAnim != null) { revealAnim.removeAllListeners(); revealAnim.cancel(); revealAnim = null; }
        // the new window's first frame is slow (~40 ms, still invisible), and taking focus stalls ~30 ms
        // (the keyboard service); the animation starts after both, so none of its frames is lost.
        // Focus is asked for right after that first frame, so Back and the reply box work from the start
        removeCallbacks(startReveal);
        revealPending = true;
        getViewTreeObserver().registerFrameCommitCallback(() -> post(() -> { if (revealPending) svc.popupReady(); }));
        postDelayed(startReveal, 200); // in case focus never comes
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus && revealPending) { removeCallbacks(startReveal); post(startReveal); }
    }

    private boolean revealPending;
    private final Runnable startReveal = () -> {
        if (!revealPending) return;
        revealPending = false;
        animateOutline(1f, 420, new OvershootInterpolator(0.9f), () -> {
            setClipToOutline(false);
            setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        });
    };

    /** Outline between the capsule (revealK 0) and the full card (1); the card is clipped to it. */
    private void shapedOutline() {
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                float f = revealK, w = v.getWidth(), h = v.getHeight(), l0 = PopupView.this.pivotX - PopupView.this.capW / 2;
                float r0 = PopupView.this.pivotX + PopupView.this.capW / 2, c = PopupView.this.capH;
                o.setRoundRect(Math.round(l0 + (0 - l0) * f), 0, Math.round(r0 + (w - r0) * f),
                        Math.round(c + (h - c) * f), c / 2 + (26 * d - c / 2) * f);
            }
        });
        setClipToOutline(true);
    }

    /** Closing: the card draws back up into the capsule, then end runs (removes the window). */
    void collapse(Runnable end) {
        if (pivotX == 0 && capW == 0) { end.run(); return; } // never revealed: nothing to shrink to
        if (revealPending) { revealPending = false; removeCallbacks(startReveal); end.run(); return; } // never shown
        shapedOutline();
        revealK = 1f;
        setAlpha(1f);
        animateOutline(0f, 220, new android.view.animation.AccelerateInterpolator(1.5f), end);
    }

    void stopAnim() {
        revealPending = false;
        removeCallbacks(startReveal);
        if (revealAnim != null) { revealAnim.removeAllListeners(); revealAnim.cancel(); revealAnim = null; }
        setLayerType(LAYER_TYPE_NONE, null);
        revealK = 1f;
        setAlpha(1f);
        setClipToOutline(false);
        setOutlineProvider(ViewOutlineProvider.BACKGROUND);
    }

    private void animateOutline(float to, long ms, android.animation.TimeInterpolator in, Runnable end) {
        // a run still going (closed and reopened fast) must not reset this one's outline when it ends
        if (revealAnim != null) { revealAnim.removeAllListeners(); revealAnim.cancel(); }
        ValueAnimator a = revealAnim = ValueAnimator.ofFloat(revealK, to);
        setLayerType(LAYER_TYPE_HARDWARE, null); // fade one GPU picture of the card, not redraw every row each frame
        a.setDuration(ms);
        a.setInterpolator(in);
        a.addUpdateListener(an -> {
            revealK = (float) an.getAnimatedValue();
            setAlpha(Math.max(0f, Math.min(1f, revealK * 3f)));
            invalidateOutline();
        });
        a.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator an) {
                setLayerType(LAYER_TYPE_NONE, null);
                setAlpha(to > 0 ? 1f : 0f);
                if (end != null) end.run();
            }
        });
        a.start();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_OUTSIDE) {
            hideKeyboard();
            svc.closePopup();
            return true;
        }
        // swipe up from the header puts the card back into the hole (the list below scrolls instead)
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) swipeY0 = ev.getY() < dp(64) ? ev.getY() : -1;
        else if (ev.getActionMasked() == MotionEvent.ACTION_MOVE && swipeY0 >= 0 && swipeY0 - ev.getY() > dp(40)) {
            swipeY0 = -1;
            hideKeyboard();
            svc.closePopup();
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_UP) { hideKeyboard(); svc.closePopup(); }
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private void hideKeyboard() {
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
    }
}
