package com.liu0615j.homeworkprint;

/** Full-screen preview paging + zoom maths. Pure Java, no Android types,
 *  so it is desktop-testable. Zoom 1 = whole A4 page fitted on screen;
 *  pan offsets are view pixels added to the centred fitted page. */
public final class PreviewMath {
    private PreviewMath() {}

    public static final double MIN_ZOOM = 1.0;
    public static final double MAX_ZOOM = 5.0;
    /** Double-tap jumps to this zoom (and back to 1 on the next tap). */
    public static final double DOUBLE_TAP_ZOOM = 2.5;
    /** Horizontal swipe (view px) needed to turn the page at zoom 1. */
    public static final double SWIPE_MIN_PX = 90;

    /** What tapping「看预览效果」should do right now. */
    public static final int PREVIEW_NONE = 0; // no file yet: explain
    public static final int PREVIEW_WAIT = 1; // re-rendering: open when done
    public static final int PREVIEW_OPEN = 2; // pages ready: open now

    /** A settings change re-renders asynchronously; opening the preview
     *  mid-render would show the old pages (about to be recycled), so
     *  wait for the fresh render instead. No file at all explains. */
    public static int previewAction(boolean hasFile, boolean rendering,
                                    int pageCount) {
        if (!hasFile) return PREVIEW_NONE;
        if (rendering) return PREVIEW_WAIT;
        return pageCount > 0 ? PREVIEW_OPEN : PREVIEW_NONE;
    }

    /** List-preview bitmap width for a sheet count. Every sheet's
     *  preview bitmap is held at once, so width shrinks as sheets
     *  grow (特大 one-slide-per-sheet turns a 31-slide deck into 31
     *  sheets; 31 x 800px previews would be ~112MB and risk OOM).
     *  Total preview pixels stay near 9M (~36MB) at any count;
     *  full-screen preview still renders one sheet hi-res. */
    public static int listPreviewWidth(int pageCount) {
        if (pageCount <= 0) return 800;
        double w = Math.sqrt(9000000.0 / pageCount / 1.4142);
        return (int) Math.max(240, Math.min(800, Math.round(w)));
    }

    /** Clamp a page index into [0, count-1]; -1 when there are no pages. */
    public static int clampPage(int index, int count) {
        if (count <= 0) return -1;
        return Math.max(0, Math.min(count - 1, index));
    }

    /** Page after moving delta pages, stopping at both ends (no wrap). */
    public static int movePage(int index, int delta, int count) {
        return clampPage(index + delta, count);
    }

    public static double clampZoom(double zoom) {
        if (Double.isNaN(zoom)) return MIN_ZOOM;
        return Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoom));
    }

    /** Pinch: zoom scaled by the finger-distance ratio, clamped. */
    public static double pinchZoom(double startZoom, double startDist, double dist) {
        if (startDist <= 0) return clampZoom(startZoom);
        return clampZoom(startZoom * dist / startDist);
    }

    /** Double-tap toggles between fit-page and a readable zoom. */
    public static double doubleTapZoom(double zoom) {
        return zoom > MIN_ZOOM + 0.01 ? MIN_ZOOM : DOUBLE_TAP_ZOOM;
    }

    /** Fitted page size {w,h} for a page of the given aspect (w/h)
     *  inside a view of viewW x viewH, centred by the caller. */
    public static double[] fitSize(double viewW, double viewH, double aspect) {
        if (viewW <= 0 || viewH <= 0 || aspect <= 0) return new double[]{0, 0};
        double w = Math.min(viewW, viewH * aspect);
        return new double[]{w, w / aspect};
    }

    /** Clamp pan offsets {dx,dy} so the zoomed page never leaves a gap:
     *  on each axis the page edge may not move inside the view edge, and
     *  when the page is smaller than the view it stays centred (pan 0). */
    public static double[] clampPan(double panX, double panY,
                                    double viewW, double viewH,
                                    double pageW, double pageH, double zoom) {
        double maxX = Math.max(0, (pageW * zoom - viewW) / 2);
        double maxY = Math.max(0, (pageH * zoom - viewH) / 2);
        return new double[]{
                Math.max(-maxX, Math.min(maxX, panX)),
                Math.max(-maxY, Math.min(maxY, panY))};
    }

    /** Swipe decision at fit zoom: -1 previous page, +1 next, 0 stay.
     *  Needs a mostly-horizontal drag past the threshold, so vertical
     *  scrolling / diagonal drags never turn the page by accident. */
    public static int swipeDelta(double dx, double dy) {
        if (Math.abs(dx) < SWIPE_MIN_PX) return 0;
        if (Math.abs(dx) < Math.abs(dy) * 1.5) return 0;
        return dx < 0 ? 1 : -1; // swipe left = next page
    }
}
