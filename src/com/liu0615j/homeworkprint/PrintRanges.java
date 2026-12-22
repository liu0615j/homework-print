package com.liu0615j.homeworkprint;

import java.util.ArrayList;
import java.util.List;

/** Which pages a print write must contain. Pure logic.
 *
 *  Android's print framework may call onWrite several times for one
 *  job (preview, then the pages the user ticked, possibly in
 *  segments). The adapter must write ONLY the requested ranges each
 *  time and report exactly those pages. The old adapter ignored the
 *  ranges, wrote every page on every call and reported all pages —
 *  tai ticked only page 1 of 2 in the Pantum preview and the same
 *  sheet came out several times.
 *
 *  v3.0 still repeated the same sheet on tai's Pantum even with the
 *  ranges honoured. Two more things therefore matter:
 *  (1) the document handed to the system contains ONLY the pages the
 *      user chose inside this app (all pages, or one named page), so
 *      nobody has to tick pages in the system preview; and
 *  (2) onLayout must report contentChanged=false after the first
 *      layout. Our A4 content never reflows when the system changes
 *      printer attributes, and reporting "changed" on every attribute
 *      change makes the framework throw away its cached document and
 *      ask for the same pages again and again. */
public final class PrintRanges {
    private PrintRanges() {}

    /** Layout content is fixed for the whole job: only the first
     *  layout is a change. Later printer-attribute changes (printer,
     *  colour, resolution) do not change our A4 pages, so the
     *  framework may reuse the document it already has instead of
     *  requesting the same pages repeatedly. */
    public static boolean contentChanged(boolean firstLayout) {
        return firstLayout;
    }

    /** Page indices for the job the user chose in-app: onlyIndex < 0
     *  means every page; otherwise just that one page (clamped). */
    public static List<Integer> selectedIndices(int pageCount, int onlyIndex) {
        List<Integer> out = new ArrayList<>();
        if (pageCount <= 0) return out;
        if (onlyIndex < 0) {
            for (int i = 0; i < pageCount; i++) out.add(i);
        } else {
            out.add(Math.max(0, Math.min(onlyIndex, pageCount - 1)));
        }
        return out;
    }

    /** First unit to lay out when the user ticks 不打第一张（封面）:
     *  skip unit 0 of a deck/PDF, but never skip the only unit. */
    public static int firstUnitIndex(int unitCount, boolean skipFirst) {
        return skipFirst && unitCount > 1 ? 1 : 0;
    }

    /** Short Chinese label naming the chosen scope, for the print
     *  job/document name so the system preview shows what will print. */
    public static String scopeLabel(int pageCount, int onlyIndex) {
        if (pageCount <= 1) return "共1页";
        if (onlyIndex < 0) return "全部" + pageCount + "页";
        int one = Math.max(0, Math.min(onlyIndex, pageCount - 1)) + 1;
        return "只打印第" + one + "页";
    }

    /** Normalize requested ranges against the page count: clamp to
     *  [0, pageCount-1] (ALL_PAGES arrives as end=Integer.MAX_VALUE),
     *  drop empty/invalid ranges, sort, merge overlapping or adjacent
     *  ranges so no page is ever written twice in one call.
     *  Input/output rows are {start, end} inclusive. */
    public static List<int[]> normalize(List<int[]> ranges, int pageCount) {
        List<int[]> out = new ArrayList<>();
        if (ranges == null || pageCount <= 0) return out;
        List<int[]> clamped = new ArrayList<>();
        for (int[] r : ranges) {
            if (r == null || r.length < 2) continue;
            int start = Math.max(0, Math.min(r[0], r[1]));
            int end = Math.min(pageCount - 1, Math.max(r[0], r[1]));
            if (start > pageCount - 1 || end < 0 || start > end) continue;
            clamped.add(new int[]{start, end});
        }
        java.util.Collections.sort(clamped, new java.util.Comparator<int[]>() {
            public int compare(int[] a, int[] b) {
                return a[0] != b[0] ? a[0] - b[0] : a[1] - b[1];
            }
        });
        for (int[] r : clamped) {
            if (!out.isEmpty() && r[0] <= out.get(out.size() - 1)[1] + 1) {
                int[] last = out.get(out.size() - 1);
                last[1] = Math.max(last[1], r[1]);
            } else {
                out.add(new int[]{r[0], r[1]});
            }
        }
        return out;
    }

    /** Page indices to write, in order, each exactly once. */
    public static List<Integer> pages(List<int[]> ranges, int pageCount) {
        List<Integer> out = new ArrayList<>();
        for (int[] r : normalize(ranges, pageCount))
            for (int i = r[0]; i <= r[1]; i++) out.add(i);
        return out;
    }
}
