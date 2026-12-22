package com.liu0615j.homeworkprint;

import java.util.ArrayList;
import java.util.List;

/** Shared document model for DOCX / XLSX / TXT flow layout. Pure Java.
 *  Sizes are in A4-page pixels at 150dpi (1240x1754) unless noted. */
public final class DocModel {
    private DocModel() {}

    public static final class Run {
        public String text = "";
        public double sizePt = 14;
        public boolean bold;
        public int color = 0xFF000000;
        public boolean underline;
        public Run() {}
        public Run(String text, double sizePt, boolean bold, int color) {
            this.text = text; this.sizePt = sizePt; this.bold = bold; this.color = color;
        }
    }

    public static final class Para {
        public final List<Run> runs = new ArrayList<>();
        public int align; // 0 left, 1 center, 2 right, 3 justify
        public double spaceBeforePt;
        public double spaceAfterPt = 4;
        public double lineSpacing = 1.25;
        public boolean pageBreakBefore;
        public String plainText() {
            StringBuilder sb = new StringBuilder();
            for (Run r : runs) sb.append(r.text);
            return sb.toString();
        }
        public double maxSizePt() {
            double m = 12;
            for (Run r : runs) m = Math.max(m, r.sizePt);
            return m;
        }
    }

    public static final class Block {
        public enum Type { PARA, IMAGE, TABLE, PAGE_BREAK }
        public final Type type;
        public Para para;
        public byte[] imageBytes;
        public double imageAspect = 0.75; // height / width
        public List<List<Para>> table;    // rows of cells
        public double[] colWeights;       // relative column widths, may be null
        private Block(Type t) { type = t; }
        public static Block para(Para p) { Block b = new Block(Type.PARA); b.para = p; return b; }
        public static Block image(byte[] bytes, double aspect) {
            Block b = new Block(Type.IMAGE); b.imageBytes = bytes; b.imageAspect = aspect; return b;
        }
        public static Block table(List<List<Para>> rows, double[] weights) {
            Block b = new Block(Type.TABLE); b.table = rows; b.colWeights = weights; return b;
        }
        public static Block pageBreak() { return new Block(Type.PAGE_BREAK); }
    }

    /** Estimated text width in px: CJK full width, ASCII ~0.55em. */
    public static double textWidth(String s, double sizePx, boolean bold) {
        double w = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\t') w += sizePx * 2;
            else if (c < 128) w += sizePx * (c == ' ' ? 0.32 : 0.55);
            else w += sizePx;
        }
        return bold ? w * 1.04 : w;
    }

    /** One wrapped line: runs clipped to the line, with x offsets in px. */
    public static final class Line {
        public final List<Run> runs = new ArrayList<>();
        public double width;
        public double sizePt;
    }

    /** Wrap a paragraph to maxWidthPx at the given px-per-pt factor. */
    public static List<Line> wrap(Para para, double maxWidthPx, double pxPerPt) {
        List<Line> lines = new ArrayList<>();
        Line cur = new Line();
        cur.sizePt = para.maxSizePt();
        for (Run run : para.runs) {
            String text = run.text;
            int i = 0;
            while (i < text.length()) {
                char c = text.charAt(i);
                if (c == '\n') {
                    lines.add(cur);
                    cur = new Line(); cur.sizePt = para.maxSizePt();
                    i++;
                    continue;
                }
                // take a chunk: one CJK char or one ASCII word
                int j = i + 1;
                if (c < 128 && c != ' ') {
                    while (j < text.length()) {
                        char d = text.charAt(j);
                        if (d >= 128 || d == ' ' || d == '\n') break;
                        j++;
                    }
                }
                String chunk = text.substring(i, j);
                double cw = textWidth(chunk, run.sizePt * pxPerPt, run.bold);
                if (cur.width + cw > maxWidthPx && cur.width > 0) {
                    lines.add(cur);
                    cur = new Line(); cur.sizePt = para.maxSizePt();
                    if (chunk.equals(" ")) { i = j; continue; }
                }
                // a single chunk wider than the line: split by chars
                if (cw > maxWidthPx && chunk.length() > 1) {
                    int k = i + 1;
                    while (k < j && textWidth(text.substring(i, k + 1),
                            run.sizePt * pxPerPt, run.bold) <= maxWidthPx) k++;
                    chunk = text.substring(i, k);
                    cw = textWidth(chunk, run.sizePt * pxPerPt, run.bold);
                    j = k;
                }
                Run piece = new Run(chunk, run.sizePt, run.bold, run.color);
                piece.underline = run.underline;
                cur.runs.add(piece);
                cur.width += cw;
                cur.sizePt = Math.max(cur.sizePt, run.sizePt);
                i = j;
            }
        }
        lines.add(cur);
        return lines;
    }
}
