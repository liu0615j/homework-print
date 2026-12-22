package com.liu0615j.homeworkprint;

/** Manual drag placement for whole-page units (slides / PDF pages / images).
 *  A placement rect is {x, y, w, h} as fractions of the A4 page (0..1),
 *  so the same rect drives preview, print and PDF at any resolution.
 *  Pure Java, no Android types, so it is desktop-testable. */
public final class DragLayout {
    private DragLayout() {}

    /** Smallest block width, as a fraction of page width. */
    public static final double MIN_W = 0.06;

    /** Clamp a rect fully inside the page. Size is capped at the page,
     *  position shifted back in; never returns a rect outside 0..1. */
    public static double[] clamp(double[] r) {
        double w = Math.max(MIN_W, Math.min(1.0, r[2]));
        double h = Math.max(0.01, Math.min(1.0, r[3]));
        double x = Math.max(0.0, Math.min(1.0 - w, r[0]));
        double y = Math.max(0.0, Math.min(1.0 - h, r[1]));
        return new double[]{x, y, w, h};
    }

    /** Move a rect by (dx, dy) page fractions, clamped inside the page. */
    public static double[] move(double[] r, double dx, double dy) {
        return clamp(new double[]{r[0] + dx, r[1] + dy, r[2], r[3]});
    }

    /** Scale a rect about its centre by factor, keeping aspect ratio.
     *  Growth stops at the page edge / page size; shrink stops at MIN_W. */
    public static double[] scale(double[] r, double factor) {
        if (factor <= 0) return clamp(r.clone());
        double aspect = r[3] / Math.max(1e-9, r[2]); // h / w, preserved
        double w = r[2] * factor;
        w = Math.max(MIN_W, Math.min(1.0, w));
        double h = w * aspect;
        if (h > 1.0) { h = 1.0; w = h / aspect; }
        double cx = r[0] + r[2] / 2, cy = r[1] + r[3] / 2;
        return clamp(new double[]{cx - w / 2, cy - h / 2, w, h});
    }

    /** Index of the topmost rect containing point (px, py) in page
     *  fractions, or -1. Later rects are drawn on top. */
    public static int hit(double[][] rects, double px, double py) {
        if (rects == null) return -1;
        for (int i = rects.length - 1; i >= 0; i--) {
            double[] r = rects[i];
            if (r == null) continue;
            if (px >= r[0] && px <= r[0] + r[2]
                    && py >= r[1] && py <= r[1] + r[3]) return i;
        }
        return -1;
    }

    /** Fit content of the given aspect (w/h) inside a rect, centred.
     *  Returns the fitted rect in the same units as the input rect. */
    public static double[] fitInside(double[] rect, double aspect) {
        if (aspect <= 0) return rect.clone();
        double w = Math.min(rect[2], rect[3] * aspect);
        double h = w / aspect;
        return new double[]{rect[0] + (rect[2] - w) / 2,
                rect[1] + (rect[3] - h) / 2, w, h};
    }

    /** Convert a page-fraction rect to pixels on a page of pageW x pageH
     *  (preview bitmap, print bitmap and PDF points all use this). */
    public static double[] toPixels(double[] r, double pageW, double pageH) {
        return new double[]{r[0] * pageW, r[1] * pageH,
                r[2] * pageW, r[3] * pageH};
    }

    public static double[][] copy(double[][] rects) {
        if (rects == null) return null;
        double[][] out = new double[rects.length][];
        for (int i = 0; i < rects.length; i++)
            out[i] = rects[i] == null ? null : rects[i].clone();
        return out;
    }
}
