package com.almaateeq.mukarrar;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** محرك المسح: يجمع الملفات، ثم يطابقها بالحجم، ثم ببصمة المحتوى. مطابقة حرفية تامة. */
final class Scanner {

    interface Out { void progress(String phase, int done, int total); }

    static final String QUARANTINE = "المكررات";

    private static final Set<String> IMG = set("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "dng", "tif", "tiff", "avif");
    private static final Set<String> VID = set("mp4", "mkv", "mov", "3gp", "avi", "webm", "m4v", "ts", "flv", "wmv", "mpg", "mpeg");
    private static final Set<String> AUD = set("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "amr", "wma", "mid", "3ga");
    private static final Pattern COPY = Pattern.compile(".*(\\(\\d+\\)|[Cc]opy|نسخة).*");

    volatile boolean cancel;

    private static Set<String> set(String... a) { return new HashSet<String>(Arrays.asList(a)); }

    static String typeOf(String name) {
        int i = name.lastIndexOf('.');
        String e = i < 0 ? "" : name.substring(i + 1).toLowerCase(java.util.Locale.ROOT);
        return IMG.contains(e) ? "image" : VID.contains(e) ? "video" : AUD.contains(e) ? "audio" : "other";
    }

    private static final class E {
        File f; long size, time; String type;
    }

    /** يعيد النتيجة JSON جاهزة للواجهة، أو null إن أُلغي المسح. */
    byte[] run(List<File> roots, Set<String> types, boolean hidden, Out out) throws Exception {
        // 1) الجمع
        Map<Long, ArrayList<E>> bySize = new HashMap<Long, ArrayList<E>>();
        ArrayDeque<File> stack = new ArrayDeque<File>();
        Set<String> skip = new HashSet<String>();
        for (File r : roots) {
            stack.push(r);
            skip.add(new File(r, "Android/data").getPath());
            skip.add(new File(r, "Android/obb").getPath());
            skip.add(new File(r, QUARANTINE).getPath());
        }
        int seen = 0;
        while (!stack.isEmpty()) {
            if (cancel) return null;
            File[] kids = stack.pop().listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                String n = k.getName();
                if (!hidden && n.startsWith(".")) continue;
                if (k.isDirectory()) {
                    if (!skip.contains(k.getPath())) stack.push(k);
                    continue;
                }
                long len = k.length();
                if (len == 0) continue;
                String t = typeOf(n);
                if (!types.contains(t)) continue;
                E e = new E();
                e.f = k; e.size = len; e.time = k.lastModified(); e.type = t;
                ArrayList<E> l = bySize.get(len);
                if (l == null) { l = new ArrayList<E>(2); bySize.put(len, l); }
                l.add(e);
                if (++seen % 400 == 0) out.progress("list", seen, 0);
            }
        }
        out.progress("list", seen, 0);

        // 2) المطابقة
        ArrayList<ArrayList<E>> cand = new ArrayList<ArrayList<E>>();
        int total = 0;
        for (ArrayList<E> l : bySize.values()) if (l.size() > 1) { cand.add(l); total += l.size(); }
        bySize = null;
        ArrayList<ArrayList<E>> groups = new ArrayList<ArrayList<E>>();
        byte[] buf = new byte[1 << 16];
        int done = 0;
        out.progress("hash", 0, total);
        for (ArrayList<E> l : cand) {
            Map<String, ArrayList<E>> quick = bucket(l, buf, true);
            if (quick == null) return null;
            for (ArrayList<E> q : quick.values()) {
                if (q.size() > 1) {
                    Map<String, ArrayList<E>> full = bucket(q, buf, false);
                    if (full == null) return null;
                    for (ArrayList<E> g : full.values()) if (g.size() > 1) groups.add(g);
                }
            }
            done += l.size();
            out.progress("hash", done, total);
        }

        // 3) الترتيب: الأصل أولًا
        final Comparator<E> origFirst = new Comparator<E>() {
            public int compare(E a, E b) {
                boolean ca = COPY.matcher(a.f.getName()).matches(), cb = COPY.matcher(b.f.getName()).matches();
                if (ca != cb) return ca ? 1 : -1;
                if (a.time != b.time) return a.time < b.time ? -1 : 1;
                return a.f.getPath().length() - b.f.getPath().length();
            }
        };
        for (ArrayList<E> g : groups) Collections.sort(g, origFirst);
        Collections.sort(groups, new Comparator<ArrayList<E>>() {
            public int compare(ArrayList<E> a, ArrayList<E> b) {
                long x = a.get(0).size * (a.size() - 1), y = b.get(0).size * (b.size() - 1);
                return x == y ? 0 : x < y ? 1 : -1;
            }
        });

        StringBuilder sb = new StringBuilder(groups.size() * 256 + 32);
        sb.append("{\"groups\":[");
        boolean firstG = true;
        for (ArrayList<E> g : groups) {
            if (!firstG) sb.append(',');
            firstG = false;
            sb.append("{\"type\":\"").append(g.get(0).type).append("\",\"size\":").append(g.get(0).size).append(",\"files\":[");
            for (int i = 0; i < g.size(); i++) {
                E e = g.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"id\":").append(JSONObject.quote(e.f.getPath()))
                  .append(",\"name\":").append(JSONObject.quote(e.f.getName()))
                  .append(",\"dir\":").append(JSONObject.quote(e.f.getParent() + "/"))
                  .append(",\"date\":").append(e.time).append('}');
            }
            sb.append("]}");
        }
        sb.append("]}");
        return sb.toString().getBytes("UTF-8");
    }

    private Map<String, ArrayList<E>> bucket(ArrayList<E> l, byte[] buf, boolean quick) {
        Map<String, ArrayList<E>> m = new HashMap<String, ArrayList<E>>();
        for (E e : l) {
            if (cancel) return null;
            String k;
            try { k = digest(e, buf, quick); } catch (Exception x) { continue; }
            if (k == null) return null;
            ArrayList<E> b = m.get(k);
            if (b == null) { b = new ArrayList<E>(2); m.put(k, b); }
            b.add(e);
        }
        return m;
    }

    /** quick: أول 16 ك.ب للفرز السريع. غير ذلك: الملف كله، فلا يُعدّ مكررًا إلا المتطابق حرفيًا. */
    private String digest(E e, byte[] buf, boolean quick) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        if (quick) {
            InputStream in = new FileInputStream(e.f);
            try { int n = in.read(buf, 0, 16384); if (n > 0) md.update(buf, 0, n); } finally { in.close(); }
        } else {
            InputStream in = new FileInputStream(e.f);
            try {
                int n;
                while ((n = in.read(buf)) > 0) { if (cancel) return null; md.update(buf, 0, n); }
            } finally { in.close(); }
        }
        byte[] d = md.digest();
        StringBuilder s = new StringBuilder(32);
        for (byte b : d) s.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return s.toString();
    }

    /** اسم غير مستعمل داخل مجلد «المكررات». */
    static File freeName(File dir, String name) throws IOException {
        File t = new File(dir, name);
        if (!t.exists()) return t;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; i < 100000; i++) {
            t = new File(dir, base + " (" + i + ")" + ext);
            if (!t.exists()) return t;
        }
        throw new IOException("no free name");
    }
}
