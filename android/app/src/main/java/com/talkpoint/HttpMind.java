package com.talkpoint;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A model that's reached over the network: in the cloud with the person's own key, or Ollama on
 * a computer. Nearly all of them understand the same kind of request; Claude has its own.
 *
 * The key is only ever sent to the address it was entered for, never written to the log, and a
 * redirect to somewhere else isn't followed.
 *
 * [feature: ultra mode] Plain Java, so it can be tested on a computer.
 */
final class HttpMind implements Mind {

    enum Way { OPENAI, CLAUDE }

    private final Way way;
    private final String url, key, model, name;
    private final boolean sees;
    private final int timeoutMs;
    volatile HttpURLConnection open;                 // so that "stop" can end it at once

    HttpMind(Way way, String url, String key, String model, String name, boolean sees, int timeoutMs) {
        this.way = way; this.url = url; this.key = key == null ? "" : key.trim(); this.model = model; this.name = name; this.sees = sees; this.timeoutMs = timeoutMs;
    }

    @Override public String name() { return name; }
    @Override public boolean sees() { return sees; }

    void stop() { HttpURLConnection c = open; if (c != null) c.disconnect(); }

    /** Only https, except for this very phone, which is where the cable to a computer comes out. */
    static String allowed(String address) {
        try {
            URL u = new URL(address);
            String h = u.getHost();
            if (u.getUserInfo() != null) return "That address has a name or password in it";
            if (u.getProtocol().equals("https") && !h.isEmpty()) return null;
            return u.getProtocol().equals("http") && (h.equals("127.0.0.1") || h.equals("localhost")) ? null : "The address has to start with https://";
        } catch (java.net.MalformedURLException e) { return "That isn't an address"; }
    }

    static String body(Way way, String model, String system, String[][] examples, String question, int mostWords) {
        List<Object> m = new ArrayList<>();
        if (way == Way.OPENAI) m.add(Json.map("role", "system", "content", system));
        for (String[] e : examples) { m.add(Json.map("role", "user", "content", e[0])); m.add(Json.map("role", "assistant", "content", e[1])); }
        m.add(Json.map("role", "user", "content", question));
        Map<String, Object> b = Json.map("model", model, "messages", m, "max_tokens", mostWords * 2, "temperature", 0);
        if (way == Way.CLAUDE) { b.put("system", system); b.remove("temperature"); }
        // Models that think first would use up all the room for the answer.
        if (way == Way.OPENAI && model.toLowerCase(Locale.ROOT).matches(".*(qwen3|gemma4|gemma-4|deepseek-r1|gpt-oss|magistral).*")) b.put("reasoning_effort", model.toLowerCase(Locale.ROOT).contains("gpt-oss") ? "low" : "none");
        return Json.write(b);
    }

    static String answer(Way way, String reply) {
        Object o = Json.read(reply);
        String t = way == Way.CLAUDE ? Json.text(o, "content", 0, "text") : Json.text(o, "choices", 0, "message", "content");
        return t.replaceAll("(?s)<think>.*?</think>", "").trim();
    }

    @Override public String ask(String system, String[][] examples, String question, int mostWords) throws IOException {
        String no = allowed(url);
        if (no != null) throw new IOException(no);
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        open = c;
        try {
            c.setConnectTimeout(Math.min(8000, timeoutMs));
            c.setReadTimeout(timeoutMs);
            c.setInstanceFollowRedirects(false);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            if (way == Way.CLAUDE) { c.setRequestProperty("x-api-key", key); c.setRequestProperty("anthropic-version", "2023-06-01"); }
            else if (!key.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + key);
            byte[] b = body(way, model, system, examples, question, mostWords).getBytes(StandardCharsets.UTF_8);
            try (OutputStream o = c.getOutputStream()) { o.write(b); }
            int code = c.getResponseCode();
            String reply = all(code < 400 ? c.getInputStream() : c.getErrorStream());
            if (code >= 300) throw new IOException(trouble(code, reply));
            String t;
            try { t = answer(way, reply); } catch (IllegalArgumentException e) { throw new IOException("The AI's answer couldn't be read"); }
            if (t.isEmpty()) throw new IOException("The AI gave an empty answer");
            return t;
        } catch (java.net.SocketTimeoutException e) { throw new IOException("The AI took too long");
        } catch (java.net.ConnectException e) { throw new IOException(url.startsWith("http://") ? "The computer doesn't answer. Is the cable in and Ollama running?" : "Can't reach the AI. Is the internet on?");
        } catch (java.net.UnknownHostException e) { throw new IOException("Can't reach the AI. Is the internet on?");
        } finally { open = null; c.disconnect(); }
    }

    private String trouble(int code, String reply) {
        String why = "";
        try { why = Json.text(Json.read(reply), "error", "message"); } catch (IllegalArgumentException ignored) {}
        if (!key.isEmpty()) why = why.replace(key, "…");
        why = why.length() > 140 ? why.substring(0, 140) + "…" : why;
        switch (code) {
            case 401: case 403: return "The AI refused the key" + (why.isEmpty() ? "" : ": " + why);
            case 404: return "No model called “" + model + "” there";
            case 429: return "The AI says that's too many requests, or the free amount is used up";
            default: return "The AI answered with error " + code + (why.isEmpty() ? "" : ": " + why);
        }
    }

    private static String all(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        for (int n; (n = in.read(b)) > 0; ) { o.write(b, 0, n); if (o.size() > 2_000_000) throw new IOException("The AI's answer is too long"); }
        return o.toString("UTF-8");
    }
}
