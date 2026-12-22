package com.liu0615j.homeworkprint;

import java.util.Locale;
import java.util.Set;

/** Format detection by magic bytes first, then zip contents, then
 *  extension / mime. WeChat shares often have odd names, so never trust
 *  the extension alone. Pure Java. */
public final class FormatDetect {
    public enum Kind {
        IMAGE, PDF, PPTX, DOCX, XLSX, TXT, OLD_OFFICE, ARCHIVE, UNKNOWN
    }

    private FormatDetect() {}

    public static String label(Kind k) {
        switch (k) {
            case IMAGE: return "图片";
            case PDF: return "PDF";
            case PPTX: return "PPT课件";
            case DOCX: return "Word文档";
            case XLSX: return "Excel表格";
            case TXT: return "文本";
            case OLD_OFFICE: return "旧版Office文件";
            case ARCHIVE: return "压缩包";
            default: return "不认识的格式";
        }
    }

    /** head: first bytes of file (may be whole file). zipEntries: entry names
     *  if the file is a zip, else null. */
    public static Kind detect(byte[] head, String name, String mime, Set<String> zipEntries) {
        String ext = extOf(name);
        if (head != null && head.length >= 4) {
            if (starts(head, "%PDF")) return Kind.PDF;
            if (isImageMagic(head)) return Kind.IMAGE;
            // OLE2 compound file: old .ppt/.doc/.xls
            if ((head[0] & 0xFF) == 0xD0 && (head[1] & 0xFF) == 0xCF
                    && (head[2] & 0xFF) == 0x11 && (head[3] & 0xFF) == 0xE0)
                return Kind.OLD_OFFICE;
            if (starts(head, "Rar!")) return Kind.ARCHIVE;
            if (head.length >= 6 && (head[0] & 0xFF) == 0x37 && (head[1] & 0xFF) == 0x7A
                    && (head[2] & 0xFF) == 0xBC && (head[3] & 0xFF) == 0xAF)
                return Kind.ARCHIVE; // 7z
            if (head[0] == 'P' && head[1] == 'K') {
                if (zipEntries != null) {
                    if (zipEntries.contains("ppt/presentation.xml")) return Kind.PPTX;
                    if (zipEntries.contains("word/document.xml")) return Kind.DOCX;
                    if (zipEntries.contains("xl/workbook.xml")) return Kind.XLSX;
                    return Kind.ARCHIVE;
                }
                // zip but entries unknown: fall through to extension
                Kind byExt = byExtension(ext);
                if (byExt == Kind.PPTX || byExt == Kind.DOCX || byExt == Kind.XLSX) return byExt;
                return Kind.ARCHIVE;
            }
        }
        Kind byExt = byExtension(ext);
        if (byExt != Kind.UNKNOWN) return byExt;
        if (mime != null) {
            String m = mime.toLowerCase(Locale.US);
            if (m.startsWith("image/")) return Kind.IMAGE;
            if (m.equals("application/pdf")) return Kind.PDF;
            if (m.contains("presentationml")) return Kind.PPTX;
            if (m.contains("wordprocessingml")) return Kind.DOCX;
            if (m.contains("spreadsheetml")) return Kind.XLSX;
            if (m.equals("application/vnd.ms-powerpoint")
                    || m.equals("application/msword")
                    || m.equals("application/vnd.ms-excel")) return Kind.OLD_OFFICE;
            if (m.startsWith("text/")) return Kind.TXT;
            if (m.contains("zip") || m.contains("rar") || m.contains("7z")) return Kind.ARCHIVE;
        }
        if (head != null && looksLikeText(head)) return Kind.TXT;
        return Kind.UNKNOWN;
    }

    static boolean isImageMagic(byte[] h) {
        if (h.length >= 3 && (h[0] & 0xFF) == 0xFF && (h[1] & 0xFF) == 0xD8 && (h[2] & 0xFF) == 0xFF)
            return true; // jpeg
        if (h.length >= 8 && (h[0] & 0xFF) == 0x89 && h[1] == 'P' && h[2] == 'N' && h[3] == 'G')
            return true; // png
        if (starts(h, "GIF8")) return true;
        if (h.length >= 2 && h[0] == 'B' && h[1] == 'M') return true; // bmp
        if (h.length >= 12 && starts(h, "RIFF") && h[8] == 'W' && h[9] == 'E'
                && h[10] == 'B' && h[11] == 'P') return true; // webp
        return false;
    }

    static boolean starts(byte[] h, String magic) {
        if (h.length < magic.length()) return false;
        for (int i = 0; i < magic.length(); i++)
            if (h[i] != (byte) magic.charAt(i)) return false;
        return true;
    }

    static String extOf(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        return name.substring(dot + 1).toLowerCase(Locale.US);
    }

    static Kind byExtension(String ext) {
        switch (ext) {
            case "jpg": case "jpeg": case "png": case "webp": case "gif": case "bmp":
                return Kind.IMAGE;
            case "pdf": return Kind.PDF;
            case "pptx": case "ppsx": return Kind.PPTX;
            case "docx": return Kind.DOCX;
            case "xlsx": return Kind.XLSX;
            case "txt": case "md": case "log": case "csv": return Kind.TXT;
            case "ppt": case "doc": case "xls": case "pps": case "wps": case "et": case "dps":
                return Kind.OLD_OFFICE;
            case "zip": case "rar": case "7z": case "tar": case "gz": return Kind.ARCHIVE;
            default: return Kind.UNKNOWN;
        }
    }

    static boolean looksLikeText(byte[] h) {
        int n = Math.min(h.length, 2048);
        if (n == 0) return false;
        int bad = 0;
        for (int i = 0; i < n; i++) {
            int c = h[i] & 0xFF;
            if (c == 0) return false;
            if (c < 9 || (c > 13 && c < 32)) bad++;
        }
        return bad * 50 < n || bad == 0;
    }
}
