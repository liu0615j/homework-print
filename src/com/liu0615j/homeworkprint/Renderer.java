package com.liu0615j.homeworkprint;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Android Canvas rendering of slides and flow documents onto A4 pages. */
final class Renderer {
    private Renderer() {}

    static final Map<String, Bitmap> imageCache = new HashMap<>();

    static Bitmap decodeImage(byte[] bytes, String cacheKey) {
        if (bytes == null) return null;
        if (cacheKey != null && imageCache.containsKey(cacheKey))
            return imageCache.get(cacheKey);
        Bitmap bmp = null;
        try {
            if (TiffDecoder.isTiff(bytes)) {
                TiffDecoder.Image t = TiffDecoder.decode(bytes);
                bmp = Bitmap.createBitmap(t.argb, t.width, t.height,
                        Bitmap.Config.ARGB_8888);
            } else {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
                int sample = 1;
                // cap near 300dpi slide width so print stays sharp
                while (bounds.outWidth / sample > 2600
                        || bounds.outHeight / sample > 2600) sample *= 2;
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = sample;
                bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            }
        } catch (Throwable ignored) {
            bmp = null;
        }
        if (cacheKey != null) {
            if (imageCache.size() > 80) imageCache.clear();
            imageCache.put(cacheKey, bmp);
        }
        return bmp;
    }

    /** Paint for drawing source bitmaps (photos, PDF pages, slide images).
     *  Print renders get a mild contrast lift; black/white gets grey plus
     *  stronger contrast so pale print darkens instead of washing out. */
    static Paint bitmapPaint(boolean bw, boolean enhance) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        if (bw) {
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(0);
            float k = enhance ? 1.30f : 1.25f;
            float off = enhance ? -22f : -18f;
            cm.postConcat(new ColorMatrix(new float[]{
                    k, 0, 0, 0, off, 0, k, 0, 0, off, 0, 0, k, 0, off,
                    0, 0, 0, 1, 0}));
            paint.setColorFilter(new ColorMatrixColorFilter(cm));
        } else if (enhance) {
            ColorMatrix cm = new ColorMatrix(new float[]{
                    1.10f, 0, 0, 0, -7, 0, 1.10f, 0, 0, -7,
                    0, 0, 1.10f, 0, -7, 0, 0, 0, 1, 0});
            paint.setColorFilter(new ColorMatrixColorFilter(cm));
        }
        return paint;
    }

    // ---------- PPTX slide ----------
    static void drawSlide(Canvas c, PptxParser.Deck deck, PptxParser.Slide slide,
                          float bx, float by, float bw, float bh,
                          boolean bwMode, boolean enhance, double fontScale) {
        double k = Math.min(bw / deck.slideW, bh / deck.slideH);
        double ox = bx + (bw - deck.slideW * k) / 2;
        double oy = by + (bh - deck.slideH * k) / 2;
        Paint paint = bitmapPaint(bwMode, enhance);
        c.save();
        c.clipRect(bx, by, bx + bw, by + bh);
        paint.setStyle(Paint.Style.FILL);
        paint.setColorFilter(null);
        paint.setColor(Enhance.printColor(
                slide.bgColor != null ? slide.bgColor : Color.WHITE,
                bwMode, enhance, false));
        c.drawRect((float) ox, (float) oy,
                (float) (ox + deck.slideW * k), (float) (oy + deck.slideH * k), paint);
        if (slide.bgImagePath != null) {
            Bitmap img = decodeImage(deck.pack.get(slide.bgImagePath),
                    System.identityHashCode(deck) + ":" + slide.bgImagePath);
            if (img != null) {
                paint.setColorFilter(bitmapPaint(bwMode, enhance).getColorFilter());
                c.drawBitmap(img, null, new RectF((float) ox, (float) oy,
                        (float) (ox + deck.slideW * k), (float) (oy + deck.slideH * k)), paint);
                paint.setColorFilter(null);
            }
        }
        for (int i = 0; i < slide.elems.size(); i++)
            drawElem(c, deck, slide, i, ox, oy, k, paint, bwMode, enhance, fontScale);
        c.restore();
    }

    private static void drawElem(Canvas c, PptxParser.Deck deck, PptxParser.Slide slide,
                                 int idx, double ox, double oy, double k, Paint paint,
                                 boolean bwMode, boolean enhance, double fontScale) {
        PptxParser.Elem e = slide.elems.get(idx);
        float x = (float) (ox + e.x * k), y = (float) (oy + e.y * k);
        float w = (float) (e.w * k), h = (float) (e.h * k);
        c.save();
        if (e.rot != 0 || e.flipH || e.flipV) {
            c.translate(x + w / 2, y + h / 2);
            if (e.rot != 0) c.rotate((float) e.rot);
            c.scale(e.flipH ? -1 : 1, e.flipV ? -1 : 1);
            c.translate(-(x + w / 2), -(y + h / 2));
        }
        if (e.imagePath != null) {
            Bitmap img = decodeImage(deck.pack.get(e.imagePath),
                    System.identityHashCode(deck) + ":" + e.imagePath);
            if (img != null) {
                paint.setColorFilter(bitmapPaint(bwMode, enhance).getColorFilter());
                c.drawBitmap(img, null, new RectF(x, y, x + w, y + h), paint);
                paint.setColorFilter(null);
            }
        }
        if (e.fill != null && e.type != PptxParser.Elem.Type.PIC && e.imagePath == null) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Enhance.printColor(e.fill, bwMode, enhance, false));
            drawGeom(c, e.geom, x, y, w, h, paint);
        }
        if (e.lineColor != null) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Enhance.printColor(e.lineColor, bwMode, enhance, true));
            paint.setStrokeWidth((float) Math.max(1, e.lineWidthPt * 12700 * k));
            drawGeom(c, e.geom, x, y, w, h, paint);
        }
        if (e.paras != null && !e.hideText)
            drawSlideText(c, deck, slide, idx, x, y, w, h, k, bwMode, enhance, fontScale);
        c.restore();
    }

    private static void drawGeom(Canvas c, String geom, float x, float y,
                                 float w, float h, Paint paint) {
        RectF r = new RectF(x, y, x + w, y + h);
        if (geom.equals("ellipse") || geom.equals("circle")) {
            c.drawOval(r, paint);
        } else if (geom.contains("roundRect") || geom.contains("Callout")) {
            float rad = Math.min(w, h) * 0.15f;
            c.drawRoundRect(r, rad, rad, paint);
        } else if (geom.equals("triangle")) {
            Path p = new Path();
            p.moveTo(x + w / 2, y); p.lineTo(x, y + h); p.lineTo(x + w, y + h); p.close();
            c.drawPath(p, paint);
        } else if (geom.equals("diamond")) {
            Path p = new Path();
            p.moveTo(x + w / 2, y); p.lineTo(x + w, y + h / 2);
            p.lineTo(x + w / 2, y + h); p.lineTo(x, y + h / 2); p.close();
            c.drawPath(p, paint);
        } else if (geom.equals("line") || geom.startsWith("straightConnector")
                || geom.startsWith("bentConnector") || geom.startsWith("curvedConnector")) {
            paint.setStyle(Paint.Style.STROKE);
            c.drawLine(x, y, x + w, y + h, paint);
        } else {
            c.drawRect(r, paint);
        }
    }

    private static void drawSlideText(Canvas c, PptxParser.Deck deck,
                                      PptxParser.Slide slide, int idx,
                                      float x, float y, float w, float h, double k,
                                      boolean bwMode, boolean enhance, double fontScale) {
        PptxParser.Elem e = slide.elems.get(idx);
        // Bigger levels grow only inside the original box (spare
        // height + tighter leading + smaller effective insets),
        // fitted so text never leaves the box onto neighbours
        // (v2.8 applied the full level and overlapped into a pile;
        // v2.9 expanded into "free" space around the box and still
        // overlapped pictures/lines it had ignored).
        SlideTextFit.Fit fit = SlideTextFit.fit(slide, idx, deck.slideW, deck.slideH,
                x, y, w, h, k, fontScale);
        double pxPerPt = fit.pxPerPt;
        // draw with the exact effective insets the fit used
        float inL = (float) fit.inL, inT = (float) fit.inT;
        float inR = (float) fit.inR, inB = (float) fit.inB;
        double textW = Math.max(10, fit.w - inL - inR);
        double totalH = fit.estH;
        double cy = fit.y + inT;
        if (e.anchor == 1) cy = y + Math.max(inT, (h - totalH) / 2);
        else if (e.anchor == 2) cy = y + Math.max(inT, h - inB - totalH);
        // keep the text block inside the original box for any anchor
        cy = Math.max(fit.y + inT, Math.min(cy, fit.y + fit.h - inB - totalH));
        if (totalH > fit.h - inT - inB) cy = fit.y + inT;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setHinting(Paint.HINTING_ON);
        for (DocModel.Para p : e.paras) {
            List<DocModel.Line> lines =
                    DocModel.wrap(SlideTextFit.scalePara(p, e.fontScale), textW, pxPerPt);
            for (DocModel.Line line : lines) {
                double lineH = SlideTextFit.lineHeight(p, line.sizePt, pxPerPt, fit.leading);
                double lx = fit.x + inL;
                if (p.align == 1) lx = fit.x + inL + (textW - line.width) / 2;
                else if (p.align == 2) lx = fit.x + inL + (textW - line.width);
                double baseline = cy + line.sizePt * pxPerPt * 1.05;
                for (DocModel.Run run : line.runs) {
                    float size = (float) Math.max(4, run.sizePt * pxPerPt);
                    paint.setTextSize(size);
                    paint.setTypeface(run.bold
                            ? Typeface.create(Typeface.SERIF, Typeface.BOLD)
                            : Typeface.SERIF);
                    paint.setColor(Enhance.printColor(run.color, bwMode, enhance, true));
                    double rw = DocModel.textWidth(run.text, run.sizePt * pxPerPt, run.bold);
                    float measured = paint.measureText(run.text);
                    if (measured > rw && measured > 0)
                        paint.setTextSize(Math.max(4f, size * (float) (rw / measured)));
                    c.drawText(run.text, (float) lx, (float) baseline, paint);
                    // second pass deepens anti-aliased edges on paper
                    if (enhance) c.drawText(run.text, (float) lx, (float) baseline, paint);
                    lx += rw;
                }
                cy += lineH;
            }
            cy += p.spaceAfterPt * pxPerPt
                    * SlideTextFit.spaceAfterScale(fit.leading);
        }
    }

    // ---------- Flow document page ----------
    static void drawFlowPage(Canvas c, List<FlowLayout.Placed> page,
                             float bx, float by, float bw, float scale, double fontScale,
                             boolean bwMode, boolean enhance) {
        double pxPt = FlowLayout.PX_PER_PT * fontScale * scale;
        Paint paint = bitmapPaint(bwMode, enhance);
        paint.setHinting(Paint.HINTING_ON);
        for (FlowLayout.Placed p : page) {
            float y = by + (float) (p.y * scale);
            switch (p.block.type) {
                case PARA:
                    drawFlowPara(c, p, bx, y, bw, scale, pxPt, paint, bwMode, enhance);
                    break;
                case IMAGE: {
                    Bitmap img = decodeImage(p.block.imageBytes,
                            "flow:" + System.identityHashCode(p.block));
                    float ih = (float) (p.height * scale);
                    if (img != null) {
                        paint.setColorFilter(
                                bitmapPaint(bwMode, enhance).getColorFilter());
                        float iw = bw;
                        float drawH = Math.min(ih, iw * img.getHeight() / img.getWidth());
                        c.drawBitmap(img, null,
                                new RectF(bx, y, bx + iw, y + drawH), paint);
                    }
                    break;
                }
                case TABLE:
                    drawFlowTable(c, p, bx, y, scale, pxPt, paint, bwMode, enhance);
                    break;
                default:
                    break;
            }
        }
    }

    private static void drawFlowPara(Canvas c, FlowLayout.Placed p, float bx, float y,
                                     float bw, float scale, double pxPt, Paint paint,
                                     boolean bwMode, boolean enhance) {
        double cy = y + p.block.para.spaceBeforePt * pxPt;
        for (DocModel.Line line : p.lines) {
            double lineH = line.sizePt * pxPt * p.block.para.lineSpacing;
            double lx = bx;
            double lineW = line.width * scale;
            if (p.block.para.align == 1) lx = bx + (bw - lineW) / 2;
            else if (p.block.para.align == 2) lx = bx + (bw - lineW);
            double baseline = cy + line.sizePt * pxPt * 0.95;
            for (DocModel.Run run : line.runs) {
                float size = (float) Math.max(4, run.sizePt * pxPt);
                paint.setTextSize(size);
                paint.setTypeface(run.bold
                        ? Typeface.create(Typeface.SERIF, Typeface.BOLD) : Typeface.SERIF);
                paint.setColorFilter(null);
                paint.setColor(Enhance.printColor(run.color, bwMode, enhance, true));
                paint.setUnderlineText(run.underline);
                double rw = DocModel.textWidth(run.text, run.sizePt * pxPt / scale, run.bold) * scale;
                float measured = paint.measureText(run.text);
                if (measured > rw && measured > 0)
                    paint.setTextSize(Math.max(4f, size * (float) (rw / measured)));
                c.drawText(run.text, (float) lx, (float) baseline, paint);
                if (enhance) c.drawText(run.text, (float) lx, (float) baseline, paint);
                lx += rw;
            }
            cy += lineH;
        }
        paint.setUnderlineText(false);
    }

    private static void drawFlowTable(Canvas c, FlowLayout.Placed p, float bx, float y,
                                      float scale, double pxPt, Paint paint,
                                      boolean bwMode, boolean enhance) {
        float totalW = 0;
        for (double cw : p.colWidths) totalW += (float) (cw * scale);
        float cy = y;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, scale));
        for (int r = 0; r < p.cellLines.size(); r++) {
            float rh = (float) (p.rowHeights[r] * scale);
            float cx = bx;
            for (int col = 0; col < p.colWidths.length; col++) {
                float cw = (float) (p.colWidths[col] * scale);
                paint.setColorFilter(null);
                paint.setColor(Enhance.printColor(Color.rgb(160, 160, 160),
                        bwMode, enhance, true));
                c.drawRect(cx, cy, cx + cw, cy + rh, paint);
                List<DocModel.Line> lines = p.cellLines.get(r).get(col);
                double ly = cy + 4 * scale;
                for (DocModel.Line line : lines) {
                    double lx = cx + 7 * scale;
                    double baseline = ly + line.sizePt * pxPt * 0.95;
                    for (DocModel.Run run : line.runs) {
                        float size = (float) Math.max(4, run.sizePt * pxPt);
                        paint.setStyle(Paint.Style.FILL);
                        paint.setTextSize(size);
                        paint.setTypeface(run.bold
                                ? Typeface.create(Typeface.SERIF, Typeface.BOLD)
                                : Typeface.SERIF);
                        paint.setColor(Enhance.printColor(run.color, bwMode, enhance, true));
                        double rw = DocModel.textWidth(run.text,
                                run.sizePt * pxPt / scale, run.bold) * scale;
                        float measured = paint.measureText(run.text);
                        if (measured > rw && measured > 0)
                            paint.setTextSize(Math.max(4f, size * (float) (rw / measured)));
                        c.drawText(run.text, (float) lx, (float) baseline, paint);
                        if (enhance)
                            c.drawText(run.text, (float) lx, (float) baseline, paint);
                        lx += rw;
                    }
                    ly += line.sizePt * pxPt * 1.25;
                }
                paint.setStyle(Paint.Style.STROKE);
                cx += cw;
            }
            cy += rh;
        }
    }
}
