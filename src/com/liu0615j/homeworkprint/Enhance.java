package com.liu0615j.homeworkprint;

/** Print clarity colour maths. Pure Java, no Android deps.
 *
 *  tai's Pantum print came out faint: light-coloured text/lines at 150dpi
 *  wash out on paper. For print/PDF rendering (not the on-screen preview)
 *  text and line colours are darkened so they survive paper, while white
 *  text (e.g. a cover title on a dark board) and fill/background colours
 *  are left alone in colour mode. In black/white mode everything goes
 *  grey, text/lines darkened harder and fills contrast-stretched. */
public final class Enhance {
    private Enhance() {}

    /** Perceived luminance 0..255. */
    public static double luminance(int argb) {
        int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
        return 0.299 * r + 0.587 * g + 0.114 * b;
    }

    private static int clamp(double v) {
        return v < 0 ? 0 : v > 255 ? 255 : (int) Math.round(v);
    }

    /**
     * Colour to actually draw with.
     * bw: black/white mode. enhance: print/PDF render (preview passes false).
     * textOrLine: text and strokes get darkened; fills/backgrounds do not
     * (colour mode) so the page still looks like the original.
     */
    public static int printColor(int argb, boolean bw, boolean enhance,
                                 boolean textOrLine) {
        int a = argb & 0xFF000000;
        int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
        if (bw) {
            double v = luminance(argb);
            if (enhance) {
                // Text/lines: pull every grey down so pale print reads.
                // Fills: contrast around a high pivot, pale stays pale,
                // dark boards get darker (white text on them pops more).
                v = textOrLine ? v * 0.78 - 8 : (v - 160) * 1.25 + 160;
            }
            int grey = clamp(v);
            return a | (grey << 16) | (grey << 8) | grey;
        }
        if (!enhance || !textOrLine) return argb;
        double lum = luminance(argb);
        if (lum > 235) return argb; // white text on a dark board: keep white
        double f = lum > 200 ? 0.62
                : lum > 160 ? 0.72
                : lum > 110 ? 0.82
                : lum > 60 ? 0.90 : 0.95;
        return a | (clamp(r * f) << 16) | (clamp(g * f) << 8) | clamp(b * f);
    }
}
