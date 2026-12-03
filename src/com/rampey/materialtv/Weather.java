package com.rampey.materialtv;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.ImageSpan;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * The weather beside the clock, from Open-Meteo (open-meteo.com: free, no account or key): conditions, humidity and
 * the next rain from its forecast API, the US air quality index and UV index from its air-quality API. The place
 * comes from weather.txt in the app's files folder ("latitude,longitude,name"); without it, from the network's public
 * IP (ipwho.is), once per run. Only coordinates are sent to Open-Meteo.
 */
final class Weather {
    static final class Now {
        final String place, condition, icon;
        final int temp;
        /** US AQI, UV index and relative humidity (%) now; -1 when unknown. */
        final int aqi, uv, humidity;
        /** "HH:mm" of the first hour of rain in the next 12 hours, or null. */
        final String rainAt;

        Now(String place, String condition, String icon, int temp, int aqi, int uv, int humidity, String rainAt) {
            this.place = place;
            this.condition = condition;
            this.icon = icon;
            this.temp = temp;
            this.aqi = aqi;
            this.uv = uv;
            this.humidity = humidity;
            this.rainAt = rainAt;
        }

        /** US EPA AQI category colors (good green to hazardous maroon, the last lightened to read on dark). */
        int aqiColor() {
            if (aqi <= 50) return 0xFF00E400;
            if (aqi <= 100) return 0xFFFFFF00;
            if (aqi <= 150) return 0xFFFF7E00;
            if (aqi <= 200) return 0xFFFF0000;
            if (aqi <= 300) return 0xFFB45CC0;
            return 0xFFC0405A;
        }

        /** WHO UV index colors: low green, moderate yellow, high orange, very high red, extreme violet. */
        int uvColor() {
            if (uv <= 2) return 0xFF4EB400;
            if (uv <= 5) return 0xFFF7E400;
            if (uv <= 7) return 0xFFF85900;
            if (uv <= 10) return 0xFFE8303A;
            return 0xFF8E6BE0;
        }

        /** "Bandung · Partly cloudy · Rain 15:00" (or "3 PM" in 12-hour mode). */
        String placeLine(boolean h24) {
            String line = place.isEmpty() ? condition : place + " \u00B7 " + condition;
            if (rainAt == null) return line;
            int h = Integer.parseInt(rainAt.substring(0, 2));
            return line + " \u00B7 Rain " + (h24 ? rainAt : (h % 12 == 0 ? 12 : h % 12) + (h < 12 ? " AM" : " PM"));
        }

        /**
         * The air quality chip: an icon in the AQI category color and "AQI 140", or "" when unknown. Chips are drawn at
         * chipPx in chipColor (0: the view's own text color, so a recolored view recolors them too).
         */
        CharSequence aqiChip(Context c, int chipPx, int iconPx, int chipColor) {
            SpannableStringBuilder b = new SpannableStringBuilder();
            if (aqi >= 0) chip(c, b, R.drawable.ic_air, aqiColor(), "AQI " + aqi, chipPx, iconPx, chipColor);
            return b;
        }

        /** The line under it: UV (icon in its WHO color) and humidity (a water-blue drop), or "" when neither is known. */
        CharSequence uvHumidity(Context c, int chipPx, int iconPx, int chipColor) {
            SpannableStringBuilder b = new SpannableStringBuilder();
            if (uv >= 0) chip(c, b, R.drawable.ic_uv, uvColor(), "UV " + uv, chipPx, iconPx, chipColor);
            if (humidity >= 0) chip(c, b, R.drawable.ic_humidity, 0xFF7FC8F8, humidity + "%", chipPx, iconPx, chipColor);
            return b;
        }

        private static void chip(Context c, SpannableStringBuilder b, int iconRes, int tint, String text,
                                 int chipPx, int iconPx, int textColor) {
            int start = b.length();
            String gap = start == 0 ? "" : "    ";
            b.append(gap).append("\uFFFC ").append(text);
            Drawable d = c.getDrawable(iconRes).mutate();
            d.setTint(tint);
            d.setBounds(0, 0, iconPx, iconPx);
            int at = start + gap.length();
            b.setSpan(new ImageSpan(d, ImageSpan.ALIGN_BASELINE), at, at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            b.setSpan(new AbsoluteSizeSpan(chipPx), start, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (textColor != 0) {
                b.setSpan(new ForegroundColorSpan(textColor), start, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
    }

    private static final String AGENT = "MaterialTVLauncher (https://github.com/0xRampey/material-tv-launcher)";
    private static final long FRESH_MS = 30 * 60_000L;
    private static Now last;
    private static long lastAt;
    private static boolean busy;
    private static double[] ipPlace;
    private static String ipName;

    private Weather() {
    }

    /** Calls back on the main thread with the weather, or not at all when it can't be had. Fresh answers are reused. */
    static void get(File filesDir, Consumer<Now> done) {
        if (last != null && System.currentTimeMillis() - lastAt < FRESH_MS) {
            done.accept(last);
            return;
        }
        if (busy) return;
        busy = true;
        new Thread(() -> {
            Now now = null;
            try {
                now = fetch(filesDir);
            } catch (Exception ignored) {
                // Offline or a bad answer: keep the old weather, try again on the next check.
            }
            Now result = now;
            new Handler(Looper.getMainLooper()).post(() -> {
                busy = false;
                if (result == null) return;
                last = result;
                lastAt = System.currentTimeMillis();
                done.accept(result);
            });
        }, "weather").start();
    }

    private static Now fetch(File filesDir) throws Exception {
        double lat, lon;
        String place;
        String[] fixed = fixedPlace(filesDir);
        if (fixed != null) {
            lat = Double.parseDouble(fixed[0].trim());
            lon = Double.parseDouble(fixed[1].trim());
            place = fixed[2].trim();
        } else {
            if (ipPlace == null) {
                JSONObject ip = new JSONObject(request("https://ipwho.is/?fields=success,latitude,longitude,city"));
                if (!ip.optBoolean("success")) return null;
                ipPlace = new double[]{ip.getDouble("latitude"), ip.getDouble("longitude")};
                ipName = ip.optString("city", "");
            }
            lat = ipPlace[0];
            lon = ipPlace[1];
            place = ipName;
        }
        JSONObject json = new JSONObject(request(String.format(Locale.ROOT,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&current=temperature_2m,relative_humidity_2m,weather_code,is_day&hourly=weather_code"
                        + "&timezone=auto&forecast_days=2",
                lat, lon)));
        JSONObject current = json.getJSONObject("current");
        int code = current.getInt("weather_code");
        boolean day = current.optInt("is_day", 1) == 1;
        int aqi = -1, uv = -1;
        try {
            JSONObject air = new JSONObject(request(String.format(Locale.ROOT,
                    "https://air-quality-api.open-meteo.com/v1/air-quality?latitude=%.4f&longitude=%.4f"
                            + "&current=us_aqi,uv_index&timezone=auto", lat, lon))).getJSONObject("current");
            if (!air.isNull("us_aqi")) aqi = air.getInt("us_aqi");
            if (!air.isNull("uv_index")) uv = (int) Math.round(air.getDouble("uv_index"));
        } catch (Exception ignored) {
            // The weather still shows without its air quality and UV chips.
        }
        int humidity = current.isNull("relative_humidity_2m") ? -1 : current.getInt("relative_humidity_2m");
        return new Now(place, condition(code), icon(code, day), (int) Math.round(current.getDouble("temperature_2m")),
                aqi, uv, humidity, rain(json.getJSONObject("hourly"), current.getString("time"), code));
    }

    /** weather.txt: "latitude,longitude,name" on its first non-comment line, or null. */
    private static String[] fixedPlace(File filesDir) {
        if (filesDir == null) return null;
        File file = new File(filesDir, "weather.txt");
        if (!file.isFile()) return null;
        try {
            for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] parts = line.split(",", 3);
                return parts.length == 3 ? parts : null;
            }
        } catch (java.io.IOException ignored) {
        }
        return null;
    }

    /** "HH:mm" of the first rainy hour after now (within 12 hours) when it isn't raining yet, else null. */
    private static String rain(JSONObject hourly, String nowTime, int nowCode) throws Exception {
        if (rainy(nowCode)) return null;
        JSONArray times = hourly.getJSONArray("time"), codes = hourly.getJSONArray("weather_code");
        String hour = nowTime.length() >= 13 ? nowTime.substring(0, 13) : nowTime;
        int start = -1;
        for (int i = 0; i < times.length(); i++) {
            if (times.getString(i).startsWith(hour)) {
                start = i;
                break;
            }
        }
        if (start < 0) return null;
        for (int i = start + 1; i <= start + 12 && i < times.length(); i++) {
            if (rainy(codes.getInt(i))) return times.getString(i).substring(11, 16);
        }
        return null;
    }

    private static boolean rainy(int code) {
        return (code >= 51 && code <= 67) || (code >= 80 && code <= 82) || code >= 95;
    }

    /** WMO weather code to words. */
    private static String condition(int code) {
        if (code == 0) return "Clear";
        if (code <= 2) return "Partly cloudy";
        if (code == 3) return "Cloudy";
        if (code == 45 || code == 48) return "Fog";
        if (code <= 57) return "Drizzle";
        if (code <= 67) return "Rain";
        if (code <= 77) return "Snow";
        if (code <= 82) return "Showers";
        if (code <= 86) return "Snow showers";
        return "Thunderstorm";
    }

    private static String icon(int code, boolean day) {
        if (code == 0) return day ? "\u2600\uFE0F" : "\uD83C\uDF19";
        if (code <= 2) return day ? "\u26C5" : "\u2601\uFE0F";
        if (code == 3) return "\u2601\uFE0F";
        if (code == 45 || code == 48) return "\uD83C\uDF2B\uFE0F";
        if (code <= 57 || (code >= 80 && code <= 82)) return "\uD83C\uDF26\uFE0F";
        if (code <= 67) return "\uD83C\uDF27\uFE0F";
        if (code <= 77 || code <= 86) return "\uD83C\uDF28\uFE0F";
        return "\u26C8\uFE0F";
    }

    private static String request(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(6000);
        c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", AGENT);
        try {
            if (c.getResponseCode() != 200) throw new java.io.IOException("weather " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                return out.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }
}
