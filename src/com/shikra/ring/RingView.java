package com.shikra.ring;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

/** Draws the ring around the camera hole and the text on both sides. Not touchable. */
final class RingView extends View {

    private final float d;
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();

    // geometry (px)
    private float cx, cy, holeR, barH;
    private int width;

    // model
    private Hub.Live live;
    private Hub.Item top;
    private int count, icons;
    private boolean sides = true;
    private float leftReserve, rightReserve, extra;

    // a new notification's sender and text beside the hole for a few seconds
    private String peekL, peekR;
    private int peekColor;
    private final Runnable endPeek = () -> { peekL = null; invalidate(); };

    private float glowAlpha = 0.55f;
    private ValueAnimator anim;

    RingView(Context c) {
        super(c);
        d = c.getResources().getDisplayMetrics().density;
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeCap(Paint.Cap.ROUND);
        ring.setStrokeWidth(2.6f * d);
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeWidth(2.6f * d);
        track.setColor(0x40FFFFFF);
        tp.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                12.5f, c.getResources().getDisplayMetrics()));
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tp.setShadowLayer(2.5f * d, 0, 0, 0xAA000000);
        setWillNotDraw(false);
    }

    void setGeometry(int w, float barH, float cx, float cy, float holeR) {
        this.width = w;
        this.barH = barH;
        this.cx = cx;
        this.cy = cy;
        this.holeR = holeR;
        invalidate();
    }

    void setModel(Hub.Live live, Hub.Item top, int count, int icons, boolean sides,
                  int leftReserveDp, int rightReserveDp, int extraDp) {
        this.live = live;
        this.top = top;
        this.count = count;
        this.icons = icons;
        this.sides = sides;
        this.leftReserve = leftReserveDp * d;
        this.rightReserve = rightReserveDp * d;
        this.extra = extraDp * d;
        invalidate();
    }

    /** A few pulses when something new arrives, then a steady glow. No endless animation. */
    void pulse() {
        stopAnim();
        anim = ValueAnimator.ofFloat(0.25f, 1f);
        anim.setDuration(800);
        anim.setRepeatMode(ValueAnimator.REVERSE);
        anim.setRepeatCount(5);
        anim.addUpdateListener(a -> { glowAlpha = (float) a.getAnimatedValue(); invalidate(); });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) { glowAlpha = 0.55f; invalidate(); }
        });
        anim.start();
    }

    void peek(String left, String right, int color) {
        peekL = left == null ? "" : left;
        peekR = right == null ? "" : right;
        peekColor = color;
        removeCallbacks(endPeek);
        postDelayed(endPeek, 3500);
        invalidate();
    }

    void stopAnim() {
        if (anim != null) { anim.cancel(); anim = null; }
        glowAlpha = 0.55f;
    }

    @Override
    protected void onDraw(Canvas c) {
        if (live == null && top == null) return;
        float rr = holeR + 1.3f * d + extra; // half the stroke: at gap 0 the ring's inner edge touches the hole

        // glow: newest notification colour, or green while on a call
        int glowColor = 0;
        if (top != null) glowColor = top.color;
        else if (live != null && live.type == Hub.CALL) glowColor = live.color;
        if (glowColor != 0) {
            float outer = rr + 10 * d;
            int a = Math.min(255, (int) (210 * glowAlpha));
            glow.setShader(new RadialGradient(cx, cy, outer,
                    new int[]{0x00000000, 0x00000000, (glowColor & 0x00FFFFFF) | (a << 24), 0x00000000},
                    new float[]{0f, (rr - 1.5f * d) / outer, rr / outer, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, outer, glow);
        }

        // ring: live progress, else full ring in the notification colour
        int ringColor = live != null ? live.color : top.color;
        float prog = live != null ? Hub.ringProgress(live) : -1f;
        ring.setColor(ringColor);
        if (prog >= 0f) {
            oval.set(cx - rr, cy - rr, cx + rr, cy + rr);
            c.drawCircle(cx, cy, rr, track);
            c.drawArc(oval, -90f, 360f * Math.max(0.02f, prog), false, ring);
        } else {
            c.drawCircle(cx, cy, rr, ring);
        }

        if (!sides) return;

        String left, right;
        int sideColor;
        if (peekL != null) {
            left = peekL;
            right = peekR;
            sideColor = peekColor;
        } else if (live != null) {
            left = live.label == null ? "" : live.label;
            right = Hub.rightText(live);
            sideColor = live.color;
        } else {
            left = top.app;
            right = count + " new";
            sideColor = top.color;
        }
        tp.setColor(lighten(sideColor));
        dot.setColor(sideColor);
        Paint.FontMetrics fm = tp.getFontMetrics();
        float y = barH / 2f - (fm.ascent + fm.descent) / 2f;
        float gap = 7 * d;

        // left side: between clock + notification icons and the hole
        float leftEnd = cx - rr - gap;
        float leftStart = leftReserve + icons * 17 * d;
        float dotSpace = 9 * d;
        float availL = leftEnd - leftStart - dotSpace;
        if (availL >= 22 * d && !left.isEmpty()) {
            CharSequence t = TextUtils.ellipsize(left, tp, availL, TextUtils.TruncateAt.END);
            float tw = tp.measureText(t, 0, t.length());
            c.drawText(t, 0, t.length(), leftEnd - tw, y, tp);
            c.drawCircle(leftEnd - tw - 5.5f * d, barH / 2f, 3 * d, dot);
        } else if (leftEnd - leftStart >= 8 * d) {
            c.drawCircle(leftEnd - 3.5f * d, barH / 2f, 3 * d, dot);
        }

        // right side: between the hole and the system icons
        float rightStart = cx + rr + gap;
        float availR = width - rightReserve - rightStart;
        if (availR >= 18 * d && !right.isEmpty()) {
            CharSequence t = TextUtils.ellipsize(right, tp, availR, TextUtils.TruncateAt.END);
            c.drawText(t, 0, t.length(), rightStart, y, tp);
        }
    }

    /** Side text is drawn a bit lighter so it reads on any wallpaper. */
    private static int lighten(int c) {
        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
        r = r + (255 - r) / 4; g = g + (255 - g) / 4; b = b + (255 - b) / 4;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }
}
