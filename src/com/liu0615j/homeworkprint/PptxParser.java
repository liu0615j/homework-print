package com.liu0615j.homeworkprint;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Self-written PPTX parser (zip + tiny XML DOM). Pure Java.
 *  Produces a slide model: shapes/pictures/text with EMU coordinates,
 *  including slide-layout and slide-master inherited decorations. */
public final class PptxParser {
    public static final class Elem {
        public enum Type { SHAPE, PIC, TEXT }
        public Type type;
        public double x, y, w, h;          // EMU
        public double rot;                 // degrees
        public boolean flipH, flipV;
        public String geom = "rect";       // prstGeom name
        public Integer fill;               // ARGB or null = no fill
        public Integer lineColor;
        public double lineWidthPt;
        public String imagePath;           // zip entry for PIC / picture fill
        public List<DocModel.Para> paras;  // TEXT (also shape text)
        public int anchor;                 // 0 top, 1 middle, 2 bottom
        public double fontScale = 1.0;     // normAutofit
        public boolean hideText; // animation layer superseded by a later box
        public double insetL = 91440, insetT = 45720, insetR = 91440, insetB = 45720;
    }

    public static final class Slide {
        public final List<Elem> elems = new ArrayList<>();
        public Integer bgColor;
        public String bgImagePath;
        public String plainText() {
            StringBuilder sb = new StringBuilder();
            for (Elem e : elems) if (e.paras != null && !e.hideText)
                for (DocModel.Para p : e.paras) sb.append(p.plainText()).append('\n');
            return sb.toString();
        }
        public int picCount() {
            int n = 0;
            for (Elem e : elems) if (e.type == Elem.Type.PIC) n++;
            return n;
        }
    }

    public static final class Deck {
        public double slideW = 9144000, slideH = 5143500; // EMU, 16:9 default
        public final List<Slide> slides = new ArrayList<>();
        public ZipPack pack;
        public int deoverlapped; // text boxes safely moved apart for print
        public int deduped; // animation text layers hidden (last layer kept)
    }

    private final ZipPack pack;
    private final Map<String, Integer> themeColors = new HashMap<>();
    private final Map<String, String> clrMap = new HashMap<>();

    private PptxParser(ZipPack pack) { this.pack = pack; }

    public static Deck parse(byte[] data) throws IOException {
        ZipPack pack = ZipPack.read(data);
        return new PptxParser(pack).parseDeck();
    }

    private Deck parseDeck() throws IOException {
        Deck deck = new Deck();
        deck.pack = pack;
        byte[] presXml = pack.get("ppt/presentation.xml");
        if (presXml == null) throw new IOException("这个 PPT 文件读不了，让老师重新发一次。");
        MiniXml.Node pres = MiniXml.parse(presXml);
        MiniXml.Node sldSz = pres.find("sldSz");
        if (sldSz != null) {
            deck.slideW = num(sldSz.attr("cx"), deck.slideW);
            deck.slideH = num(sldSz.attr("cy"), deck.slideH);
        }
        loadTheme();
        Map<String, String> presRels = pack.rels("ppt/presentation.xml");
        // master clrMap (first master)
        for (String target : presRels.values()) {
            if (target.contains("slideMasters/")) { loadClrMap(target); break; }
        }
        MiniXml.Node sldIdLst = pres.find("sldIdLst");
        List<String> slidePaths = new ArrayList<>();
        if (sldIdLst != null) {
            for (MiniXml.Node id : sldIdLst.children("sldId")) {
                String rid = id.attr("r:id");
                if (rid == null) rid = id.attr("id");
                String path = presRels.get(rid);
                if (path != null) slidePaths.add(path);
            }
        }
        if (slidePaths.isEmpty()) {
            for (String name : pack.entries.keySet())
                if (name.matches("ppt/slides/slide\\d+\\.xml")) slidePaths.add(name);
            java.util.Collections.sort(slidePaths);
        }
        for (String path : slidePaths) deck.slides.add(parseSlide(path));
        for (Slide slide : deck.slides) {
            deck.deoverlapped += deoverlap(slide, deck.slideW, deck.slideH);
            deck.deduped += dedupeAnimationLayers(slide);
        }
        if (deck.slides.isEmpty()) throw new IOException("这个 PPT 里没有页面。");
        return deck;
    }

    private static boolean hasText(Elem e) {
        if (e.paras == null || e.hideText || e.rot != 0 || e.w <= 0 || e.h <= 0) return false;
        for (DocModel.Para p : e.paras)
            if (p.plainText().trim().length() >= 4) return true;
        return false;
    }

    private static double overlapArea(Elem a, double bx, double by, double bw, double bh) {
        double ox = Math.min(a.x + a.w, bx + bw) - Math.max(a.x, bx);
        double oy = Math.min(a.y + a.h, by + bh) - Math.max(a.y, by);
        return (ox > 0 && oy > 0) ? ox * oy : 0;
    }

    /**
     * Animation decks stack text boxes in the same spot (shown one after
     * another on screen, all at once in print). Move a later box below the
     * earlier one ONLY when the destination is essentially empty, so print
     * never gets worse than the original overlap. Returns boxes moved.
     */
    public static int deoverlap(Slide slide, double slideW, double slideH) {
        int moved = 0;
        double slideArea = slideW * slideH;
        for (int i = 0; i < slide.elems.size(); i++) {
            Elem e = slide.elems.get(i);
            if (!hasText(e) || e.w * e.h < slideArea * 0.02) continue;
            double below = -1;
            for (int j = 0; j < i; j++) {
                Elem a = slide.elems.get(j);
                if (!hasText(a)) continue;
                double ov = overlapArea(a, e.x, e.y, e.w, e.h);
                double oy = Math.min(a.y + a.h, e.y + e.h) - Math.max(a.y, e.y);
                if (ov > 0.35 * Math.min(a.w * a.h, e.w * e.h)
                        && oy > 0.5 * Math.min(a.h, e.h))
                    below = Math.max(below, a.y + a.h);
            }
            if (below < 0) continue;
            double newY = below + slideH * 0.01;
            if (newY + e.h > slideH * 0.99) continue;
            boolean blocked = false;
            for (int j = 0; j < slide.elems.size() && !blocked; j++) {
                if (j == i) continue;
                Elem a = slide.elems.get(j);
                if (a.w <= 0 || a.h <= 0) continue;
                double ov = overlapArea(a, e.x, newY, e.w, e.h);
                if (ov <= 0) continue;
                double ratio = ov / Math.min(a.w * a.h, e.w * e.h);
                if (hasText(a) ? ratio > 0.10 : ratio > 0.15) blocked = true;
            }
            if (!blocked) {
                e.y = newY;
                if (e.fill == null) e.fill = 0xFFFFFFFF;
                moved++;
            }
        }
        return moved;
    }


    private static String textOf(Elem e) {
        StringBuilder sb = new StringBuilder();
        if (e.paras != null) for (DocModel.Para p : e.paras) sb.append(p.plainText());
        return sb.toString().trim();
    }

    /**
     * Animation steps often replace a text box with a near-identical box
     * in the same spot (e.g. the answer changes 8 -> 9). On screen only
     * one shows at a time; in print both draw on top of each other.
     * When a later box sits in essentially the same rectangle as an
     * earlier one (or repeats its text over it), hide the earlier
     * box's text and keep the last layer. Shape fill/outline of the
     * earlier box still draws, so bubbles stay. Returns layers hidden.
     */
    public static int dedupeAnimationLayers(Slide slide) {
        int hidden = 0;
        for (int i = 0; i < slide.elems.size(); i++) {
            Elem e = slide.elems.get(i);
            if (!hasText(e)) continue;
            String et = textOf(e);
            for (int j = 0; j < i; j++) {
                Elem a = slide.elems.get(j);
                if (!hasText(a)) continue;
                double ov = overlapArea(a, e.x, e.y, e.w, e.h);
                double ratio = ov / Math.min(a.w * a.h, e.w * e.h);
                boolean sameText = et.length() >= 4 && et.equals(textOf(a));
                double dcx = Math.abs((a.x + a.w / 2) - (e.x + e.w / 2));
                double dcy = Math.abs((a.y + a.h / 2) - (e.y + e.h / 2));
                boolean sameSpot = ratio > 0.7
                        && dcx < 0.18 * Math.min(a.w, e.w)
                        && dcy < 0.35 * Math.min(a.h, e.h)
                        && a.w < 1.55 * e.w && e.w < 1.55 * a.w
                        && a.h < 1.67 * e.h && e.h < 1.67 * a.h;
                if (sameSpot || (sameText && ratio > 0.3)) {
                    a.hideText = true;
                    hidden++;
                }
            }
        }
        return hidden;
    }

    private void loadTheme() {
        // first theme file wins; decks here use one visual theme
        for (String name : pack.entries.keySet()) {
            if (!name.matches("ppt/theme/theme\\d+\\.xml")) continue;
            try {
                MiniXml.Node theme = MiniXml.parse(pack.get(name));
                MiniXml.Node scheme = theme.find("clrScheme");
                if (scheme == null) continue;
                for (MiniXml.Node c : scheme.children) {
                    Integer col = colorOf(c);
                    if (col != null) themeColors.put(c.name, col);
                }
                if (!themeColors.isEmpty()) return;
            } catch (Exception ignored) { }
        }
    }

    private void loadClrMap(String masterPath) {
        try {
            byte[] xml = pack.get(masterPath);
            if (xml == null) return;
            MiniXml.Node master = MiniXml.parse(xml);
            MiniXml.Node map = master.find("clrMap");
            if (map != null) clrMap.putAll(map.attrs);
        } catch (Exception ignored) { }
    }

    private Slide parseSlide(String path) {
        Slide slide = new Slide();
        try {
            MiniXml.Node root = MiniXml.parse(pack.get(path));
            Map<String, String> rels = pack.rels(path);
            // inherited decorations: master, then layout, then the slide
            String layoutPath = null;
            for (Map.Entry<String, String> e : rels.entrySet())
                if (e.getValue().contains("slideLayouts/")) layoutPath = e.getValue();
            if (layoutPath != null) {
                Map<String, String> layoutRels = pack.rels(layoutPath);
                for (String target : layoutRels.values())
                    if (target.contains("slideMasters/"))
                        addInherited(slide, target, true);
                addInherited(slide, layoutPath, false);
            }
            MiniXml.Node cSld = root.find("cSld");
            if (cSld != null) {
                MiniXml.Node bg = cSld.child("bg");
                if (bg != null) parseBg(slide, bg, rels);
                MiniXml.Node tree = cSld.child("spTree");
                if (tree != null) walkTree(tree, rels, slide.elems,
                        new Transform(0, 0, 1, 1), false);
            }
        } catch (Exception ignored) {
            // one bad slide should not kill the deck; it renders blank
        }
        return slide;
    }

    private void addInherited(Slide slide, String path, boolean isMaster) {
        try {
            byte[] xml = pack.get(path);
            if (xml == null) return;
            MiniXml.Node root = MiniXml.parse(xml);
            Map<String, String> rels = pack.rels(path);
            MiniXml.Node cSld = root.find("cSld");
            if (cSld == null) return;
            if (slide.bgColor == null && slide.bgImagePath == null) {
                MiniXml.Node bg = cSld.child("bg");
                if (bg != null) parseBg(slide, bg, rels);
            }
            MiniXml.Node tree = cSld.child("spTree");
            if (tree != null) walkTree(tree, rels, slide.elems,
                    new Transform(0, 0, 1, 1), true);
        } catch (Exception ignored) { }
    }

    private void parseBg(Slide slide, MiniXml.Node bg, Map<String, String> rels) {
        MiniXml.Node blip = bg.find("blip");
        if (blip != null) {
            String rid = blip.attr("r:embed");
            if (rid != null && rels.containsKey(rid)) {
                slide.bgImagePath = rels.get(rid);
                return;
            }
        }
        Integer c = fillColor(bg);
        if (c != null) slide.bgColor = c;
    }

    private static final class Transform {
        final double ox, oy, sx, sy;
        Transform(double ox, double oy, double sx, double sy) {
            this.ox = ox; this.oy = oy; this.sx = sx; this.sy = sy;
        }
        double x(double v) { return ox + v * sx; }
        double y(double v) { return oy + v * sy; }
    }

    private void walkTree(MiniXml.Node tree, Map<String, String> rels,
                          List<Elem> out, Transform tr, boolean inherited) {
        for (MiniXml.Node node : tree.children) {
            switch (node.name) {
                case "grpSp": {
                    Transform child = tr;
                    MiniXml.Node xfrm = findXfrm(node);
                    if (xfrm != null) {
                        double[] off = offExt(xfrm, "off");
                        double[] ext = offExt(xfrm, "ext");
                        double[] chOff = offExt(xfrm, "chOff");
                        double[] chExt = offExt(xfrm, "chExt");
                        if (ext != null && chExt != null && chExt[0] != 0 && chExt[1] != 0) {
                            double sx = tr.sx * ext[0] / chExt[0];
                            double sy = tr.sy * ext[1] / chExt[1];
                            double ox = tr.x(off[0]) - chOff[0] * sx;
                            double oy = tr.y(off[1]) - chOff[1] * sy;
                            child = new Transform(ox, oy, sx, sy);
                        }
                    }
                    walkTree(node, rels, out, child, inherited);
                    break;
                }
                case "sp":
                case "cxnSp": {
                    if (inherited && isPlaceholder(node)) break;
                    Elem e = parseShape(node, rels, tr);
                    if (e != null) out.add(e);
                    break;
                }
                case "pic": {
                    if (inherited && isPlaceholder(node)) break;
                    Elem e = parsePic(node, rels, tr);
                    if (e != null) out.add(e);
                    break;
                }
                case "graphicFrame": {
                    Elem e = parseGraphicFrame(node, tr);
                    if (e != null) out.add(e);
                    break;
                }
                default:
                    break;
            }
        }
    }

    private boolean isPlaceholder(MiniXml.Node shape) {
        MiniXml.Node nvPr = shape.find("nvPr");
        return nvPr != null && nvPr.child("ph") != null;
    }

    private MiniXml.Node findXfrm(MiniXml.Node shape) {
        for (String holder : new String[]{"spPr", "grpSpPr"}) {
            MiniXml.Node h = shape.child(holder);
            if (h != null) {
                MiniXml.Node x = h.child("xfrm");
                if (x != null) return x;
            }
        }
        return null;
    }

    private double[] offExt(MiniXml.Node xfrm, String tag) {
        MiniXml.Node n = xfrm.child(tag);
        if (n == null) return null;
        String a = tag.startsWith("ch") || tag.equals("ext") ? "cx" : "x";
        String b = tag.startsWith("ch") || tag.equals("ext") ? "cy" : "y";
        if (tag.equals("off") || tag.equals("chOff")) { a = "x"; b = "y"; }
        return new double[]{num(n.attr(a), 0), num(n.attr(b), 0)};
    }

    private void applyXfrm(Elem e, MiniXml.Node shape, Transform tr) {
        MiniXml.Node xfrm = findXfrm(shape);
        if (xfrm == null) return;
        double[] off = offExt(xfrm, "off");
        double[] ext = offExt(xfrm, "ext");
        if (off != null) { e.x = tr.x(off[0]); e.y = tr.y(off[1]); }
        if (ext != null) { e.w = ext[0] * tr.sx; e.h = ext[1] * tr.sy; }
        e.rot = num(xfrm.attr("rot"), 0) / 60000.0;
        e.flipH = "1".equals(xfrm.attr("flipH"));
        e.flipV = "1".equals(xfrm.attr("flipV"));
    }

    private Elem parseShape(MiniXml.Node shape, Map<String, String> rels, Transform tr) {
        Elem e = new Elem();
        e.type = Elem.Type.SHAPE;
        applyXfrm(e, shape, tr);
        MiniXml.Node spPr = shape.child("spPr");
        if (spPr != null) {
            MiniXml.Node geom = spPr.child("prstGeom");
            if (geom != null && geom.attr("prst") != null) e.geom = geom.attr("prst");
            // Only a direct solidFill child is the shape fill; a solidFill
            // nested in <a:ln> is the border colour (speech bubbles here
            // have white fill + coloured border, picking the first
            // solidFill anywhere painted them solid purple/pink).
            if (spPr.child("noFill") == null && spPr.child("solidFill") != null)
                e.fill = fillColor(spPr.child("solidFill"));
            MiniXml.Node style = shape.child("style");
            if (e.fill == null && spPr.child("noFill") == null && style != null) {
                MiniXml.Node fillRef = style.child("fillRef");
                if (fillRef != null && num(fillRef.attr("idx"), 0) > 0)
                    e.fill = colorOf(fillRef);
            }
            MiniXml.Node blip = spPr.find("blip");
            if (blip != null) {
                String rid = blip.attr("r:embed");
                if (rid != null) e.imagePath = rels.get(rid);
            }
            MiniXml.Node ln = spPr.child("ln");
            if (ln != null && ln.child("noFill") == null
                    && ln.child("solidFill") != null) {
                e.lineColor = fillColor(ln.child("solidFill"));
                e.lineWidthPt = num(ln.attr("w"), 9525) / 12700.0;
            } else if (ln == null && style != null) {
                MiniXml.Node lnRef = style.child("lnRef");
                if (lnRef != null && num(lnRef.attr("idx"), 0) > 0) {
                    e.lineColor = colorOf(lnRef);
                    e.lineWidthPt = 1.0;
                }
            }
        }
        MiniXml.Node txBody = shape.child("txBody");
        if (txBody != null) {
            e.paras = parseParas(txBody);
            parseBodyPr(e, txBody);
            boolean hasText = false;
            for (DocModel.Para p : e.paras)
                if (!p.plainText().trim().isEmpty()) hasText = true;
            if (hasText && e.fill == null && e.imagePath == null)
                e.type = Elem.Type.TEXT;
        }
        if (e.w <= 0 || e.h <= 0) {
            // keep text even without geometry (placeholder fallback)
            if (e.paras == null || e.paras.isEmpty()) return null;
            e.w = 6000000; e.h = 800000;
        }
        return e;
    }

    private Elem parsePic(MiniXml.Node pic, Map<String, String> rels, Transform tr) {
        Elem e = new Elem();
        e.type = Elem.Type.PIC;
        applyXfrm(e, pic, tr);
        MiniXml.Node blip = pic.find("blip");
        if (blip != null) {
            String rid = blip.attr("r:embed");
            if (rid != null) e.imagePath = rels.get(rid);
        }
        if (e.imagePath == null || e.w <= 0 || e.h <= 0) return null;
        return e;
    }

    /** Tables inside graphicFrame: flatten cell text into one text elem. */
    private Elem parseGraphicFrame(MiniXml.Node frame, Transform tr) {
        MiniXml.Node tbl = frame.find("tbl");
        if (tbl == null) return null;
        Elem e = new Elem();
        e.type = Elem.Type.TEXT;
        MiniXml.Node xfrm = frame.child("xfrm");
        if (xfrm != null) {
            double[] off = offExt(xfrm, "off");
            double[] ext = offExt(xfrm, "ext");
            if (off != null) { e.x = tr.x(off[0]); e.y = tr.y(off[1]); }
            if (ext != null) { e.w = ext[0] * tr.sx; e.h = ext[1] * tr.sy; }
        }
        e.paras = new ArrayList<>();
        for (MiniXml.Node row : tbl.children("tr")) {
            StringBuilder sb = new StringBuilder();
            for (MiniXml.Node cell : row.children("tc")) {
                MiniXml.Node tx = cell.child("txBody");
                if (tx != null)
                    for (DocModel.Para p : parseParas(tx)) sb.append(p.plainText());
                sb.append("   ");
            }
            DocModel.Para p = new DocModel.Para();
            p.runs.add(new DocModel.Run(sb.toString().trim(), 14, false, 0xFF000000));
            e.paras.add(p);
        }
        return e.w > 0 ? e : null;
    }

    private void parseBodyPr(Elem e, MiniXml.Node txBody) {
        MiniXml.Node bodyPr = txBody.child("bodyPr");
        if (bodyPr == null) return;
        String anchor = bodyPr.attr("anchor");
        if ("ctr".equals(anchor)) e.anchor = 1;
        else if ("b".equals(anchor)) e.anchor = 2;
        e.insetL = num(bodyPr.attr("lIns"), e.insetL);
        e.insetT = num(bodyPr.attr("tIns"), e.insetT);
        e.insetR = num(bodyPr.attr("rIns"), e.insetR);
        e.insetB = num(bodyPr.attr("bIns"), e.insetB);
        MiniXml.Node norm = bodyPr.child("normAutofit");
        if (norm != null)
            e.fontScale = num(norm.attr("fontScale"), 100000) / 100000.0;
    }

    List<DocModel.Para> parseParas(MiniXml.Node txBody) {
        List<DocModel.Para> paras = new ArrayList<>();
        for (MiniXml.Node p : txBody.children("p")) {
            DocModel.Para para = new DocModel.Para();
            para.spaceAfterPt = 2;
            para.lineSpacing = 1.18;
            MiniXml.Node pPr = p.child("pPr");
            double defSize = 18;
            Integer defColor = null;
            boolean defBold = false;
            if (pPr != null) {
                String algn = pPr.attr("algn");
                if ("ctr".equals(algn)) para.align = 1;
                else if ("r".equals(algn)) para.align = 2;
                else if ("just".equals(algn)) para.align = 3;
                MiniXml.Node defRPr = pPr.child("defRPr");
                if (defRPr != null) {
                    defSize = num(defRPr.attr("sz"), defSize * 100) / 100.0;
                    defBold = "1".equals(defRPr.attr("b"));
                    defColor = fillColor(defRPr);
                }
                MiniXml.Node lnSpc = pPr.child("lnSpc");
                if (lnSpc != null) {
                    MiniXml.Node pct = lnSpc.child("spcPct");
                    if (pct != null) para.lineSpacing = num(pct.attr("val"), 100000) / 100000.0 * 1.2;
                }
            }
            for (MiniXml.Node child : p.children) {
                if (child.name.equals("r") || child.name.equals("fld")) {
                    MiniXml.Node t = child.child("t");
                    if (t == null) continue;
                    DocModel.Run run = new DocModel.Run();
                    run.text = t.text;
                    run.sizePt = defSize;
                    run.bold = defBold;
                    run.color = defColor != null ? defColor : 0xFF000000;
                    MiniXml.Node rPr = child.child("rPr");
                    if (rPr != null) {
                        if (rPr.attr("sz") != null)
                            run.sizePt = num(rPr.attr("sz"), run.sizePt * 100) / 100.0;
                        if (rPr.attr("b") != null) run.bold = "1".equals(rPr.attr("b"));
                        Integer c = fillColor(rPr);
                        if (c != null) run.color = c;
                    }
                    para.runs.add(run);
                } else if (child.name.equals("br")) {
                    DocModel.Run run = new DocModel.Run("\n", defSize, false, 0xFF000000);
                    para.runs.add(run);
                }
            }
            MiniXml.Node endPr = p.child("endParaRPr");
            if (para.runs.isEmpty() && endPr != null && endPr.attr("sz") != null) {
                DocModel.Run run = new DocModel.Run("", num(endPr.attr("sz"), 1800) / 100.0,
                        false, 0xFF000000);
                para.runs.add(run);
            }
            paras.add(para);
        }
        return paras;
    }

    /** First solidFill color under node, resolved through theme/clrMap. */
    Integer fillColor(MiniXml.Node node) {
        MiniXml.Node solid = node.name.equals("solidFill") ? node : node.find("solidFill");
        if (solid == null) return null;
        return colorOf(solid);
    }

    private Integer colorOf(MiniXml.Node holder) {
        for (MiniXml.Node c : holder.children) {
            Integer base = null;
            if (c.name.equals("srgbClr") && c.attr("val") != null) {
                try { base = 0xFF000000 | Integer.parseInt(c.attr("val"), 16); }
                catch (Exception ignored) { }
            } else if (c.name.equals("schemeClr") && c.attr("val") != null) {
                String key = c.attr("val");
                String mapped = clrMap.get(key);
                if (mapped != null) key = mapped;
                base = themeColors.get(key);
                if (base == null) base = defaultScheme(key);
            } else if (c.name.equals("sysClr")) {
                String last = c.attr("lastClr");
                if (last != null) {
                    try { base = 0xFF000000 | Integer.parseInt(last, 16); }
                    catch (Exception ignored) { }
                }
            }
            if (base != null) return applyColorMods(base, c);
        }
        return null;
    }

    private Integer defaultScheme(String key) {
        switch (key) {
            case "bg1": case "lt1": return 0xFFFFFFFF;
            case "tx1": case "dk1": return 0xFF000000;
            case "bg2": case "lt2": return 0xFFE7E6E6;
            case "tx2": case "dk2": return 0xFF44546A;
            case "accent1": return 0xFF4472C4;
            case "accent2": return 0xFFED7D31;
            case "accent3": return 0xFFA5A5A5;
            case "accent4": return 0xFFFFC000;
            case "accent5": return 0xFF5B9BD5;
            case "accent6": return 0xFF70AD47;
            default: return null;
        }
    }

    private int applyColorMods(int argb, MiniXml.Node clr) {
        double r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
        int a = (argb >>> 24) & 0xFF;
        for (MiniXml.Node mod : clr.children) {
            double v = num(mod.attr("val"), 100000) / 100000.0;
            switch (mod.name) {
                case "alpha": a = (int) Math.round(255 * v); break;
                case "tint":
                    r += (255 - r) * v; g += (255 - g) * v; b += (255 - b) * v;
                    break;
                case "shade": r *= v; g *= v; b *= v; break;
                case "lumMod": r *= v; g *= v; b *= v; break;
                case "lumOff":
                    r += 255 * v; g += 255 * v; b += 255 * v;
                    break;
                default: break;
            }
        }
        return (clamp255(a) << 24) | (clamp255((int) Math.round(r)) << 16)
                | (clamp255((int) Math.round(g)) << 8) | clamp255((int) Math.round(b));
    }

    private static int clamp255(int v) { return Math.max(0, Math.min(255, v)); }

    static double num(String s, double def) {
        if (s == null) return def;
        try { return Double.parseDouble(s.trim()); }
        catch (Exception e) { return def; }
    }
}
