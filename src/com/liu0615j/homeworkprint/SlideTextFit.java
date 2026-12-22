package com.liu0615j.homeworkprint;

import java.util.List;

/** PPTX slide text sizing for the font-size levels. Pure logic.
 *
 *  Normal level: PowerPoint-style auto-fit — shrink text until it fits
 *  its box height, never grow past the authored size.
 *
 *  Bigger levels （大/特大） grow the glyphs ONLY inside the original
 *  text box: the fit rectangle always equals the authored box, so
 *  drawn text can never reach neighbouring pictures, lines, pale
 *  shapes or text that sit outside the box. (v2.9 expanded the text
 *  area into the "free" space around the box; its free-rectangle
 *  ignored small pictures / lines / pale shapes, so tai's real-device
 *  2x8 大 preview still overlapped. That expansion is gone.)
 *  Growth room comes only from inside the box:
 *   1. whatever height the box itself had spare,
 *   2. tighter leading (line-height floor 1.45 -> ~1.22/1.12, still
 *      normal single-spacing for CJK print) and paragraph spacing,
 *   3. smaller effective insets (text may use more of its own box).
 *  The multiplier is binary-searched so the estimated text height
 *  fits the box height minus the effective insets and every wrapped
 *  line fits the box width minus the effective insets. A box packed
 *  tight grows only a little (or not at all); a box with spare height
 *  grows up to the full level. A box already overlapping another
 *  text box renders exactly as at normal level, so an existing
 *  overlap never gets worse. The effective insets are carried on
 *  the Fit and the renderers draw with exactly those insets, so the
 *  fitted estimate and the drawn text use the same geometry. */
public final class SlideTextFit {
    private SlideTextFit() {}

    public static final class Fit {
        public double pxPerPt;   // draw size factor
        public double x, y, w, h; // text area in px == original box
        public double inL, inT, inR, inB; // effective insets in px
        public double leading;   // line-height floor factor
        public double mult;      // pxPerPt / normal pxPerPt
        public double estH;      // estimated text height at pxPerPt
        public double allowedH;  // height budget estH was fitted into
    }

    public static DocModel.Para scalePara(DocModel.Para p, double fontScale) {
        if (fontScale == 1.0) return p;
        DocModel.Para out = new DocModel.Para();
        out.align = p.align;
        out.lineSpacing = p.lineSpacing;
        out.spaceAfterPt = p.spaceAfterPt;
        out.spaceBeforePt = p.spaceBeforePt;
        for (DocModel.Run r : p.runs) {
            DocModel.Run nr = new DocModel.Run(r.text, r.sizePt * fontScale, r.bold, r.color);
            nr.underline = r.underline;
            out.runs.add(nr);
        }
        return out;
    }

    public static double lineHeight(DocModel.Para p, double sizePt,
                                    double pxPerPt, double leading) {
        double spacing = p.lineSpacing;
        if (leading < 1.45) {
            // bigger levels also tighten authored line spacing toward
            // the tighter floor instead of only lowering the floor
            spacing = Math.max(leading, spacing * leading / 1.45);
        } else {
            spacing = Math.max(spacing, leading);
        }
        return sizePt * pxPerPt * spacing;
    }

    /** Estimated wrapped text height. inL/inR are the effective
     *  horizontal insets in px — the same ones the renderer draws
     *  with, so estimate and drawing wrap identically. */
    public static double estimateHeight(PptxParser.Elem e, double wPx,
                                        double pxPerPt, double leading,
                                        double inL, double inR) {
        double textW = Math.max(10, wPx - inL - inR);
        double total = 0;
        for (DocModel.Para p : e.paras) {
            List<DocModel.Line> lines =
                    DocModel.wrap(scalePara(p, e.fontScale), textW, pxPerPt);
            for (DocModel.Line l : lines)
                total += lineHeight(p, l.sizePt, pxPerPt, leading);
            total += p.spaceAfterPt * pxPerPt * spaceAfterScale(leading);
        }
        return total;
    }

    /** Widest wrapped line at this size; a single glyph wider than
     *  the inner width shows up here as width > textW. */
    static double maxLineWidth(PptxParser.Elem e, double wPx,
                               double pxPerPt, double inL, double inR) {
        double textW = Math.max(10, wPx - inL - inR);
        double widest = 0;
        for (DocModel.Para p : e.paras) {
            List<DocModel.Line> lines =
                    DocModel.wrap(scalePara(p, e.fontScale), textW, pxPerPt);
            for (DocModel.Line l : lines) widest = Math.max(widest, l.width);
        }
        return widest;
    }

    /** Normal-level size: authored size shrunk until it fits the box. */
    public static double basePxPerPt(PptxParser.Elem e, double wPx, double hPx, double k) {
        double authored = 12700 * k;
        double inL = e.insetL * k, inR = e.insetR * k;
        if (estimateHeight(e, wPx, authored, 1.45, inL, inR) <= hPx) return authored;
        double lo = 0.02, hi = 1.0; // multiplier on authored size
        for (int i = 0; i < 28; i++) {
            double mid = (lo + hi) / 2;
            if (estimateHeight(e, wPx, authored * mid, 1.45, inL, inR) <= hPx) lo = mid;
            else hi = mid;
        }
        return authored * lo;
    }

    public static double leadingFor(double level) {
        if (level <= 1.0) return 1.45;
        // authored slide line spacing is ~1.18; 1.12 floor still
        // leaves a visible gap between CJK glyph rows
        return Math.max(1.12, 1.45 / Math.sqrt(level));
    }

    /** Paragraph space-after tightens with the leading at bigger
     *  levels. Renderers must apply the same scale when drawing. */
    public static double spaceAfterScale(double leading) {
        return leading < 1.45 ? leading / 1.45 : 1.0;
    }

    private static boolean hasText(PptxParser.Elem a) {
        if (a.paras == null || a.hideText) return false;
        for (DocModel.Para p : a.paras)
            if (p.plainText().trim().length() >= 1) return true;
        return false;
    }

    /** Fit elem idx's text at the given font level. x/y/w/h are the
     *  elem box in px, k converts EMU to px. The returned fit
     *  rectangle always equals x/y/w/h — text never leaves its box. */
    public static Fit fit(PptxParser.Slide slide, int idx,
                          double slideW, double slideH,
                          double x, double y, double w, double h,
                          double k, double level) {
        PptxParser.Elem e = slide.elems.get(idx);
        Fit f = new Fit();
        double base = basePxPerPt(e, w, h, k);
        f.x = x; f.y = y; f.w = w; f.h = h;
        f.leading = leadingFor(level);
        // boxes already overlapping another text box at normal level
        // (animation stacks that could not be deduped, labels inside
        // a bigger box) do not grow at all and keep authored insets,
        // so bigger levels never make an existing overlap worse
        boolean overlapped = false;
        if (level > 1.0) {
            for (int j = 0; j < slide.elems.size() && !overlapped; j++) {
                if (j == idx) continue;
                PptxParser.Elem a = slide.elems.get(j);
                if (!hasText(a) || a.imagePath != null) continue;
                double ox = Math.min(e.x + e.w, a.x + a.w) - Math.max(e.x, a.x);
                double oy = Math.min(e.y + e.h, a.y + a.h) - Math.max(e.y, a.y);
                if (ox > 0 && oy > 0
                        && ox * oy > 0.1 * Math.min(e.w * e.h, a.w * a.h))
                    overlapped = true;
            }
        }
        // overlapped boxes render exactly as at normal level (same
        // size, leading and insets): tightening leading alone would
        // shift line positions onto the shapes they already overlap
        if (overlapped) f.leading = 1.45;
        // effective insets: authored at normal/small (and for
        // overlapped boxes), shrunk at bigger levels so text may
        // use more of its own box
        double insetScale = level > 1.0 && !overlapped ? 0.3 : 1.0;
        f.inL = e.insetL * k * insetScale;
        f.inT = e.insetT * k * insetScale;
        f.inR = e.insetR * k * insetScale;
        f.inB = e.insetB * k * insetScale;
        // never let insets eat the whole box
        double maxInX = Math.max(0, w * 0.45), maxInY = Math.max(0, h * 0.45);
        if (f.inL + f.inR > maxInX && f.inL + f.inR > 0) {
            double s = maxInX / (f.inL + f.inR); f.inL *= s; f.inR *= s;
        }
        if (f.inT + f.inB > maxInY && f.inT + f.inB > 0) {
            double s = maxInY / (f.inT + f.inB); f.inT *= s; f.inB *= s;
        }
        // grown boxes fit inside box minus effective insets;
        // overlapped boxes keep the normal-level budget (box height)
        // so they render identically to normal, neither growing nor
        // shrinking
        f.allowedH = overlapped || level <= 1.0
                ? h : Math.max(1, h - f.inT - f.inB);
        if (level <= 1.0) {
            f.pxPerPt = base * level;
            f.mult = level;
            f.estH = estimateHeight(e, w, f.pxPerPt, f.leading, f.inL, f.inR);
            return f;
        }
        double cap = overlapped ? 1.0 : level;
        double textW = Math.max(10, w - f.inL - f.inR);
        // largest multiplier up to the cap whose text fits inside
        // the box (height budget and line width); the search floor
        // is below 1 so a box packed to the brim still fits its
        // budget instead of spilling
        double lo = 0.5, hi = cap;
        if (fitsInside(e, w, base * hi, f, textW)) {
            lo = hi;
        } else {
            for (int i = 0; i < 28; i++) {
                double mid = (lo + hi) / 2;
                if (fitsInside(e, w, base * mid, f, textW)) lo = mid;
                else hi = mid;
            }
        }
        f.mult = lo;
        f.pxPerPt = base * lo;
        f.estH = estimateHeight(e, w, f.pxPerPt, f.leading, f.inL, f.inR);
        return f;
    }

    private static boolean fitsInside(PptxParser.Elem e, double w,
                                      double pxPerPt, Fit f, double textW) {
        return estimateHeight(e, w, pxPerPt, f.leading, f.inL, f.inR) <= f.allowedH
                && maxLineWidth(e, w, pxPerPt, f.inL, f.inR) <= textW + 0.5;
    }
}
