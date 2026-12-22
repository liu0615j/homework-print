package com.liu0615j.homeworkprint;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** OOXML zip package: all entries in memory (capped), rels resolution. */
public final class ZipPack {
    public final Map<String, byte[]> entries = new LinkedHashMap<>();

    static ZipPack read(byte[] data) throws IOException {
        ZipPack pack = new ZipPack();
        ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(data));
        ZipEntry e;
        long total = 0;
        byte[] buf = new byte[65536];
        while ((e = zin.getNextEntry()) != null) {
            if (e.isDirectory()) continue;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int r;
            while ((r = zin.read(buf)) > 0) {
                out.write(buf, 0, r);
                total += r;
                if (out.size() > 48L * 1024 * 1024 || total > 160L * 1024 * 1024)
                    throw new IOException("文件太大了，手机处理不了。");
            }
            pack.entries.put(normalize(e.getName()), out.toByteArray());
        }
        zin.close();
        if (pack.entries.isEmpty()) throw new IOException("这个文件读不了。");
        return pack;
    }

    static String normalize(String path) {
        path = path.replace('\\', '/');
        while (path.startsWith("/")) path = path.substring(1);
        List<String> parts = new ArrayList<>();
        for (String p : path.split("/")) {
            if (p.equals(".") || p.isEmpty()) continue;
            if (p.equals("..")) { if (!parts.isEmpty()) parts.remove(parts.size() - 1); }
            else parts.add(p);
        }
        StringBuilder sb = new StringBuilder();
        for (String p : parts) { if (sb.length() > 0) sb.append('/'); sb.append(p); }
        return sb.toString();
    }

    public byte[] get(String path) { return entries.get(normalize(path)); }
    boolean has(String path) { return entries.containsKey(normalize(path)); }

    /** id -> resolved target path for a part like ppt/slides/slide1.xml */
    Map<String, String> rels(String partPath) {
        Map<String, String> out = new HashMap<>();
        int slash = partPath.lastIndexOf('/');
        String dir = slash >= 0 ? partPath.substring(0, slash) : "";
        String file = slash >= 0 ? partPath.substring(slash + 1) : partPath;
        byte[] xml = get(dir + "/_rels/" + file + ".rels");
        if (xml == null) return out;
        try {
            MiniXml.Node root = MiniXml.parse(xml);
            List<MiniXml.Node> rels = new ArrayList<>();
            root.findAll("Relationship", rels);
            for (MiniXml.Node r : rels) {
                String id = r.attr("Id"), target = r.attr("Target");
                if (id == null || target == null) continue;
                if (target.startsWith("http:") || target.startsWith("https:")) continue;
                out.put(id, normalize(dir + "/" + target));
            }
        } catch (Exception ignored) { }
        return out;
    }

    static byte[] readAll(InputStream in, long cap) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int r;
        while ((r = in.read(buf)) > 0) {
            out.write(buf, 0, r);
            if (out.size() > cap) throw new IOException("文件太大了，手机处理不了。");
        }
        return out.toByteArray();
    }
}
