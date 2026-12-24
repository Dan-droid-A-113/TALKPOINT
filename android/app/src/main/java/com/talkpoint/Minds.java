package com.talkpoint;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.IOException;

/**
 * Which AI ultra mode uses, and where it is. Nothing leaves the phone unless the person chose
 * the cloud or their computer here. [feature: ultra mode]
 */
final class Minds {

    static final String PREF = "ultra_ai", PREF_SERVICE = "ultra_service", PREF_MODEL = "ultra_model_", PREF_URL = "ultra_url", PREF_PC_MODEL = "ultra_pc_model";
    static final String NONE = "none", PHONE = "phone", COMPUTER = "computer", CLOUD = "cloud";

    /** Cloud services that work with one key. The model names are only what's filled in at first. */
    static final class Service {
        final String id, name, url, model, keys, note;
        final HttpMind.Way way;
        Service(String id, String name, HttpMind.Way way, String url, String model, String keys, String note) { this.id = id; this.name = name; this.way = way; this.url = url; this.model = model; this.keys = keys; this.note = note; }
    }

    static final Service[] SERVICES = {
            new Service("gemini", "Google Gemini", HttpMind.Way.OPENAI, "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", "gemini-3.5-flash-lite", "https://aistudio.google.com/apikey", "Has a free amount. On the free one, Google may use what's sent to improve its products."),
            new Service("claude", "Claude", HttpMind.Way.CLAUDE, "https://api.anthropic.com/v1/messages", "claude-haiku-5-5", "https://platform.claude.com/settings/keys", "Paid by use."),
            new Service("openrouter", "OpenRouter", HttpMind.Way.OPENAI, "https://openrouter.ai/api/v1/chat/completions", "google/gemini-3.5-flash-lite", "https://openrouter.ai/keys", "One key for many models. Paid by use, some are free."),
            new Service("other", "Another one", HttpMind.Way.OPENAI, "", "", "", "Any service that works like OpenAI's. The address ends in /chat/completions."),
    };

    private Minds() {}

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE); }

    static String choice(Context c) { return prefs(c).getString(PREF, PHONE); }

    static Service service(Context c) {
        String id = prefs(c).getString(PREF_SERVICE, SERVICES[0].id);
        for (Service s : SERVICES) if (s.id.equals(id)) return s;
        return SERVICES[0];
    }

    static String model(Context c, Service s) { return prefs(c).getString(PREF_MODEL + s.id, s.model); }

    static String url(Context c, Service s) { return s.url.isEmpty() ? prefs(c).getString(PREF_URL, "") : s.url; }

    static String computerModel(Context c) { return prefs(c).getString(PREF_PC_MODEL, "qwen3.5:4b"); }

    /** Where the cable to the computer comes out on the phone (adb reverse tcp:11434 tcp:11434). */
    static final String CABLE = "http://127.0.0.1:11434/v1/chat/completions";

    /** The AI that makes a plan when the rules don't know the task, or null when there is none. */
    static Mind planner(Context c) {
        switch (choice(c)) {
            case CLOUD: {
                Service s = service(c);
                String key = Vault.get(c, s.id);
                return key.isEmpty() ? null : new HttpMind(s.way, url(c, s), key, model(c, s), s.name, true, 40_000);
            }
            case COMPUTER: return new HttpMind(HttpMind.Way.OPENAI, CABLE, "", computerModel(c), "your computer", !computerModel(c).matches(".*(?:0\\.6b|0\\.8b|270m|1b|1\\.7b)"), 90_000);
            case PHONE: return PhoneMind.ready(c) ? new PhoneMind(c) : null;
            default: return null;
        }
    }

    /** One that's strong enough to work from the screen, step by step. */
    static Mind seeing(Context c) { Mind m = planner(c); return m != null && m.sees() ? m : null; }

    /** Asks for a plan and checks it. */
    static Script plan(Mind m, String task) throws IOException {
        if (m instanceof PhoneMind) return ((PhoneMind) m).plan(task);
        String[][] ex = new String[Planner.EXAMPLES.length][];
        for (int i = 0; i < ex.length; i++) ex[i] = new String[] {"Task: " + Planner.EXAMPLES[i][0] + "\nSteps:", Planner.EXAMPLES[i][1]};
        return Planner.fromModel(m.ask(Planner.SYSTEM, ex, "Task: " + task + "\nSteps:", 160), task);
    }
}
