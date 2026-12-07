package com.deskhub.sunrise;

import android.app.AlarmManager;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.TimeZone;

/**
 * Programs the WLED light strip so it does a sunrise before your next alarm.
 *
 * The schedule lives on the WLED chip itself (its "Time & Macros" timers), so it
 * runs even if this phone, the desk phone and the PC are all asleep or off.
 *
 * For each alarm:
 *   alarm - sunriseMin : lights turn on at 1% and fade up to full (warm white)
 *   alarm + stayOnMin  : lights turn off (unless you tapped "I'm up" on DeskHub)
 * When that alarm rings, Android announces the next one, and this runs again.
 */
public final class Sunrise {
    static final String PREFS = "sunrise";
    static final String SUNRISE_NAME = "DeskHub Sunrise";
    static final String OFF_NAME = "DeskHub Off";
    static final int WARM_R = 255, WARM_G = 147, WARM_B = 41;

    private Sunrise() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String ip(Context c) { return prefs(c).getString("ip", "192.168.1.235").trim(); }
    static int sunriseMin(Context c) { return prefs(c).getInt("sunriseMin", 20); }
    static int stayOnMin(Context c) { return prefs(c).getInt("stayOnMin", 15); }
    static boolean enabled(Context c) { return prefs(c).getBoolean("enabled", true); }

    // ---------------- HTTP ----------------

    static String http(String method, String url, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(3000);
            c.setReadTimeout(5000);
            c.setRequestMethod(method);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes("UTF-8")); }
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (in != null) {
                byte[] buf = new byte[8192];
                int k;
                while ((k = in.read(buf)) > 0) bo.write(buf, 0, k);
            }
            if (code >= 400) throw new Exception("WLED said " + code);
            return bo.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    static JSONObject getJson(String ip, String path) throws Exception {
        return new JSONObject(http("GET", "http://" + ip + path, null));
    }

    static void postJson(String ip, String path, JSONObject body) throws Exception {
        http("POST", "http://" + ip + path, body.toString());
    }

    // ---------------- presets ----------------

    /** Finds (or creates) our two presets. Returns {sunriseId, offId}. */
    static int[] ensurePresets(Context c, String ip, int sunriseMin) throws Exception {
        JSONObject all;
        try { all = getJson(ip, "/presets.json"); } catch (Exception e) { all = new JSONObject(); }
        int sun = 0, off = 0;
        boolean[] used = new boolean[251];
        for (Iterator<String> it = all.keys(); it.hasNext(); ) {
            String k = it.next();
            int id;
            try { id = Integer.parseInt(k); } catch (NumberFormatException e) { continue; }
            if (id <= 0 || id > 250) continue;
            JSONObject p = all.optJSONObject(k);
            if (p == null || p.length() == 0) continue;
            used[id] = true;
            String n = p.optString("n", "");
            if (SUNRISE_NAME.equals(n)) sun = id;
            if (OFF_NAME.equals(n)) off = id;
        }
        for (int id = 250; id > 1 && (sun == 0 || off == 0); id--) {
            if (used[id]) continue;
            if (sun == 0) { sun = id; used[id] = true; }
            else if (off == 0) { off = id; used[id] = true; }
        }
        if (sun == 0 || off == 0) throw new Exception("No free preset slots on WLED");

        // Saved as stored HTTP-API commands ("win"), so saving doesn't switch the lights on.
        // Nightlight "fade" goes from the current brightness (1) up to the target (255).
        String sunCmd = "T=1&A=1&FX=0&R=" + WARM_R + "&G=" + WARM_G + "&B=" + WARM_B
                + "&NT=255&NF=1&NL=" + Math.max(1, Math.min(255, sunriseMin));
        String saved = prefs(c).getString("savedSunCmd", "");
        if (!sunCmd.equals(saved) || sun != prefs(c).getInt("sunId", 0)) {
            JSONObject s = new JSONObject();
            s.put("psave", sun); s.put("o", true); s.put("n", SUNRISE_NAME); s.put("win", sunCmd);
            postJson(ip, "/json/state", s);
            Thread.sleep(400);
        }
        if (off != prefs(c).getInt("offId", 0) || !prefs(c).getBoolean("offSaved", false)) {
            JSONObject o = new JSONObject();
            o.put("psave", off); o.put("o", true); o.put("n", OFF_NAME); o.put("win", "T=0");
            postJson(ip, "/json/state", o);
            Thread.sleep(400);
        }
        prefs(c).edit().putString("savedSunCmd", sunCmd).putInt("sunId", sun).putInt("offId", off)
                .putBoolean("offSaved", true).apply();
        return new int[]{sun, off};
    }

    // ---------------- clock ----------------

    /** Make WLED's clock match this phone (UTC + this phone's current offset). */
    static void syncClock(String ip) throws Exception {
        int offsetSec = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000;
        JSONObject ntp = new JSONObject();
        ntp.put("en", true); ntp.put("tz", 0); ntp.put("offset", offsetSec);
        JSONObject iface = new JSONObject();
        iface.put("ntp", ntp);
        JSONObject cfg = new JSONObject();
        cfg.put("if", iface);
        postJson(ip, "/json/cfg", cfg);
        JSONObject t = new JSONObject();
        t.put("time", System.currentTimeMillis() / 1000);
        postJson(ip, "/json/state", t);
    }

    // ---------------- timers ----------------

    static JSONObject timer(long when, int preset) throws Exception {
        Calendar k = Calendar.getInstance();
        k.setTimeInMillis(when);
        JSONObject t = new JSONObject();
        t.put("en", 1);
        t.put("hour", k.get(Calendar.HOUR_OF_DAY));
        t.put("min", k.get(Calendar.MINUTE));
        t.put("macro", preset);
        t.put("dow", 127);
        // Only on that one date (date range = that day)
        JSONObject d = new JSONObject();
        d.put("mon", k.get(Calendar.MONTH) + 1); d.put("day", k.get(Calendar.DAY_OF_MONTH));
        t.put("start", d);
        t.put("end", new JSONObject(d.toString()));
        return t;
    }

    static JSONObject emptyTimer() throws Exception {
        JSONObject t = new JSONObject();
        t.put("en", 0); t.put("hour", 0); t.put("min", 0); t.put("macro", 0); t.put("dow", 127);
        return t;
    }

    /** Replace our timers in WLED's list, keeping every other timer exactly where it was. */
    static void writeTimers(String ip, int sun, int off, List<JSONObject> ours) throws Exception {
        JSONObject cfg = getJson(ip, "/json/cfg");
        JSONObject tm = cfg.optJSONObject("timers");
        JSONArray ins = tm == null ? new JSONArray() : tm.optJSONArray("ins");
        if (ins == null) ins = new JSONArray();

        JSONArray out = new JSONArray();
        List<Integer> free = new ArrayList<>();
        for (int i = 0; i < ins.length(); i++) {
            JSONObject t = ins.getJSONObject(i);
            int macro = t.optInt("macro", 0), hour = t.optInt("hour", 0);
            boolean special = hour >= 254 || i >= 8; // sunrise/sunset slots: leave alone
            boolean ours_ = macro == sun || macro == off;
            boolean empty = macro == 0 && t.optInt("en", 0) == 0;
            if (!special && (ours_ || empty)) {
                free.add(i);
                out.put(emptyTimer());
            } else {
                out.put(t);
            }
        }
        int qi = 0;
        for (JSONObject t : ours) {
            if (qi < free.size()) out.put(free.get(qi++), t);
            else {
                // Newer WLED keeps a plain list: insert before the sunrise/sunset entries.
                int at = out.length();
                for (int i = 0; i < out.length(); i++) if (out.getJSONObject(i).optInt("hour", 0) >= 254) { at = i; break; }
                JSONArray n = new JSONArray();
                for (int i = 0; i < at; i++) n.put(out.get(i));
                n.put(t);
                for (int i = at; i < out.length(); i++) n.put(out.get(i));
                out = n;
            }
        }
        JSONObject timers = new JSONObject();
        timers.put("ins", out);
        JSONObject body = new JSONObject();
        body.put("timers", timers);
        postJson(ip, "/json/cfg", body);
    }

    // ---------------- the main job ----------------

    /** Returns a short human-readable status line. Safe to call any time. */
    static synchronized String sync(Context c) {
        SharedPreferences p = prefs(c);
        String ip = ip(c);
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            AlarmManager.AlarmClockInfo next = am == null ? null : am.getNextAlarmClock();
            int sMin = sunriseMin(c), kMin = stayOnMin(c);
            long now = System.currentTimeMillis();

            int[] ids = ensurePresets(c, ip, sMin);
            int sun = ids[0], off = ids[1];
            syncClock(ip);

            List<JSONObject> ours = new ArrayList<>();
            String status;
            long pendingOff = p.getLong("pendingOff", 0);

            if (!enabled(c) || next == null) {
                if (pendingOff > now) ours.add(timer(pendingOff, off));
                status = !enabled(c) ? "Sunrise is turned off" : "No alarm set";
                p.edit().putLong("nextSunrise", 0).apply();
            } else {
                long alarm = next.getTriggerTime();
                long start = alarm - sMin * 60_000L;
                long end = alarm + kMin * 60_000L;

                // An earlier cycle's "lights off" that is still to come, and ends
                // before this sunrise begins: keep it (lights go off in between).
                if (pendingOff > now && pendingOff < start) ours.add(timer(pendingOff, off));

                if (start > now + 60_000) {
                    ours.add(timer(start, sun));
                    status = "Sunrise at " + fmt(c, start) + " for your " + fmt(c, alarm) + " alarm";
                } else if (alarm > now) {
                    // Alarm is very close (e.g. one of several alarms): start now, shorter fade.
                    JSONObject st = getJson(ip, "/json/state");
                    if (!st.optBoolean("on", false)) {
                        int mins = (int) Math.max(1, (alarm - now) / 60_000L);
                        http("GET", "http://" + ip + "/win&T=1&A=1&FX=0&R=" + WARM_R + "&G=" + WARM_G + "&B=" + WARM_B
                                + "&NT=255&NF=1&NL=" + mins, null);
                    }
                    status = "Sunrise started for your " + fmt(c, alarm) + " alarm";
                } else {
                    status = "Alarm is ringing";
                }
                ours.add(timer(end, off));
                p.edit().putLong("pendingOff", end).putLong("nextSunrise", start).putLong("nextAlarm", alarm).apply();
            }

            writeTimers(ip, sun, off, ours);
            p.edit().putString("status", status).putLong("lastSync", now).putString("error", "").apply();
            return status;
        } catch (Exception e) {
            String err = "Couldn't reach the lights at " + ip + " (" + e.getMessage() + ")";
            p.edit().putString("error", err).putLong("lastSync", System.currentTimeMillis()).apply();
            return err;
        }
    }

    /** Quick test: a 1-minute sunrise right now. */
    static String test(Context c) {
        String ip = ip(c);
        try {
            http("GET", "http://" + ip + "/win&T=1&A=1&FX=0&R=" + WARM_R + "&G=" + WARM_G + "&B=" + WARM_B
                    + "&NT=255&NF=1&NL=1", null);
            return "Watch the lights: 1-minute sunrise started";
        } catch (Exception e) {
            return "Couldn't reach the lights at " + ip + " (" + e.getMessage() + ")";
        }
    }

    static String fmt(Context c, long t) {
        DateFormat tf = android.text.format.DateFormat.getTimeFormat(c);
        Calendar a = Calendar.getInstance(), b = Calendar.getInstance();
        b.setTimeInMillis(t);
        String day = a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR) ? "" :
                (b.getTimeInMillis() - a.getTimeInMillis() < 2 * 86_400_000L
                        && (a.get(Calendar.DAY_OF_YEAR) + 1 == b.get(Calendar.DAY_OF_YEAR) || b.get(Calendar.DAY_OF_YEAR) == 1)
                        ? "tomorrow " : new java.text.SimpleDateFormat("EEE ", java.util.Locale.getDefault()).format(new Date(t)));
        return day + tf.format(new Date(t));
    }

    static void scheduleBackupJob(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        JobInfo job = new JobInfo.Builder(1, new ComponentName(c, SyncJob.class))
                .setPeriodic(3 * 60 * 60 * 1000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build();
        js.schedule(job);
    }
}
