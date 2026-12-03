package com.rampey.materialtv;

import android.animation.ValueAnimator;
import android.content.ComponentName;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.dreams.DreamService;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;


/**
 * The launcher's screensaver: a large clock, the date and the weather (with air quality, UV and humidity) over generated
 * Material You-style wallpapers (ShapeScene); while music plays, the song and its synced lyrics. Every hour a new
 * palette and arrangement crossfades in, under a dark veil. Both blocks move a little every minute so nothing sits
 * still for hours.
 */
public class Screensaver extends DreamService {
    // The wallpaper stands still between its hourly changes: redrawing it every frame cost a core for a dimmed backdrop.
    private static final long PALETTE_EVERY = 60 * 60_000L;   // a new wallpaper every hour (owner choice)
    private static final long LYRIC_MS = 200;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private ShapeScene scene;
    private LinearLayout header, music;   // top: clock, date, weather; middle: the song and its lyrics
    private TextView clock, date, weather, aqi, uvHumidity, place, song, lyric, lyricNext;
    private LinearLayout weatherRow;
    private double hue;
    private long seed;
    private boolean running;
    private int minuteShift;
    private Weather.Now shownWeather;
    private PlaybackState songState;   // the playing session's last state, for the lyric position
    private String lyricsKey;
    private Lyrics.Synced lyrics;
    private int lyricIndex = -2;
    private float clockSize = 128;
    private Typeface clockLight, clockBold;   // the clock turns bold while lyrics show

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            Date d = new Date();
            clock.setText(new SimpleDateFormat(android.text.format.DateFormat.is24HourFormat(Screensaver.this) ? "HH:mm" : "h:mm",
                    Locale.getDefault()).format(d));
            date.setText(new SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(d));
            updateSong();
            // Move both blocks slightly each minute (no fixed pixels on the panel for hours).
            int m = (int) (System.currentTimeMillis() / 60_000L);
            if (m != minuteShift) {
                minuteShift = m;
                float dx = dp(((m * 37) % 41) - 20), dy = dp(((m * 53) % 25) - 12);
                for (View v : new View[]{header, music}) {
                    v.animate().translationX(dx).translationY(dy).setDuration(2400)
                            .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f)).start();
                }
                Weather.get(getExternalFilesDir(null), Screensaver.this::showWeather);
            }
            handler.postDelayed(this, 1000 - (System.currentTimeMillis() % 1000) + 5);
        }
    };

    private final Runnable lyricTick = new Runnable() {
        @Override public void run() {
            showLyric();
            if (lyrics != null) handler.postDelayed(this, LYRIC_MS);
        }
    };

    private final Runnable shift = new Runnable() {
        @Override public void run() {
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            ShapeScene next = sceneForNow();
            next.setAlpha(0f);
            ShapeScene old = scene;
            root.addView(next, root.indexOfChild(old) + 1,
                    new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            scene = next;
            next.animate().alpha(1f).setDuration(2400).setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f))
                    .withEndAction(() -> root.removeView(old)).start();
            recolorText(next);
            handler.postDelayed(this, PALETTE_EVERY);
        }
    };

    @Override public void onAttachedToWindow() {
        super.onAttachedToWindow();
        setInteractive(false);
        setFullscreen(true);
        hue = (System.currentTimeMillis() / 1000L) % 360;
        seed = System.currentTimeMillis();
        setContentView(build());
    }

    @Override public void onDreamingStarted() {
        super.onDreamingStarted();
        running = true;
        lyricsKey = null;     // a restarted dream looks the song up again, which restarts the lyric ticker
        minuteShift = 0;      // and asks for the weather at once
        handler.post(tick);
        handler.postDelayed(shift, PALETTE_EVERY);
    }

    @Override public void onDreamingStopped() {
        running = false;
        handler.removeCallbacksAndMessages(null);
        super.onDreamingStopped();
    }

    private View build() {
        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        root.addView(new View(this));   // index 0 placeholder so scenes always sit under the clock
        scene = sceneForNow();
        root.addView(scene, 1, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // A dark veil over the wallpaper: it stays dim at night in a dark room and the text reads first. New
        // wallpapers go in just above the old one (see shift), so they stay under it.
        View veil = new View(this);
        veil.setBackgroundColor(0xB0000000);
        root.addView(veil, 2, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top left: the clock, and beside it the date, the weather (temperature, air quality over UV and humidity)
        // and the place.
        clockLight = font("'wght' 300, 'opsz' 48, 'ROND' 0");
        clockBold = font("'wght' 700, 'opsz' 48, 'ROND' 0");
        clock = text(128, scene.onColor, null);
        clock.setTypeface(clockLight);
        clock.setIncludeFontPadding(false);
        clock.setLetterSpacing(-0.01f);
        clock.setFontFeatureSettings("'tnum'");
        date = text(24, scene.mutedColor, "'wght' 560, 'opsz' 24, 'ROND' 0");
        weather = text(24, scene.onColor, "'wght' 400, 'opsz' 24, 'ROND' 0");
        weather.setIncludeFontPadding(false);
        aqi = text(15, scene.mutedColor, "'wght' 500, 'opsz' 24, 'ROND' 0");
        uvHumidity = text(15, scene.mutedColor, "'wght' 500, 'opsz' 24, 'ROND' 0");
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.VERTICAL);
        chips.addView(aqi);
        chips.addView(uvHumidity);
        weatherRow = new LinearLayout(this);
        weatherRow.setOrientation(LinearLayout.HORIZONTAL);
        weatherRow.setGravity(Gravity.CENTER_VERTICAL);
        weatherRow.setPadding(0, dp(8), 0, 0);
        weatherRow.addView(weather);
        LinearLayout.LayoutParams chipsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipsLp.setMarginStart(dp(18));
        weatherRow.addView(chips, chipsLp);
        weatherRow.setVisibility(View.GONE);
        place = text(15, scene.mutedColor, "'wght' 500, 'opsz' 24, 'ROND' 0");
        place.setPadding(0, dp(4), 0, 0);
        place.setVisibility(View.GONE);
        LinearLayout side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        side.addView(date);
        side.addView(weatherRow);
        side.addView(place);
        header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(clock);
        LinearLayout.LayoutParams sideLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sideLp.setMarginStart(dp(36));
        header.addView(side, sideLp);
        root.addView(header, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // The middle and lower screen belong to the music: the song, the line being sung large, the next one below.
        song = text(22, scene.accentColor, "'wght' 560, 'opsz' 24, 'ROND' 0");
        song.setSingleLine(true);
        song.setMaxWidth(dp(820));
        song.setEllipsize(android.text.TextUtils.TruncateAt.END);
        lyric = text(48, scene.onColor, "'wght' 650, 'opsz' 48, 'ROND' 0");
        lyric.setPadding(0, dp(14), 0, 0);
        lyric.setMaxLines(2);
        lyric.setMaxWidth(dp(820));
        lyric.setLineSpacing(0, 1.05f);
        lyric.setEllipsize(android.text.TextUtils.TruncateAt.END);
        lyricNext = text(28, scene.mutedColor, "'wght' 450, 'opsz' 24, 'ROND' 0");
        lyricNext.setPadding(0, dp(12), 0, 0);
        lyricNext.setSingleLine(true);
        lyricNext.setMaxWidth(dp(820));
        lyricNext.setEllipsize(android.text.TextUtils.TruncateAt.END);
        music = new LinearLayout(this);
        music.setOrientation(LinearLayout.VERTICAL);
        for (TextView t : new TextView[]{song, lyric, lyricNext}) {
            music.addView(t);
            t.setVisibility(View.GONE);
        }
        FrameLayout.LayoutParams ml = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.BOTTOM);
        ml.setMargins(dp(72), 0, 0, dp(72));
        root.addView(music, ml);
        return root;
    }

    // Time of day -> hue and brightness. Keyframes: hour, hue (degrees), light (0 night .. 1 midday).
    private static final double[][] SKY = {
            {0, 265, 0.0}, {5, 250, 0.05}, {7, 35, 0.45}, {10, 75, 0.8}, {13, 205, 1.0},
            {16, 190, 0.85}, {18, 25, 0.6}, {19.5, 340, 0.35}, {21, 285, 0.1}, {24, 265, 0.0}};

    /** A new wallpaper for the current time of day, with a little randomness in hue. */
    private ShapeScene sceneForNow() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        double h = cal.get(java.util.Calendar.HOUR_OF_DAY) + cal.get(java.util.Calendar.MINUTE) / 60.0;
        int i = 0;
        while (i < SKY.length - 2 && h >= SKY[i + 1][0]) i++;
        double t = (h - SKY[i][0]) / (SKY[i + 1][0] - SKY[i][0]);
        double from = SKY[i][1], to = SKY[i + 1][1];
        double d = ((to - from + 540) % 360) - 180;            // shortest way around the color wheel
        double jitter = ((seed >>> 33) % 25) - 12;              // +-12 degrees so days differ
        hue = (from + d * t + jitter + 360) % 360;
        float light = (float) (SKY[i][2] + (SKY[i + 1][2] - SKY[i][2]) * t);
        return new ShapeScene(this, hue, light, seed);
    }

    /** Glide the text colors to the new wallpaper's palette. */
    private void recolorText(ShapeScene next) {
        TextView[] views = {clock, date, weather, aqi, uvHumidity, place, song, lyric, lyricNext};
        int[] to = {next.onColor, next.mutedColor, next.onColor, next.mutedColor, next.mutedColor, next.mutedColor,
                next.accentColor, next.onColor, next.mutedColor};
        int[] from = new int[views.length];
        for (int i = 0; i < views.length; i++) from[i] = views[i].getCurrentTextColor();
        android.animation.ArgbEvaluator argb = new android.animation.ArgbEvaluator();
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f).setDuration(2400);
        a.addUpdateListener(an -> {
            float t = (float) an.getAnimatedValue();
            for (int i = 0; i < views.length; i++) views[i].setTextColor((int) argb.evaluate(t, from[i], to[i]));
        });
        a.start();
    }

    private void showWeather(Weather.Now w) {
        if (w == shownWeather) return;
        shownWeather = w;
        int chipPx = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 15, getResources().getDisplayMetrics()));
        weather.setText(w.icon + "  " + w.temp + "\u00B0");
        CharSequence a = w.aqiChip(this, chipPx, dp(17), 0), u = w.uvHumidity(this, chipPx, dp(17), 0);
        aqi.setText(a);
        aqi.setVisibility(a.length() == 0 ? View.GONE : View.VISIBLE);
        uvHumidity.setText(u);
        uvHumidity.setVisibility(u.length() == 0 ? View.GONE : View.VISIBLE);
        weatherRow.setVisibility(View.VISIBLE);
        place.setText(w.placeLine(android.text.format.DateFormat.is24HourFormat(this)));
        place.setVisibility(View.VISIBLE);
    }

    /** "♪ Title · Artist" while music plays (needs the Now Playing listener the launcher already uses), and its lyrics. */
    private void updateSong() {
        String line = "";
        PlaybackState state = null;
        MediaMetadata meta = null;
        try {
            MediaSessionManager m = getSystemService(MediaSessionManager.class);
            for (MediaController c : m.getActiveSessions(new ComponentName(this, MediaListener.class))) {
                PlaybackState st = c.getPlaybackState();
                MediaMetadata md = c.getMetadata();
                if (st == null || md == null || st.getState() != PlaybackState.STATE_PLAYING) continue;
                CharSequence title = md.getText(MediaMetadata.METADATA_KEY_TITLE);
                CharSequence artist = md.getText(MediaMetadata.METADATA_KEY_ARTIST);
                if (title == null) continue;
                line = "♪  " + title + (artist != null ? "  ·  " + artist : "");
                state = st;
                meta = md;
                break;
            }
        } catch (SecurityException ignored) {
        }
        song.setText(line);
        song.setVisibility(line.isEmpty() ? View.GONE : View.VISIBLE);
        // The clock steps down a size while music plays, so the lyrics hold the eye.
        float clockSp = line.isEmpty() ? 128 : 96;
        if (clockSp != clockSize) {
            clockSize = clockSp;
            clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, clockSp);
        }
        songState = state;
        CharSequence title = meta != null ? meta.getText(MediaMetadata.METADATA_KEY_TITLE) : null;
        CharSequence artist = meta != null ? meta.getText(MediaMetadata.METADATA_KEY_ARTIST) : null;
        long duration = meta != null ? meta.getLong(MediaMetadata.METADATA_KEY_DURATION) : 0;
        if (title == null || artist == null || duration <= 0) {
            lyricsKey = null;
            lyrics = null;
            showLyric();
            return;
        }
        String key = Lyrics.key(title, artist, duration);
        if (key.equals(lyricsKey)) return;
        lyricsKey = key;
        lyrics = null;
        showLyric();
        Lyrics.find(title, artist, meta.getText(MediaMetadata.METADATA_KEY_ALBUM), duration, found -> {
            if (!running || !key.equals(lyricsKey)) return;   // the song changed or the screensaver closed meanwhile
            lyrics = found;
            lyricIndex = -2;
            handler.removeCallbacks(lyricTick);
            handler.post(lyricTick);
        });
    }

    /** The line playing now, large, and the next one below it; hidden without synced lyrics. */
    private void showLyric() {
        if (lyrics == null || songState == null) {
            lyricIndex = -2;
            lyric.setVisibility(View.GONE);
            lyricNext.setVisibility(View.GONE);
            clock.setTypeface(clockLight);
            placeHeader(false);
            return;
        }
        long pos = songState.getPosition()
                + (long) ((SystemClock.elapsedRealtime() - songState.getLastPositionUpdateTime()) * songState.getPlaybackSpeed());
        int i = lyrics.indexAt(pos);
        if (i == lyricIndex) return;
        lyricIndex = i;
        String now = i >= 0 ? lyrics.lines[i] : "";
        lyric.setText(now.trim().isEmpty() ? "♪" : now);
        String next = i + 1 < lyrics.lines.length ? lyrics.lines[i + 1] : "";
        lyricNext.setText(next);
        lyricNext.setVisibility(next.trim().isEmpty() ? View.GONE : View.VISIBLE);
        lyric.setVisibility(View.VISIBLE);
        clock.setTypeface(clockBold);
        placeHeader(true);
        lyric.setAlpha(0.4f);
        lyric.animate().alpha(1f).setDuration(250).start();
    }

    private boolean headerAtTop;

    /** The clock block sits in the middle of the screen, and moves to the top left while lyrics show. */
    private void placeHeader(boolean top) {
        if (top == headerAtTop) return;
        headerAtTop = top;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) header.getLayoutParams();
        lp.gravity = top ? Gravity.START | Gravity.TOP : Gravity.CENTER;
        lp.setMargins(top ? dp(72) : 0, top ? dp(44) : 0, 0, 0);
        header.setLayoutParams(lp);
    }

    private TextView text(float sp, int color, String axes) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        Typeface face = axes == null ? null : font(axes);   // null: the caller sets its own
        if (face != null) t.setTypeface(face);
        return t;
    }

    private Typeface font(String axes) {
        try {
            return new Typeface.Builder(getAssets(), "fonts/GoogleSansFlex.ttf").setFontVariationSettings(axes).build();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
