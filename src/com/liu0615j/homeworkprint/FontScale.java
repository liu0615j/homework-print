package com.liu0615j.homeworkprint;

/** Font-size levels （小/正常/大/特大） and how a level scales each format.
 *  Pure logic, no Android deps, so desktop tests cover it.
 *
 *  Levels are wide apart (0.7 / 1.0 / 1.4 / 1.9) so every step is
 *  obvious at a glance on paper; the old 0.85/1.2/1.45 steps were
 *  hard to tell apart even where they worked.
 *
 *  How the level takes effect per format (wired in MainActivity/Renderer):
 *  - Long image: Slicer already cuts shorter slices at bigger levels
 *    (slice height ~ 1/level, slice aspect ~ level). sliceRect then
 *    draws the slice at exactly level x the normal text width: in a
 *    page-size cell that means wider than the cell, sides cropped by
 *    the cell clip, height still filling the cell; in a small grid
 *    cell the taller/narrower slice aspect does the scaling. The old
 *    draw maths multiplied by the level and then fit-clamped back
 *    into the cell, which cancelled the level exactly (text width
 *    ratio 1.000 at 大/特大 on a 1x1 sheet) — user reported
 *    「字体调整无效」.
 *  - PPTX: slide text grows toward size x level but is fitted
 *    strictly inside its original box (SlideTextFit: spare box
 *    height + tighter leading + smaller effective insets), so
 *    bigger levels never spill onto neighbouring content. Applying
 *    the full level unconditionally (v2.8) overlapped into a pile,
 *    and expanding into the space around the box (v2.9) still
 *    overlapped pictures/lines that space actually contained.
 *    In-box growth alone is only ~1.11x/1.13x on a packed deck —
 *    tai: 「字体大小变化不明显」「放一页字就大」. So for slides
 *    the level also drives how many slides share a sheet
 *    (slideGridFor): 大 = 1列x3行 (whole slide ~1.7x wider than
 *    2列x4行）, 特大 = 1列x1行 (one slide per sheet, ~2x wider).
 *    Fewer slides per sheet is the only way the glyphs get
 *    obviously bigger without overlap; it costs more paper.
 *    Tapping 左右/上下 afterwards overrides the font grid.
 *  - DOCX/XLSX/TXT: flow layout paginates and draws at size x level.
 *  - PDF / single photo: the page content is zoomed by the level about
 *    the cell centre and clipped to the cell (contentRect). */
public final class FontScale {
    public static final String[] LABELS = {"小", "正常", "大", "特大"};
    public static final double[] LEVELS = {0.7, 1.0, 1.4, 1.9};
    public static final int NORMAL = 1;

    private FontScale() {}

    public static int clampIndex(int idx) {
        return Math.max(0, Math.min(LEVELS.length - 1, idx));
    }

    public static double scaleFor(int idx) {
        return LEVELS[clampIndex(idx)];
    }

    public static String labelFor(int idx) {
        return LABELS[clampIndex(idx)];
    }

    /** Slides-per-sheet grid {cols, rows} for a font level, used for
     *  PPTX when the user picks a font size: 小 2x6 (12/sheet, glyphs
     *  0.7x in-box), 正常 2x4 (8/sheet), 大 1x3 (3/sheet, whole slide
     *  ~1.7x wider than 2x4), 特大 1x1 (one slide per sheet, ~2x
     *  wider). Reducing rows alone never enlarges a slide — its width
     *  is capped by the column width — so bigger levels must drop to
     *  one column. */
    /** Whether picking a font size may drive the slide grid. Only
     *  when the user has not manually chosen columns/rows (0 = 自动）:
     *  tai picked 2列 then 大 and it jumped to 1列 on its own —
     *  a manual grid must win over the font-size grid. */
    public static boolean shouldUseSlideGrid(boolean hasPptx,
                                             int selCols, int selRows) {
        return hasPptx && selCols == 0 && selRows == 0;
    }

    public static int[] slideGridFor(int idx) {
        switch (clampIndex(idx)) {
            case 0: return new int[]{2, 6};
            case 2: return new int[]{1, 3};
            case 3: return new int[]{1, 1};
            default: return new int[]{2, 4};
        }
    }

    /** Rect for content of the given aspect fitted into a cell, then
     *  scaled about the cell centre by the font level. Level > 1 zooms
     *  in (caller clips to the cell); level < 1 shrinks with margin.
     *  Returns {x, y, w, h} in the same units as the cell. */
    public static double[] contentRect(double cx, double cy, double cw, double ch,
                                       double aspect, double level) {
        double[] f = DragLayout.fitInside(new double[]{cx, cy, cw, ch}, aspect);
        if (level == 1.0) return f;
        double mx = f[0] + f[2] / 2, my = f[1] + f[3] / 2;
        double w = f[2] * level, h = f[3] * level;
        return new double[]{mx - w / 2, my - h / 2, w, h};
    }

    /** Rect for one long-image slice in a cell. The slice was cut at
     *  this level, so its aspect already carries the level (aspect ~
     *  level x the normal aspect). Draw width is the smaller of
     *  cellW x level (page-size cell: zoom, sides cropped by the
     *  caller's cell clip, height fills the cell) and cellH x aspect
     *  (small grid cell: slice fits the cell height and the changed
     *  aspect gives exactly level x text width). Either way the text
     *  width ratio against 正常 is the level itself — never clamped
     *  back to 1. Returns {x, y, w, h} centred in the cell. */
    public static double[] sliceRect(double cx, double cy, double cw, double ch,
                                     double aspect, double level) {
        if (aspect <= 0) aspect = 0.707;
        double w = Math.min(cw * level, ch * aspect);
        double h = w / aspect;
        return new double[]{cx + (cw - w) / 2, cy + (ch - h) / 2, w, h};
    }

    /** Rough multiplier for PPTX slide text given the height budget:
     *  wrapped text height grows ~mult^2, so mult ~ sqrt(budget/est),
     *  capped at the level. SlideTextFit does the exact binary search
     *  against the real wrap; this is the closed-form estimate. */
    public static double slideTextMultiplier(double level, double estH, double allowedH) {
        if (level <= 1.0) return level;
        if (estH <= 0) return level;
        return Math.min(level, Math.max(1.0, Math.sqrt(allowedH / estH)));
    }
}
