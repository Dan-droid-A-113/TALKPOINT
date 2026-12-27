package com.talkpoint;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * What the update page says about the newest version, and how it is fetched. The page is a small
 * text file, one "key=value" per line, with "new=" once for each thing that changed.
 *
 * Plain Java with no Android in it, so it can be tested on a computer.
 */
final class UpdateInfo {

    int code;                               // the version code, which only ever goes up
    String name = "", apk = "", sha256 = "";
    long size;
    final List<String> changes = new ArrayList<>();

    /** Null when anything is missing or odd. from is where the app file has to be: nowhere else is trusted. */
    static UpdateInfo parse(String page, String... from) {
        UpdateInfo u = new UpdateInfo();
        try {
            for (String line : page.replace("\uFEFF", "").split("\\r?\\n")) {
                int eq = line.indexOf('=');
                if (eq < 1 || line.startsWith("#")) continue;
                String k = line.substring(0, eq).trim(), v = line.substring(eq + 1).trim();
                switch (k) {
                    case "code": u.code = Integer.parseInt(v); break;
                    case "name": u.name = v; break;
                    case "apk": u.apk = v; break;
                    case "size": u.size = Long.parseLong(v); break;
                    case "sha256": u.sha256 = v.toLowerCase(java.util.Locale.ROOT); break;
                    case "new": if (!v.isEmpty() && u.changes.size() < 8) u.changes.add(v.length() > 160 ? v.substring(0, 160) : v); break;
                    default: break;
                }
            }
        } catch (NumberFormatException e) { return null; }
        boolean trusted = false;
        for (String f : from) trusted |= u.apk.startsWith(f) && u.apk.matches("https://[A-Za-z0-9/._-]+") && !u.apk.contains("..");         // no "%2e%2e" either
        boolean fine = u.code > 0 && u.name.matches("\\d+(\\.\\d+){1,3}") && trusted && u.sha256.matches("[0-9a-f]{64}")
                && u.size > 100_000 && u.size < 600_000_000L;
        return fine ? u : null;
    }

    /** A small text page. */
    static String read(String url) throws IOException {
        HttpURLConnection c = open(url, 0);
        try {
            if (c.getResponseCode() != 200) throw new IOException("the update page answered " + c.getResponseCode());
            InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096];
            for (int n; (n = in.read(b)) > 0; ) {
                out.write(b, 0, n);
                if (out.size() > 64_000) throw new IOException("the update page is too long");
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally { c.disconnect(); }
    }

    /**
     * Fetches the app file into to, going on from where an earlier try stopped. Returns only when the
     * file is complete and is exactly the one the update page described; otherwise it throws.
     */
    void download(File to, IntConsumer percent, BooleanSupplier stop) throws IOException {
        if (to.length() == size && matches(to)) { percent.accept(100); return; }
        if (to.length() >= size && !to.delete()) throw new IOException("can't replace the old download");
        for (int tries = 0; ; tries++) {
            try { fetch(to, percent, stop); break; }
            catch (IOException e) {
                // Networks drop out. Go on from there, unless it's been asked to stop or nothing helps.
                if (stop.getAsBoolean() || tries >= 4) throw e;
                try { Thread.sleep(800L * (tries + 1)); } catch (InterruptedException i) { throw e; }
            }
        }
        if (!matches(to)) { to.delete(); throw new IOException("the download was damaged. Try again"); }
        percent.accept(100);
    }

    private void fetch(File to, IntConsumer percent, BooleanSupplier stop) throws IOException {
        long have = to.length();
        if (have == size) return;
        HttpURLConnection c = open(apk, have);
        try (RandomAccessFile out = new RandomAccessFile(to, "rw")) {
            int r = c.getResponseCode();
            if (r == 200) have = 0;                                 // it doesn't do "go on from there": start again
            else if (r != 206) throw new IOException("the download answered " + r);
            out.setLength(have);
            out.seek(have);
            InputStream in = c.getInputStream();
            byte[] b = new byte[64 * 1024];
            int last = -1;
            for (int n; (n = in.read(b)) > 0; ) {
                if (stop.getAsBoolean()) throw new IOException("stopped");
                if (have + n > size) throw new IOException("the file is bigger than it should be");
                out.write(b, 0, n);
                have += n;
                int p = (int) (have * 99 / size);
                if (p != last) percent.accept(last = p);
            }
            if (have < size) throw new IOException("the connection dropped");
        } finally { c.disconnect(); }
    }

    boolean matches(File f) throws IOException {
        if (f.length() != size) return false;
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[64 * 1024];
            for (int n; (n = in.read(b)) > 0; ) d.update(b, 0, n);
            StringBuilder s = new StringBuilder();
            for (byte x : d.digest()) s.append(String.format("%02x", x));
            return s.toString().equals(sha256);
        } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
    }

    private static HttpURLConnection open(String url, long from) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(20_000);
        c.setUseCaches(false);
        c.setRequestProperty("Accept-Encoding", "identity");
        if (from > 0) c.setRequestProperty("Range", "bytes=" + from + "-");
        return c;
    }
}
