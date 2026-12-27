package com.talkpoint;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Looper;
import android.os.Handler;
import android.text.InputFilter;
import android.text.InputType;
import android.util.Log;
import android.widget.EditText;
import android.widget.TextView;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Proxy;
import java.net.SocketException;
import java.net.URL;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Pairs this phone with a computer, once, with six digits from the computer's screen. [feature: laptop] */
public class LaptopActivity extends Page {

    static final String NAME = "laptop_name", KEY = "laptop";
    private static final String PIN = "laptop_pin", HOST = "laptop_host", PORT = "laptop_port";

    private String shown = "";
    private EditText code;
    private TextView state;
    private boolean busy, knocked;
    private final Handler main = new Handler(Looper.getMainLooper());

    /** What the paired computer calls itself, or null when there's none. */
    static String paired(Context c) {
        String n = prefs(c).getString(NAME, "");
        return n.isEmpty() || !Vault.has(c, KEY) ? null : n;
    }

    /** The paired computer, ready to be asked. Not on the main thread. */
    static Laptop laptop(Context c) {
        SharedPreferences p = prefs(c);
        return new Laptop(Laptop.CABLE, new Laptop.Paired(Vault.get(c, KEY), p.getString(NAME, ""), p.getString(PIN, ""), p.getString(HOST, ""), p.getInt(PORT, 0)), airs(c));
    }

    /** Keeps what an answer brought: a new name, a new address. Not when it was forgotten in the meantime. */
    static void keep(Context c, Laptop l) {
        Laptop.Paired k = l.known();
        SharedPreferences p = prefs(c);
        if (paired(c) == null || k.same(new Laptop.Paired(k.key, p.getString(NAME, ""), p.getString(PIN, ""), p.getString(HOST, ""), p.getInt(PORT, 0)))) return;
        write(c, k);
    }

    private static void write(Context c, Laptop.Paired k) {
        prefs(c).edit().putString(NAME, k.name).putString(PIN, k.pin).putString(HOST, k.host).putInt(PORT, k.port).commit();
    }

    /** The networks around this phone where the laptop can be: its Wi-Fi, and its own hotspot. */
    private static Laptop.Air[] airs(Context c) {
        List<Laptop.Air> out = new ArrayList<>();
        Set<InetAddress> known = new HashSet<>();
        ConnectivityManager m = c.getSystemService(ConnectivityManager.class);
        for (final Network n : m.getAllNetworks()) {
            NetworkCapabilities can = m.getNetworkCapabilities(n);
            LinkProperties p = m.getLinkProperties(n);
            if (p == null) continue;
            // Asked for by name, so it also works when that Wi-Fi has no internet and mobile data is used for that.
            Laptop.Air air = new Laptop.Air("Wi-Fi") {
                @Override URLConnection open(URL u) throws IOException { return n.openConnection(u, Proxy.NO_PROXY); }
                @Override void use(DatagramSocket s) throws IOException { n.bindSocket(s); }
            };
            for (LinkAddress a : p.getLinkAddresses()) { known.add(a.getAddress()); air.add(a.getAddress(), a.getPrefixLength()); }
            if (can != null && can.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && can.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) && !air.empty()) out.add(air);
        }
        // Android doesn't list a hotspot among the networks. It's what is left: a private address of this phone that none of them has.
        try {
            for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!i.isUp() || i.isLoopback() || i.isPointToPoint() || i.getName().matches("(?:v4-)?(?:rmnet|ccmni|pdp|ppp|tun|ipsec|dummy).*")) continue;
                Laptop.Air air = new Laptop.Air("the hotspot") { };
                for (InterfaceAddress a : i.getInterfaceAddresses())
                    if (a.getAddress().isSiteLocalAddress() && !known.contains(a.getAddress())) air.add(a.getAddress(), a.getNetworkPrefixLength());
                if (!air.empty()) out.add(air);
            }
        } catch (SocketException | NullPointerException e) { Log.i(TalkService.TAG, "no look at the hotspot: " + e); }
        return out.toArray(new Laptop.Air[0]);
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE); }

    @Override void fill() {
        final String name = paired(this);
        title("Laptop");
        state = text(shown, 16, INK, false);
        if (name == null) {
            add(text("“Open WhatsApp on my laptop” opens it there", 18, INK, true), 0);
            add(text("Once a laptop is paired, “open WhatsApp” without “Talkpoint” in front is for the laptop too. A switch on this page turns that off.", 15, GRAPHITE, false), 6);
            sheet();
            add(text("Pair it once, over the USB cable", 18, INK, true), 0);
            add(text("1. On the laptop, open link.bat in the folder link.", 16, INK, false), 10);
            add(text("2. Connect the phone with the USB cable. The link's window then shows six digits.", 16, INK, false), 8);
            add(text("3. Type them here. After that the cable isn't needed.", 16, INK, false), 8);
            code = field(new EditText(this), 24);
            code.setHint("Six digits");
            code.setContentDescription("Six digits");
            code.setInputType(InputType.TYPE_CLASS_NUMBER);
            code.setFilters(new InputFilter[] {new InputFilter.LengthFilter(6)});
            add(code, 16);
            add(button("Pair", true, v -> pair()), 12);
            add(button("Show the digits on the laptop", false, v -> knock()), 10);
            add(state, 14);
            add(text("The folder link is on Talkpoint's page on GitHub. It works together with Skydive, which isn't offered to everyone yet.", 14, GRAPHITE, false), 14);
            if (!knocked) { knocked = true; main.post(this::knock); }
        } else {
            boolean air = !prefs(this).getString(PIN, "").isEmpty() && !prefs(this).getString(HOST, "").isEmpty();
            add(text("Paired with " + name, 20, INK, true), 0);
            add(text(TalkService.nameDecides(this) ? "“Talkpoint, open Instagram” is for this phone. “Open Instagram” or “laptop, open Instagram” is for " + name + "."
                    : "Say “open WhatsApp on " + name + "”, “" + name + ", open Spotify” or “volume up on my laptop”. Everything else stays on this phone.", 16, INK, false), 8);
            add(text(air ? "Works over the cable, and without it on the same Wi-Fi or on this phone's hotspot." : "Works over the USB cable. For Wi-Fi, run link.bat --wifi on the laptop once. Then plug in the cable and check here.", 15, GRAPHITE, false), 8);
            add(button("Check that it answers", true, v -> check()), 16);
            add(state, 14);
            sheet();
            add(toggle("Without “Talkpoint”, it's for the laptop", prefs(this).getBoolean(TalkService.PREF_NAME_DECIDES, true),
                    on -> { prefs(this).edit().putBoolean(TalkService.PREF_NAME_DECIDES, on).apply(); build(); }), 0);
            if (TalkService.nameDecides(this)) {
                add(text("These go to the laptop: open, start, go to or switch to something, volume, mute, play and pause, next song, scroll, tabs, refresh, minimize, show desktop and lock the computer. "
                        + "It only opens what it knows by that exact name, so “open the door” is sent but does nothing. Everything else said in the room is dropped on this phone and never sent. After “" + name + ", …” all of it is sent.", 15, GRAPHITE, false), 6);
                add(text("This phone hears you only while its screen is on and it's unlocked. On the table, keep the screen from turning off: Android's screen timeout, or “Stay awake” in the developer options while it charges.", 15, GRAPHITE, false), 10);
            } else add(text("Now only sentences with the laptop's name in them go there.", 15, GRAPHITE, false), 6);
        }
        sheet();
        add(text("What it can do there", 18, INK, true), 0);
        add(text("The laptop opens apps, folders and websites, changes the volume, plays and pauses, scrolls and locks. It never types, clicks, closes or deletes anything from here. "
                + "Nothing works on it while this phone is locked.", 15, GRAPHITE, false), 6);
        if (name != null) add(button("Forget " + name, false, v -> { forget(this); knocked = true; shown = "Forgotten. On the laptop, link.bat --forget does the same"; build(); }), 14);
    }

    static void forget(Context c) {
        Vault.put(c, KEY, "");
        prefs(c).edit().remove(NAME).remove(PIN).remove(HOST).remove(PORT).apply();
    }

    private void say(String s) { shown = s; if (state != null) state.setText(s); }

    /** The laptop shows its six digits when this page is opened. What's typed here already stays. */
    private void knock() {
        if (busy) return;
        busy = true;
        say("Looking for the laptop on the cable…");
        new Thread(() -> {
            String s = "The laptop shows six digits now";
            try { Laptop.knock(Laptop.CABLE, Build.MODEL); } catch (IOException e) { s = e.getMessage(); }
            final String r = s;
            main.post(() -> { busy = false; if (!isDestroyed()) say(r); });
        }).start();
    }

    private void pair() {
        final String six = code.getText().toString().trim();
        if (six.length() != 6) { say("It's six digits"); return; }
        if (busy) return;
        busy = true;
        say("Asking the laptop…");
        new Thread(() -> {
            String s;
            try {
                Laptop.Paired p = Laptop.pair(Laptop.CABLE, six, Build.MODEL);
                if (Vault.put(this, KEY, p.key)) { write(this, p); s = "Paired with " + p.name; }
                else s = "This phone couldn't store the key safely";
            } catch (IOException e) { s = e.getMessage(); }
            final String r = s;
            runOnUiThread(() -> { busy = false; shown = r; build(); });
        }).start();
    }

    private void check() {
        if (busy) return;
        busy = true;
        say("Asking…");
        new Thread(() -> {
            String s;
            try {
                Laptop l = laptop(this);
                String now = l.name();
                keep(this, l);
                s = now + " answers over " + l.via();
            } catch (IOException e) { s = e.getMessage(); }
            final String r = s;
            runOnUiThread(() -> { busy = false; shown = r; build(); });
        }).start();
    }
}
