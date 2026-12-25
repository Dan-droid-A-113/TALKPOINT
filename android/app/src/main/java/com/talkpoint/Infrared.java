package com.talkpoint;

import java.util.Arrays;

/**
 * Turns a button's code into the flashes of light a remote control makes for it: how long the light is on and off, in millionths of
 * a second, one after the other, beginning with on. Plain Java, checked against Flipper's own encoders. [feature: tv and fan remote]
 */
final class Infrared {

    private Infrared() {}

    static final class Signal {
        final int hz;
        final int[] times;
        Signal(int hz, int[] times) { this.hz = hz; this.times = times; }
        long micros() { long s = 0; for (int t : times) s += t; return s; }
    }

    /** Collects flashes. Two of the same kind after each other are one longer one. */
    private static final class Out {
        int[] t = new int[160];
        int n;                                           // even: the next one is light
        void light(int us) { if (n % 2 == 1) t[n - 1] += us; else add(us); }
        void dark(int us) { if (n == 0) return; if (n % 2 == 0) t[n - 1] += us; else add(us); }
        private void add(int us) { if (n == t.length) t = Arrays.copyOf(t, n * 2); t[n++] = us; }
        void bit(boolean one, int on, int zero, int ones) { light(on); dark(one ? ones : zero); }
        int length() { int s = 0; for (int i = 0; i < n; i++) s += t[i]; return s; }
        Signal at(int hz) { if (n % 2 == 1) dark(10_000); return new Signal(hz, Arrays.copyOf(t, n)); }
    }

    /**
     * protocol, address and code as they stand in remotes.txt. toggle: changes with every new press, for remotes that tell a second press
     * from a held button that way. Null when there's no such protocol.
     */
    static Signal of(String protocol, String address, String code, boolean toggle) {
        int[] a = bytes(address), c = bytes(code);
        Out o = new Out();
        switch (protocol) {
            case "NEC": return nec(o, new int[] {a[0], ~a[0] & 255, c[0], ~c[0] & 255});
            case "NECX": return nec(o, new int[] {a[0], a[1], c[0], c[1]});
            case "SAM":
                o.light(4500); o.dark(4500);
                low(o, new int[] {a[0], a[0], c[0], ~c[0] & 255}, 32, 550, 550, 1650);
                o.light(550);
                return o.at(38_000);
            case "SONY12": return sony(c[0] & 127 | (a[0] & 31) << 7, 12);
            case "SONY15": return sony(c[0] & 127 | a[0] << 7, 15);
            case "SONY20": return sony(c[0] & 127 | ((a[0] | a[1] << 8) & 0x1FFF) << 7, 20);
            case "RC5": case "RC5X": {
                // 1 is dark and then light. RC5X keeps the seventh bit of the code, turned round, where RC5 has its second start bit.
                int bits = 1 << 13 | ((protocol.equals("RC5X") ? 0 : 1) << 12) | (toggle ? 1 << 11 : 0) | (a[0] & 31) << 6 | c[0] & 63;
                for (int i = 13; i >= 0; i--) if ((bits >> i & 1) == 1) { o.dark(888); o.light(888); } else { o.light(888); o.dark(888); }
                return o.at(36_000);
            }
            case "RC6": {
                o.light(2666); o.dark(889);
                half(o, true, 444);
                for (int i = 0; i < 3; i++) half(o, false, 444);
                half(o, toggle, 888);
                int bits = a[0] << 8 | c[0];
                for (int i = 15; i >= 0; i--) half(o, (bits >> i & 1) == 1, 444);
                return o.at(36_000);
            }
            case "KAS": {                                // Panasonic
                int maker = a[1] | a[2] << 8, id = a[3] & 3, press = c[0] | c[1] << 8, x = a[1] ^ a[2];
                int two = (x & 15 ^ x >> 4) & 15 | (a[0] >> 4) << 4, three = a[0] & 15 | (press & 15) << 4, four = id << 6 | press >> 4 & 63;
                o.light(3456); o.dark(1728);
                low(o, new int[] {maker & 255, maker >> 8, two, three, four, two ^ three ^ four}, 48, 432, 432, 1296);
                o.light(432);
                return o.at(38_000);
            }
            case "RCA": {
                int bits = a[0] & 15 | c[0] << 4 | (~a[0] & 15) << 12 | (~c[0] & 255) << 16;
                o.light(4000); o.dark(4000);
                for (int i = 0; i < 24; i++) o.bit((bits >> i & 1) == 1, 500, 1000, 2000);
                o.light(500);
                return o.at(38_000);
            }
            case "MI": {                                 // Xiaomi: two bits in each gap, three frames
                int nibbles = a[0] << 8 | c[0], check = a[0] >> 4 ^ a[0] & 15 ^ c[0] >> 4 ^ c[0] & 15, bits = nibbles << 4 | check;
                for (int frame = 0; frame < 3; frame++) {
                    int from = o.length();
                    o.light(987); o.dark(605);
                    for (int i = 18; i >= 0; i -= 2) { o.light(587); o.dark(589 + 294 * (bits >> i & 3)); }
                    o.light(587);
                    if (frame < 2) o.dark(Math.max(6000, 30_000 - (o.length() - from)));
                }
                return o.at(38_000);
            }
            default: return null;
        }
    }

    private static Signal nec(Out o, int[] four) {
        o.light(9000); o.dark(4500);
        low(o, four, 32, 560, 560, 1690);
        o.light(560);
        return o.at(38_000);
    }

    /** Sony: the light says what a bit is, not the dark. Every press is sent three times, 45 ms apart. */
    private static Signal sony(int bits, int n) {
        Out o = new Out();
        for (int frame = 0; frame < 3; frame++) {
            int from = o.length();
            o.light(2400); o.dark(600);
            for (int i = 0; i < n; i++) { o.light((bits >> i & 1) == 1 ? 1200 : 600); if (i < n - 1) o.dark(600); }
            if (frame < 2) o.dark(45_000 - (o.length() - from));
        }
        return o.at(40_000);
    }

    /** RC6: 1 is light and then dark. */
    private static void half(Out o, boolean one, int us) { if (one) { o.light(us); o.dark(us); } else { o.dark(us); o.light(us); } }

    /** Bytes one after the other, each from its lowest bit up. */
    private static void low(Out o, int[] bytes, int bits, int on, int zero, int one) { for (int i = 0; i < bits; i++) o.bit((bytes[i / 8] >> i % 8 & 1) == 1, on, zero, one); }

    static int[] bytes(String hex) {
        int[] b = new int[Math.max(4, hex.length() / 2)];
        for (int i = 0; i + 1 < hex.length(); i += 2) b[i / 2] = Integer.parseInt(hex.substring(i, i + 2), 16);
        return b;
    }
}
