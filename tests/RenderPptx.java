import com.liu0615j.homeworkprint.DocModel;
import com.liu0615j.homeworkprint.PptxParser;
import com.liu0615j.homeworkprint.TiffDecoder;
import com.liu0615j.homeworkprint.GridLayout;
import com.liu0615j.homeworkprint.FontScale;
import com.liu0615j.homeworkprint.SlideTextFit;
import com.liu0615j.homeworkprint.Enhance;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Desktop (AWT) render of parsed PPTX slides to PNG for visual checking.
 *  Mirrors the Android slide renderer geometry. Usage:
 *  RenderPptx <file.pptx> <outDir> [slideCount] */
public class RenderPptx {
    static double fontLevel = 1.0;
    static final Map<String, BufferedImage> imgCache = new HashMap<>();

    public static void main(String[] args) throws Exception {
        byte[] data = Files.readAllBytes(Paths.get(args[0]));
        PptxParser.Deck deck = PptxParser.parse(data);
        File outDir = new File(args[1]);
        outDir.mkdirs();
        int count = args.length > 2 ? Integer.parseInt(args[2]) : 2;
        String prefix = args.length > 3 ? args[3] : "app-render-";
        int pageW = args.length > 4 ? Integer.parseInt(args[4]) : 1240;
        fontLevel = args.length > 5 ? Double.parseDouble(args[5]) : 1.0;
        int pageH = (int) Math.round(1754.0 * pageW / 1240);
        double ratio = pageW / 1240.0;
        // A4 page, margin 48 layout units, auto grid (app default)
        double margin = 48 * ratio, gap = 24 * ratio;
        double contentW = pageW - margin * 2, contentH = pageH - margin * 2;
        int wantCols = args.length > 6 ? Integer.parseInt(args[6]) : 0;
        int wantRows = args.length > 7 ? Integer.parseInt(args[7]) : 0;
        int[] grid = GridLayout.choose(deck.slideW / deck.slideH,
                contentW, contentH, wantCols, wantRows, deck.slides.size());
        int cols = grid[0], rows = grid[1], perSheet = cols * rows;
        System.out.println("auto grid " + cols + "x" + rows + " pages="
                + (deck.slides.size() + perSheet - 1) / perSheet
                + " fill=" + GridLayout.fill(cols, rows, deck.slideW / deck.slideH,
                        contentW, contentH)
                + " deoverlapped=" + deck.deoverlapped);
        int pageNo = 0;
        for (int s = 0; s < Math.min(count, deck.slides.size()); s += perSheet) {
            pageNo++;
            BufferedImage page = new BufferedImage(pageW, pageH, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = page.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, pageW, pageH);
            double boxW = (contentW - gap * (cols - 1)) / cols;
            double boxH = (contentH - gap * (rows - 1)) / rows;
            for (int j = 0; j < perSheet && s + j < deck.slides.size(); j++) {
                double x = margin + (j % cols) * (boxW + gap);
                double y = margin + (j / cols) * (boxH + gap);
                drawSlide(g, deck, deck.slides.get(s + j), x, y, boxW, boxH);
                double k = Math.min(boxW / deck.slideW, boxH / deck.slideH);
                double fw = deck.slideW * k, fh = deck.slideH * k;
                g.setColor(new Color(Enhance.printColor(0xFFC0C0C0,
                        false, pageW >= 1240, true), true));
                g.drawRect((int) (x + (boxW - fw) / 2), (int) (y + (boxH - fh) / 2),
                        (int) fw, (int) fh);
            }
            g.dispose();
            File out = new File(outDir, prefix + pageNo + ".png");
            ImageIO.write(page, "png", out);
            System.out.println("wrote " + out.getPath());
        }
    }

    static void drawSlide(Graphics2D g, PptxParser.Deck deck, PptxParser.Slide slide,
                          double bx, double by, double bw, double bh) {
        double k = Math.min(bw / deck.slideW, bh / deck.slideH);
        double ox = bx + (bw - deck.slideW * k) / 2;
        double oy = by + (bh - deck.slideH * k) / 2;
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS,
                RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        java.awt.Shape oldClip = g.getClip();
        g.clipRect((int) bx, (int) by, (int) bw, (int) bh);
        g.setColor(slide.bgColor != null ? new Color(slide.bgColor, true) : Color.WHITE);
        g.fillRect((int) ox, (int) oy, (int) (deck.slideW * k), (int) (deck.slideH * k));
        if (slide.bgImagePath != null) {
            BufferedImage img = image(deck, slide.bgImagePath);
            if (img != null) g.drawImage(img, (int) ox, (int) oy,
                    (int) (deck.slideW * k), (int) (deck.slideH * k), null);
        }
        for (int i = 0; i < slide.elems.size(); i++) drawElem(g, deck, slide, i, ox, oy, k);
        g.setClip(oldClip);
    }

    static void drawElem(Graphics2D g, PptxParser.Deck deck, PptxParser.Slide slide,
                         int idx, double ox, double oy, double k) {
        PptxParser.Elem e = slide.elems.get(idx);
        double x = ox + e.x * k, y = oy + e.y * k, w = e.w * k, h = e.h * k;
        AffineTransform saved = g.getTransform();
        if (e.rot != 0 || e.flipH || e.flipV) {
            g.translate(x + w / 2, y + h / 2);
            if (e.rot != 0) g.rotate(Math.toRadians(e.rot));
            g.scale(e.flipH ? -1 : 1, e.flipV ? -1 : 1);
            g.translate(-(x + w / 2), -(y + h / 2));
        }
        if (e.type == PptxParser.Elem.Type.PIC || e.imagePath != null) {
            BufferedImage img = image(deck, e.imagePath);
            if (img != null) g.drawImage(img, (int) x, (int) y, (int) w, (int) h, null);
        }
        if (e.fill != null && e.type != PptxParser.Elem.Type.PIC && e.imagePath == null) {
            g.setColor(new Color(e.fill, true));
            fillGeom(g, e.geom, x, y, w, h);
        }
        if (e.lineColor != null) {
            g.setColor(new Color(e.lineColor, true));
            g.setStroke(new java.awt.BasicStroke(
                    (float) Math.max(1, e.lineWidthPt * 12700 * k)));
            strokeGeom(g, e.geom, x, y, w, h);
        }
        if (e.paras != null && !e.hideText) drawText(g, deck, slide, idx, x, y, w, h, k);
        g.setTransform(saved);
    }

    static void fillGeom(Graphics2D g, String geom, double x, double y, double w, double h) {
        if (geom.equals("ellipse") || geom.equals("circle"))
            g.fill(new Ellipse2D.Double(x, y, w, h));
        else if (geom.contains("roundRect") || geom.contains("Callout"))
            g.fill(new RoundRectangle2D.Double(x, y, w, h, Math.min(w, h) * 0.3, Math.min(w, h) * 0.3));
        else if (geom.equals("triangle")) {
            int[] xs = {(int) (x + w / 2), (int) x, (int) (x + w)};
            int[] ys = {(int) y, (int) (y + h), (int) (y + h)};
            g.fillPolygon(xs, ys, 3);
        } else if (geom.equals("diamond")) {
            int[] xs = {(int) (x + w / 2), (int) (x + w), (int) (x + w / 2), (int) x};
            int[] ys = {(int) y, (int) (y + h / 2), (int) (y + h), (int) (y + h / 2)};
            g.fillPolygon(xs, ys, 4);
        } else {
            g.fillRect((int) x, (int) y, (int) Math.ceil(w), (int) Math.ceil(h));
        }
    }

    static void strokeGeom(Graphics2D g, String geom, double x, double y, double w, double h) {
        if (geom.equals("ellipse") || geom.equals("circle"))
            g.draw(new Ellipse2D.Double(x, y, w, h));
        else if (geom.contains("roundRect") || geom.contains("Callout"))
            g.draw(new RoundRectangle2D.Double(x, y, w, h, Math.min(w, h) * 0.3, Math.min(w, h) * 0.3));
        else if (geom.equals("line") || geom.equals("straightConnector1"))
            g.drawLine((int) x, (int) y, (int) (x + w), (int) (y + h));
        else
            g.drawRect((int) x, (int) y, (int) w, (int) h);
    }

    static void drawText(Graphics2D g, PptxParser.Deck deck, PptxParser.Slide slide,
                         int idx, double x, double y, double w, double h, double k) {
        PptxParser.Elem e = slide.elems.get(idx);
        SlideTextFit.Fit fit = SlideTextFit.fit(slide, idx, deck.slideW, deck.slideH,
                x, y, w, h, k, fontLevel);
        double pxPerPt = fit.pxPerPt;
        // draw with the exact effective insets the fit used (mirrors Renderer)
        double inL = fit.inL, inT = fit.inT, inR = fit.inR, inB = fit.inB;
        double textW = Math.max(10, fit.w - inL - inR);
        double totalH = fit.estH;
        java.util.List<java.util.List<DocModel.Line>> allLines = new java.util.ArrayList<>();
        for (DocModel.Para p : e.paras) {
            DocModel.Para scaled = SlideTextFit.scalePara(p, e.fontScale);
            allLines.add(DocModel.wrap(scaled, textW, pxPerPt));
        }
        double cy = fit.y + inT;
        if (e.anchor == 1) cy = y + Math.max(inT, (h - totalH) / 2);
        else if (e.anchor == 2) cy = y + Math.max(inT, h - inB - totalH);
        cy = Math.max(fit.y + inT, Math.min(cy, fit.y + fit.h - inB - totalH));
        if (totalH > fit.h - inT - inB) cy = fit.y + inT;
        for (int pi = 0; pi < e.paras.size(); pi++) {
            DocModel.Para p = e.paras.get(pi);
            for (DocModel.Line line : allLines.get(pi)) {
                double lineH = SlideTextFit.lineHeight(p, line.sizePt, pxPerPt, fit.leading);
                double lx = fit.x + inL;
                if (p.align == 1) lx = fit.x + inL + (textW - line.width) / 2;
                else if (p.align == 2) lx = fit.x + inL + (textW - line.width);
                double baseline = cy + line.sizePt * pxPerPt * 1.0;
                for (DocModel.Run run : line.runs) {
                    float size = (float) (run.sizePt * pxPerPt);
                    if (size < 4) size = 4;
                    g.setFont(new Font("Noto Serif CJK SC",
                            run.bold ? Font.BOLD : Font.PLAIN, Math.round(size)));
                    g.setColor(new Color(Enhance.printColor(run.color,
                            false, true, true), true));
                    double rw = DocModel.textWidth(run.text, run.sizePt * pxPerPt, run.bold);
                    java.awt.FontMetrics fm = g.getFontMetrics();
                    int measured = fm.stringWidth(run.text);
                    if (measured > rw && measured > 0) {
                        float adj = size * (float) (rw / measured);
                        g.setFont(g.getFont().deriveFont(Math.max(4f, adj)));
                    }
                    g.drawString(run.text, (float) lx, (float) baseline);
                    lx += rw;
                }
                cy += lineH;
            }
            cy += p.spaceAfterPt * pxPerPt
                    * SlideTextFit.spaceAfterScale(fit.leading);
        }
    }

    static BufferedImage image(PptxParser.Deck deck, String path) {
        if (path == null) return null;
        if (imgCache.containsKey(path)) return imgCache.get(path);
        BufferedImage img = null;
        byte[] bytes = deck.pack.get(path);
        if (bytes != null) {
            try {
                if (TiffDecoder.isTiff(bytes)) {
                    TiffDecoder.Image t = TiffDecoder.decode(bytes);
                    img = new BufferedImage(t.width, t.height, BufferedImage.TYPE_INT_ARGB);
                    img.setRGB(0, 0, t.width, t.height, t.argb, 0, t.width);
                } else {
                    img = ImageIO.read(new ByteArrayInputStream(bytes));
                }
            } catch (Exception ignored) { }
        }
        imgCache.put(path, img);
        return img;
    }
}
