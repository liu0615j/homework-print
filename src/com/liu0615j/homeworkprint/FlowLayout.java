package com.liu0615j.homeworkprint;

import java.util.ArrayList;
import java.util.List;

/** Flow pagination for DOCX/XLSX/TXT blocks into A4 pages. Pure Java.
 *  Coordinates are px on the 1240x1754 page, content box passed in. */
public final class FlowLayout {
    public static final double PX_PER_PT = 150.0 / 72.0;

    public static final class Placed {
        public DocModel.Block block;
        public double y;            // top within content box
        public double height;
        public List<DocModel.Line> lines;        // for PARA
        public double[] colWidths;               // for TABLE
        public List<List<List<DocModel.Line>>> cellLines; // TABLE rows/cells/lines
        public double[] rowHeights;              // TABLE
    }

    private FlowLayout() {}

    public static List<List<Placed>> paginate(List<DocModel.Block> blocks,
                                              double contentW, double contentH,
                                              double scale) {
        List<List<Placed>> pages = new ArrayList<>();
        List<Placed> page = new ArrayList<>();
        double y = 0;
        double pxPt = PX_PER_PT * scale;
        for (DocModel.Block b : blocks) {
            if (b.type == DocModel.Block.Type.PAGE_BREAK) {
                if (!page.isEmpty()) { pages.add(page); page = new ArrayList<>(); y = 0; }
                continue;
            }
            if (b.type == DocModel.Block.Type.PARA && b.para.pageBreakBefore && !page.isEmpty()) {
                pages.add(page); page = new ArrayList<>(); y = 0;
            }
            Placed p = measure(b, contentW, pxPt);
            // Tables taller than a page split by rows; paragraphs split by lines.
            while (p.height > contentH - y && !page.isEmpty()) {
                Placed head = splitHead(p, contentH - y, pxPt);
                if (head != null && head.height > 0) {
                    head.y = y;
                    page.add(head);
                    p = splitTail(p, head, pxPt);
                }
                pages.add(page);
                page = new ArrayList<>();
                y = 0;
                if (head == null) break;
            }
            if (p.height > contentH) {
                // still too tall for an empty page (huge image/table row):
                // shrink to fit one page
                p.height = contentH;
            }
            p.y = y;
            page.add(p);
            y += p.height;
        }
        if (!page.isEmpty() || pages.isEmpty()) pages.add(page);
        return pages;
    }

    static Placed measure(DocModel.Block b, double contentW, double pxPt) {
        Placed p = new Placed();
        p.block = b;
        switch (b.type) {
            case PARA: {
                p.lines = DocModel.wrap(b.para, contentW, pxPt);
                double h = (b.para.spaceBeforePt + b.para.spaceAfterPt) * pxPt;
                for (DocModel.Line l : p.lines)
                    h += l.sizePt * pxPt * b.para.lineSpacing;
                p.height = h;
                break;
            }
            case IMAGE: {
                double w = Math.min(contentW, contentW);
                p.height = w * Math.max(0.05, Math.min(3.0, b.imageAspect)) + 12;
                break;
            }
            case TABLE: {
                int cols = 0;
                for (List<DocModel.Para> row : b.table) cols = Math.max(cols, row.size());
                if (cols == 0) cols = 1;
                p.colWidths = new double[cols];
                double totalW = 0;
                for (int c = 0; c < cols; c++) {
                    double w = (b.colWeights != null && c < b.colWeights.length)
                            ? Math.max(0.2, b.colWeights[c]) : 1.0;
                    p.colWidths[c] = w;
                    totalW += w;
                }
                for (int c = 0; c < cols; c++)
                    p.colWidths[c] = contentW * p.colWidths[c] / totalW;
                p.cellLines = new ArrayList<>();
                p.rowHeights = new double[b.table.size()];
                double h = 0;
                for (int r = 0; r < b.table.size(); r++) {
                    List<List<DocModel.Line>> rowLines = new ArrayList<>();
                    double rh = 0;
                    for (int c = 0; c < cols; c++) {
                        DocModel.Para cell = c < b.table.get(r).size()
                                ? b.table.get(r).get(c) : new DocModel.Para();
                        List<DocModel.Line> lines = DocModel.wrap(
                                cell, Math.max(30, p.colWidths[c] - 14), pxPt);
                        rowLines.add(lines);
                        double ch = 8;
                        for (DocModel.Line l : lines)
                            ch += l.sizePt * pxPt * cell.lineSpacing;
                        rh = Math.max(rh, ch);
                    }
                    p.cellLines.add(rowLines);
                    p.rowHeights[r] = rh;
                    h += rh;
                }
                p.height = h + 8;
                break;
            }
            default:
                p.height = 0;
        }
        return p;
    }

    /** Split off the part of p that fits in availH; null if nothing fits. */
    private static Placed splitHead(Placed p, double availH, double pxPt) {
        if (p.block.type == DocModel.Block.Type.PARA && p.lines != null) {
            double h = p.block.para.spaceBeforePt * pxPt;
            int count = 0;
            for (DocModel.Line l : p.lines) {
                double lh = l.sizePt * pxPt * p.block.para.lineSpacing;
                if (h + lh > availH) break;
                h += lh;
                count++;
            }
            if (count == 0 || count >= p.lines.size()) return null;
            Placed head = new Placed();
            head.block = p.block;
            head.lines = new ArrayList<>(p.lines.subList(0, count));
            head.height = h;
            return head;
        }
        if (p.block.type == DocModel.Block.Type.TABLE && p.rowHeights != null) {
            double h = 0;
            int count = 0;
            for (double rh : p.rowHeights) {
                if (h + rh > availH) break;
                h += rh;
                count++;
            }
            if (count == 0 || count >= p.rowHeights.length) return null;
            Placed head = new Placed();
            head.block = p.block;
            head.colWidths = p.colWidths;
            head.cellLines = new ArrayList<>(p.cellLines.subList(0, count));
            head.rowHeights = new double[count];
            System.arraycopy(p.rowHeights, 0, head.rowHeights, 0, count);
            head.height = h;
            return head;
        }
        return null;
    }

    private static Placed splitTail(Placed p, Placed head, double pxPt) {
        Placed tail = new Placed();
        tail.block = p.block;
        if (p.block.type == DocModel.Block.Type.PARA) {
            tail.lines = new ArrayList<>(
                    p.lines.subList(head.lines.size(), p.lines.size()));
            double h = p.block.para.spaceAfterPt * pxPt;
            for (DocModel.Line l : tail.lines)
                h += l.sizePt * pxPt * p.block.para.lineSpacing;
            tail.height = h;
        } else if (p.block.type == DocModel.Block.Type.TABLE) {
            int from = head.rowHeights.length;
            tail.colWidths = p.colWidths;
            tail.cellLines = new ArrayList<>(p.cellLines.subList(from, p.cellLines.size()));
            tail.rowHeights = new double[p.rowHeights.length - from];
            System.arraycopy(p.rowHeights, from, tail.rowHeights, 0, tail.rowHeights.length);
            double h = 8;
            for (double rh : tail.rowHeights) h += rh;
            tail.height = h;
        }
        return tail;
    }
}
