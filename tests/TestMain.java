import com.liu0615j.homeworkprint.Slicer;
import com.liu0615j.homeworkprint.FormatDetect;
import com.liu0615j.homeworkprint.PptxParser;
import com.liu0615j.homeworkprint.OfficeParsers;
import com.liu0615j.homeworkprint.DocModel;
import com.liu0615j.homeworkprint.FlowLayout;
import com.liu0615j.homeworkprint.TiffDecoder;
import com.liu0615j.homeworkprint.GridLayout;
import com.liu0615j.homeworkprint.DragLayout;
import com.liu0615j.homeworkprint.Enhance;
import com.liu0615j.homeworkprint.PreviewMath;
import com.liu0615j.homeworkprint.FontScale;
import com.liu0615j.homeworkprint.SlideTextFit;
import com.liu0615j.homeworkprint.PrintRanges;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.List;

public class TestMain {
    static int passed = 0, failed = 0;
    static void check(String name, boolean ok) {
        if (ok) { passed++; } else { failed++; System.out.println("FAIL: " + name); }
    }
    public static void main(String[] args) {
        // long image 900x5200, normal scale/margin -> several pages, full coverage
        List<int[]> p = Slicer.slice(900, 5200, null, 1.0, 48, 0.03, false);
        check("long image multi page", p.size() >= 3 && p.size() <= 6);
        check("first page starts 0", p.get(0)[0] == 0);
        check("last page ends at height", p.get(p.size()-1)[1] == 5200);
        boolean monotonic = true;
        for (int i = 1; i < p.size(); i++) if (p.get(i)[0] <= p.get(i-1)[0]) monotonic = false;
        check("pages advance", monotonic);

        // overlap: next page starts before previous end
        boolean overlapped = false;
        for (int i = 1; i < p.size(); i++) if (p.get(i)[0] < p.get(i-1)[1]) overlapped = true;
        check("overlap repeats a bit", overlapped);
        List<int[]> p0 = Slicer.slice(900, 5200, null, 1.0, 48, 0.0, false);
        boolean noOverlap = true;
        for (int i = 1; i < p0.size(); i++) if (p0.get(i)[0] < p0.get(i-1)[1]) noOverlap = false;
        check("zero overlap no repeat", noOverlap);

        // short image -> one page
        List<int[]> s = Slicer.slice(900, 800, null, 1.0, 48, 0.03, false);
        check("short image one page", s.size() == 1 && s.get(0)[0] == 0 && s.get(0)[1] == 800);

        // bigger font scale -> more pages; smaller -> fewer
        int small = Slicer.slice(900, 5200, null, 0.85, 48, 0.03, false).size();
        int big = Slicer.slice(900, 5200, null, 1.45, 48, 0.03, false).size();
        check("bigger scale more pages", big > small);

        // header reduces room -> pages >= without header
        int noHead = Slicer.slice(900, 5200, null, 1.0, 48, 0.03, false).size();
        int head = Slicer.slice(900, 5200, null, 1.0, 48, 0.03, true).size();
        check("header pages >= no header", head >= noHead);

        // smart cut avoids ink rows: ink everywhere except blank bands every 500px
        int H = 5200;
        float[] ink = new float[H];
        for (int y = 0; y < H; y++) ink[y] = (y % 300 < 40) ? 0 : 1000;
        List<int[]> smart = Slicer.slice(900, H, ink, 1.0, 48, 0.0, false);
        boolean cutsBlank = true;
        for (int i = 0; i < smart.size() - 1; i++) {
            int cut = smart.get(i)[1];
            // cut should land in or near a blank band (within the search window tolerance)
            boolean nearBlank = false;
            for (int d = -45; d <= 45; d++) {
                int yy = cut + d;
                if (yy >= 0 && yy < H && ink[yy] == 0) { nearBlank = true; break; }
            }
            if (!nearBlank) cutsBlank = false;
        }
        check("smart cut near blank rows", cutsBlank);
        check("smart still covers all", smart.get(smart.size()-1)[1] == H);

        // boxed questions like the web test: 900x5200, 60 light-grey boxes,
        // box i at y=60+i*85 height 46, blank gap between boxes.
        float[] boxInk = new float[H];
        for (int i = 0; i < 60; i++) {
            int by = 60 + i * 85;
            for (int y = by; y <= by + 46 && y < H; y++) boxInk[y] = 300; // borders+text
        }
        List<int[]> boxed = Slicer.slice(900, H, boxInk, 1.0, 48, 0.03, false);
        boolean cutsInGaps = true;
        for (int i = 0; i < boxed.size() - 1; i++) {
            int cut = boxed.get(i)[1];
            for (int q = 0; q < 60; q++) {
                int by = 60 + q * 85;
                if (cut > by && cut < by + 46) cutsInGaps = false; // inside a box = split question
            }
        }
        check("boxed long image cuts in gaps", cutsInGaps);
        check("boxed covers all", boxed.get(boxed.size()-1)[1] == H);
        // clean cuts in gaps must NOT overlap (no leftover strip on next page top)
        boolean cleanNoOverlap = true;
        for (int i = 1; i < boxed.size(); i++)
            if (boxed.get(i)[0] != boxed.get(i-1)[1]) cleanNoOverlap = false;
        check("clean cut no overlap", cleanNoOverlap);

        // dirty cut (ink everywhere, nowhere blank) must overlap to补齐
        float[] dirtyInk = new float[H];
        java.util.Arrays.fill(dirtyInk, 1000f);
        List<int[]> dirty = Slicer.slice(900, H, dirtyInk, 1.0, 48, 0.03, false);
        boolean dirtyOverlaps = dirty.size() > 1 && dirty.get(1)[0] < dirty.get(0)[1];
        check("dirty cut overlaps", dirtyOverlaps);

        // Regression (web v1.0 bug): boxed questions whose box interior also
        // contains blank rows. Analysis-scale ink like rowInk on the real
        // 900x5200 test image: 1156 rows, box ~10 rows of ink with 3 blank
        // rows inside, ~9-row blank gap band between boxes (measured 16-17
        // on the real image). Cuts must land in the gap bands between boxes,
        // never inside a box, and clean cuts must not overlap.
        int AH = 1156;
        float[] aInk = new float[AH];
        int[][] boxes = new int[60][2];
        for (int i = 0; i < 60; i++) {
            int by = (int) Math.round((60 + i * 85) * AH / (double) H);
            int bh = (int) Math.round(46 * AH / (double) H);
            boxes[i][0] = by; boxes[i][1] = by + bh;
            for (int y = by; y <= by + bh && y < AH; y++) aInk[y] = 300;
            for (int y = by + 4; y <= by + 6 && y < AH; y++) aInk[y] = 0; // blank rows inside box
        }
        List<int[]> ab = Slicer.slice(900, H, aInk, 1.0, 48, 0.03, true);
        boolean cutsInGapBands = ab.size() > 1;
        for (int i = 0; i < ab.size() - 1; i++) {
            double cutA = ab.get(i)[1] * AH / (double) H;
            for (int[] b : boxes)
                if (cutA > b[0] && cutA < b[1]) cutsInGapBands = false; // inside a box = split
            if (ab.get(i + 1)[0] != ab.get(i)[1]) cutsInGapBands = false; // clean: no overlap
        }
        check("boxed interior-blank cuts in gap bands, no overlap", cutsInGapBands);
        check("boxed interior-blank covers all", ab.get(ab.size()-1)[1] == H);

        // No blank band anywhere (only isolated single blank rows): fallback
        // cut is dirty, so the next page must overlap to repeat the split part
        // even though the cut row itself is blank.
        float[] noBand = new float[H];
        java.util.Arrays.fill(noBand, 500f);
        for (int y = 50; y < H; y += 100) noBand[y] = 0;
        List<int[]> nb = Slicer.slice(900, H, noBand, 1.0, 48, 0.03, false);
        boolean nbOverlaps = nb.size() > 1;
        for (int i = 1; i < nb.size(); i++)
            if (nb.get(i)[0] >= nb.get(i-1)[1]) nbOverlaps = false;
        check("no blank band falls back to overlap", nbOverlaps);
        check("no blank band covers all", nb.get(nb.size()-1)[1] == H);

        // Blank band truncated by the search-window edge must not be chosen
        // (its centre is biased and the cut can slice the next question's top
        // border); a fully-inside band farther from the target wins instead.
        // 900 wide, margin 48: pageH~1304, first window lo~1095 hi~1356.
        float[] edgeInk = new float[H];
        java.util.Arrays.fill(edgeInk, 500f);
        for (int y = 1150; y <= 1190; y++) edgeInk[y] = 0; // full band, centre 1170
        for (int y = 1320; y <= 1370; y++) edgeInk[y] = 0; // straddles hi edge, centre 1345
        List<int[]> edge = Slicer.slice(900, H, edgeInk, 1.0, 48, 0.03, false);
        check("window-edge band not chosen", edge.size() > 1 && edge.get(0)[1] == 1170);
        check("window-edge case covers all", edge.get(edge.size()-1)[1] == H);

        // Remaining height within 1.25 pages goes on one page (slightly
        // shrunk when drawn), no extra cut / mostly-empty last page.
        List<int[]> rem1 = Slicer.slice(900, 1600, null, 1.0, 48, 0.03, false);
        check("remaining <=1.25 page one page", rem1.size() == 1
                && rem1.get(0)[0] == 0 && rem1.get(0)[1] == 1600);
        List<int[]> rem2 = Slicer.slice(900, 1700, null, 1.0, 48, 0.03, false);
        check("remaining >1.25 page still cuts", rem2.size() == 2
                && rem2.get(1)[1] == 1700);
        List<int[]> longP = Slicer.slice(900, H, null, 1.0, 48, 0.03, false);
        int[] lastPg = longP.get(longP.size()-1);
        check("long image no tiny last page", lastPg[1] - lastPg[0] > 650
                && lastPg[1] == H);

        // fitScale: oversize slice shrinks into content box, normal stays 1
        check("fit height overflow", Math.abs(Slicer.fitScale(1144, 1800, 1144, 1658) - 1658.0/1800) < 1e-9);
        check("fit width overflow", Math.abs(Slicer.fitScale(1600, 1000, 1144, 1658) - 1144.0/1600) < 1e-9);
        check("fit normal unchanged", Slicer.fitScale(1144, 1600, 1144, 1658) == 1.0);

        // degenerate inputs
        check("empty height", Slicer.slice(900, 0, null, 1.0, 48, 0.03, false).isEmpty());
        check("tiny image one page", Slicer.slice(100, 50, null, 1.0, 48, 0.03, false).size() == 1);
        // very tall image terminates with sane page count
        List<int[]> tall = Slicer.slice(1080, 30000, null, 1.0, 48, 0.03, false);
        check("very tall terminates", tall.size() > 10 && tall.size() < 60
                && tall.get(tall.size()-1)[1] == 30000);

        // --- grid layout: auto fills sheet, manual respected ---
        int[] g169 = GridLayout.choose(16.0/9, 1144, 1658, 0, 0, 31);
        check("grid 16:9 auto 1x3", g169[0] == 1 && g169[1] == 3);
        int[] g43 = GridLayout.choose(4.0/3, 1144, 1658, 0, 0, 20);
        check("grid 4:3 auto 1x2", g43[0] == 1 && g43[1] == 2);
        int[] gA4 = GridLayout.choose(0.707, 1144, 1658, 0, 0, 10);
        check("grid portrait auto 1x1", gA4[0] == 1 && gA4[1] == 1);
        int[] gManual = GridLayout.choose(16.0/9, 1144, 1658, 2, 4, 31);
        check("grid manual 2x4 kept", gManual[0] == 2 && gManual[1] == 4);
        int[] gManualMax = GridLayout.choose(16.0/9, 1144, 1658, 4, 6, 31);
        check("grid manual 4x6 kept", gManualMax[0] == 4 && gManualMax[1] == 6);
        int[] gColsOnly = GridLayout.choose(16.0/9, 1144, 1658, 2, 0, 31);
        check("grid manual cols auto rows", gColsOnly[0] == 2 && gColsOnly[1] >= 1);
        int[] gRowsOnly = GridLayout.choose(16.0/9, 1144, 1658, 0, 2, 31);
        check("grid manual rows auto cols", gRowsOnly[1] == 2 && gRowsOnly[0] >= 1);
        int[] gFew = GridLayout.choose(1.0, 1144, 1658, 0, 0, 1);
        check("grid single unit 1x1", gFew[0] == 1 && gFew[1] == 1);
        check("grid fill 1x3 16:9 high", GridLayout.fill(1, 3, 16.0/9, 1144, 1658) > 0.8);
        // v2.4: manual up to 6 cols x 12 rows (17小题两列八行)
        int[] g28 = GridLayout.choose(1.4, 1144, 1658, 2, 8, 17);
        check("grid manual 2x8 kept", g28[0] == 2 && g28[1] == 8);
        int[] g29 = GridLayout.choose(1.4, 1144, 1658, 2, 9, 17);
        check("grid manual 2x9 kept", g29[0] == 2 && g29[1] == 9);
        int[] gMax = GridLayout.choose(1.4, 1144, 1658, 6, 12, 72);
        check("grid manual 6x12 kept", gMax[0] == 6 && gMax[1] == 12);
        int[] gOver = GridLayout.choose(1.4, 1144, 1658, 9, 20, 72);
        check("grid manual clamped 6x12", gOver[0] == 6 && gOver[1] == 12);
        check("grid max constants", GridLayout.MAX_COLS == 6 && GridLayout.MAX_ROWS == 12);
        // auto never picks the big manual grids on its own
        int[] gAutoBig = GridLayout.choose(1.4, 1144, 1658, 0, 0, 72);
        check("grid auto stays readable", gAutoBig[0] <= 2 && gAutoBig[1] <= 4);

        // --- pptx text de-overlap: safe move only ---
        PptxParser.Slide ds = new PptxParser.Slide();
        for (int i = 0; i < 2; i++) {
            PptxParser.Elem e = new PptxParser.Elem();
            e.type = PptxParser.Elem.Type.TEXT;
            e.x = 1000000; e.y = 500000; e.w = 6000000; e.h = 800000;
            DocModel.Para para = new DocModel.Para();
            para.runs.add(new DocModel.Run("动画叠加的文字内容", 24, false, 0xFF000000));
            e.paras = java.util.Collections.singletonList(para);
            ds.elems.add(e);
        }
        int movedSafe = PptxParser.deoverlap(ds, 9144000, 5143500);
        check("deoverlap safe move", movedSafe == 1 && ds.elems.get(1).y > ds.elems.get(0).y);
        PptxParser.Slide bs = new PptxParser.Slide();
        bs.elems.addAll(ds.elems);
        PptxParser.Elem blocker = new PptxParser.Elem();
        blocker.type = PptxParser.Elem.Type.PIC;
        blocker.x = 1000000; blocker.y = 1400000; blocker.w = 6000000; blocker.h = 2000000;
        bs.elems.add(blocker);
        bs.elems.get(1).y = 500000; // reset overlap, destination now blocked
        int movedBlocked = PptxParser.deoverlap(bs, 9144000, 5143500);
        check("deoverlap blocked stays", movedBlocked == 0 && bs.elems.get(1).y == 500000);

        try { extraTests(args); } catch (Exception e) {
            failed++; System.out.println("FAIL: extra tests threw " + e);
            e.printStackTrace();
        }
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }

    static byte[] zipOf(String[][] entries) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ZipOutputStream z = new ZipOutputStream(out);
        for (String[] e : entries) {
            z.putNextEntry(new ZipEntry(e[0]));
            z.write(e[1].getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        }
        z.close();
        return out.toByteArray();
    }

    static void extraTests(String[] args) throws Exception {
        // --- format detection: magic beats extension (WeChat odd names) ---
        check("detect pdf magic", FormatDetect.detect(
                "%PDF-1.7".getBytes(), "作业.bin", null, null) == FormatDetect.Kind.PDF);
        check("detect png magic", FormatDetect.detect(
                new byte[]{(byte)0x89,'P','N','G',13,10,26,10}, "x.dat", null, null)
                == FormatDetect.Kind.IMAGE);
        check("detect ole old office", FormatDetect.detect(
                new byte[]{(byte)0xD0,(byte)0xCF,0x11,(byte)0xE0}, "a.ppt", null, null)
                == FormatDetect.Kind.OLD_OFFICE);
        check("detect rar archive", FormatDetect.detect(
                "Rar!xx".getBytes(), "a.rar", null, null) == FormatDetect.Kind.ARCHIVE);
        HashSet<String> pptxEntries = new HashSet<>();
        pptxEntries.add("ppt/presentation.xml");
        check("detect pptx by zip entries", FormatDetect.detect(
                new byte[]{'P','K',3,4}, "微信文件", "application/octet-stream", pptxEntries)
                == FormatDetect.Kind.PPTX);
        HashSet<String> zipEntries = new HashSet<>();
        zipEntries.add("readme.txt");
        check("detect plain zip archive", FormatDetect.detect(
                new byte[]{'P','K',3,4}, "a.zip", null, zipEntries)
                == FormatDetect.Kind.ARCHIVE);
        check("detect txt by content", FormatDetect.detect(
                "第一题 计算 3+5".getBytes(StandardCharsets.UTF_8), "作业", null, null)
                == FormatDetect.Kind.TXT);

        // --- real teacher PPTX ---
        String pptxPath = args.length > 0 ? args[0]
                : "sample.pptx";
        byte[] pptxData = Files.readAllBytes(Paths.get(pptxPath));
        PptxParser.Deck deck = PptxParser.parse(pptxData);
        check("pptx 31 slides", deck.slides.size() == 31);
        check("pptx 16:9 size", deck.slideW == 9144000 && deck.slideH == 5143500);
        check("pptx slide1 title text", deck.slides.get(0).plainText().contains("植树问题")
                && deck.slides.get(0).plainText().contains("探索乐园"));
        check("pptx slide1 inherited pics", deck.slides.get(0).picCount() >= 4);
        check("pptx slide2 layout text", deck.slides.get(1).plainText().contains("情景导入"));
        check("pptx slide2 pics", deck.slides.get(1).picCount() >= 5);
        int slidesWithText = 0, totalPics = 0;
        for (PptxParser.Slide sl : deck.slides) {
            if (!sl.plainText().trim().isEmpty()) slidesWithText++;
            totalPics += sl.picCount();
        }
        check("pptx most slides have text", slidesWithText >= 28);
        check("pptx many pics", totalPics >= 150);
        check("pptx 2-up pages 16", (deck.slides.size() + 1) / 2 == 16);
        int[] autoGrid = GridLayout.choose(deck.slideW / deck.slideH, 1144, 1658, 0, 0, 31);
        check("pptx auto grid 1x3", autoGrid[0] == 1 && autoGrid[1] == 3);
        check("pptx auto grid 11 pages", (31 + 2) / 3 == 11);
        double fillAuto = GridLayout.fill(1, 3, 16.0/9, 1144, 1658);
        double fillOld = GridLayout.fill(1, 2, 16.0/9, 1144, 1658);
        check("auto grid fills more than old 1x2", fillAuto > fillOld && fillAuto > 0.8);
        System.out.println("pptx auto grid=" + autoGrid[0] + "x" + autoGrid[1]
                + " fill=" + fillAuto + " deoverlapped=" + deck.deoverlapped);

        // TIFF embedded in the deck decodes (LZW + predictor)
        byte[] tiff = null;
        for (java.util.Map.Entry<String, byte[]> e : deck.pack.entries.entrySet())
            if (e.getKey().endsWith(".tiff") || e.getKey().endsWith(".tif")) {
                tiff = e.getValue(); break;
            }
        check("pptx has tiff media", tiff != null && TiffDecoder.isTiff(tiff));
        TiffDecoder.Image timg = TiffDecoder.decode(tiff);
        check("tiff decodes to pixels", timg.width > 10 && timg.height > 10
                && timg.argb.length == timg.width * timg.height);

        // --- DOCX synthetic ---
        String docxXml = "<?xml version=\"1.0\"?>"
            + "<w:document xmlns:w=\"urn:w\"><w:body>"
            + "<w:p><w:pPr><w:pStyle w:val=\"Heading1\"/><w:jc w:val=\"center\"/></w:pPr>"
            + "<w:r><w:t>数学作业</w:t></w:r></w:p>"
            + "<w:p><w:r><w:rPr><w:sz w:val=\"28\"/><w:b/></w:rPr><w:t>第一题：3+5=</w:t></w:r></w:p>"
            + "<w:tbl><w:tr><w:tc><w:p><w:r><w:t>姓名</w:t></w:r></w:p></w:tc>"
            + "<w:tc><w:p><w:r><w:t>得分</w:t></w:r></w:p></w:tc></w:tr></w:tbl>"
            + "</w:body></w:document>";
        byte[] docx = zipOf(new String[][]{{"word/document.xml", docxXml}});
        java.util.List<DocModel.Block> docBlocks = OfficeParsers.parseDocx(docx);
        check("docx blocks", docBlocks.size() == 3);
        check("docx heading centered big", docBlocks.get(0).para.align == 1
                && docBlocks.get(0).para.maxSizePt() >= 20);
        check("docx table cell", docBlocks.get(2).table.get(0).get(1)
                .plainText().equals("得分"));

        // --- XLSX synthetic ---
        String wb = "<?xml version=\"1.0\"?><workbook xmlns:r=\"urn:r\">"
            + "<sheets><sheet name=\"成绩\" r:id=\"rId1\"/></sheets></workbook>";
        String wbRels = "<?xml version=\"1.0\"?><Relationships>"
            + "<Relationship Id=\"rId1\" Target=\"worksheets/sheet1.xml\"/></Relationships>";
        String shared = "<?xml version=\"1.0\"?><sst>"
            + "<si><t>姓名</t></si><si><t>小明</t></si></sst>";
        String sheet = "<?xml version=\"1.0\"?><worksheet><sheetData>"
            + "<row><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\"><v>95</v></c></row>"
            + "<row><c r=\"A2\" t=\"s\"><v>1</v></c><c r=\"B2\"><v>88.5</v></c></row>"
            + "</sheetData></worksheet>";
        byte[] xlsx = zipOf(new String[][]{
            {"xl/workbook.xml", wb}, {"xl/_rels/workbook.xml.rels", wbRels},
            {"xl/sharedStrings.xml", shared}, {"xl/worksheets/sheet1.xml", sheet}});
        java.util.List<DocModel.Block> xBlocks = OfficeParsers.parseXlsx(xlsx);
        check("xlsx one table block", xBlocks.size() == 1
                && xBlocks.get(0).type == DocModel.Block.Type.TABLE);
        check("xlsx shared string + number",
                xBlocks.get(0).table.get(0).get(0).plainText().equals("姓名")
                && xBlocks.get(0).table.get(0).get(1).plainText().equals("95")
                && xBlocks.get(0).table.get(1).get(1).plainText().equals("88.5"));

        // --- TXT utf8 + gbk ---
        java.util.List<DocModel.Block> txtBlocks = OfficeParsers.parseTxt(
                "第一行\n第二行".getBytes(StandardCharsets.UTF_8));
        check("txt utf8 lines", txtBlocks.size() == 2
                && txtBlocks.get(1).para.plainText().equals("第二行"));
        byte[] gbk = "中文作业".getBytes("GBK");
        check("txt gbk decode", OfficeParsers.decodeText(gbk).equals("中文作业"));

        // --- flow pagination: long doc splits, table splits by rows ---
        java.util.List<DocModel.Block> many = new java.util.ArrayList<>();
        for (int i = 0; i < 200; i++) {
            DocModel.Para p = new DocModel.Para();
            p.runs.add(new DocModel.Run("第" + i + "题 计算下面各题并写出过程", 14, false, 0xFF000000));
            many.add(DocModel.Block.para(p));
        }
        java.util.List<java.util.List<FlowLayout.Placed>> flowPages =
                FlowLayout.paginate(many, 1144, 1658, 1.0);
        check("flow paginates long doc", flowPages.size() > 2);
        int placedCount = 0;
        for (java.util.List<FlowLayout.Placed> pg : flowPages) placedCount += pg.size();
        check("flow keeps all blocks", placedCount >= 200);

        // --- drag placement: clamp inside page ---
        double[] r1 = DragLayout.clamp(new double[]{-0.2, 0.9, 0.5, 0.3});
        check("drag clamp left/bottom", r1[0] == 0 && Math.abs(r1[1] - 0.7) < 1e-9);
        double[] r2 = DragLayout.move(new double[]{0.8, 0.1, 0.3, 0.2}, 0.5, -0.5);
        check("drag move cannot leave page",
                Math.abs(r2[0] - 0.7) < 1e-9 && r2[1] == 0);
        double[] r3 = DragLayout.clamp(new double[]{0.1, 0.1, 2.0, 2.0});
        check("drag clamp oversize", r3[2] == 1.0 && r3[3] == 1.0
                && r3[0] == 0 && r3[1] == 0);

        // --- drag scale: aspect preserved, centre kept, limits held ---
        double[] base = {0.25, 0.4, 0.5, 0.28125}; // 16:9-ish on A4 fractions
        double[] big = DragLayout.scale(base, 1.1);
        check("drag scale up aspect", Math.abs(big[3] / big[2]
                - base[3] / base[2]) < 1e-9 && big[2] > base[2]);
        check("drag scale keeps centre",
                Math.abs(big[0] + big[2] / 2 - 0.5) < 1e-9
                && Math.abs(big[1] + big[3] / 2 - (0.4 + 0.28125 / 2)) < 1e-9);
        double[] huge = DragLayout.scale(base, 10);
        check("drag scale capped at page", huge[2] <= 1.0 && huge[3] <= 1.0
                && huge[0] >= 0 && huge[1] >= 0
                && huge[0] + huge[2] <= 1.0 + 1e-9
                && huge[1] + huge[3] <= 1.0 + 1e-9);
        double[] tiny = DragLayout.scale(base, 0.001);
        check("drag scale min size", tiny[2] >= DragLayout.MIN_W - 1e-9
                && Math.abs(tiny[3] / tiny[2] - base[3] / base[2]) < 1e-9);
        double[] edge = DragLayout.scale(new double[]{0.7, 0.8, 0.3, 0.15}, 1.5);
        check("drag scale at edge stays in page",
                edge[0] + edge[2] <= 1.0 + 1e-9 && edge[1] + edge[3] <= 1.0 + 1e-9);

        // --- drag hit test: topmost wins, empty misses ---
        double[][] rects = {{0.1, 0.1, 0.5, 0.3}, {0.3, 0.2, 0.5, 0.3}};
        check("drag hit topmost", DragLayout.hit(rects, 0.4, 0.3) == 1);
        check("drag hit lower only", DragLayout.hit(rects, 0.15, 0.15) == 0);
        check("drag hit empty", DragLayout.hit(rects, 0.95, 0.95) == -1);

        // --- manual rect flows into print/PDF coordinates ---
        double[] manual = {0.1, 0.2, 0.8, 0.45};
        double[] printPx = DragLayout.toPixels(manual, 1240, 1754);
        check("drag rect to print px", Math.abs(printPx[0] - 124) < 1e-6
                && Math.abs(printPx[1] - 350.8) < 1e-6
                && Math.abs(printPx[2] - 992) < 1e-6);
        double[] pdfPt = DragLayout.toPixels(manual, 595, 842);
        check("drag rect to pdf pt same fraction",
                Math.abs(pdfPt[0] / 595 - printPx[0] / 1240) < 1e-9
                && Math.abs(pdfPt[3] / 842 - printPx[3] / 1754) < 1e-9);
        double[] fitted = DragLayout.fitInside(manual, 16.0 / 9.0);
        check("drag fit inside keeps aspect",
                Math.abs(fitted[2] / fitted[3] - 16.0 / 9.0) < 1e-9
                && fitted[0] >= manual[0] && fitted[1] >= manual[1]
                && fitted[0] + fitted[2] <= manual[0] + manual[2] + 1e-9
                && fitted[1] + fitted[3] <= manual[1] + manual[3] + 1e-9);
        double[][] copied = DragLayout.copy(rects);
        copied[0][0] = 0.99;
        check("drag copy is deep", rects[0][0] == 0.1);

        // --- v2.3 print clarity: 300dpi page, coordinate scaling ---
        check("print page is 300dpi A4",
                Slicer.PRINT_W == 2480 && Slicer.PRINT_H == 3508
                && Slicer.PRINT_DPI == 300);
        check("print page exactly 2x layout units",
                Slicer.PRINT_W == Slicer.PAGE_W * 2
                && Slicer.PRINT_H == Slicer.PAGE_H * 2);
        double[] printRect = DragLayout.toPixels(manual, Slicer.PRINT_W, Slicer.PRINT_H);
        check("manual rect scales to 300dpi",
                Math.abs(printRect[0] - printPx[0] * 2) < 1e-6
                && Math.abs(printRect[1] - printPx[1] * 2) < 1e-6
                && Math.abs(printRect[2] - printPx[2] * 2) < 1e-6
                && Math.abs(printRect[3] - printPx[3] * 2) < 1e-6);
        check("300dpi bitmap fits one page budget",
                (long) Slicer.PRINT_W * Slicer.PRINT_H * 4 < 40_000_000L);

        // --- v2.3 enhance: pale text darkens, white/fills protected ---
        int paleGreen = 0xFF7FB069, lightGrey = 0xFFC0C0C0;
        check("preview colour untouched",
                Enhance.printColor(paleGreen, false, false, true) == paleGreen);
        check("colour fill untouched in print",
                Enhance.printColor(paleGreen, false, true, false) == paleGreen);
        check("pale text darkened for print",
                Enhance.luminance(Enhance.printColor(paleGreen, false, true, true))
                        < Enhance.luminance(paleGreen) * 0.85);
        check("light grey line darkened for print",
                Enhance.luminance(Enhance.printColor(lightGrey, false, true, true))
                        < 150);
        check("white text stays white",
                Enhance.printColor(0xFFFFFFFF, false, true, true) == 0xFFFFFFFF);
        check("black text stays near black",
                Enhance.luminance(Enhance.printColor(0xFF000000, false, true, true)) == 0);
        int bwText = Enhance.printColor(paleGreen, true, true, true);
        check("bw text is grey and darker",
                ((bwText >> 16) & 0xFF) == ((bwText >> 8) & 0xFF)
                && ((bwText >> 8) & 0xFF) == (bwText & 0xFF)
                && Enhance.luminance(bwText) < Enhance.luminance(paleGreen) * 0.8);
        int bwFill = Enhance.printColor(0xFFF2F2F2, true, true, false);
        check("bw pale fill stays pale", Enhance.luminance(bwFill) > 230);
        int bwBoard = Enhance.printColor(0xFF2E5E4E, true, true, false);
        check("bw dark board gets darker",
                Enhance.luminance(bwBoard) < Enhance.luminance(0xFF2E5E4E));
        check("alpha preserved",
                (Enhance.printColor(0x807FB069, false, true, true) >>> 24) == 0x80);

        // --- v2.5 full-screen preview: paging ---
        check("preview clamp page low", PreviewMath.clampPage(-3, 11) == 0);
        check("preview clamp page high", PreviewMath.clampPage(99, 11) == 10);
        check("preview clamp page empty", PreviewMath.clampPage(0, 0) == -1);
        check("preview next page", PreviewMath.movePage(0, 1, 11) == 1);
        check("preview prev stops at first", PreviewMath.movePage(0, -1, 11) == 0);
        check("preview next stops at last", PreviewMath.movePage(10, 1, 11) == 10);
        // --- preview zoom ---
        check("preview zoom clamp min", PreviewMath.clampZoom(0.5) == 1.0);
        check("preview zoom clamp max", PreviewMath.clampZoom(99) == PreviewMath.MAX_ZOOM);
        check("preview pinch in", Math.abs(
                PreviewMath.pinchZoom(1.0, 100, 250) - 2.5) < 1e-9);
        check("preview pinch out stops at fit",
                PreviewMath.pinchZoom(2.0, 200, 50) == 1.0);
        check("preview pinch bad dist keeps zoom",
                PreviewMath.pinchZoom(2.0, 0, 100) == 2.0);
        check("preview double tap zooms in",
                PreviewMath.doubleTapZoom(1.0) == PreviewMath.DOUBLE_TAP_ZOOM);
        check("preview double tap back to fit",
                PreviewMath.doubleTapZoom(PreviewMath.DOUBLE_TAP_ZOOM) == 1.0);
        // --- preview fit + pan clamp ---
        double[] fit = PreviewMath.fitSize(1080, 2000, 1240.0 / 1754);
        check("preview fit width bound", Math.abs(fit[0] - 1080) < 1e-9
                && fit[1] < 2000);
        double[] fitH = PreviewMath.fitSize(2000, 1000, 1240.0 / 1754);
        check("preview fit height bound", Math.abs(fitH[1] - 1000) < 1e-9
                && fitH[0] < 2000);
        double[] panFit = PreviewMath.clampPan(500, 500, 1080, 2000, 1080, 1527, 1.0);
        check("preview pan locked at fit zoom", panFit[0] == 0 && panFit[1] == 0);
        double[] panZoom = PreviewMath.clampPan(9999, -9999, 1080, 2000, 1080, 1527, 2.0);
        check("preview pan clamped at zoom 2",
                Math.abs(panZoom[0] - 540) < 1e-9
                && Math.abs(panZoom[1] + (1527 * 2 - 2000) / 2.0) < 1e-9);
        double[] panSmall = PreviewMath.clampPan(100, 100, 1080, 2000, 700, 990, 1.2);
        check("preview pan centred when page smaller than view",
                panSmall[0] == 0 && panSmall[1] == 0);
        // --- preview swipe turns page only on real horizontal swipe ---
        check("preview swipe left next", PreviewMath.swipeDelta(-200, 10) == 1);
        check("preview swipe right prev", PreviewMath.swipeDelta(200, -10) == -1);
        check("preview short drag stays", PreviewMath.swipeDelta(-40, 0) == 0);
        check("preview vertical drag stays", PreviewMath.swipeDelta(-120, 300) == 0);

        // --- 看预览效果: open now / wait for re-render / explain ---
        // list previews: width shrinks with sheet count so holding
        // every preview stays near 9M pixels (31 sheets at 特大）
        check("preview width few sheets", PreviewMath.listPreviewWidth(4) == 800);
        check("preview width 31 sheets", PreviewMath.listPreviewWidth(31) < 500
                && PreviewMath.listPreviewWidth(31) >= 240);
        check("preview width memory bounded",
                31.0 * PreviewMath.listPreviewWidth(31)
                        * PreviewMath.listPreviewWidth(31) * 1.4142 < 10000000);
        check("preview effect no file explains",
                PreviewMath.previewAction(false, false, 0)
                        == PreviewMath.PREVIEW_NONE);
        check("preview effect waits while re-rendering",
                PreviewMath.previewAction(true, true, 11)
                        == PreviewMath.PREVIEW_WAIT);
        check("preview effect waits on first render",
                PreviewMath.previewAction(true, true, 0)
                        == PreviewMath.PREVIEW_WAIT);
        check("preview effect opens when ready",
                PreviewMath.previewAction(true, false, 11)
                        == PreviewMath.PREVIEW_OPEN);
        check("preview effect no pages explains",
                PreviewMath.previewAction(true, false, 0)
                        == PreviewMath.PREVIEW_NONE);

        // --- font size levels: 小/正常/大/特大 (v2.8: wide steps,
        // every format really changes; tai reported 字体调整无效) ---
        check("font labels", FontScale.LABELS.length == 4
                && FontScale.LABELS[FontScale.NORMAL].equals("正常"));
        check("font normal is 1", FontScale.scaleFor(FontScale.NORMAL) == 1.0);
        check("font levels wide steps", FontScale.scaleFor(0) == 0.7
                && FontScale.scaleFor(2) == 1.4
                && FontScale.scaleFor(3) == 1.9);
        check("font index clamped", FontScale.scaleFor(-5) == FontScale.scaleFor(0)
                && FontScale.scaleFor(99) == FontScale.scaleFor(3));
        check("font label for status", FontScale.labelFor(2).equals("大")
                && FontScale.labelFor(99).equals("特大"));
        // PPTX font level drives slides per sheet (tai: in-box growth
        // alone 变化不明显, 放一页字就大): 大 1x3, 特大 one per sheet
        check("slide grid by font level",
                java.util.Arrays.equals(FontScale.slideGridFor(0), new int[]{2, 6})
                && java.util.Arrays.equals(FontScale.slideGridFor(1), new int[]{2, 4})
                && java.util.Arrays.equals(FontScale.slideGridFor(2), new int[]{1, 3})
                && java.util.Arrays.equals(FontScale.slideGridFor(3), new int[]{1, 1})
                && java.util.Arrays.equals(FontScale.slideGridFor(99), new int[]{1, 1}));
        // whole-slide width vs 2列x4行 on A4 (margin 48, gap 24):
        // 大 ~1.7x, 特大 ~2.04x wider, so glyphs are obviously bigger
        double slideW24 = 560;
        double slideW13 = Math.min(1144, ((1754 - 96 - 48) / 3.0) * 16 / 9);
        double slideW11 = 1144;
        System.out.println("slide width ratios big=" + String.format("%.2f", slideW13 / slideW24)
                + " xbig=" + String.format("%.2f", slideW11 / slideW24));
        // manual grid wins: 选2列再选大不能自动变1列
        check("manual grid beats font grid",
                FontScale.shouldUseSlideGrid(true, 0, 0)
                && !FontScale.shouldUseSlideGrid(true, 2, 0)
                && !FontScale.shouldUseSlideGrid(true, 0, 4)
                && !FontScale.shouldUseSlideGrid(true, 2, 4)
                && !FontScale.shouldUseSlideGrid(false, 0, 0));
        check("slide big/xbig obviously wider",
                slideW13 / slideW24 > 1.6 && slideW11 / slideW24 > 2.0);

        // PDF / single photo: content zooms about the cell centre,
        // draw width ratio == level exactly
        double[] fitN = FontScale.contentRect(0, 0, 1144, 1658, 0.707, 1.0);
        for (int i = 0; i < 4; i++) {
            double[] f = FontScale.contentRect(0, 0, 1144, 1658, 0.707,
                    FontScale.scaleFor(i));
            check("pdf/photo zoom ratio " + FontScale.LABELS[i],
                    Math.abs(f[2] / fitN[2] - FontScale.scaleFor(i)) < 1e-9);
            System.out.println("font pdf/photo " + FontScale.LABELS[i]
                    + " drawW=" + Math.round(f[2]) + " drawH=" + Math.round(f[3]));
        }
        double[] fitBig = FontScale.contentRect(0, 0, 1000, 1400, 0.707,
                FontScale.scaleFor(3));
        check("content zoom keeps centre",
                Math.abs(fitBig[0] + fitBig[2] / 2 - 500) < 1e-9
                && Math.abs(fitBig[1] + fitBig[3] / 2 - 700) < 1e-9);

        // Long image: slice at each level + sliceRect draw width.
        // Regression: old fit-clamp made 大/特大 ratio exactly 1.000.
        // 1x1 page cell and 2x8 grid cell (tai's 17小题 layout) both
        // must give text-width ratio == level.
        double[][] cells = {{1144, 1658}, {560, 186}};
        String[] cellNames = {"1x1", "2x8"};
        for (int c = 0; c < cells.length; c++) {
            List<int[]> slBase = Slicer.slice(900, 5200, null, 1.0, 48, 0.03, false);
            double baseAspect = 900.0 / Math.max(1, slBase.get(0)[1] - slBase.get(0)[0]);
            double baseW = FontScale.sliceRect(0, 0, cells[c][0], cells[c][1],
                    baseAspect, 1.0)[2];
            for (int i = 0; i < 4; i++) {
                List<int[]> sl = Slicer.slice(900, 5200, null,
                        FontScale.scaleFor(i), 48, 0.03, false);
                int[] s0 = sl.get(0);
                double aspect = 900.0 / Math.max(1, s0[1] - s0[0]);
                double[] r = FontScale.sliceRect(0, 0, cells[c][0], cells[c][1],
                        aspect, FontScale.scaleFor(i));
                double ratio = r[2] / baseW;
                check("long image " + cellNames[c] + " ratio "
                        + FontScale.LABELS[i],
                        Math.abs(ratio - FontScale.scaleFor(i)) < 0.03);
                System.out.println("font longimg " + cellNames[c] + " "
                        + FontScale.LABELS[i] + " slices=" + sl.size()
                        + " sliceH=" + (s0[1] - s0[0])
                        + " drawW=" + Math.round(r[2])
                        + " drawH=" + Math.round(r[3])
                        + " ratio=" + String.format("%.3f", ratio));
            }
        }
        // sliceRect never shrinks height below the cell at big levels
        // on a page cell (sides crop, questions not cut top/bottom)
        List<int[]> slBig = Slicer.slice(900, 5200, null, 1.9, 48, 0.03, false);
        double aspBig = 900.0 / (slBig.get(0)[1] - slBig.get(0)[0]);
        double[] rBig = FontScale.sliceRect(0, 0, 1144, 1658, aspBig, 1.9);
        check("long image 特大 fills height, crops sides",
                rBig[3] > 1658 * 0.97 && rBig[2] > 1144 * 1.8);

        // PPTX slide text: bigger levels grow ONLY inside the
        // original box (spare height + tighter leading + smaller
        // effective insets), never into the space around it.
        // (v2.8 applied the full level and overlapped into a pile;
        // v2.9 expanded into "free" space around the box, ignoring
        // small pictures/lines/pale shapes, and tai's real-device
        // 2x8 大 preview still overlapped. The old test only measured
        // text-text rectangles and tolerated +35% worse overlap, so
        // it passed anyway — these assertions are strict now.)
        check("slide mult capped by budget",
                FontScale.slideTextMultiplier(1.9, 1600, 400) == 1.0
                && FontScale.slideTextMultiplier(1.4, 100, 400) == 1.4
                && FontScale.slideTextMultiplier(0.7, 100, 400) == 0.7);
        check("pptx animation layers deduped", deck.deduped >= 3);
        // real deck in tai's 2x8 cell: at 大/特大 every text elem's
        // fit rectangle equals its original box, estimated height
        // fits the in-box budget, no wrapped line exceeds the inner
        // width, and drawn-text overlap between boxes is not worse
        // than normal (tiny tolerance only for estimate rounding;
        // boxes already overlapping another text box do not grow
        // at all, so no legitimate increase is expected)
        double cellW2 = 560, cellH2 = 200;
        double k2 = Math.min(cellW2 / deck.slideW, cellH2 / deck.slideH);
        double[] overlapSum = new double[3];
        double[] levels3 = {1.0, 1.4, 1.9};
        for (int li = 0; li < 3; li++) {
            java.util.List<Double> mults = new java.util.ArrayList<>();
            int fitsBudget = 0, rectIsBox = 0, lineFits = 0, textElems = 0;
            int grown = 0, shrunk = 0;
            for (PptxParser.Slide sl : deck.slides) {
                java.util.List<double[]> trects = new java.util.ArrayList<>();
                for (int i = 0; i < sl.elems.size(); i++) {
                    PptxParser.Elem e = sl.elems.get(i);
                    if (e.paras == null || e.hideText) continue;
                    StringBuilder sb = new StringBuilder();
                    for (DocModel.Para pp : e.paras) sb.append(pp.plainText());
                    if (sb.toString().trim().length() < 2) continue;
                    textElems++;
                    double bx = e.x * k2, by = e.y * k2;
                    double bw = e.w * k2, bh = e.h * k2;
                    SlideTextFit.Fit f = SlideTextFit.fit(sl, i,
                            deck.slideW, deck.slideH,
                            bx, by, bw, bh, k2, levels3[li]);
                    mults.add(f.mult);
                    if (f.mult > 1.01) grown++;
                    if (f.mult < 0.999) shrunk++;
                    if (f.estH <= f.allowedH + 0.5) fitsBudget++;
                    if (Math.abs(f.x - bx) < 1e-9 && Math.abs(f.y - by) < 1e-9
                            && Math.abs(f.w - bw) < 1e-9
                            && Math.abs(f.h - bh) < 1e-9) rectIsBox++;
                    double textW = Math.max(10, f.w - f.inL - f.inR);
                    double widest = 0;
                    for (DocModel.Para pp : e.paras) {
                        java.util.List<DocModel.Line> lines = DocModel.wrap(
                                SlideTextFit.scalePara(pp, e.fontScale),
                                textW, f.pxPerPt);
                        for (DocModel.Line ln : lines)
                            widest = Math.max(widest, ln.width);
                    }
                    if (widest <= textW + 0.5) lineFits++;
                    // drawn-text rectangle, mirroring Renderer anchor maths
                    double top = f.y + f.inT;
                    if (e.anchor == 1)
                        top = by + Math.max(f.inT, (bh - f.estH) / 2);
                    else if (e.anchor == 2)
                        top = by + Math.max(f.inT, bh - f.inB - f.estH);
                    top = Math.max(f.y + f.inT,
                            Math.min(top, f.y + f.h - f.inB - f.estH));
                    if (f.estH > f.h - f.inT - f.inB) top = f.y + f.inT;
                    trects.add(new double[]{f.x + f.inL, top,
                            Math.min(widest, textW),
                            Math.min(f.estH, f.allowedH)});
                }
                for (int a = 0; a < trects.size(); a++)
                    for (int b = a + 1; b < trects.size(); b++) {
                        double[] ra = trects.get(a), rb = trects.get(b);
                        double ox = Math.min(ra[0] + ra[2], rb[0] + rb[2])
                                - Math.max(ra[0], rb[0]);
                        double oy = Math.min(ra[1] + ra[3], rb[1] + rb[3])
                                - Math.max(ra[1], rb[1]);
                        if (ox > 0 && oy > 0) overlapSum[li] += ox * oy;
                    }
            }
            java.util.Collections.sort(mults);
            double median = mults.get(mults.size() / 2);
            System.out.println("font pptx level=" + levels3[li]
                    + " textElems=" + textElems + " fitsBudget=" + fitsBudget
                    + " rectIsBox=" + rectIsBox + " lineFits=" + lineFits
                    + " grown=" + grown + " shrunk=" + shrunk
                    + " medianMult=" + String.format("%.3f", median)
                    + " overlap=" + Math.round(overlapSum[li]));
            check("pptx fit rect is original box level " + levels3[li],
                    rectIsBox == textElems);
            if (li > 0) {
                check("pptx fits in-box budget level " + levels3[li],
                        fitsBudget == textElems);
                check("pptx line width inside box level " + levels3[li],
                        lineFits == textElems);
                // honest growth: in-box only, packed boxes grow
                // little; do not loosen overlap to chase this number
                check("pptx glyphs grow level " + levels3[li],
                        median > 1.0);
            }
        }
        check("pptx big overlap not worse than normal",
                overlapSum[1] <= overlapSum[0] * 1.05 + 200);
        check("pptx xbig overlap not worse than normal",
                overlapSum[2] <= overlapSum[0] * 1.05 + 200);

        // print ranges: write only requested pages, each once
        // (tai ticked page 1 of 2 on the Pantum and got repeats)
        java.util.List<int[]> req1 = new java.util.ArrayList<>();
        req1.add(new int[]{0, 0});
        check("print only ticked page",
                PrintRanges.pages(req1, 2).toString().equals("[0]"));
        java.util.List<int[]> reqAll = new java.util.ArrayList<>();
        reqAll.add(new int[]{0, Integer.MAX_VALUE});
        check("print ALL_PAGES clamped",
                PrintRanges.pages(reqAll, 2).toString().equals("[0, 1]"));
        java.util.List<int[]> reqDup = new java.util.ArrayList<>();
        reqDup.add(new int[]{0, 1});
        reqDup.add(new int[]{0, 0});
        reqDup.add(new int[]{1, 1});
        check("print overlapping ranges deduped",
                PrintRanges.pages(reqDup, 2).toString().equals("[0, 1]")
                && PrintRanges.normalize(reqDup, 2).size() == 1);
        java.util.List<int[]> reqSeg = new java.util.ArrayList<>();
        reqSeg.add(new int[]{3, 3});
        reqSeg.add(new int[]{0, 1});
        reqSeg.add(new int[]{9, 12});
        check("print segments sorted clamped",
                PrintRanges.pages(reqSeg, 4).toString().equals("[0, 1, 3]"));
        check("print empty request",
                PrintRanges.pages(new java.util.ArrayList<int[]>(), 2).isEmpty()
                && PrintRanges.pages(req1, 0).isEmpty());
        // v3.1: in-app scope choice + layout caching. tai's Pantum
        // preview auto-selects all 4 pages and the same sheet still
        // repeated, so the job itself must contain only the chosen
        // pages and later layouts must not claim content changed.
        check("print scope all pages",
                PrintRanges.selectedIndices(4, -1).toString().equals("[0, 1, 2, 3]")
                && PrintRanges.scopeLabel(4, -1).equals("全部4页"));
        check("print scope only first page",
                PrintRanges.selectedIndices(4, 0).toString().equals("[0]")
                && PrintRanges.scopeLabel(4, 0).equals("只打印第1页"));
        check("print scope only third page",
                PrintRanges.selectedIndices(4, 2).toString().equals("[2]")
                && PrintRanges.scopeLabel(4, 2).equals("只打印第3页"));
        check("print scope clamped and empty",
                PrintRanges.selectedIndices(4, 99).toString().equals("[3]")
                && PrintRanges.selectedIndices(0, -1).isEmpty()
                && PrintRanges.scopeLabel(1, -1).equals("共1页"));
        // 不打第一张（封面）: skip unit 0, never the only unit
        check("skip cover first unit",
                PrintRanges.firstUnitIndex(31, true) == 1
                && PrintRanges.firstUnitIndex(31, false) == 0
                && PrintRanges.firstUnitIndex(1, true) == 0
                && PrintRanges.firstUnitIndex(0, true) == 0);
        check("print layout changed only first time",
                PrintRanges.contentChanged(true)
                && !PrintRanges.contentChanged(false));

        // flow docs (DOCX/XLSX/TXT): bigger level -> more pages,
        // glyph size (pxPt) ratio == level
        int[] flowCount = new int[4];
        for (int i = 0; i < 4; i++) {
            flowCount[i] = FlowLayout.paginate(many, 1144, 1658,
                    FontScale.scaleFor(i)).size();
            System.out.println("font flow " + FontScale.LABELS[i]
                    + " pages=" + flowCount[i] + " glyphPx(12pt)="
                    + String.format("%.1f", 12 * FlowLayout.PX_PER_PT
                            * FontScale.scaleFor(i)));
        }
        check("flow bigger font more pages", flowCount[3] > flowCount[2]
                && flowCount[2] > flowCount[1]
                && flowCount[1] > flowCount[0]);
    }
}
