package com.shikra.ring;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

import java.util.HashMap;
import java.util.Map;

/** Draws the ring around the camera hole and the compact island around it. Not touchable. */
final class RingView extends View {

    private final float d;
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ledDot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint sub = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF(), drawn = new RectF();
    /** Where the compact capsule is; empty when it is not drawn. The tap window follows it. */
    final RectF box = new RectF();
    Runnable onBoxChanged;
    private final Map<String, Drawable> iconCache = new HashMap<>();
    private final Map<Integer, Drawable> symbols = new HashMap<>();

    // geometry (px)
    private float cx, cy, holeR;
    private int width;

    // model
    private Hub.Live live;
    private Hub.Item top;
    private int count, icons;
    private boolean sides = true, locked, notifNew;
    private float leftReserve, rightReserve, extra;

    private int shaderColor;
    private float shaderOuter, shaderCx;
    private float ledT = -1f; // 0..1 while the LED effect runs, -1 otherwise
    private int ledStyle;
    private ValueAnimator anim;

    RingView(Context c) {
        super(c);
        d = c.getResources().getDisplayMetrics().density;
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeCap(Paint.Cap.ROUND);
        // whole pixels: a 5.06 px line spreads each edge over two half-lit pixels
        lw = Math.max(1, Math.round(RING_W * d));
        nib.setColor(0xFFFFFFFF);
        ring.setStrokeWidth(lw);
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeWidth(lw);
        track.setColor(0x40FFFFFF);
        tp.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                12.5f, c.getResources().getDisplayMetrics()));
        tp.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        sub.setTextSize(tp.getTextSize());
        sub.setTypeface(tp.getTypeface());
        sub.setColor(0xFF9AA3AE);
        pill.setColor(0xFF000000);
        setWillNotDraw(false);
    }

    void setGeometry(int w, float cx, float cy, float holeR) {
        this.width = w;
        // on the pixel grid, so the ring's edges fall on pixel edges and stay sharp
        this.cx = Math.round(cx);
        this.cy = Math.round(cy);
        this.holeR = holeR;
        invalidate();
    }

    void setModel(Hub.Live live, Hub.Item top, boolean notifNew, int count, int icons, boolean sides, boolean locked,
                  int leftReserveDp, int rightReserveDp, int extraDp) {
        this.notifNew = notifNew;
        this.locked = locked;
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
    /**
     * New message: Samsung's face-unlock light (One UI's punch_hole_ic_circle), in the app's colour, on the ring
     * itself: the ring lights up from the top, then stays solid while a bright 45° streak sweeps across it three
     * times; then the plain ring stays. Never an endless animation.
     */
    void pulse() { pulse(3, true); }

    /**
     * The light with n sweeps of 1.5 s, first lighting the ring up from the top if ignite (a new message; a
     * reminder does not). The same for every notification.
     */
    void pulse(int n, boolean ignite) {
        stopAnim();
        igniteMs = ignite ? 400 : 0;
        float total = igniteMs + n * sweepMs;
        anim = ValueAnimator.ofFloat(0f, total);
        anim.setDuration((long) total);
        anim.setInterpolator(new android.view.animation.LinearInterpolator());
        anim.addUpdateListener(a -> { rippleT = (float) a.getAnimatedValue(); invalidate(); });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) { rippleT = -1f; invalidate(); }
        });
        anim.start();
    }

    private float rippleT = -1f;
    private float sweepMs = 1500;
    private final Paint nib = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float igniteMs;

    /** True while a pulse or LED effect plays (a reminder then waits for its next turn). */
    boolean animating() { return anim != null && anim.isRunning(); }
    /** The ring's line, in dp. */
    static final float RING_W = Prefs.RING_DEF / 10f;
    /** a mixed toward b by t (0 = a, 1 = b), per colour channel. */
    private static int blend(int a, int b, float t) {
        int r = (int) (((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * t);
        int g = (int) (((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * t);
        int bl = (int) ((a & 255) + ((b & 255) - (a & 255)) * t);
        return 0xFF000000 | r << 16 | g << 8 | bl;
    }

    /** The ring's line in whole pixels. */
    private float lw;

    /** The user's ring thickness (dp) and light speed (ms per sweep), from Settings. */
    void setStyle(float ringDp, int sweep) {
        float w = Math.max(1, Math.round(ringDp * d));
        if (w == lw && sweep == sweepMs) return;
        lw = w;
        ring.setStrokeWidth(lw);
        track.setStrokeWidth(lw);
        cometColor = 0; // the comet takes the new width when next drawn
        sweepMs = sweep;
        invalidate();
    }
    private final Paint shine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private android.graphics.LinearGradient shineShader;
    private int shineColor;
    private float shineD;
    private final android.graphics.Matrix turn = new android.graphics.Matrix();
    // Samsung's easing curves for the swell, the sink and the streak
    private static final android.view.animation.PathInterpolator
            SWELL = new android.view.animation.PathInterpolator(0.33f, 0f, 0.5f, 1f),
            SINK = new android.view.animation.PathInterpolator(0.1f, 0f, 0.833f, 1f),
            SWEEP = new android.view.animation.PathInterpolator(0.33f, 0f, 0.1f, 1f);
    private final Paint comet = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int cometColor;
    private float cometCx = -1;

    private static float easeInOut(float t) { return t < 0.5f ? 2 * t * t : 1 - (float) Math.pow(-2 * t + 2, 2) / 2; }

    /** Like an old notification LED, for about 5.6 s: 0 breathe, 1 blink, 2 chase (a light runs round), 3 dot, 4 shine. */
    void blink(int style) { blink(style, false); }

    /** short: 3.5 s, for the screen-off light, as Samsung turns that screen off again after about 4 s. */
    void blink(int style, boolean short_) {
        if (style == 4) { pulse(short_ ? 2 : 4, false); return; } // the new-message shine
        stopAnim();
        ledStyle = style;
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(short_ ? 3500 : 5600);
        anim.setInterpolator(new android.view.animation.LinearInterpolator());
        anim.addUpdateListener(a -> { ledT = (float) a.getAnimatedValue(); invalidate(); });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) { ledT = -1f; invalidate(); }
        });
        anim.start();
    }

    void stopAnim() {
        if (anim != null) { anim.cancel(); anim = null; }
        ledT = -1f;
        rippleT = -1f;
    }

    @Override
    protected void onDraw(Canvas c) {
        if (live == null && top == null) return;
        // a new message pops the ring and capsule like a spring (the iPhone island's feel): 0.6 s, settles at 1
        float pop = 1f;
        if (rippleT >= 0f && igniteMs > 0f && rippleT < 600f) {
            float x = rippleT / 600f;
            pop = 1f + 0.12f * (float) (Math.exp(-4 * x) * Math.sin(3 * Math.PI * x));
        }
        if (pop == 1f) { drawAll(c); return; }
        c.save();
        c.scale(pop, pop, cx, cy);
        drawAll(c);
        c.restore();
    }

    private void drawAll(Canvas c) {
        float rr = Math.round(holeR) + lw / 2 + extra; // half the stroke: at gap 0 the ring's inner edge touches the hole
        if (sides) drawCompact(c, rr);
        else box.setEmpty();

        // LED effect: four slow cycles; the ring stays solid, breathe and blink brighten it toward white
        float whiten = 0f, env = 0f;
        if (ledT >= 0f) {
            // envelope: fades in over the first 0.4 s and back into the plain ring over the last 0.8 s
            env = ledT < 0.07f ? easeInOut(ledT / 0.07f) : ledT > 0.86f ? 1f - easeInOut((ledT - 0.86f) / 0.14f) : 1f;
            float wave = 0.5f + 0.5f * (float) Math.cos(2 * Math.PI * 4 * ledT); // 1 at the start of each cycle
            float fx = 1f;
            if (ledStyle == 0) whiten = 0.55f * wave * env;
            else if (ledStyle == 1) {
                // a real LED's flash: quick to light, slow to fade, then plain
                float s = (ledT * 4) % 1f;
                fx = s < 0.12f ? easeInOut(s / 0.12f) : s < 0.4f ? 1f : s < 0.75f ? 1f - easeInOut((s - 0.4f) / 0.35f) : 0f;
                whiten = 0.75f * fx * env;
            }
        }
        // new message: Samsung's face-unlock timing; the ring stays solid, the streak's light rises and falls
        // rippleT: ms since the light started; first the ring lights up from the top, then the sweeps
        float shineEnv = 0f, shineF = 0f, ignite = 1f;
        if (rippleT >= 0f && rippleT < igniteMs) ignite = easeInOut(rippleT / igniteMs);
        else if (rippleT >= 0f) {
            shineF = ((rippleT - igniteMs) / sweepMs) % 1f * 61f; // Samsung's 61 frames: up in frames 0-9, gone by 53
            shineEnv = shineF < 9 ? SWELL.getInterpolation(shineF / 9f)
                    : shineF < 53 ? 1f - SINK.getInterpolation((shineF - 9f) / 44f) : 0f;
        }
        // capsule moved or resized: a growing one is tappable at once (the island covers that moment);
        // a shrinking one moves its tap window after the morph, as moving a window stalls ~20 ms and drops frames
        if (!box.equals(drawn)) {
            boolean grows = !box.isEmpty() && (drawn.isEmpty() || !drawn.contains(box));
            drawn.set(box);
            if (onBoxChanged != null) { removeCallbacks(onBoxChanged); postDelayed(onBoxChanged, grows ? 0 : 400); }
        }

        // glow: newest notification colour, or green while on a call
        int glowColor = 0;
        if (top != null) glowColor = top.color;
        else if (live != null && live.type == Hub.CALL) glowColor = live.color;
        if (glowColor != 0) {
            float outer = rr + (!box.isEmpty() ? lw / 2 : 10 * d); // with the capsule, keep the glow inside it
            if (glowColor != shaderColor || outer != shaderOuter || cx != shaderCx) {
                shaderColor = glowColor; shaderOuter = outer; shaderCx = cx;
                glow.setShader(new RadialGradient(cx, cy, outer,
                        new int[]{0x00000000, 0x00000000, glowColor | 0xFF000000, 0x00000000},
                        new float[]{0f, (rr - lw / 2) / outer, rr / outer, 1f}, Shader.TileMode.CLAMP));
            }
            glow.setAlpha(Math.min(255, (int) (210 * 0.55f * ignite)));
            c.drawCircle(cx, cy, outer, glow);
        }

        // ring: live progress, else full ring in the notification colour
        int ringColor = live != null ? live.color : top.color;
        float prog = live != null ? Hub.ringProgress(live) : -1f;
        ring.setColor(whiten > 0f ? blend(ringColor | 0xFF000000, 0xFFFFFFFF, whiten) : ringColor);
        if (prog >= 0f) {
            oval.set(cx - rr, cy - rr, cx + rr, cy + rr);
            c.drawCircle(cx, cy, rr, track);
            c.drawArc(oval, -90f, 360f * Math.max(0.02f, prog), false, ring);
        } else if (ignite < 1f) {
            oval.set(cx - rr, cy - rr, cx + rr, cy + rr);
            c.drawArc(oval, -90f, 360f * ignite, false, ring);
            // a bright white tip leads the line as it lights up
            double a = Math.toRadians(-90 + 360 * ignite);
            c.drawCircle(cx + rr * (float) Math.cos(a), cy + rr * (float) Math.sin(a), lw * 0.65f, nib);
        } else {
            c.drawCircle(cx, cy, rr, ring);
        }

        if (ledT >= 0f && ledStyle == 2) {
            // chase: a comet, bright head and a soft tail, four rounds, gently speeding up and slowing down
            if (ringColor != cometColor || cx != cometCx) {
                cometColor = ringColor; cometCx = cx;
                int hi = blend(ringColor | 0xFF000000, 0xFFFFFFFF, 0.6f), clear = hi & 0x00FFFFFF;
                comet.setStyle(Paint.Style.STROKE);
                comet.setStrokeCap(Paint.Cap.ROUND);
                comet.setStrokeWidth(ring.getStrokeWidth());
                comet.setShader(new android.graphics.SweepGradient(cx, cy,
                        new int[]{clear, hi, clear}, new float[]{0f, 110f / 360f, 1f}));
            }
            float head = -90f + 360f * 4 * easeInOut(ledT);
            comet.setAlpha((int) (255 * env));
            oval.set(cx - rr, cy - rr, cx + rr, cy + rr);
            c.save();
            c.rotate(head - 110f, cx, cy); // the gradient's bright end sits on the head
            c.drawArc(oval, 0f, 110f, false, comet);
            c.restore();
            // a white tip on the head, as when the ring lights up
            double a = Math.toRadians(head);
            nib.setAlpha((int) (255 * env));
            c.drawCircle(cx + rr * (float) Math.cos(a), cy + rr * (float) Math.sin(a), lw * 0.65f, nib);
            nib.setAlpha(255);
        } else if (ledT >= 0f && ledStyle == 3) {
            // dot: a small LED at the hole's upper right corner
            float wave = 0.5f + 0.5f * (float) Math.cos(2 * Math.PI * 4 * ledT);
            float off = (rr + 4 * d) * 0.7071f;
            ledDot.setColor(blend(ringColor | 0xFF000000, 0xFFFFFFFF, 0.3f)); // crisp, no glow
            ledDot.setAlpha((int) (255 * (0.15f + 0.85f * wave) * env));
            c.drawCircle(cx + off, cy - off, 3.5f * d, ledDot);
        }

        if (shineEnv > 0f) {
            // the streak runs on the solid ring: a brighter, near-white band with short soft ends, a little thicker
            float D = 2 * holeR;
            float u = SWEEP.getInterpolation(Math.min(shineF / 60f, 1f));
            // every other sweep runs back the way the last one came, to and fro
            if (((int) ((rippleT - igniteMs) / sweepMs)) % 2 == 1) u = 1f - u;
            float x = cx + D * (-1.07f + 2.11f * u);
            if (shineShader == null || shineColor != ringColor || shineD != D) {
                float h = 0.16f * D;
                int hi = blend(ringColor | 0xFF000000, 0xFFFFFFFF, 0.6f); // near-white
                shineShader = new android.graphics.LinearGradient(-1.2f * h, 0, 1.2f * h, 0,
                        new int[]{hi & 0x00FFFFFF, hi, hi, hi & 0x00FFFFFF},
                        new float[]{0f, 0.12f, 0.88f, 1f}, android.graphics.Shader.TileMode.CLAMP);
                shineColor = ringColor;
                shineD = D;
            }
            turn.setRotate(45);
            turn.postTranslate(x, cy);
            shineShader.setLocalMatrix(turn);
            shine.setShader(shineShader);
            shine.setAlpha((int) (255 * shineEnv));
            shine.setStyle(Paint.Style.STROKE);
            shine.setStrokeWidth(lw + 0.8f * d * shineEnv);
            // on a progress ring (timer, download) only the filled part lights up
            if (prog >= 0f) {
                oval.set(cx - rr, cy - rr, cx + rr, cy + rr);
                c.drawArc(oval, -90f, 360f * Math.max(0.02f, prog), false, shine);
            } else c.drawCircle(cx, cy, rr, shine);
        }

    }

    // capsule morph: it slides from its old shape to the new one instead of jumping
    private final RectF goal = new RectF(), from = new RectF(), shown = new RectF(), circle = new RectF();
    private float morph = 1f;
    private ValueAnimator morphAnim;
    private String shownId = "";
    private float contentFrom = 1f; // content alpha at the morph's start (fades in only for a new item)
    // ellipsize once per text change, not every frame
    private String lastText;
    private float lastAvail = -1;
    private CharSequence lastCut = "";
    private final Paint.FontMetrics fm = new Paint.FontMetrics();

    private void morphTo(RectF to, boolean newItem) {
        if (shown.isEmpty()) from.set(circle); else from.set(shown);
        goal.set(to);
        contentFrom = newItem ? 0f : 1f;
        if (morphAnim != null) morphAnim.cancel();
        morph = 0f;
        morphAnim = ValueAnimator.ofFloat(0f, 1f);
        morphAnim.setDuration(380);
        morphAnim.setInterpolator(new android.view.animation.OvershootInterpolator(0.9f)); // one soft bounce
        morphAnim.addUpdateListener(an -> { morph = (float) an.getAnimatedValue(); invalidate(); });
        morphAnim.start();
    }

    /**
     * iPhone-style compact island: a black capsule around the hole, the app's icon on the left,
     * the sender (or a live value such as 1:23 or 85%) on the right. Sized to what the status bar leaves free.
     */
    /** Read notifications keep a small capsule (app icons and count) instead of only the ring. */
    boolean keepSeen = true;

    private void drawCompact(Canvas c, float rr) {
        // as tall as the ring's outer edge: the capsule hugs the camera like the iPhone's island
        float h2 = rr + lw / 2, pad = 8 * d, iconS = 18 * d;
        circle.set(cx - h2, cy - h2, cx + h2, cy + h2);
        // read notifications: a small capsule with their apps and count while any are left,
        // or (switched off) just the ring, like the iPhone keeps them out of the island
        boolean seenMode = live == null && !notifNew && keepSeen;
        if (live == null && !notifNew && !keepSeen) {
            box.setEmpty();
            if (!goal.isEmpty()) { morphTo(circle, false); goal.setEmpty(); }
            if (!shown.isEmpty()) {
                // shrinking back into the ring
                float f = Math.min(1f, morph);
                shown.set(lerp(from.left, circle.left, f), circle.top, lerp(from.right, circle.right, f), circle.bottom);
                if (morph >= 1f) shown.setEmpty();
                else c.drawRoundRect(shown, h2, h2, pill);
            }
            return;
        }
        Drawable ic;
        String text, badge = "", id;
        int tint;
        if (live != null) {
            ic = live.icon != 0 ? symbol(live.icon, live.color) : icon(live.pkg);
            text = Hub.rightText(live);
            tint = live.color;
            id = "L" + live.type + live.key + live.label;
        } else if (seenMode) {
            ic = null; // no big icon and no name: only which apps, and how many
            tint = 0xFF9AA3AE;
            id = "S";
            text = String.valueOf(count);
        } else {
            // the sender's picture, like the iPhone's island; never on the lock screen (it tells who wrote)
            ic = !locked && top.photo != null ? photo(top) : null;
            if (ic == null) ic = icon(top.pkg);
            tint = top.color;
            id = "N" + top.key;
            if (locked) text = count > 1 ? count + " new" : "New";
            else text = top.title;
        }
        // other apps with notifications, newest first, once each (the shown app not again); only when unlocked
        others.clear();
        if (live == null && !locked)
            for (int k = Hub.items.size() - 1; k >= 0; k--) {
                String pk = Hub.items.get(k).pkg;
                if ((seenMode || !pk.equals(top.pkg)) && !others.contains(pk)) others.add(pk);
            }
        float minL = leftReserve + icons * 17 * d, maxR = width - rightReserve;

        float left = cx - h2, right = cx + h2;
        float iconX = cx - rr - pad - iconS;
        boolean showIcon = ic != null && iconX - pad >= minL;
        if (showIcon) left = iconX - pad;

        tp.setColor(seenMode ? tint : lighten(tint));
        // a new notification during a call or timer: its own small circle beside the capsule (iPhone's "minimal")
        // not beside a brief system flash: it is gone in 1.8 s, and its short text needs the room
        Drawable ni = live != null && live.type != Hub.SYSTEM && top != null && notifNew ? icon(top.pkg) : null;
        float br = h2 - 1 * d, bGap = 4 * d;
        float textX = cx + rr + pad;
        // left of the app icon: up to three small overlapping icons of other apps, as far as the status bar leaves room
        float miniEnd = showIcon ? iconX - 4 * d : cx - rr - 6 * d; // right edge of the nearest small icon
        int k = 0;
        if (showIcon || seenMode) while (k < Math.min(3, others.size()) && miniEnd - (miniS + k * miniStep) - pad >= minL) k++;
        if (k > 0) left = miniEnd - miniS - (k - 1) * miniStep - pad;
        // "+N": the notifications not already shown as an icon
        int rest = 0;
        if (live == null && !locked && !seenMode)
            for (Hub.Item i : Hub.items) if (i != top && !others.subList(0, k).contains(i.pkg)) rest++;
        badge = rest > 0 ? "+" + rest : "";
        float bw = badge.isEmpty() ? 0 : sub.measureText(badge) + 5 * d;
        float avail = Math.min(maxR - pad, textX + 100 * d) - textX - bw - (ni != null ? bGap + 2 * br : 0);
        if (!text.equals(lastText) || avail != lastAvail) {
            lastText = text;
            lastAvail = avail;
            lastCut = avail >= 16 * d ? TextUtils.ellipsize(text, tp, avail, TextUtils.TruncateAt.END) : "";
        }
        CharSequence t = lastCut;
        float textW = t.length() == 0 ? 0 : tp.measureText(t, 0, t.length());
        if (textW > 0) right = textX + textW + bw + pad + 2 * d;

        // new target shape: slide there; a different item also fades its content in
        box.set(left, cy - h2, right, cy + h2);
        if (!box.equals(goal)) {
            boolean newItem = !id.equals(shownId);
            shownId = id;
            morphTo(box, newItem);
        }
        float f = morph;
        // the bounce may pass the goal, but never into the status icons on either side
        float maxRight = Math.max(goal.right, maxR + pad - (ni != null ? bGap + 2 * br : 0));
        shown.set(Math.max(lerp(from.left, goal.left, f), Math.min(goal.left, minL)), goal.top,
                Math.min(lerp(from.right, goal.right, f), maxRight), goal.bottom);
        c.drawRoundRect(shown, h2, h2, pill);

        float ca = contentFrom + (1f - contentFrom) * Math.max(0f, Math.min(1f, (morph - 0.35f) / 0.65f));
        int alpha = (int) (255 * ca);
        c.save();
        c.clipRect(shown);
        tp.getFontMetrics(fm);
        float y = cy - (fm.ascent + fm.descent) / 2f;
        // farthest first, so the newest app's small icon sits on top, next to the big one
        for (int j = k - 1; j >= 0; j--) {
            android.graphics.Bitmap m = mini(others.get(j));
            float mx = miniEnd - miniS / 2f - j * miniStep;
            c.drawCircle(mx, cy, miniS / 2f + 1.5f * d, pill); // black ring, so overlapping icons stay apart
            if (m != null) { miniP.setAlpha(alpha); c.drawBitmap(m, mx - miniS / 2f, cy - miniS / 2f, miniP); }
        }
        if (showIcon) {
            ic.setAlpha(alpha);
            ic.setBounds((int) iconX, (int) (cy - iconS / 2), (int) (iconX + iconS), (int) (cy + iconS / 2));
            ic.draw(c);
        }
        if (textW > 0) {
            tp.setAlpha(alpha);
            c.drawText(t, 0, t.length(), textX, y, tp);
            if (bw > 0) { sub.setAlpha(alpha); c.drawText(badge, textX + textW + 5 * d, y, sub); }
        }
        c.restore();

        float bx = shown.right + bGap + br;
        if (ni != null && box.right + bGap + 2 * br <= maxR + pad) {
            pill.setAlpha(alpha);
            c.drawCircle(bx, cy, br, pill);
            pill.setAlpha(255);
            ni.setAlpha(alpha);
            ni.setBounds((int) (bx - iconS / 2), (int) (cy - iconS / 2), (int) (bx + iconS / 2), (int) (cy + iconS / 2));
            ni.draw(c);
            box.right = box.right + bGap + 2 * br; // the tap window covers the circle too
        }
    }

    private static float lerp(float a, float b, float f) { return a + (b - a) * f; }

    /** Shared with the island; both set bounds and alpha right before they draw it. */
    Drawable icon(String pkg) {
        if (pkg == null) return null;
        if (!iconCache.containsKey(pkg)) {
            Drawable i = null;
            try { i = getContext().getPackageManager().getApplicationIcon(pkg).mutate(); } catch (Exception ignored) {}
            iconCache.put(pkg, i);
        }
        return iconCache.get(pkg);
    }

    /** A filled system symbol in one colour, like Apple's SF Symbols in the island. */
    private Drawable symbol(int res, int color) {
        Drawable s = symbols.get(res);
        if (s == null) { s = getContext().getDrawable(res).mutate(); symbols.put(res, s); }
        s.setTint(color);
        return s;
    }

    /** Called on screen-off, so an app's updated icon shows up the next time. */
    void clearIcons() { iconCache.clear(); minis.clear(); photos.clear(); }

    private final Map<String, Drawable> photos = new HashMap<>();

    private final java.util.Set<String> loading = new java.util.HashSet<>();
    /** Runs when a photo read in the background is ready (the island may be showing without it). */
    Runnable onPhotoLoaded;

    /** A chat's picture as a round drawable, made once per notification; null if none (or still loading). */
    Drawable photo(Hub.Item it) {
        if (photos.containsKey(it.key)) return photos.get(it.key);
        int type = it.photo.getType();
        if (type == android.graphics.drawable.Icon.TYPE_URI || type == android.graphics.drawable.Icon.TYPE_URI_ADAPTIVE_BITMAP) {
            // a picture behind a file address: read it off the main thread; the app icon shows meanwhile
            if (loading.add(it.key)) {
                String key = it.key;
                it.photo.loadDrawableAsync(getContext(), d -> {
                    loading.remove(key);
                    photos.put(key, round(d));
                    invalidate();
                    if (onPhotoLoaded != null) onPhotoLoaded.run();
                }, getHandler() != null ? getHandler() : new android.os.Handler(android.os.Looper.getMainLooper()));
            }
            return null;
        }
        Drawable out = null;
        try { out = round(it.photo.loadDrawable(getContext())); } catch (Exception ignored) {}
        photos.put(it.key, out);
        return out;
    }

    private Drawable round(Drawable src) {
        Drawable out = null;
        try {
            if (src != null) {
                int s = Math.round(44 * d);
                android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(s, s, android.graphics.Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bm);
                android.graphics.Path circle = new android.graphics.Path();
                circle.addCircle(s / 2f, s / 2f, s / 2f, android.graphics.Path.Direction.CW);
                c.clipPath(circle);
                src.setBounds(0, 0, s, s);
                src.draw(c);
                out = new android.graphics.drawable.BitmapDrawable(getResources(), bm);
            }
        } catch (Exception ignored) {}
        return out;
    }

    // small round app icons after the name
    private final java.util.List<String> others = new java.util.ArrayList<>();
    private final Map<String, android.graphics.Bitmap> minis = new HashMap<>();
    private final Paint miniP = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final float miniS = 16 * getResources().getDisplayMetrics().density, miniStep = 10 * getResources().getDisplayMetrics().density;

    /** The app's icon drawn once into a small circle. */
    private android.graphics.Bitmap mini(String pkg) {
        if (minis.containsKey(pkg)) return minis.get(pkg);
        android.graphics.Bitmap bm = null;
        Drawable dr = icon(pkg);
        if (dr != null) {
            int s = Math.round(miniS);
            bm = android.graphics.Bitmap.createBitmap(s, s, android.graphics.Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bm);
            android.graphics.Path circle = new android.graphics.Path();
            circle.addCircle(s / 2f, s / 2f, s / 2f, android.graphics.Path.Direction.CW);
            c.clipPath(circle);
            android.graphics.Rect old = dr.copyBounds();
            dr.setAlpha(255);
            dr.setBounds(0, 0, s, s);
            dr.draw(c);
            dr.setBounds(old); // shared: the capsule and the island set their own bounds before drawing
        }
        minis.put(pkg, bm);
        return bm;
    }

    /** Capsule text is drawn a bit lighter than the app colour so it reads on black. */
    static int lighten(int c) { return blend(c, 0xFFFFFFFF, 0.25f); }
}
