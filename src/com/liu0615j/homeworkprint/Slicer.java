package com.liu0615j.homeworkprint;

import java.util.ArrayList;
import java.util.List;

/** Pure slicing logic: long homework image -> A4 pages. No Android deps. */
public final class Slicer {
    public static final int PAGE_W = 1240;   // layout units: A4 @150dpi
    public static final int PAGE_H = 1754;
    public static final int PRINT_DPI = 300;
    public static final int PRINT_W = 2480;  // A4 @300dpi, print/PDF render
    public static final int PRINT_H = 3508;
    public static final int HEADER_H = 64;

    private Slicer() {}

    /** Source-image height that fits on one A4 page. */
    public static double pageSrcHeight(int imgW, double scale, int margin, boolean hasHeader) {
        int contentW = PAGE_W - margin * 2;
        int contentH = PAGE_H - margin * 2 - (hasHeader ? HEADER_H : 0);
        return contentH / (contentW / (double) imgW) / scale;
    }

    /**
     * Slice into [y0,y1) ranges.
     * ink: per-row darkness, length may differ from imgH (downscaled analysis);
     *      may be null (then cuts are purely geometric).
     * overlap: 0..0.10 fraction of a page repeated on the next page.
     */
    public static List<int[]> slice(int imgW, int imgH, float[] ink,
                                    double scale, int margin, double overlap,
                                    boolean hasHeader) {
        List<int[]> pages = new ArrayList<>();
        if (imgW <= 0 || imgH <= 0) return pages;
        double pageH = pageSrcHeight(imgW, scale, margin, hasHeader);
        if (pageH < 10) pageH = 10;
        double y = 0;
        int guard = 0;
        while (y < imgH - 4 && guard++ < 300) {
            // Remaining height within 1.25 pages: put it all on one page
            // (drawn slightly shrunk via fitScale) instead of cutting off a
            // mostly-empty last page or slicing through a question near the end.
            if (imgH - y <= pageH * 1.25) {
                pages.add(new int[]{(int) Math.round(y), imgH});
                break;
            }
            double end = Math.min(imgH, y + pageH);
            // Only overlap when the cut is dirty; a clean cut in a blank band
            // starts the next page right at the cut, otherwise the repeated
            // strip shows as a leftover sliver at the page top.
            boolean dirty = true;
            if (end < imgH && ink != null && ink.length > 0) {
                Cut cut = smartCut(imgH, ink, end, pageH);
                end = cut.y;
                dirty = !cut.clean;
            }
            if (end <= y + 10) { end = Math.min(imgH, y + pageH); dirty = true; }
            pages.add(new int[]{(int) Math.round(y), (int) Math.round(end)});
            if (end >= imgH) break;
            y = dirty ? Math.max(y + 10, end - pageH * overlap) : end;
        }
        if (pages.isEmpty()) pages.add(new int[]{0, imgH});
        return pages;
    }

    /** Rows at or below this ink count as blank. */
    static double blankThreshold(float[] ink) {
        float max = 0;
        for (float v : ink) if (v > max) max = v;
        return Math.max(10.0, max * 0.02);
    }

    /** Scale factor to fit a drawn slice inside the content box (never overflow). */
    public static double fitScale(double drawW, double drawH, double contentW, double contentH) {
        double s = 1.0;
        if (drawW > contentW) s = Math.min(s, contentW / drawW);
        if (drawH > contentH) s = Math.min(s, contentH / drawH);
        return s;
    }

    static final class Cut {
        final double y;
        final boolean clean; // true only when cut inside a real blank band
        Cut(double y, boolean clean) { this.y = y; this.clean = clean; }
    }

    /**
     * Move the cut into a blank band near the target so questions are not split.
     * A single blankest row is not enough: the inside of a question box can
     * contain blank rows too, and cutting there splits the question (seen in
     * the web version: half a box at the page bottom, only its bottom border
     * left as a sliver on the next page). So first look for a whole blank
     * band (consecutive near-zero-ink rows, e.g. the gap between questions;
     * measured ~16-17 analysis rows on the boxed test image) whose centre is
     * closest to the target inside the search window (16% of a page above,
     * 4% below), and cut at its centre. Only bands lying fully inside the
     * window count: a band truncated by the window edge has a biased centre
     * and cutting there can slice through the next question's top border
     * (last dirty cut in the web retest). Only when no such band exists fall
     * back to the blankest single row, marked dirty so the caller overlaps
     * the next page and the split question repeats in full.
     */
    static Cut smartCut(int imgH, float[] ink, double targetY, double pageH) {
        double ratio = ink.length / (double) imgH;
        int lo = Math.max(0, (int) Math.floor((targetY - pageH * 0.16) * ratio));
        int hi = Math.min(ink.length - 1, (int) Math.ceil((targetY + pageH * 0.04) * ratio));
        double target = targetY * ratio;
        double blankTh = blankThreshold(ink);
        // A real inter-question gap is a band, not a stray blank row inside a
        // box; require a minimum width scaled to the analysis resolution.
        int minBand = Math.max(3, (int) Math.ceil(pageH * ratio * 0.015));
        double bestCenter = -1, bestDist = Double.MAX_VALUE;
        int bandStart = -1;
        for (int yy = 0; yy <= ink.length; yy++) {
            boolean blank = yy < ink.length && ink[yy] <= blankTh;
            if (blank && bandStart < 0) bandStart = yy;
            if (!blank && bandStart >= 0) {
                int width = yy - bandStart;
                double center = (bandStart + yy - 1) / 2.0;
                // Fully inside the window, not touching either edge: a band
                // cut off by the window would give a biased centre.
                boolean fullyInside = bandStart > lo && (yy - 1) < hi;
                if (width >= minBand && fullyInside) {
                    double dist = Math.abs(center - target);
                    if (dist < bestDist) { bestDist = dist; bestCenter = center; }
                }
                bandStart = -1;
            }
        }
        if (bestCenter >= 0) return new Cut(bestCenter / ratio, true);
        int best = (int) Math.round(target);
        if (best < lo) best = lo;
        if (best > hi) best = hi;
        double bestVal = Double.MAX_VALUE;
        for (int yy = lo; yy <= hi; yy++) {
            double v = 0;
            for (int k = -2; k <= 2; k++) {
                int i = yy + k;
                if (i >= 0 && i < ink.length) v += ink[i];
            }
            if (v < bestVal) { bestVal = v; best = yy; }
        }
        return new Cut(best / ratio, false);
    }
}
