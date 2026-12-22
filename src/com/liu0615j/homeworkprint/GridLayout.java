package com.liu0615j.homeworkprint;

/** Grid choice for whole-page units (PPT slides / PDF pages / image slices)
 *  on one A4 sheet: columns left-right x rows top-bottom. Pure Java.
 *  Auto mode picks the grid that fills the A4 content area best while
 *  keeping each cell big enough to read. */
public final class GridLayout {
    private GridLayout() {}

    public static final int MAX_COLS = 6;
    public static final int MAX_ROWS = 12;
    private static final double GAP = 24; // px at 150dpi, matches renderer

    /** Fraction of the content area actually covered by fitted units. */
    public static double fill(int cols, int rows, double unitAspect,
                              double areaW, double areaH) {
        double cellW = (areaW - GAP * (cols - 1)) / cols;
        double cellH = (areaH - GAP * (rows - 1)) / rows;
        if (cellW <= 0 || cellH <= 0 || unitAspect <= 0) return 0;
        double fitW = Math.min(cellW, cellH * unitAspect);
        double fitH = fitW / unitAspect;
        return cols * rows * fitW * fitH / (areaW * areaH);
    }

    /**
     * Choose {cols, rows}. manualCols/manualRows 0 = auto for that axis.
     * Both manual: returned as-is (clamped). Auto axes search for the
     * best fill, penalising many tiny cells so text stays readable:
     * 16:9 slides on A4 portrait -> 1x3 (fills height, no blank bottom),
     * 4:3 slides -> 1x2, portrait A4-like pages -> 1x1.
     */
    public static int[] choose(double unitAspect, double areaW, double areaH,
                               int manualCols, int manualRows, int unitCount) {
        int colsLo = manualCols > 0 ? clamp(manualCols, 1, MAX_COLS) : 1;
        int colsHi = manualCols > 0 ? colsLo : 2;
        int rowsLo = manualRows > 0 ? clamp(manualRows, 1, MAX_ROWS) : 1;
        int rowsHi = manualRows > 0 ? rowsLo : 4;
        if (unitAspect <= 0) unitAspect = 0.707;
        int bestCols = colsLo, bestRows = rowsLo;
        double bestScore = -1e9;
        for (int cols = colsLo; cols <= colsHi; cols++) {
            for (int rows = rowsLo; rows <= rowsHi; rows++) {
                int n = cols * rows;
                // never auto-pick a grid with more cells than units
                if (manualCols == 0 && manualRows == 0 && unitCount > 0
                        && n > unitCount) continue;
                double cellW = (areaW - GAP * (cols - 1)) / cols;
                double cellH = (areaH - GAP * (rows - 1)) / rows;
                double score = fill(cols, rows, unitAspect, areaW, areaH)
                        - 0.02 * (n - 1);
                if (cellW < 500) score -= (500 - cellW) / 500.0 * 0.25;
                if (cellH < 260) score -= (260 - cellH) / 260.0 * 0.25;
                if (score > bestScore) {
                    bestScore = score;
                    bestCols = cols;
                    bestRows = rows;
                }
            }
        }
        return new int[]{bestCols, bestRows};
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
