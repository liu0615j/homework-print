package com.liu0615j.homeworkprint;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** DOCX / XLSX / TXT parsers into flow blocks. Pure Java. */
public final class OfficeParsers {
    private OfficeParsers() {}

    // ---------------- DOCX ----------------
    public static List<DocModel.Block> parseDocx(byte[] data) throws IOException {
        ZipPack pack = ZipPack.read(data);
        byte[] xml = pack.get("word/document.xml");
        if (xml == null) throw new IOException("这个 Word 文件读不了，让老师重新发一次。");
        Map<String, String> rels = pack.rels("word/document.xml");
        MiniXml.Node root = MiniXml.parse(xml);
        MiniXml.Node body = root.find("body");
        List<DocModel.Block> blocks = new ArrayList<>();
        if (body != null) walkDocx(body, pack, rels, blocks);
        if (blocks.isEmpty()) throw new IOException("这个 Word 文件里没有内容。");
        return blocks;
    }

    private static void walkDocx(MiniXml.Node node, ZipPack pack,
                                 Map<String, String> rels, List<DocModel.Block> blocks) {
        for (MiniXml.Node child : node.children) {
            if (child.name.equals("p")) {
                DocModel.Para para = docxPara(child);
                blocks.add(DocModel.Block.para(para));
                // inline images inside the paragraph become image blocks after it
                List<MiniXml.Node> blips = new ArrayList<>();
                child.findAll("blip", blips);
                for (MiniXml.Node blip : blips) {
                    String rid = blip.attr("r:embed");
                    String path = rid != null ? rels.get(rid) : null;
                    byte[] img = path != null ? pack.get(path) : null;
                    if (img != null) {
                        double aspect = 0.75;
                        MiniXml.Node extent = child.find("extent");
                        if (extent != null) {
                            double cx = PptxParser.num(extent.attr("cx"), 0);
                            double cy = PptxParser.num(extent.attr("cy"), 0);
                            if (cx > 0) aspect = cy / cx;
                        }
                        blocks.add(DocModel.Block.image(img, aspect));
                    }
                }
            } else if (child.name.equals("tbl")) {
                blocks.add(docxTable(child));
            } else if (child.name.equals("sectPr")) {
                // section properties: ignore
            } else {
                walkDocx(child, pack, rels, blocks);
            }
        }
    }

    private static DocModel.Block docxTable(MiniXml.Node tbl) {
        List<List<DocModel.Para>> rows = new ArrayList<>();
        double[] weights = null;
        MiniXml.Node grid = tbl.child("tblGrid");
        if (grid != null) {
            List<MiniXml.Node> cols = grid.children("gridCol");
            weights = new double[cols.size()];
            for (int i = 0; i < cols.size(); i++)
                weights[i] = Math.max(200, PptxParser.num(cols.get(i).attr("w"), 1000));
        }
        for (MiniXml.Node tr : tbl.children("tr")) {
            List<DocModel.Para> row = new ArrayList<>();
            for (MiniXml.Node tc : tr.children("tc")) {
                DocModel.Para cell = new DocModel.Para();
                cell.spaceAfterPt = 0;
                boolean first = true;
                for (MiniXml.Node p : tc.children("p")) {
                    DocModel.Para cp = docxPara(p);
                    if (!first) cell.runs.add(new DocModel.Run("\n", 12, false, 0xFF000000));
                    cell.runs.addAll(cp.runs);
                    first = false;
                }
                row.add(cell);
            }
            if (!row.isEmpty()) rows.add(row);
        }
        return DocModel.Block.table(rows, weights);
    }

    private static DocModel.Para docxPara(MiniXml.Node p) {
        DocModel.Para para = new DocModel.Para();
        MiniXml.Node pPr = p.child("pPr");
        String style = null;
        if (pPr != null) {
            MiniXml.Node jc = pPr.child("jc");
            if (jc != null) {
                String v = jc.attr("val");
                if ("center".equals(v)) para.align = 1;
                else if ("right".equals(v)) para.align = 2;
                else if ("both".equals(v) || "distribute".equals(v)) para.align = 3;
            }
            MiniXml.Node pStyle = pPr.child("pStyle");
            if (pStyle != null) style = pStyle.attr("val");
            MiniXml.Node spacing = pPr.child("spacing");
            if (spacing != null) {
                para.spaceBeforePt = PptxParser.num(spacing.attr("before"), 0) / 20.0;
                para.spaceAfterPt = PptxParser.num(spacing.attr("after"), 80) / 20.0;
                double line = PptxParser.num(spacing.attr("line"), 0);
                if (line > 0) para.lineSpacing = Math.max(1.0, line / 240.0 * 1.2);
            }
            if (pPr.child("pageBreakBefore") != null) para.pageBreakBefore = true;
        }
        double styleSize = 14;
        boolean styleBold = false;
        if (style != null) {
            String s = style.toLowerCase(java.util.Locale.US);
            if (s.contains("heading1") || s.contains("title")) { styleSize = 22; styleBold = true; }
            else if (s.contains("heading2")) { styleSize = 18; styleBold = true; }
            else if (s.contains("heading")) { styleSize = 16; styleBold = true; }
        }
        for (MiniXml.Node child : p.children) {
            if (child.name.equals("r") || child.name.equals("hyperlink")
                    || child.name.equals("smartTag")) {
                List<MiniXml.Node> runs = new ArrayList<>();
                if (child.name.equals("r")) runs.add(child);
                else child.findAll("r", runs);
                for (MiniXml.Node r : runs) {
                    DocModel.Run run = new DocModel.Run();
                    run.sizePt = styleSize;
                    run.bold = styleBold;
                    MiniXml.Node rPr = r.child("rPr");
                    if (rPr != null) {
                        MiniXml.Node sz = rPr.child("sz");
                        if (sz != null) run.sizePt = PptxParser.num(sz.attr("val"), 28) / 2.0;
                        if (rPr.child("b") != null
                                && !"0".equals(rPr.child("b").attr("val"))) run.bold = true;
                        if (rPr.child("u") != null) run.underline = true;
                        MiniXml.Node color = rPr.child("color");
                        if (color != null && color.attr("val") != null
                                && !color.attr("val").equalsIgnoreCase("auto")) {
                            try {
                                run.color = 0xFF000000
                                        | Integer.parseInt(color.attr("val"), 16);
                            } catch (Exception ignored) { }
                        }
                    }
                    StringBuilder sb = new StringBuilder();
                    for (MiniXml.Node part : r.children) {
                        if (part.name.equals("t")) sb.append(part.text);
                        else if (part.name.equals("tab")) sb.append('\t');
                        else if (part.name.equals("br")) {
                            if ("page".equals(part.attr("type")))
                                blocksPageBreak(para);
                            else sb.append('\n');
                        }
                    }
                    run.text = sb.toString();
                    if (!run.text.isEmpty()) para.runs.add(run);
                }
            }
        }
        if (para.runs.isEmpty())
            para.runs.add(new DocModel.Run("", styleSize, false, 0xFF000000));
        return para;
    }

    private static void blocksPageBreak(DocModel.Para para) {
        para.runs.add(new DocModel.Run("\n", 14, false, 0xFF000000));
    }

    // ---------------- XLSX ----------------
    public static List<DocModel.Block> parseXlsx(byte[] data) throws IOException {
        ZipPack pack = ZipPack.read(data);
        byte[] wbXml = pack.get("xl/workbook.xml");
        if (wbXml == null) throw new IOException("这个 Excel 文件读不了，让老师重新发一次。");
        List<String> shared = new ArrayList<>();
        byte[] ssXml = pack.get("xl/sharedStrings.xml");
        if (ssXml != null) {
            MiniXml.Node ss = MiniXml.parse(ssXml);
            for (MiniXml.Node si : ss.children("si")) {
                List<MiniXml.Node> ts = new ArrayList<>();
                si.findAll("t", ts);
                StringBuilder sb = new StringBuilder();
                for (MiniXml.Node t : ts) sb.append(t.text);
                shared.add(sb.toString());
            }
        }
        Map<String, String> wbRels = pack.rels("xl/workbook.xml");
        MiniXml.Node wb = MiniXml.parse(wbXml);
        List<DocModel.Block> blocks = new ArrayList<>();
        List<MiniXml.Node> sheets = new ArrayList<>();
        wb.findAll("sheet", sheets);
        for (MiniXml.Node sheet : sheets) {
            String name = sheet.attr("name");
            String rid = sheet.attr("r:id");
            String path = rid != null ? wbRels.get(rid) : null;
            if (path == null || pack.get(path) == null) continue;
            MiniXml.Node root = MiniXml.parse(pack.get(path));
            if (sheets.size() > 1 && name != null) {
                DocModel.Para title = new DocModel.Para();
                title.runs.add(new DocModel.Run(name, 16, true, 0xFF000000));
                blocks.add(DocModel.Block.para(title));
            }
            blocks.add(xlsxSheet(root, shared));
        }
        if (blocks.isEmpty()) throw new IOException("这个 Excel 文件里没有内容。");
        return blocks;
    }

    private static DocModel.Block xlsxSheet(MiniXml.Node root, List<String> shared) {
        double[] weights = null;
        MiniXml.Node cols = root.find("cols");
        if (cols != null) {
            List<MiniXml.Node> colNodes = cols.children("col");
            int max = 0;
            for (MiniXml.Node c : colNodes)
                max = Math.max(max, (int) PptxParser.num(c.attr("max"), 0));
            if (max > 0 && max <= 64) {
                weights = new double[max];
                java.util.Arrays.fill(weights, 8.43);
                for (MiniXml.Node c : colNodes) {
                    int min = (int) PptxParser.num(c.attr("min"), 1);
                    int mx = (int) PptxParser.num(c.attr("max"), min);
                    double w = PptxParser.num(c.attr("width"), 8.43);
                    for (int i = min; i <= mx && i <= max; i++) weights[i - 1] = Math.max(2, w);
                }
            }
        }
        List<List<DocModel.Para>> rows = new ArrayList<>();
        MiniXml.Node sheetData = root.find("sheetData");
        int maxCols = 0;
        if (sheetData != null) {
            for (MiniXml.Node row : sheetData.children("row")) {
                List<DocModel.Para> cells = new ArrayList<>();
                for (MiniXml.Node c : row.children("c")) {
                    int colIdx = colIndex(c.attr("r"));
                    while (cells.size() < colIdx)
                        cells.add(emptyCell());
                    cells.add(xlsxCell(c, shared));
                }
                maxCols = Math.max(maxCols, cells.size());
                rows.add(cells);
            }
        }
        // trim trailing empty rows
        while (!rows.isEmpty()) {
            boolean empty = true;
            for (DocModel.Para cell : rows.get(rows.size() - 1))
                if (!cell.plainText().trim().isEmpty()) empty = false;
            if (!empty) break;
            rows.remove(rows.size() - 1);
        }
        if (weights != null && weights.length > maxCols && maxCols > 0) {
            double[] trimmed = new double[maxCols];
            System.arraycopy(weights, 0, trimmed, 0, maxCols);
            weights = trimmed;
        }
        return DocModel.Block.table(rows, weights);
    }

    private static DocModel.Para emptyCell() {
        DocModel.Para p = new DocModel.Para();
        p.spaceAfterPt = 0;
        p.runs.add(new DocModel.Run("", 12, false, 0xFF000000));
        return p;
    }

    private static DocModel.Para xlsxCell(MiniXml.Node c, List<String> shared) {
        DocModel.Para cell = new DocModel.Para();
        cell.spaceAfterPt = 0;
        String type = c.attr("t");
        String value = "";
        if ("s".equals(type)) {
            MiniXml.Node v = c.child("v");
            if (v != null) {
                int idx = (int) PptxParser.num(v.text.trim(), -1);
                if (idx >= 0 && idx < shared.size()) value = shared.get(idx);
            }
        } else if ("inlineStr".equals(type)) {
            List<MiniXml.Node> ts = new ArrayList<>();
            c.findAll("t", ts);
            StringBuilder sb = new StringBuilder();
            for (MiniXml.Node t : ts) sb.append(t.text);
            value = sb.toString();
        } else {
            MiniXml.Node v = c.child("v");
            if (v != null) value = formatNumber(v.text.trim());
        }
        cell.runs.add(new DocModel.Run(value, 12, false, 0xFF000000));
        return cell;
    }

    static String formatNumber(String v) {
        try {
            double d = Double.parseDouble(v);
            if (d == Math.floor(d) && Math.abs(d) < 1e15)
                return String.valueOf((long) d);
            String s = String.valueOf(d);
            return s;
        } catch (Exception e) {
            return v;
        }
    }

    static int colIndex(String ref) {
        if (ref == null) return 0;
        int col = 0;
        for (int i = 0; i < ref.length(); i++) {
            char ch = ref.charAt(i);
            if (ch >= 'A' && ch <= 'Z') col = col * 26 + (ch - 'A' + 1);
            else if (ch >= 'a' && ch <= 'z') col = col * 26 + (ch - 'a' + 1);
            else break;
        }
        return Math.max(0, col - 1);
    }

    // ---------------- TXT ----------------
    public static String decodeText(byte[] data) {
        if (data.length >= 3 && (data[0] & 0xFF) == 0xEF
                && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF)
            return new String(data, 3, data.length - 3, Charset.forName("UTF-8"));
        if (data.length >= 2 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xFE)
            return new String(data, Charset.forName("UTF-16LE"));
        if (data.length >= 2 && (data[0] & 0xFF) == 0xFE && (data[1] & 0xFF) == 0xFF)
            return new String(data, Charset.forName("UTF-16BE"));
        try {
            return Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data)).toString();
        } catch (CharacterCodingException e) {
            return new String(data, Charset.forName("GBK"));
        }
    }

    public static List<DocModel.Block> parseTxt(byte[] data) {
        return textToBlocks(decodeText(data));
    }

    public static List<DocModel.Block> textToBlocks(String text) {
        List<DocModel.Block> blocks = new ArrayList<>();
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        for (String line : lines) {
            DocModel.Para p = new DocModel.Para();
            p.spaceAfterPt = 2;
            p.runs.add(new DocModel.Run(line, 14, false, 0xFF000000));
            blocks.add(DocModel.Block.para(p));
        }
        return blocks;
    }
}
