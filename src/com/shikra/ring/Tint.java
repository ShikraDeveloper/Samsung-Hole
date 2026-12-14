package com.shikra.ring;

/**
 * The main colour of an app icon, for apps that give their notifications no colour (as Holey Light does).
 * Plain Java with a self-check CI runs (javac Tint.java && java com.shikra.ring.Tint).
 */
final class Tint {
    private Tint() {}

    /**
     * The average of the most common colourful hue among the pixels (ARGB), weighted by how colourful each is;
     * 0 if the icon is all grey, white, black or see-through (then the ring keeps its default blue).
     */
    static int dominant(int[] px) {
        float[] w = new float[12], r = new float[12], g = new float[12], b = new float[12];
        float[] hsv = new float[3];
        for (int p : px) {
            if ((p >>> 24) < 200) continue;
            int R = (p >> 16) & 255, G = (p >> 8) & 255, B = p & 255;
            hsv(R, G, B, hsv);
            if (hsv[1] < 0.35f || hsv[2] < 0.3f) continue; // greys, whites and dark pixels
            int k = (int) (hsv[0] / 30f) % 12;
            float wt = hsv[1] * hsv[2];
            w[k] += wt; r[k] += R * wt; g[k] += G * wt; b[k] += B * wt;
        }
        int best = -1;
        for (int k = 0; k < 12; k++) if (w[k] > 0 && (best < 0 || w[k] > w[best])) best = k;
        if (best < 0) return 0;
        return 0xFF000000 | Math.round(r[best] / w[best]) << 16 | Math.round(g[best] / w[best]) << 8
                | Math.round(b[best] / w[best]);
    }

    /** Hue 0-360, saturation and value 0-1 (android.graphics.Color.RGBToHSV, without Android). */
    private static void hsv(int r, int g, int b, float[] out) {
        int max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b)), d = max - min;
        float h = 0;
        if (d > 0) {
            if (max == r) h = 60f * (((g - b) / (float) d) % 6);
            else if (max == g) h = 60f * ((b - r) / (float) d + 2);
            else h = 60f * ((r - g) / (float) d + 4);
        }
        out[0] = h < 0 ? h + 360 : h;
        out[1] = max == 0 ? 0 : d / (float) max;
        out[2] = max / 255f;
    }

    public static void main(String[] args) {
        int orange = 0xFFF85606, white = 0xFFFFFFFF, clear = 0x00F85606, grey = 0xFF808080, green = 0xFF22C55E;
        check(dominant(new int[]{white, white, grey, 0xFF000000, clear}) == 0, "only grey, white, black, clear");
        check(dominant(new int[]{orange, orange, white, white, white, green}) == orange, "orange on a white icon");
        check(dominant(new int[]{green, green, green, orange}) == green, "the most common hue wins");
        check(dominant(new int[]{}) == 0, "empty");
        System.out.println("Tint: all checks passed");
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError("Tint: wrong for " + what);
    }
}
