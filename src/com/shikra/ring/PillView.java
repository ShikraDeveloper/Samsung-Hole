package com.shikra.ring;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.OvershootInterpolator;

/**
 * iPhone-style island for a new notification: a black capsule grows out of the camera hole,
 * shows icon, app, sender and message for a few seconds, then shrinks back into the hole.
 */
final class PillView extends View {

    private static final long HOLD_MS = 4000;

    private final float d;
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint appP = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint titleP = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint textP = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF start = new RectF(), full = new RectF(), cur = new RectF();
    private float cx, cy, holeR;

    private Drawable icon, photo;
    private String rawApp, rawTitle, rawText;

    /** Sets (or, once it has loaded, adds) the sender's photo; the text is cut again to the room left. */
    void setPhoto(Drawable photo) {
        this.photo = photo;
        float left = full.left + 16 * d, appX = left + 22 * d + 8 * d;
        float maxW = full.width() - 32 * d - (photo != null ? PHOTO * d + 10 * d : 0);
        float appMax = cx - holeR - 10 * d - appX;
        this.app = appMax > 20 * d ? cut(rawApp, appP, appMax) : "";
        this.title = cut(rawTitle, titleP, maxW);
        this.text = cut(rawText == null ? null : rawText.replace('\n', ' '), textP, maxW);
        invalidate();
    }
    private static final float PHOTO = 40; // dp
    private final Paint badgeBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    { badgeBg.setColor(0xFF000000); }
    // cut to width once per show, not on every animation frame
    private CharSequence app = "", title = "", text = "", now = "now";
    private final Paint.FontMetrics fm = new Paint.FontMetrics();
    private float t; // 0 = inside the hole, 1 = fully open
    private ValueAnimator anim;
    private Runnable onGone;
    private final Runnable collapse = this::collapse;

    PillView(Context c) {
        super(c);
        d = getResources().getDisplayMetrics().density;
        bg.setColor(0xFF000000);
        appP.setTextSize(sp(12));
        appP.setColor(0xFF9AA3AE);
        titleP.setTextSize(sp(15));
        titleP.setColor(0xFFFFFFFF);
        titleP.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textP.setTextSize(sp(13.5f));
        textP.setColor(0xFFC9D2DB);
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }

    /** Hole position in screen px; the window starts at the screen's top-left. */
    void setGeometry(int screenW, float cx, float cy, float holeR) {
        this.cx = cx;
        this.cy = cy;
        this.holeR = holeR;
        float r = holeR + 3 * d;
        start.set(cx - r, cy - r, cx + r, cy + r);
        float pad = holeR + 8 * d;
        full.set(10 * d, Math.max(2 * d, cy - pad), screenW - 10 * d, cy + pad + 50 * d);
    }

    /** Window height that fits the open pill. */
    int windowHeight() { return (int) (full.bottom + 6 * d); }

    /** Opens (or, if already open, refreshes the text and restarts the timer). */
    void show(Drawable icon, Drawable photo, String app, String title, String text, Runnable onGone) {
        this.icon = icon;
        rawApp = app; rawTitle = title; rawText = text;
        setPhoto(photo);
        this.onGone = onGone;
        removeCallbacks(collapse);
        if (t < 1f) animateTo(1f, 480, new OvershootInterpolator(1.1f), null);
        postDelayed(collapse, HOLD_MS);
        invalidate();
    }

    void collapse() {
        removeCallbacks(collapse);
        animateTo(0f, 300, new AccelerateInterpolator(1.4f), () -> { if (onGone != null) onGone.run(); });
    }

    /** Stops at once with no animation, e.g. when the screen turns off. */
    void cancel() {
        removeCallbacks(collapse);
        if (anim != null) { anim.removeAllListeners(); anim.cancel(); anim = null; }
        t = 0f;
    }

    private void animateTo(float to, long ms, android.animation.TimeInterpolator in, Runnable end) {
        if (anim != null) { anim.removeAllListeners(); anim.cancel(); }
        anim = ValueAnimator.ofFloat(t, to);
        anim.setDuration(ms);
        anim.setInterpolator(in);
        anim.addUpdateListener(a -> { t = (float) a.getAnimatedValue(); invalidate(); });
        if (end != null) anim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) { end.run(); }
        });
        anim.start();
    }

    @Override
    protected void onDraw(Canvas c) {
        if (t <= 0f) return;
        cur.set(lerp(start.left, full.left), lerp(start.top, full.top),
                lerp(start.right, full.right), lerp(start.bottom, full.bottom));
        float radius = Math.min(cur.height() / 2f, 30 * d);
        c.drawRoundRect(cur, radius, radius, bg);

        // content fades in over the last part of the opening, and out first when closing
        float a = Math.max(0f, Math.min(1f, (t - 0.55f) / 0.45f));
        if (a <= 0f) return;
        int alpha = (int) (255 * a);
        c.save();
        c.clipRect(cur);

        // top row, beside the hole: icon + app name on the left, "now" on the right
        float left = full.left + 16 * d;
        float iconS = 22 * d;
        if (icon != null) {
            icon.setBounds((int) left, (int) (cy - iconS / 2), (int) (left + iconS), (int) (cy + iconS / 2));
            icon.setAlpha(alpha);
            icon.draw(c);
        }
        appP.setAlpha(alpha);
        drawLine(c, app, appP, left + iconS + 8 * d, cy);
        drawLine(c, now, appP, full.right - 18 * d - appP.measureText("now"), cy);

        // below the hole: the sender's photo (with the app's small icon on its corner), then sender and message
        float y1 = cy + holeR + 8 * d + 10 * d, textX = left;
        if (photo != null) {
            float ps = PHOTO * d, py = y1 + 10.5f * d - ps / 2;
            photo.setBounds((int) left, (int) py, (int) (left + ps), (int) (py + ps));
            photo.setAlpha(alpha);
            photo.draw(c);
            if (icon != null) {
                float bs = 15 * d, bx = left + ps - bs + 2 * d, by = py + ps - bs + 2 * d;
                badgeBg.setAlpha(alpha);
                c.drawRoundRect(bx - 2 * d, by - 2 * d, bx + bs + 2 * d, by + bs + 2 * d, 5 * d, 5 * d, badgeBg);
                icon.setBounds((int) bx, (int) by, (int) (bx + bs), (int) (by + bs));
                icon.draw(c);
            }
            textX = left + ps + 10 * d;
        }
        titleP.setAlpha(alpha);
        drawLine(c, title, titleP, textX, y1);
        textP.setAlpha((int) (alpha * 0.92f));
        drawLine(c, text, textP, textX, y1 + 21 * d);
        c.restore();
    }

    private static CharSequence cut(String s, TextPaint p, float maxW) {
        return s == null || s.isEmpty() ? "" : TextUtils.ellipsize(s, p, maxW, TextUtils.TruncateAt.END);
    }

    /** One line of text, vertically centred on y. */
    private void drawLine(Canvas c, CharSequence s, TextPaint p, float x, float y) {
        if (s.length() == 0) return;
        p.getFontMetrics(fm);
        c.drawText(s, 0, s.length(), x, y - (fm.ascent + fm.descent) / 2f, p);
    }

    private float lerp(float a, float b) { return a + (b - a) * t; }
}
