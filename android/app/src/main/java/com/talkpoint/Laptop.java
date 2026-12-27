package com.talkpoint;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * The paired computer, at the other end of the cable or on the same Wi-Fi (link/link.py). It gets one sentence and
 * says what came of it. Blocks, so never on the main thread. Plain Java. [feature: laptop]
 *
 * Pairing happens over the cable. There the phone also learns the computer's certificate, and from then on it
 * talks to nothing else: the key is only sent once the other side has proved to be that computer.
 */
final class Laptop {

    /** Where the cable comes out on the phone: adb reverse tcp:47800 tcp:47800 */
    static final String CABLE = "http://127.0.0.1:47800";

    static final class Answer {
        final boolean done;
        final String say;
        Answer(boolean done, String say) { this.done = done; this.say = say; }
    }

    /** What's kept: the key, what the computer calls itself, the fingerprint of its certificate, and where it was last on the Wi-Fi. */
    static final class Paired {
        final String key, name, pin, host;
        final int port;
        Paired(String key, String name, String pin, String host, int port) { this.key = key; this.name = name; this.pin = pin; this.host = host; this.port = port; }

        /** With what an answer says about it. A certificate that's known stays: only pairing again changes it. */
        Paired with(Object answer) {
            String n = Json.text(answer, "name"), p = Json.text(answer, "pin"), h = Json.text(answer, "host"), o = Json.text(answer, "port");
            boolean there = h.matches("\\d{1,3}(?:\\.\\d{1,3}){3}") && o.matches("\\d{2,5}") && Integer.parseInt(o) < 65536;
            return new Paired(key, n.isEmpty() ? name : n, !pin.isEmpty() || !p.matches("[0-9a-f]{64}") ? pin : p, there ? h : host, there ? Integer.parseInt(o) : port);
        }
        boolean same(Paired p) { return key.equals(p.key) && name.equals(p.name) && pin.equals(p.pin) && host.equals(p.host) && port == p.port; }
    }

    /** One network around the phone: the Wi-Fi it's on, or its own hotspot. */
    static abstract class Air {
        final String name;
        private final List<int[]> mine = new ArrayList<>();           // {address, how many bits are the network}

        Air(String name) { this.name = name; }

        /** One of the phone's own addresses on it. */
        void add(InetAddress a, int bits) { if (a instanceof Inet4Address && bits > 0 && bits < 31) mine.add(new int[] {number(a), bits}); }
        boolean empty() { return mine.isEmpty(); }

        /** Would this address be on it? */
        boolean near(InetAddress a) {
            if (a instanceof Inet4Address) for (int[] m : mine) if ((number(a) ^ m[0]) >>> 32 - m[1] == 0) return true;
            return false;
        }

        /** Addresses that reach everyone on it. */
        List<InetAddress> everyone() throws IOException {
            List<InetAddress> out = new ArrayList<>();
            for (int[] m : mine) out.add(InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(m[0] | -1 >>> m[1]).array()));
            return out;
        }

        URLConnection open(URL u) throws IOException { return u.openConnection(Proxy.NO_PROXY); }
        void use(DatagramSocket s) throws IOException { }

        private static int number(InetAddress a) { return ByteBuffer.wrap(a.getAddress()).getInt(); }
    }

    /** The laptop answered, and the answer is no. Another way to it wouldn't change that. */
    private static final class Refused extends IOException { Refused(String why) { super(why); } }

    private final String cable;
    private final Air[] airs;
    private Paired known;
    private String via = "";

    Laptop(String cable, Paired known, Air... airs) { this.cable = cable; this.known = known; this.airs = airs; }

    /** Asks the laptop on the cable to show its six digits. They're only ever on its own screen. */
    static void knock(String cable, String phone) throws IOException {
        try { ask(plain(cable + "/pair"), 800, "", null, Json.write(Json.map("code", "", "name", phone))); }
        catch (Refused e) { throw e; }
        catch (IOException e) { throw new IOException("The laptop doesn't answer yet. Is the cable in and the link open?"); }
    }

    static Paired pair(String cable, String code, String phone) throws IOException {
        Object o;
        try { o = ask(plain(cable + "/pair"), 800, "", null, Json.write(Json.map("code", code, "name", phone))); }
        catch (Refused e) { throw e; }
        catch (IOException e) { throw new IOException("The laptop doesn't answer. Is the cable in and the link open?"); }
        String k = Json.text(o, "key"), n = Json.text(o, "name");
        if (k.isEmpty() || n.isEmpty()) throw new IOException("The laptop's answer couldn't be read");
        return new Paired(k, n, "", "", 0).with(o);
    }

    /** What's known now. An answer can bring a new name or a new address. */
    Paired known() { return known; }
    /** "the cable", "Wi-Fi" or "the hotspot", after an answer. */
    String via() { return via; }

    /** What it's called now. Throws when it isn't there. */
    String name() throws IOException { reach("/hello", null); return known.name; }

    Answer run(String text) throws IOException { return run(text, false); }

    /** free: said without any name, so the laptop only does it when it knows exactly what's meant. */
    Answer run(String text, boolean free) throws IOException {
        // The same id whichever way it goes: a request that arrives twice is done once.
        Object o = reach("/do", Json.write(free ? Json.map("text", text, "id", UUID.randomUUID().toString(), "free", true) : Json.map("text", text, "id", UUID.randomUUID().toString())));
        return new Answer("true".equals(Json.text(o, "done")), Json.text(o, "say"));
    }

    /** The cable, then where it was last on the Wi-Fi, then wherever it says it is. */
    private Object reach(String path, String body) throws IOException {
        SSLSocketFactory only = known.pin.isEmpty() ? null : only(known.pin);
        boolean slow = false, other = false;
        try { return heard("the cable", ask(plain((only == null ? cable : cable.replaceFirst("^http:", "https:")) + path), 800, known.key, only, body)); }
        catch (Refused e) { throw e; }
        catch (IOException e) { slow = tooLong(e); other = stranger(e); }
        absent = !other && !slow;
        if (only == null) throw new IOException(slow ? "The laptop took too long" : "The laptop doesn't answer. Is the cable in and the link open?");
        if (airs.length == 0) throw new IOException(other ? NEW : slow ? "The laptop took too long" : "The laptop doesn't answer. Is the cable in and the link open? This phone has no Wi-Fi or hotspot on");
        for (int i = 0; i < 2 * airs.length; i++) {
            Air air = airs[i / 2];
            InetSocketAddress at = i % 2 != 0 ? find(air) : known.host.isEmpty() ? null : new InetSocketAddress(known.host, known.port);
            if (at == null || !air.near(at.getAddress())) continue;            // an address from home is no use on the hotspot
            try { return heard(air.name, ask(air.open(new URL("https://" + at.getAddress().getHostAddress() + ":" + at.getPort() + path)), 1500, known.key, only, body)); }
            catch (Refused e) { throw e; }
            catch (IOException e) { slow |= tooLong(e); other |= stranger(e); }
        }
        absent = !other && !slow;
        throw new IOException(other ? NEW : slow ? "The laptop took too long" : "The laptop doesn't answer. Is its link open, and is it on the same Wi-Fi or this phone's hotspot?");
    }

    private boolean absent;

    /** Nobody was there at all. Not: it said no, it isn't the paired one, or it took too long and may have done it. */
    boolean absent(IOException e) { return absent && !(e instanceof Refused); }

    private static final String NEW = "The laptop can't prove it's the one you paired. Pair it again over the cable";

    private Object heard(String way, Object answer) { via = way; known = known.with(answer); return answer; }

    private static boolean tooLong(Throwable e) { return e instanceof java.net.SocketTimeoutException && String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT).startsWith("read"); }

    private static boolean stranger(Throwable e) {
        for (int i = 0; e != null && i < 8; i++, e = e.getCause()) if (e instanceof CertificateException && STRANGER.equals(e.getMessage())) return true;
        return false;
    }

    private static URLConnection plain(String address) throws IOException { return new URL(address).openConnection(Proxy.NO_PROXY); }

    // ------------------------------------------------------------------ is it really that one

    private static final String STRANGER = "another computer";

    /**
     * Trusts one certificate and no other, so it doesn't matter who signed it or what address it's at. The computer
     * proves in the handshake that it has the private key, before anything is sent to it.
     */
    private static SSLSocketFactory only(final String pin) throws IOException {
        X509TrustManager t = new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException { throw new CertificateException(STRANGER); }
            @Override public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                if (chain == null || chain.length == 0 || !MessageDigest.isEqual(hex(sha256(chain[0].getEncoded())).getBytes(StandardCharsets.US_ASCII), pin.getBytes(StandardCharsets.US_ASCII)))
                    throw new CertificateException(STRANGER);
            }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        try {
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(null, new TrustManager[] {t}, null);
            return c.getSocketFactory();
        } catch (GeneralSecurityException e) { throw new IOException("This phone can't make a safe connection"); }
    }

    static byte[] sha256(byte[] b) {
        try { return MessageDigest.getInstance("SHA-256").digest(b); } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(Character.forDigit(x >> 4 & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }

    // ------------------------------------------------------------------ where is it

    private static final byte[] MARK = "tpl1".getBytes(StandardCharsets.US_ASCII);

    /** Calls out on a network. Only the paired computer understands the call, and only its answer counts. Null when it's quiet. */
    private InetSocketAddress find(Air air) {
        try (DatagramSocket s = new DatagramSocket()) {
            s.setBroadcast(true);
            air.use(s);
            byte[] print = hex(sha256(known.key.getBytes(StandardCharsets.UTF_8))).getBytes(StandardCharsets.US_ASCII), nonce = new byte[16];
            new SecureRandom().nextBytes(nonce);
            byte[] call = join(MARK, nonce, seal(print, "find".getBytes(StandardCharsets.US_ASCII), nonce)), in = new byte[64];
            for (int tries = 0; tries < 3; tries++) {
                for (InetAddress a : air.everyone()) {
                    try { s.send(new DatagramPacket(call, call.length, a, known.port > 0 ? known.port : 47801)); } catch (IOException e) { /* the next one may do */ }
                }
                long until = System.nanoTime() + 400_000_000L;
                for (long left; (left = (until - System.nanoTime()) / 1_000_000) > 0; ) {
                    s.setSoTimeout((int) left);
                    DatagramPacket p = new DatagramPacket(in, in.length);
                    try { s.receive(p); } catch (java.net.SocketTimeoutException e) { break; }
                    byte[] got = Arrays.copyOf(in, p.getLength());
                    if (got.length != 22) continue;
                    byte[] port = Arrays.copyOfRange(got, 4, 6);
                    if (MessageDigest.isEqual(got, join(MARK, port, seal(print, join("here".getBytes(StandardCharsets.US_ASCII), port), nonce))))
                        return new InetSocketAddress(p.getAddress(), (port[0] & 255) << 8 | port[1] & 255);
                }
            }
        } catch (IOException | GeneralSecurityException e) { /* then it isn't found */ }
        return null;
    }

    private static byte[] seal(byte[] print, byte[] word, byte[] nonce) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(print, "HmacSHA256"));
        m.update(word);
        return Arrays.copyOf(m.doFinal(nonce), 16);
    }

    private static byte[] join(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    // ------------------------------------------------------------------ one question, one answer

    private static Object ask(URLConnection u, int wait, String key, SSLSocketFactory only, String body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) u;
        try {
            if (only != null) {
                ((HttpsURLConnection) c).setSSLSocketFactory(only);
                ((HttpsURLConnection) c).setHostnameVerifier((host, session) -> true);        // the certificate itself was compared, a name adds nothing
            }
            c.setConnectTimeout(wait);                // a laptop that's off mustn't hold anything up
            c.setReadTimeout(6000);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            if (!key.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + key);
            if (body != null) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                c.setFixedLengthStreamingMode(b.length);           // and never sent a second time by itself
                try (OutputStream o = c.getOutputStream()) { o.write(b); }
            }
            int code = c.getResponseCode();
            String reply = all(code < 400 ? c.getInputStream() : c.getErrorStream());
            Object o;
            try { o = Json.read(reply); } catch (IllegalArgumentException e) { throw new Refused("The laptop's answer couldn't be read"); }
            if (code == 200) return o;
            String why = Json.text(o, "say");
            throw new Refused(why.isEmpty() ? "The laptop answered with error " + code : why);
        } finally { c.disconnect(); }
    }

    private static String all(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        for (int n; (n = in.read(b)) > 0; ) { o.write(b, 0, n); if (o.size() > 100_000) throw new IOException("The laptop's answer is too long"); }
        return o.toString("UTF-8");
    }
}
