package com.liu0615j.homeworkprint;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Tiny XML DOM parser (pure Java, runs on JVM tests and Android alike).
 *  Enough for OOXML: elements, attributes, text, entities, CDATA. */
public final class MiniXml {
    public static final class Node {
        public final String name;              // local name, e.g. "sp"
        public final String qname;             // e.g. "p:sp"
        public final Map<String, String> attrs = new HashMap<>();
        public final List<Node> children = new ArrayList<>();
        public String text = "";
        Node(String qname) {
            this.qname = qname;
            int i = qname.indexOf(':');
            this.name = i >= 0 ? qname.substring(i + 1) : qname;
        }
        public String attr(String key) {
            String v = attrs.get(key);
            if (v != null) return v;
            // fall back to any namespaced variant, e.g. r:embed for "embed"
            for (Map.Entry<String, String> e : attrs.entrySet()) {
                String k = e.getKey();
                int i = k.indexOf(':');
                if (i >= 0 && k.substring(i + 1).equals(key)) return e.getValue();
            }
            return null;
        }
        public Node child(String local) {
            for (Node c : children) if (c.name.equals(local)) return c;
            return null;
        }
        public List<Node> children(String local) {
            List<Node> out = new ArrayList<>();
            for (Node c : children) if (c.name.equals(local)) out.add(c);
            return out;
        }
        /** Depth-first search for first descendant (including self) by local name. */
        public Node find(String local) {
            if (name.equals(local)) return this;
            for (Node c : children) { Node r = c.find(local); if (r != null) return r; }
            return null;
        }
        public void findAll(String local, List<Node> out) {
            if (name.equals(local)) out.add(this);
            for (Node c : children) c.findAll(local, out);
        }
        public String allText() {
            StringBuilder sb = new StringBuilder(text);
            for (Node c : children) sb.append(c.allText());
            return sb.toString();
        }
    }

    public static Node parse(byte[] xml) throws IOException {
        String s = new String(xml, Charset.forName("UTF-8"));
        return parse(s);
    }

    public static Node parse(String s) throws IOException {
        int[] pos = {0};
        Node root = new Node("root");
        parseInto(s, pos, root);
        for (Node c : root.children) return c;
        throw new IOException("empty xml");
    }

    private static void parseInto(String s, int[] pos, Node parent) throws IOException {
        int n = s.length();
        StringBuilder text = new StringBuilder();
        while (pos[0] < n) {
            int lt = s.indexOf('<', pos[0]);
            if (lt < 0) { text.append(s.substring(pos[0])); pos[0] = n; break; }
            if (lt > pos[0]) text.append(s.substring(pos[0], lt));
            if (s.startsWith("<!--", lt)) {
                int end = s.indexOf("-->", lt);
                pos[0] = end < 0 ? n : end + 3;
            } else if (s.startsWith("<![CDATA[", lt)) {
                int end = s.indexOf("]]>", lt);
                if (end < 0) end = n;
                text.append(s, lt + 9, end);
                pos[0] = Math.min(n, end + 3);
            } else if (s.startsWith("<?", lt) || s.startsWith("<!", lt)) {
                int end = s.indexOf('>', lt);
                pos[0] = end < 0 ? n : end + 1;
            } else if (s.startsWith("</", lt)) {
                int end = s.indexOf('>', lt);
                pos[0] = end < 0 ? n : end + 1;
                parent.text += decode(text.toString());
                return;
            } else {
                int end = tagEnd(s, lt);
                if (end < 0) throw new IOException("bad xml tag");
                String inside = s.substring(lt + 1, end).trim();
                boolean selfClose = inside.endsWith("/");
                if (selfClose) inside = inside.substring(0, inside.length() - 1).trim();
                int sp = firstSpace(inside);
                String qname = sp < 0 ? inside : inside.substring(0, sp);
                Node node = new Node(qname);
                if (sp >= 0) parseAttrs(inside.substring(sp + 1), node.attrs);
                parent.children.add(node);
                pos[0] = end + 1;
                if (!selfClose) parseInto(s, pos, node);
            }
        }
        parent.text += decode(text.toString());
    }

    private static int tagEnd(String s, int lt) {
        char quote = 0;
        for (int i = lt + 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) { if (c == quote) quote = 0; }
            else if (c == '"' || c == '\'') quote = c;
            else if (c == '>') return i;
        }
        return -1;
    }

    private static int firstSpace(String s) {
        for (int i = 0; i < s.length(); i++)
            if (Character.isWhitespace(s.charAt(i))) return i;
        return -1;
    }

    private static void parseAttrs(String s, Map<String, String> out) {
        int i = 0, n = s.length();
        while (i < n) {
            while (i < n && Character.isWhitespace(s.charAt(i))) i++;
            if (i >= n) break;
            int eq = s.indexOf('=', i);
            if (eq < 0) break;
            String key = s.substring(i, eq).trim();
            int q = eq + 1;
            while (q < n && Character.isWhitespace(s.charAt(q))) q++;
            if (q >= n) break;
            char quote = s.charAt(q);
            int end = s.indexOf(quote, q + 1);
            if (end < 0) end = n;
            out.put(key, decode(s.substring(q + 1, end)));
            i = end + 1;
        }
    }

    static String decode(String s) {
        if (s.indexOf('&') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '&') { sb.append(c); continue; }
            int semi = s.indexOf(';', i);
            if (semi < 0 || semi - i > 10) { sb.append(c); continue; }
            String ent = s.substring(i + 1, semi);
            if (ent.equals("amp")) sb.append('&');
            else if (ent.equals("lt")) sb.append('<');
            else if (ent.equals("gt")) sb.append('>');
            else if (ent.equals("quot")) sb.append('"');
            else if (ent.equals("apos")) sb.append('\'');
            else if (ent.startsWith("#x") || ent.startsWith("#X")) {
                try { sb.append((char) Integer.parseInt(ent.substring(2), 16)); }
                catch (Exception e) { sb.append(s, i, semi + 1); }
            } else if (ent.startsWith("#")) {
                try { sb.append((char) Integer.parseInt(ent.substring(1))); }
                catch (Exception e) { sb.append(s, i, semi + 1); }
            } else sb.append(s, i, semi + 1);
            i = semi;
        }
        return sb.toString();
    }
}

