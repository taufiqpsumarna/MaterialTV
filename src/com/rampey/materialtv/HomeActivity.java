package com.rampey.materialtv;

import android.animation.ArgbEvaluator;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Space;
import android.widget.TextView;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A Material 3 Expressive home screen for TV: the background and accents take their color from the app in focus,
 * one dock of your most-used apps, everything else on an Apps page. Voice requests use Gemini through OpenRouter.
 */
public class HomeActivity extends Activity {
    private static java.lang.ref.WeakReference<HomeActivity> liveHome = new java.lang.ref.WeakReference<>(null);
    static volatile long lastLaunchAt;
    static Palette voicePalette() {
        HomeActivity home = liveHome.get();
        return home == null ? null : home.palette;
    }


    private static final int SIDE = 48, DOCK_PAD = 8, SCROLL_PAD = 18, GAP = 14, RING = 6, APP_MARGIN = 9;

    /** Material's "emphasized decelerate" curve for things arriving on screen. */
    private static final PathInterpolator EMPHASIZED = new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, Integer> seedCache = new ConcurrentHashMap<>();
    private final Map<Integer, Palette> paletteCache = new ConcurrentHashMap<>();
    private final Map<Integer, Typeface> titleFonts = new HashMap<>();
    private final Map<Integer, Typeface> fonts = new HashMap<>();
    private PackageManager pm;
    private Palette palette = Palette.of(Palette.DEFAULT_SEED);

    private GradientDrawable backdrop;
    private CookieDrawable cookie;
    private ImageView shape;
    private final Runnable prebuildApps = new Runnable() {
        @Override public void run() {
            if (!HomeActivity.this.showingApps) fillApps();
        }
    };
    private GradientDrawable dockShape;
    private View homePage;
    private ScrollView appsPage;
    private GridLayout appsGrid;
    private LinearLayout dock;
    private TextView clock;
    private TextView clockNext;   // the clock's second face: the new minute rolls in on it, then the two swap
    private TextView date;
    private LinearLayout weatherBox;
    private TextView weatherNow, weatherAqi, weatherUv, weatherPlace;
    private Weather.Now shownWeather;
    private TextView focusTitle;
    private ButtonGroup nav;

    // Focus settles before the expensive part runs, so holding a direction stays smooth.
    private String pendingPkg;
    private CharSequence pendingLabel;
    private Drawable pendingArt;
    private final Runnable settle = new Runnable() {
        @Override public void run() {
            applyFocus(pendingPkg, pendingLabel, pendingArt);
        }
    };

    // Now Playing.
    private MediaSessionManager sessions;
    private ComponentName mediaListener;
    private MediaController playing;
    private View nowCard;
    private ImageView nowArt;
    private TextView nowTitle;
    private TextView nowArtist;
    private WavyProgress nowProgress;
    // Synced lyrics under the dock for the song in the Now Playing card (LRCLIB), one line plus the next.
    private LinearLayout lyricsBox;
    private TextView lyricNow, lyricNext;
    private Lyrics.Synced lyrics;
    private String lyricsKey;
    private int lyricIndex = -2;
    private CharSequence lastAlbum;
    private final Runnable lyricTick = this::tickLyrics;
    private final Map<String, View> deviceDots = new HashMap<>();   // input id -> "on" dot
    private final android.media.tv.TvInputManager.TvInputCallback inputCallback = new android.media.tv.TvInputManager.TvInputCallback() {
        @Override public void onInputStateChanged(String inputId, int state) {
            showDeviceState(inputId, state);
        }

        // An HDMI device names itself over CEC a little after it appears ("Playback 1" -> "PlayStation 5").
        @Override public void onInputAdded(String inputId) {
            refreshDockSoon();
        }

        @Override public void onInputRemoved(String inputId) {
            refreshDockSoon();
        }

        @Override public void onInputUpdated(String inputId) {
            refreshDockSoon();
        }

        @Override public void onTvInputInfoUpdated(android.media.tv.TvInputInfo info) {
            refreshDockSoon();
        }
    };
    private final Runnable refreshDock = () -> {
        if (HomeActivity.this.foreground) fillDock();
    };

    private void refreshDockSoon() {
        handler.removeCallbacks(refreshDock);
        handler.postDelayed(refreshDock, 500);
    }
    private ImageView nowButton, nowPrevious, nowNext;
    private GradientDrawable nowShape;
    private GradientDrawable nowButtonShape;
    // The callbacks hand over the session's metadata and state; they are kept rather than fetched again from the
    // controller, which would re-parcel the whole bundle (album art included) several times a second.
    private final MediaController.Callback mediaCallback = new MediaController.Callback() {
        @Override public void onMetadataChanged(MediaMetadata metadata) {
            liveMeta = metadata;
            showNowPlaying();
        }

        @Override public void onPlaybackStateChanged(PlaybackState state) {
            liveState = state;
            showNowPlaying();
        }

        @Override public void onSessionDestroyed() {
            pickSession();
        }
    };
    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsChanged = list -> pickSession();
    private boolean showingApps;
    private String appsKey = "";
    private String dockKey = "";
    private ValueAnimator colorAnimator;
    private final Map<Integer, Typeface> clockFonts = new HashMap<>();

    /** Clock weight through the day: 250 at night, rising to 430 by mid-morning, easing back after sunset. */
    private static int clockWeight() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        float h = cal.get(java.util.Calendar.HOUR_OF_DAY) + cal.get(java.util.Calendar.MINUTE) / 60f;
        float[][] keys = {{0, 250}, {5, 250}, {9, 430}, {17, 430}, {21, 300}, {24, 250}};
        for (int i = 0; i < keys.length - 1; i++) {
            if (h >= keys[i][0] && h <= keys[i + 1][0]) {
                float t = (h - keys[i][0]) / (keys[i + 1][0] - keys[i][0]);
                return Math.round(keys[i][1] + (keys[i + 1][1] - keys[i][1]) * t);
            }
        }
        return 300;
    }

    /** Weights in steps of 20 (at most 10 a day), so the cache stays small. */
    private static int clockBucket(int weight) {
        return Math.round(weight / 20f) * 20;
    }

    private Typeface clockFont(int weight) {
        int w = clockBucket(weight);
        Typeface t = clockFonts.get(w);
        if (t == null) {
            t = buildClockFont(w);
            clockFonts.put(w, t);
        }
        return t;
    }

    /** Reads the 3.7 MB variable font: safe off the main thread. */
    private Typeface buildClockFont(int w) {
        try {
            return new Typeface.Builder(getAssets(), "fonts/GoogleSansFlex.ttf")
                    .setFontVariationSettings("'wght' " + w + ", 'opsz' 48, 'ROND' 0").build();
        } catch (RuntimeException e) {
            return font(300);
        }
    }

    private static final long CLOCK_MS = 450;

    /**
     * A new minute: the old time lifts away while the new one rises into place, both at once on GPU layers. A weight
     * not built yet is built first on a background thread; building it during the change (the old per-frame weight
     * swell built one per frame) is what made the change stutter.
     */
    private void changeClock(String time) {
        int w = clockBucket(clockWeight());
        Typeface ready = clockFonts.get(w);
        if (ready != null) {
            rollClock(time, ready);
            return;
        }
        new Thread(() -> {
            Typeface built = buildClockFont(w);
            handler.post(() -> {
                clockFonts.put(w, built);
                rollClock(time, built);
            });
        }, "clock-font").start();
    }

    private void rollClock(String time, Typeface face) {
        if (time.contentEquals(clock.getText())) return;
        TextView out = clock, in = clockNext;
        out.animate().cancel();
        in.animate().cancel();
        in.setTypeface(face);
        in.setText(time);
        in.setAlpha(0f);
        in.setTranslationY(dp(14));
        in.setVisibility(View.VISIBLE);
        out.animate().alpha(0f).translationY(-dp(14)).setInterpolator(Motion.DEFAULT_EFFECTS).setDuration(CLOCK_MS)
                .withLayer().withEndAction(() -> out.setVisibility(View.GONE)).start();
        in.animate().alpha(1f).translationY(0).setInterpolator(Motion.DEFAULT_EFFECTS).setDuration(CLOCK_MS)
                .withLayer().start();
        clock = in;
        clockNext = out;
    }

    /** The system's 12/24-hour choice (Settings › System › Date & time). */
    private String timePattern() {
        return android.text.format.DateFormat.is24HourFormat(this) ? "HH:mm" : "h:mm";
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            Date now = new Date();
            String time = new SimpleDateFormat(timePattern(), Locale.getDefault()).format(now);
            if (clock.getText().length() == 0) {
                clock.setText(time);
                clock.setTypeface(clockFont(clockWeight()));
            } else if (!time.contentEquals(clock.getText())) {
                changeClock(time);
            }
            date.setText(new SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(now));
            Weather.get(getExternalFilesDir(null), HomeActivity.this::showWeather);
            // Just after the minute turns, so the clock changes on time (it used to check every 15 s, up to 15 s late).
            handler.postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000 + 20);
        }
    };

    private void showWeather(Weather.Now w) {
        if (w == shownWeather) return;
        shownWeather = w;
        int chipPx = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 15, getResources().getDisplayMetrics()));
        weatherNow.setText(w.icon + "  " + w.temp + "\u00B0");
        CharSequence aqi = w.aqiChip(this, chipPx, dp(17), 0), uv = w.uvHumidity(this, chipPx, dp(17), 0);
        weatherAqi.setText(aqi);
        weatherAqi.setVisibility(aqi.length() == 0 ? View.GONE : View.VISIBLE);
        weatherUv.setText(uv);
        weatherUv.setVisibility(uv.length() == 0 ? View.GONE : View.VISIBLE);
        weatherPlace.setText(w.placeLine(android.text.format.DateFormat.is24HourFormat(this)));
        if (weatherBox.getVisibility() != View.VISIBLE) {
            weatherBox.setAlpha(0f);
            weatherBox.setVisibility(View.VISIBLE);
            weatherBox.animate().alpha(1f).setInterpolator(Motion.DEFAULT_EFFECTS).setDuration(CLOCK_MS).start();
        }
    }

    /** Opens Home on its Apps page, for a remote's Apps button mapped by a key helper. */
    static final String ACTION_SHOW_APPS = "com.rampey.materialtv.action.SHOW_APPS";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        liveHome = new java.lang.ref.WeakReference<>(this);
        pm = getPackageManager();
        setContentView(buildRoot());
        if (ACTION_SHOW_APPS.equals(getIntent().getAction())) handler.post(this::showApps);
    }

    @Override protected void onResume() {
        super.onResume();
        if (pendingResume != null) { pendingResume.cancel(); pendingResume = null; }
        fillDock();
        if (showingApps) fillApps();
        handler.removeCallbacks(tick);
        handler.post(tick);
        // Build the Apps page quietly once Home is showing, so opening it later is instant.
        handler.removeCallbacks(prebuildApps);
        handler.postDelayed(prebuildApps, 1500);
        foreground = true;
        startNowPlaying();
        android.media.tv.TvInputManager inputs = getSystemService(android.media.tv.TvInputManager.class);
        if (inputs != null) {
            inputs.registerCallback(inputCallback, handler);
            for (String id : deviceDots.keySet()) showDeviceState(id, inputs.getInputState(id));
        }
    }

    @Override protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
        handler.removeCallbacks(lyricTick);
        // Nothing animates while another app is on screen: no CPU or GPU use in the background.
        handler.removeCallbacks(prebuildApps);
        if (colorAnimator != null) colorAnimator.end();
        nav.stopAnimations();
        handler.removeCallbacks(settle);
        // The media session stays watched (it only updates fields, never views) so the card remembers what played
        // while another app had the screen; it is let go in onDestroy.
        foreground = false;
        handler.removeCallbacks(checkResumed);
        android.media.tv.TvInputManager inputs = getSystemService(android.media.tv.TvInputManager.class);
        if (inputs != null) inputs.unregisterCallback(inputCallback);
        hideLoader();
    }

    @Override protected void onDestroy() {
        if (pendingResume != null) pendingResume.cancel();
        if (liveHome.get() == this) liveHome.clear();
        stopNowPlaying();
        handler.removeCallbacks(expire);
        handler.removeCallbacks(checkResumed);
        super.onDestroy();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);   // keep getIntent() current for a warm start, as onCreate reads it
        // Exported (Home and launcher entry): only the action is read, never extras or data, and the one action
        // anyone may send just shows the Apps page.
        if (ACTION_SHOW_APPS.equals(intent.getAction())) showApps(); else showHome();
    }


    @Override public void onBackPressed() {
        if (showingApps) showHome();
        // TV back: from the Now Playing controls, back to the dock where Home's focus starts.
        else if (nowCard != null && nowCard.hasFocus() && dock.getChildCount() > 0) dock.getChildAt(0).requestFocus();
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (showingApps) showHome(); else showApps();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    // ---- layout ----

    private View buildRoot() {
        FrameLayout root = new FrameLayout(this);
        backdrop = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{palette.surfaceBright, palette.surface});
        root.setBackground(backdrop);

        // One Expressive "cookie" shape behind everything, standing still: turning it on every frame kept the
        // launcher, surfaceflinger and the compositor at about two thirds of a core while Home was up.
        cookie = new CookieDrawable(palette.primaryContainer, 9, 0.08f);
        ImageView big = new ImageView(this);
        big.setImageDrawable(cookie);
        big.setAlpha(0.55f);
        big.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        FrameLayout.LayoutParams bigLp = new FrameLayout.LayoutParams(dp(560), dp(560), Gravity.END | Gravity.TOP);
        bigLp.setMargins(0, -dp(150), -dp(120), 0);
        root.addView(big, bigLp);
        shape = big;

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(SIDE), dp(32), dp(SIDE), dp(28));
        column.setClipChildren(false);
        column.setClipToPadding(false);
        root.addView(column, match());

        nowCard = buildNowPlaying();
        // TV layout grid: 7 of the 12 columns (7 × 52dp + 6 × 20dp gutters), room for the controls and a lyric line.
        FrameLayout.LayoutParams nowLp = new FrameLayout.LayoutParams(dp(484), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.TOP);
        nowLp.setMargins(0, dp(140), dp(SIDE), 0);
        root.addView(nowCard, nowLp);

        column.addView(buildTopBar(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout pages = new FrameLayout(this);
        column.addView(pages, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        homePage = buildHomePage();
        pages.addView(homePage, match());

        appsPage = new ScrollView(this);
        appsPage.setVerticalScrollBarEnabled(false);
        appsPage.setClipToPadding(false);
        appsPage.setClipChildren(false);
        LinearLayout appsColumn = new LinearLayout(this);
        appsColumn.setOrientation(LinearLayout.VERTICAL);
        appsColumn.setClipChildren(false);
        TextView appsTitle = text("All apps", 34, palette.onSurface, 760);
        appsTitle.setPadding(dp(4), dp(28), 0, dp(8));
        appsColumn.addView(appsTitle);
        appsGrid = new GridLayout(this);
        appsGrid.setColumnCount(5);
        appsGrid.setClipChildren(false);
        appsGrid.setPadding(0, dp(12), 0, dp(32));
        appsColumn.addView(appsGrid);
        appsPage.addView(appsColumn, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        appsPage.setVisibility(View.GONE);
        pages.addView(appsPage, match());
        return root;
    }

    private View buildTopBar() {
        FrameLayout bar = new FrameLayout(this);
        // Room for a focused button to grow without its edge being cut off.
        bar.setClipChildren(false);
        bar.setClipToPadding(false);
        bar.setPadding(0, dp(4), dp(6), dp(4));

        LinearLayout when = new LinearLayout(this);
        when.setOrientation(LinearLayout.VERTICAL);
        // Two faces in one cell: the minute change cross-slides between them. Tabular digits keep the width
        // steady from minute to minute, so the weather beside it doesn't shift.
        FrameLayout clockCell = new FrameLayout(this);
        clockCell.setClipChildren(false);
        clock = text("", 46, palette.onSurface, 300);
        clockNext = text("", 46, palette.onSurface, 300);
        for (TextView face : new TextView[]{clock, clockNext}) {
            face.setIncludeFontPadding(false);
            face.setFontFeatureSettings("'tnum'");
            clockCell.addView(face, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        clockNext.setVisibility(View.GONE);
        when.addView(clockCell);
        date = text("", 15, palette.onSurfaceVariant, 500);
        date.setPadding(dp(2), dp(2), 0, 0);
        when.addView(date);

        // The weather under the date: the temperature, beside it air quality with UV and humidity under it, then the
        // place. Beside the clock there was no room before the Home/Apps buttons. Hidden until Open-Meteo answers.
        weatherBox = new LinearLayout(this);
        weatherBox.setOrientation(LinearLayout.VERTICAL);
        weatherBox.setPadding(dp(2), dp(12), 0, 0);
        LinearLayout now = new LinearLayout(this);
        now.setOrientation(LinearLayout.HORIZONTAL);
        now.setGravity(Gravity.CENTER_VERTICAL);
        weatherNow = text("", 30, palette.onSurface, 300);
        weatherNow.setIncludeFontPadding(false);
        now.addView(weatherNow);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.VERTICAL);
        weatherAqi = text("", 15, palette.onSurfaceVariant, 500);
        weatherUv = text("", 15, palette.onSurfaceVariant, 500);
        chips.addView(weatherAqi);
        chips.addView(weatherUv);
        LinearLayout.LayoutParams chipsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipsLp.setMarginStart(dp(18));
        now.addView(chips, chipsLp);
        weatherBox.addView(now);
        weatherPlace = text("", 15, palette.onSurfaceVariant, 500);
        weatherPlace.setPadding(0, dp(4), 0, 0);
        weatherBox.addView(weatherPlace);
        weatherBox.setVisibility(View.GONE);
        when.addView(weatherBox);
        bar.addView(when, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.TOP));

        nav = new ButtonGroup(this, font(600), palette,
                new String[]{"Home", "Apps", "Ask", "Settings"},
                new int[]{R.drawable.ic_home, R.drawable.ic_apps, R.drawable.ic_ask, R.drawable.ic_settings},
                new boolean[]{true, true, false, false},
                index -> {
                    if (index == 0) showHome();
                    else if (index == 1) showApps();
                    else if (index == 2) {
                        // Gemini only when it has a key and is the selected assistant; otherwise the TV's own
                        // assistant (Google Assistant), as the remote's Assistant button opens it.
                        if (AssistantSetup.hasKey(this) && AssistService.showAssistant()) return;
                        try {
                            startActivity(new Intent(Intent.ACTION_ASSIST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        } catch (android.content.ActivityNotFoundException e) {
                            startActivity(new Intent(this, TvControlActivity.class).putExtra("voice_setup", true));
                        }
                    } else launch(new Intent(this, TvControlActivity.class));
                });
        nav.select(0);
        bar.addView(nav, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.TOP));
        return bar;
    }

    private View buildHomePage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.BOTTOM);
        page.setClipChildren(false);

        focusTitle = text("", 64, palette.onSurface, 820);
        focusTitle.setIncludeFontPadding(false);
        // Normal spacing and no ligatures: at display sizes "tf" or "fl" would otherwise touch.
        focusTitle.setLetterSpacing(0.005f);
        focusTitle.setFontFeatureSettings("'liga' 0, 'clig' 0, 'dlig' 0");
        page.addView(focusTitle);
        Space gap = new Space(this);
        page.addView(gap, new LinearLayout.LayoutParams(1, dp(28)));

        // The dock: a rounded tonal container holding the favorites, like Material's floating toolbar.
        FrameLayout dockFrame = new FrameLayout(this);
        dockFrame.setClipChildren(false);
        dockShape = new GradientDrawable();
        dockShape.setCornerRadius(dp(40));
        dockShape.setColor(withAlpha(palette.container, 0xB3));
        dockFrame.setBackground(dockShape);
        dockFrame.setPadding(dp(DOCK_PAD), dp(6), dp(DOCK_PAD), dp(6));

        HorizontalScrollView scroller = new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setClipToPadding(false);
        scroller.setClipChildren(false);
        scroller.setPadding(dp(SCROLL_PAD), dp(20), dp(SCROLL_PAD), dp(16));
        dock = new LinearLayout(this);
        dock.setClipChildren(false);
        scroller.addView(dock);
        dockFrame.addView(scroller);
        page.addView(dockFrame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return page;
    }

    // ---- content ----

    private static final int DOCK_SIZE = 6;
    /** Never in the dock: settings, the stock home screen and system helpers. */
    private static final java.util.Set<String> NOT_IN_DOCK = new java.util.HashSet<>(java.util.Arrays.asList(
            "com.android.tv.settings", "com.google.android.apps.tv.launcherx", "com.google.android.tungsten.setupwraith",
            "com.google.android.katniss", "com.android.vending", "com.android.systemui"));

    /**
     * The dock: apps pinned in dock.txt (one package per line, in the app's external files folder, written over ADB)
     * in that order, then the most-used apps of the last 14 days (left = most used), topped up from the TV's other
     * installed apps.
     */
    private List<String> dockApps() {
        List<String> out = pinnedDock();
        // Screensaver apps rack up "use" while the screensaver runs: they never count toward the dock.
        java.util.Set<String> screensavers = new java.util.HashSet<>();
        for (ResolveInfo r : pm.queryIntentServices(new Intent("android.service.dreams.DreamService"), 0))
            screensavers.add(r.serviceInfo.packageName);
        try {
            android.app.usage.UsageStatsManager usm = getSystemService(android.app.usage.UsageStatsManager.class);
            long now = System.currentTimeMillis();
            List<android.app.usage.UsageStats> used = new ArrayList<>(usm.queryAndAggregateUsageStats(now - 14L * 86_400_000L, now).values());
            used.sort((a, b) -> Long.compare(b.getTotalTimeInForeground(), a.getTotalTimeInForeground()));
            for (android.app.usage.UsageStats u : used) {
                if (out.size() >= DOCK_SIZE || u.getTotalTimeInForeground() < 60_000) break;
                String pkg = u.getPackageName();
                if (out.contains(pkg) || pkg.equals(getPackageName()) || NOT_IN_DOCK.contains(pkg) || screensavers.contains(pkg) || launchIntent(pkg) == null) continue;
                out.add(pkg);
            }
        } catch (RuntimeException ignored) {
            // No usage access: the dock fills from installed apps below.
        }
        // HDMI devices that name themselves (CEC), e.g. "PlayStation 5", take the TV input app's place.
        String inputApp = inputApp();
        List<String> devices = cecDevices();
        int at = inputApp == null ? -1 : out.indexOf(inputApp);
        if (at >= 0 && !devices.isEmpty()) {
            out.remove(at);
            out.addAll(at, devices);
            while (out.size() > DOCK_SIZE) out.remove(out.size() - 1);
        } else if (!devices.isEmpty()) {
            // Not used much yet (a fresh TV): consoles still get a tile when there's room.
            for (String d : devices) if (out.size() < DOCK_SIZE) out.add(d);
        }
        boolean devicesShown = !devices.isEmpty() && out.contains(devices.get(0));
        // Top up from this TV's own installed apps: most recently used first, then the newest installs.
        if (out.size() < DOCK_SIZE) {
            java.util.Map<String, Long> lastUsed = new java.util.HashMap<>();
            try {
                android.app.usage.UsageStatsManager usm = getSystemService(android.app.usage.UsageStatsManager.class);
                long now = System.currentTimeMillis();
                for (android.app.usage.UsageStats u : usm.queryAndAggregateUsageStats(now - 90L * 86_400_000L, now).values())
                    lastUsed.put(u.getPackageName(), u.getLastTimeUsed());
            } catch (RuntimeException ignored) {
            }
            List<String> rest = new ArrayList<>();
            for (ResolveInfo info : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0)) {
                String pkg = info.activityInfo.packageName;
                if (!out.contains(pkg) && !rest.contains(pkg) && !pkg.equals(getPackageName()) && !NOT_IN_DOCK.contains(pkg)
                        && !screensavers.contains(pkg) && !(devicesShown && pkg.equals(inputApp))) rest.add(pkg);
            }
            rest.sort((a, b) -> {
                int byUse = Long.compare(lastUsed.getOrDefault(b, 0L), lastUsed.getOrDefault(a, 0L));
                return byUse != 0 ? byUse : Long.compare(installTime(b), installTime(a));
            });
            for (String pkg : rest) {
                if (out.size() >= DOCK_SIZE) break;
                out.add(pkg);
            }
        }
        return out;
    }

    /** dock.txt's installed, launchable packages in their order (at most DOCK_SIZE); empty without the file. */
    private List<String> pinnedDock() {
        List<String> pinned = new ArrayList<>();
        File dir = getExternalFilesDir(null);
        if (dir == null) return pinned;
        File file = new File(dir, "dock.txt");
        if (!file.isFile()) return pinned;
        try (java.io.BufferedReader in = new java.io.BufferedReader(new java.io.FileReader(file))) {
            for (String line; (line = in.readLine()) != null && pinned.size() < DOCK_SIZE; ) {
                String pkg = line.trim();
                if (pkg.isEmpty() || pkg.startsWith("#") || pinned.contains(pkg) || launchIntent(pkg) == null) continue;
                pinned.add(pkg);
            }
        } catch (java.io.IOException ignored) {
            // Unreadable: the dock falls back to use order.
        }
        return pinned;
    }

    /** CEC-named HDMI devices: dock key "input:<id>" -> {label, parent input id}. */
    private final Map<String, String[]> inputDevices = new HashMap<>();

    private List<String> cecDevices() {
        List<String> keys = new ArrayList<>();
        inputDevices.clear();
        try {
            android.media.tv.TvInputManager tim = getSystemService(android.media.tv.TvInputManager.class);
            if (tim == null) return keys;
            for (android.media.tv.TvInputInfo in : tim.getTvInputList()) {
                if (in.getType() != android.media.tv.TvInputInfo.TYPE_HDMI || in.getParentId() == null) continue;
                CharSequence label = in.loadLabel(this);
                if (label == null || label.length() == 0) continue;
                String key = "input:" + in.getId();
                inputDevices.put(key, new String[]{label.toString(), in.getParentId()});
                // Consoles first.
                if (isConsole(label.toString())) keys.add(0, key); else keys.add(key);
            }
        } catch (RuntimeException ignored) {
        }
        return keys;
    }

    /** The app that plays HDMI inputs (the one a passthrough link opens), e.g. "Live TV". */
    private String inputApp() {
        ResolveInfo r = pm.resolveActivity(new Intent(Intent.ACTION_VIEW,
                android.media.tv.TvContract.buildChannelUriForPassthroughInput("x")), 0);
        return r != null && r.activityInfo != null ? r.activityInfo.packageName : null;
    }

    private static boolean isConsole(String label) {
        String l = label.toLowerCase(Locale.ROOT);
        return l.contains("playstation") || l.matches(".*\\bps[2-5]\\b.*") || l.contains("xbox")
                || l.contains("nintendo") || l.contains("switch");
    }

    /**
     * A 16:9 banner for an HDMI device, Material You themed-icon style: a deep tone of the console's brand hue with a
     * large Material icon in a light tone of the same hue. No text (the name sits under the tile) and no logos.
     */
    private Drawable inputBanner(String label) {
        String l = label.toLowerCase(Locale.ROOT);
        int brand = 0xFF5F6368;
        if (l.contains("playstation") || l.matches(".*\\bps[2-5]\\b.*")) brand = 0xFF0047AB;
        else if (l.contains("xbox")) brand = 0xFF107C10;
        else if (l.contains("nintendo") || l.contains("switch")) brand = 0xFFE60012;
        palettes.TonalPalette tones = palettes.TonalPalette.fromInt(brand);
        int icon = isConsole(label) ? R.drawable.ic_gamepad : R.drawable.ic_input_tv;
        Bitmap b = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(tones.tone(30));
        Drawable d = getDrawable(icon).mutate();
        d.setTint(tones.tone(90));
        int size = 250;
        d.setBounds((640 - size) / 2, (360 - size) / 2, (640 + size) / 2, (360 + size) / 2);
        d.draw(c);
        return new android.graphics.drawable.BitmapDrawable(getResources(), b);
    }

    private Intent dockIntent(String key) {
        String[] dev = inputDevices.get(key);
        if (dev != null) return new Intent(Intent.ACTION_VIEW, android.media.tv.TvContract.buildChannelUriForPassthroughInput(dev[1]));
        return launchIntent(key);
    }

    private long installTime(String pkg) {
        try {
            return pm.getPackageInfo(pkg, 0).firstInstallTime;
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    private void fillDock() {
        List<String> present = dockApps();
        // Kept between visits; rebuild only when the dock's order or an HDMI device's name changes.
        StringBuilder names = new StringBuilder();
        for (String p : present) {
            String[] dev = inputDevices.get(p);
            if (dev != null) names.append('|').append(dev[0]);
        }
        String key = TextUtils.join(",", present) + names;
        if (key.equals(dockKey) && dock.getChildCount() > 0) {
            if (!showingApps) dock.getChildAt(0).requestFocus();
            return;
        }
        dockKey = key;
        dock.removeAllViews();
        deviceDots.clear();
        warmPalettes(present);
        int n = Math.max(1, present.size());
        float screenDp = getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density;
        float inner = screenDp - 2 * (SIDE + DOCK_PAD + SCROLL_PAD) - (n - 1) * GAP - n * 2 * RING;
        int tileDp = (int) Math.max(96, Math.min(220, inner / n));
        int i = 0;
        for (String pkg : present) {
            Intent intent = dockIntent(pkg);
            View tile = tile(pkg, intent, tileDp, true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.setMarginStart(dp(GAP));
            dock.addView(tile, lp);
            arrive(tile, i++);
        }
        if (!showingApps && dock.getChildCount() > 0) dock.getChildAt(0).requestFocus();
    }

    private void fillApps() {
        // Another home screen's own entry (CleanYourTV's "Home") is left out: this launcher is Home. Matched by
        // activity, so an app whose fallback home is another of its activities (Settings) keeps its tile.
        Set<String> homes = new java.util.HashSet<>();
        for (ResolveInfo info : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0))
            homes.add(info.activityInfo.packageName + "/" + info.activityInfo.name);
        Set<String> seen = new LinkedHashSet<>();
        List<ResolveInfo> found = new ArrayList<>();
        for (String category : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            for (ResolveInfo info : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category), 0)) {
                String pkg = info.activityInfo.packageName;
                if (pkg.equals(getPackageName()) || homes.contains(pkg + "/" + info.activityInfo.name) || !seen.add(pkg)) continue;
                found.add(info);
            }
        }
        // The grid is kept between visits; rebuild only when the set of installed apps changed.
        String key = TextUtils.join(",", seen);
        if (key.equals(appsKey) && appsGrid.getChildCount() > 0) return;
        appsKey = key;
        appsGrid.removeAllViews();
        // Read each label once (loading a label is slow), then sort.
        Map<ResolveInfo, String> labels = new HashMap<>();
        for (ResolveInfo info : found) labels.put(info, String.valueOf(info.loadLabel(pm)));
        Collections.sort(found, (a, b) -> labels.get(a).compareToIgnoreCase(labels.get(b)));
        // Five columns that exactly fill the width between the side margins (tile + focus-ring room + gaps).
        int cols = appsGrid.getColumnCount();
        float screenDp = getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density;
        float inner = screenDp - 2 * SIDE - cols * (2 * RING + 2 * APP_MARGIN);
        int tileDp = (int) Math.min(170, inner / cols);
        for (ResolveInfo info : found) {
            String pkg = info.activityInfo.packageName;
            Intent intent = launchIntent(pkg);
            if (intent == null) continue;
            View tile = tile(pkg, intent, tileDp, false);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.setMargins(dp(APP_MARGIN), dp(10), dp(APP_MARGIN), dp(16));
            appsGrid.addView(tile, lp);
        }
    }

    /** A 16:9 card: the app's TV banner, or its icon on a tonal card, with the name underneath. */
    private View tile(String pkg, Intent intent, int widthDp, boolean inDock) {
        int w = dp(widthDp);
        int h = w * 9 / 16;
        int radius = dp(Focus.MEDIA);
        LinearLayout holder = new LinearLayout(this);
        holder.setOrientation(LinearLayout.VERTICAL);
        holder.setClipChildren(false);
        holder.setGravity(Gravity.CENTER_HORIZONTAL);

        CharSequence name = pkg;
        Drawable banner = null;
        Drawable icon = null;
        String[] device = inputDevices.get(pkg);
        if (device != null) {
            name = device[0];
            banner = inputBanner(device[0]);
        } else try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            name = pm.getApplicationLabel(ai);
            banner = pm.getApplicationBanner(ai);
            if (banner == null) icon = pm.getApplicationIcon(ai);
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        final CharSequence label = name;
        final Drawable art = banner != null ? banner : icon;

        FrameLayout card = new FrameLayout(this);
        card.setFocusable(true);
        card.setClickable(true);
        // TV navigation: Up from the dock goes to the Now Playing card's main action (play/pause), not to whichever
        // control happens to be nearest; with the card hidden, focus search falls back to the usual nearest view.
        if (inDock && nowButton != null) card.setNextFocusUpId(nowButton.getId());
        GradientDrawable cardShape = new GradientDrawable();
        cardShape.setCornerRadius(radius);
        cardShape.setColor(palette.containerHigh);
        card.setBackground(cardShape);
        card.setClipToOutline(true);
        ImageView image = new ImageView(this);
        if (banner != null) {
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setImageDrawable(banner);
            card.addView(image, match());
        } else {
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setImageDrawable(icon);
            card.addView(image, new FrameLayout.LayoutParams(h / 2, h / 2, Gravity.CENTER));
        }
        card.setContentDescription(label);

        // Material focus: the card grows with a little spring, its corners tighten, and a ring in the
        // accent color appears just outside it. The whole screen re-tints to the app's color.
        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(radius + dp(RING));
        ring.setColor(Color.TRANSPARENT);
        FrameLayout ringFrame = new FrameLayout(this);
        ringFrame.setClipChildren(false);
        ringFrame.setPadding(dp(RING), dp(RING), dp(RING), dp(RING));
        ringFrame.setBackground(ring);   // the ring sits in the gap around the card; badges draw above it
        ringFrame.addView(card, new FrameLayout.LayoutParams(w, h));

        // Expressive loading indicator: a small shape that morphs while the app takes its time to open.
        CookieDrawable loaderShape = new CookieDrawable(palette.primary, 4, 0.18f);
        ImageView loader = new ImageView(this);
        loader.setImageDrawable(loaderShape);
        loader.setVisibility(View.GONE);
        ringFrame.addView(loader, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));
        card.setOnClickListener(v -> pressAndLaunch(ringFrame, loader, loaderShape, intent));

        // The Apps page names each tile; the dock shows only the artwork (the focused app's name is the big title).
        TextView caption = inDock ? null : text(label, 14, palette.onSurfaceVariant, 560);
        if (caption != null) {
            caption.setGravity(Gravity.CENTER_HORIZONTAL);
            caption.setSingleLine(true);
            caption.setEllipsize(TextUtils.TruncateAt.END);
            caption.setAlpha(0.85f);
        }

        card.setOnFocusChangeListener((v, focused) -> {
            float scale = focused ? 1.10f : 1f;
            ringFrame.animate().scaleX(scale).scaleY(scale)
                    .setInterpolator(Motion.FAST_SPATIAL).setDuration(Motion.FAST_SPATIAL_MS).start();
            // Focus is the 1.1× scale and the ring. No elevation glow: its shadow spilled past the tile into the ring's
            // clear gap and beyond the ring.
            ObjectAnimator corners = ObjectAnimator.ofFloat(cardShape, "cornerRadius", cardShape.getCornerRadius(), focused ? radius * 0.62f : radius)
                    .setDuration(Motion.FAST_SPATIAL_MS);
            corners.setInterpolator(Motion.FAST_SPATIAL);
            // The clip follows the drawable's outline, which Android doesn't refresh on its own: without this the
            // banner kept the old round corners while the card's square-ish ones showed around them.
            corners.addUpdateListener(a -> card.invalidateOutline());
            corners.start();
            ring.setCornerRadius((focused ? radius * 0.62f : radius) + dp(RING));
            fadeRing(ring, focused);
            if (inDock) shiftNeighbors(holder, focused);
            if (caption != null) {
                caption.animate().cancel();
                caption.animate().alpha(focused ? 1f : 0.85f).setInterpolator(Motion.FAST_EFFECTS).setDuration(Motion.FAST_EFFECTS_MS).start();
                caption.setTextColor(focused ? palette.onSurface : palette.onSurfaceVariant);
            }
            if (focused) onTileFocused(pkg, label, art);
        });

        // Under the tile: the name on the Apps page; in the dock only a green dot for an HDMI device that's on.
        LinearLayout captionRow = new LinearLayout(this);
        captionRow.setOrientation(LinearLayout.HORIZONTAL);
        captionRow.setGravity(Gravity.CENTER);
        captionRow.setClipChildren(false);
        if (caption != null) {
            caption.setMaxWidth(w + dp(48) - dp(30));
            captionRow.addView(caption, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        if (inDock && device != null) {
            View dot = new View(this);
            GradientDrawable dotShape = new GradientDrawable();
            dotShape.setShape(GradientDrawable.OVAL);
            dotShape.setColor(0xFF6DD58C);                 // Material green, tone 80: "on"
            dot.setBackground(dotShape);
            dot.setVisibility(View.GONE);
            captionRow.addView(dot, new LinearLayout.LayoutParams(dp(10), dp(10)));
            String inputId = pkg.substring("input:".length());
            deviceDots.put(inputId, dot);
            android.media.tv.TvInputManager tim = getSystemService(android.media.tv.TvInputManager.class);
            if (tim != null) showDeviceState(inputId, tim.getInputState(inputId));
        }
        holder.addView(ringFrame, new LinearLayout.LayoutParams(w + dp(2 * RING), h + dp(2 * RING)));
        // Fixed height so the row never jumps; a little wider than the tile (negative margins keep the spacing) so a
        // long name still fits. The dock's row only has room for the device dot.
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(w + dp(48), dp(inDock ? 12 : 32));
        rl.topMargin = dp(8);
        rl.leftMargin = -dp(24);
        rl.rightMargin = -dp(24);
        holder.addView(captionRow, rl);
        return holder;
    }

    /** The focus ring fades in (fast effects) in the palette's focus color instead of snapping on. */
    private void fadeRing(GradientDrawable ring, boolean focused) {
        int color = palette.inverseSurface;
        ValueAnimator a = ValueAnimator.ofInt(focused ? 0 : 255, focused ? 255 : 0).setDuration(Motion.FAST_EFFECTS_MS);
        a.setInterpolator(Motion.FAST_EFFECTS);
        a.addUpdateListener(an -> ring.setStroke(dp(3), (color & 0x00FFFFFF) | ((int) an.getAnimatedValue() << 24)));
        a.start();
    }

    /** Standard button-group behavior on the dock: the neighbors of the focused tile make a little room. */
    private void shiftNeighbors(View holder, boolean focused) {
        if (!(holder.getParent() instanceof ViewGroup)) return;
        ViewGroup row = (ViewGroup) holder.getParent();
        int at = row.indexOfChild(holder);
        for (int i = 0; i < row.getChildCount(); i++) {
            float dx = !focused ? 0 : i == at - 1 ? -dp(8) : i == at + 1 ? dp(8) : 0;
            if (!focused && i != at - 1 && i != at + 1) continue;
            row.getChildAt(i).animate().translationX(dx)
                    .setInterpolator(Motion.DEFAULT_SPATIAL).setDuration(Motion.DEFAULT_SPATIAL_MS).start();
        }
    }

    private View activeLoader;
    private ValueAnimator loaderAnim;
    private final Runnable[] pendingLoader = new Runnable[1];

    /** Press feedback (a quick squash), then launch; if the app hasn't appeared after 300 ms, a shape loader morphs. */
    private void pressAndLaunch(View tile, ImageView loader, CookieDrawable shape, Intent intent) {
        tile.animate().scaleX(1.0f).scaleY(1.0f).setInterpolator(Motion.FAST_SPATIAL).setDuration(120)
                .withEndAction(() -> tile.animate().scaleX(1.10f).scaleY(1.10f)
                        .setInterpolator(Motion.FAST_SPATIAL).setDuration(Motion.FAST_SPATIAL_MS).start()).start();
        launch(intent);
        if (pendingLoader[0] != null) handler.removeCallbacks(pendingLoader[0]);
        pendingLoader[0] = () -> {
            hideLoader();
            activeLoader = loader;
            shape.setColor(palette.primary);
            loader.setAlpha(0f);
            loader.setVisibility(View.VISIBLE);
            loader.animate().alpha(1f).setDuration(Motion.FAST_EFFECTS_MS).start();
            final int[] seq = {4, 6, 7, 9, 12, 7, 6};
            final int[] step = {0};
            loaderAnim = ValueAnimator.ofFloat(0f, 1f).setDuration(420);
            loaderAnim.setRepeatCount(ValueAnimator.INFINITE);
            loaderAnim.setInterpolator(Motion.DEFAULT_SPATIAL);
            loaderAnim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationRepeat(android.animation.Animator a) {
                    step[0] = (step[0] + 1) % seq.length;
                    shape.morphTo(seq[step[0]], seq[step[0]] == 4 ? 0.18f : 0.10f);
                }
            });
            shape.morphTo(seq[0], 0.18f);
            loaderAnim.addUpdateListener(an -> {
                shape.setProgress((float) an.getAnimatedValue());
                loader.setRotation(loader.getRotation() + 2.5f);
            });
            loaderAnim.start();
        };
        handler.postDelayed(pendingLoader[0], 300);
    }

    private void hideLoader() {
        if (pendingLoader[0] != null) handler.removeCallbacks(pendingLoader[0]);
        if (loaderAnim != null) loaderAnim.cancel();
        if (activeLoader != null) activeLoader.setVisibility(View.GONE);
        activeLoader = null;
    }

    private void onTileFocused(String pkg, CharSequence label, Drawable art) {
        pendingPkg = pkg;
        pendingLabel = label;
        pendingArt = art;
        handler.removeCallbacks(settle);
        handler.postDelayed(settle, 120);
    }

    /** Runs once focus has rested for a moment: the title, the background shape and the colors follow the app. */
    private void applyFocus(String pkg, CharSequence label, Drawable art) {
        if (pkg == null) return;
        if (!showingApps && !TextUtils.equals(focusTitle.getText(), label)) {
            focusTitle.setText(label);
            focusTitle.setAlpha(0f);
            focusTitle.setTranslationY(dp(12));
            focusTitle.animate().alpha(1f).translationY(0).setInterpolator(Motion.DEFAULT_SPATIAL).setDuration(Motion.DEFAULT_SPATIAL_MS).start();
            animateTitleWeight();
        }
        morphShape(pkg);
        retint(paletteFor(pkg, art));
    }

    private Palette paletteFor(String pkg, Drawable art) {
        Integer seed = seedCache.get(pkg);
        if (seed == null) {
            seed = Palette.seedFrom(art);
            seedCache.put(pkg, seed);
        }
        Palette p = paletteCache.get(seed);
        if (p == null) {
            p = Palette.of(seed);
            paletteCache.put(seed, p);
        }
        return p;
    }

    /** Work out every favorite's colors on a background thread, so the first focus on each app costs nothing. */
    private void warmPalettes(List<String> packages) {
        new Thread(() -> {
            for (String pkg : packages) {
                if (seedCache.containsKey(pkg)) continue;
                try {
                    ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                    Drawable art = pm.getApplicationBanner(ai);
                    if (art == null) art = pm.getApplicationIcon(ai);
                    int seed = Palette.seedFrom(art);
                    seedCache.put(pkg, seed);
                    if (!paletteCache.containsKey(seed)) paletteCache.put(seed, Palette.of(seed));
                } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
                }
            }
        }, "palette-warmup").start();
    }

    /** Expressive type: the app name lands a little lighter and settles into its full weight. */
    private void animateTitleWeight() {
        ValueAnimator a = ValueAnimator.ofInt(0, 6).setDuration(Motion.DEFAULT_SPATIAL_MS);
        a.setInterpolator(Motion.DEFAULT_EFFECTS);
        a.addUpdateListener(an -> focusTitle.setTypeface(titleFont(560 + 30 * (int) an.getAnimatedValue())));
        a.start();
    }

    private Typeface titleFont(int weight) {
        Typeface t = titleFonts.get(weight);
        if (t == null) {
            try {
                t = new Typeface.Builder(getAssets(), "fonts/GoogleSansFlex.ttf")
                        .setFontVariationSettings("'wght' " + weight + ", 'opsz' 48, 'ROND' 0").build();
            } catch (RuntimeException e) {
                t = font(820);
            }
            titleFonts.put(weight, t);
        }
        return t;
    }

    /** Each app gets its own Expressive shape; moving between apps morphs one outline into the next. */
    private void morphShape(String pkg) {
        // Material 3 Expressive shapes (MaterialShapes): Cookie 9, Cookie 12, Clover 4-leaf, Clover 8-leaf, Sunny,
        // Soft burst, Cookie 6, Cookie 7, Cookie 4.
        int[] lobes = {9, 12, 4, 8, 14, 10, 6, 7, 4};
        float[] depths = {0.08f, 0.06f, 0.26f, 0.16f, 0.05f, 0.11f, 0.12f, 0.10f, 0.16f};
        float[] sharp = {1f, 1f, 0.55f, 0.65f, 1f, 2.4f, 1f, 1f, 1f};
        int k = Math.abs(pkg.hashCode()) % lobes.length;
        cookie.morphTo(lobes[k], depths[k], sharp[k]);
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f).setDuration(Motion.DEFAULT_SPATIAL_MS);
        a.setInterpolator(Motion.DEFAULT_SPATIAL);
        a.addUpdateListener(an -> cookie.setProgress((float) an.getAnimatedValue()));
        a.start();
    }

    /** Cross-fade every tinted surface from the current palette to the next. */
    private void retint(Palette next) {
        if (next.seed == palette.seed) return;
        final Palette from = palette;
        palette = next;
        if (colorAnimator != null) colorAnimator.cancel();
        ArgbEvaluator argb = new ArgbEvaluator();
        colorAnimator = ValueAnimator.ofFloat(0f, 1f);
        colorAnimator.setDuration(Motion.DEFAULT_EFFECTS_MS);
        colorAnimator.setInterpolator(Motion.DEFAULT_EFFECTS);
        colorAnimator.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            int top = (int) argb.evaluate(t, from.surfaceBright, next.surfaceBright);
            int bottom = (int) argb.evaluate(t, from.surface, next.surface);
            backdrop.setColors(new int[]{top, bottom});
            cookie.setColor((int) argb.evaluate(t, from.primaryContainer, next.primaryContainer));
            dockShape.setColor(withAlpha((int) argb.evaluate(t, from.container, next.container), 0xB3));
        });
        colorAnimator.start();
        nav.setPalette(next);
        styleNowPlaying();
    }

    private Intent launchIntent(String pkg) {
        Intent intent = pm.getLeanbackLaunchIntentForPackage(pkg);
        return intent != null ? intent : pm.getLaunchIntentForPackage(pkg);
    }

    private void launch(Intent intent) {
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException ignored) {
        }
    }

    // ---- pages ----

    private void showHome() {
        showingApps = false;
        appsPage.setVisibility(View.GONE);
        homePage.setVisibility(View.VISIBLE);
        nav.select(0);
        if (nowCard != null) showNowPlaying();
        if (dock.getChildCount() > 0) dock.getChildAt(0).requestFocus();
    }

    private void showApps() {
        showingApps = true;
        fillApps();
        homePage.setVisibility(View.GONE);
        appsPage.setVisibility(View.VISIBLE);
        appsPage.scrollTo(0, 0);
        nav.select(1);
        if (nowCard != null) nowCard.setVisibility(View.GONE);
        hideLyrics();
        if (appsGrid.getChildCount() > 0) appsGrid.getChildAt(0).requestFocus();
    }

    // ---- Now Playing ----

    private View buildNowPlaying() {
        // The card: the song row (art, words, controls) and, under it, the lyrics while the song has synced ones.
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        // End padding clears the pill's round end and the 1.1× focus growth of the last button.
        card.setPadding(dp(14), dp(12), dp(22), dp(12));
        nowShape = new GradientDrawable();
        // A pill while it is one row; with lyrics it keeps the same round ends on a taller card.
        card.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                nowShape.setCornerRadius(Math.min((bottom - top) / 2f, dp(44))));
        card.setBackground(nowShape);
        card.setVisibility(View.GONE);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        // A focused button grows 1.1×: let it draw past the row and the card's padding instead of being cut flat.
        row.setClipChildren(false);
        row.setClipToPadding(false);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        nowArt = new ImageView(this);
        nowArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable artShape = new GradientDrawable();
        artShape.setCornerRadius(dp(Focus.MEDIA));
        artShape.setColor(0x33FFFFFF);
        nowArt.setBackground(artShape);
        nowArt.setClipToOutline(true);
        row.addView(nowArt, new LinearLayout.LayoutParams(dp(64), dp(64)));

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(14), 0, dp(10), 0);
        TextView label = text("NOW PLAYING", 12, palette.onSurfaceVariant, 760);
        label.setLetterSpacing(0.2f);
        words.addView(label);
        nowTitle = text("", 18, palette.onSurface, 760);   // TV title medium
        nowTitle.setSingleLine(true);
        nowTitle.setEllipsize(TextUtils.TruncateAt.END);
        nowTitle.setPadding(0, dp(3), 0, 0);
        words.addView(nowTitle);
        nowArtist = text("", 14, palette.onSurfaceVariant, 500);
        nowArtist.setSingleLine(true);
        nowArtist.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(nowArtist);
        nowProgress = new WavyProgress(this);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(12));
        pl.topMargin = dp(6);
        words.addView(nowProgress, pl);
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Previous, play/pause, next: a standard button group, the main action filled and larger.
        nowPrevious = controlButton(R.drawable.ic_skip_previous, "Previous", () -> skip(false));
        row.addView(nowPrevious, new LinearLayout.LayoutParams(dp(40), dp(40)));
        nowButton = new ImageView(this);
        nowButton.setId(View.generateViewId());
        nowButton.setScaleType(ImageView.ScaleType.CENTER);
        nowButtonShape = new GradientDrawable();
        nowButtonShape.setShape(GradientDrawable.OVAL);
        nowButton.setBackground(nowButtonShape);
        nowButton.setFocusable(true);
        nowButton.setClickable(true);
        nowButton.setContentDescription("Play or pause");
        nowButton.setOnClickListener(v -> togglePlayback());
        nowButton.setOnFocusChangeListener((v, focused) -> {
            v.animate().scaleX(focused ? 1.1f : 1f).scaleY(focused ? 1.1f : 1f).setInterpolator(Motion.FAST_SPATIAL).setDuration(Motion.FAST_SPATIAL_MS).start();
            styleNowPlaying();
        });
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(dp(56), dp(56));   // TV large icon button
        playLp.setMargins(dp(6), 0, dp(6), 0);
        row.addView(nowButton, playLp);
        nowNext = controlButton(R.drawable.ic_skip_next, "Next", () -> skip(true));
        row.addView(nowNext, new LinearLayout.LayoutParams(dp(40), dp(40)));

        // Lyrics: the line being sung, and the next one dimmed, under the song row.
        lyricsBox = new LinearLayout(this);
        lyricsBox.setOrientation(LinearLayout.VERTICAL);
        // Indented past the card's rounded corners, with room under the last line.
        lyricsBox.setPadding(dp(14), dp(10), dp(14), dp(8));
        lyricsBox.setVisibility(View.GONE);
        lyricNow = text("", 18, palette.onSurface, 640);   // TV title medium: readable from the sofa
        lyricNow.setMaxLines(2);   // a long line wraps once rather than losing its end
        lyricNow.setEllipsize(TextUtils.TruncateAt.END);
        lyricsBox.addView(lyricNow);
        lyricNext = text("", 14, palette.onSurfaceVariant, 460);   // TV body medium
        lyricNext.setSingleLine(true);
        lyricNext.setEllipsize(TextUtils.TruncateAt.END);
        lyricNext.setPadding(0, dp(3), 0, 0);
        lyricsBox.addView(lyricNext);
        card.addView(lyricsBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        styleNowPlaying();
        return card;
    }

    /** A round icon button: transparent until focused, then filled with inverseSurface like the play button. */
    private ImageView controlButton(int icon, String description, Runnable action) {
        ImageView b = new ImageView(this);
        b.setScaleType(ImageView.ScaleType.CENTER);
        b.setImageResource(icon);
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        b.setBackground(shape);
        b.setFocusable(true);
        b.setClickable(true);
        b.setContentDescription(description);
        b.setOnClickListener(v -> action.run());
        b.setOnFocusChangeListener((v, focused) -> {
            v.animate().scaleX(focused ? 1.1f : 1f).scaleY(focused ? 1.1f : 1f).setInterpolator(Motion.FAST_SPATIAL).setDuration(Motion.FAST_SPATIAL_MS).start();
            styleNowPlaying();
        });
        return b;
    }

    private void styleControl(ImageView b) {
        boolean focused = b.hasFocus();
        ((GradientDrawable) b.getBackground()).setColor(focused ? palette.inverseSurface : Color.TRANSPARENT);
        b.setImageTintList(ColorStateList.valueOf(focused ? palette.inverseOnSurface : palette.onSurface));
    }

    /** Next or previous track on the playing session. */
    private void skip(boolean next) {
        if (playing == null) return;
        if (next) playing.getTransportControls().skipToNext();
        else playing.getTransportControls().skipToPrevious();
    }

    private void styleNowPlaying() {
        if (nowShape == null) return;
        nowShape.setColor(withAlpha(palette.container, 0xD9));
        // One strong fill at a time (TV focus must be distinct): while Previous or Next has focus, play/pause drops
        // to a tonal fill so the focused control is the only bright one.
        boolean focused = nowButton.hasFocus();
        boolean siblingFocused = nowPrevious.hasFocus() || nowNext.hasFocus();
        nowButtonShape.setColor(focused ? palette.inverseSurface : siblingFocused ? withAlpha(palette.primary, 0x40) : palette.primary);
        nowButton.setImageTintList(ColorStateList.valueOf(focused ? palette.inverseOnSurface : siblingFocused ? palette.onSurface : palette.onPrimary));
        styleControl(nowPrevious);
        styleControl(nowNext);
        nowTitle.setTextColor(palette.onSurface);
        nowArtist.setTextColor(palette.onSurfaceVariant);
        if (lyricNow != null) {
            lyricNow.setTextColor(palette.onSurface);
            lyricNext.setTextColor(palette.onSurfaceVariant);
        }
        nowProgress.setColors(palette.primary, withAlpha(palette.onSurfaceVariant, 0x55));
    }

    private void startNowPlaying() {
        try {
            if (sessions == null) {
                sessions = getSystemService(MediaSessionManager.class);
                mediaListener = new ComponentName(this, MediaListener.class);
            }
            if (!listening) {
                sessions.addOnActiveSessionsChangedListener(sessionsChanged, mediaListener);
                listening = true;
            }
            pickSession();
        } catch (SecurityException notAllowed) {
            // Notification access not granted: the card simply stays hidden.
            nowCard.setVisibility(View.GONE);
        }
    }

    private void stopNowPlaying() {
        if (listening) {
            try {
                sessions.removeOnActiveSessionsChangedListener(sessionsChanged);
            } catch (RuntimeException ignored) {
            }
            listening = false;
        }
        if (playing != null) playing.unregisterCallback(mediaCallback);
        playing = null;
        liveMeta = null;
        liveState = null;
    }

    private void pickSession() {
        if (!listening) return;   // a change posted before onDestroy let the listener go: nothing to pick for
        MediaController best = null;
        MediaMetadata bestMeta = null;
        PlaybackState bestState = null;
        try {
            for (MediaController c : sessions.getActiveSessions(mediaListener)) {
                MediaMetadata m = c.getMetadata();
                if (m == null) continue;
                PlaybackState st = c.getPlaybackState();
                if (best == null || (st != null && st.getState() == PlaybackState.STATE_PLAYING)) {
                    best = c;
                    bestMeta = m;
                    bestState = st;
                }
            }
        } catch (SecurityException e) {
            best = null;
        }
        // getActiveSessions hands out a new controller object for the same session each time: the callback is
        // registered on exactly one object per token, so keep that object when the token is unchanged (a register or
        // unregister on a fresh twin would leave the old registration writing liveMeta/liveState for a stale session).
        boolean same = playing != null && best != null && best.getSessionToken().equals(playing.getSessionToken());
        if (same) {
            best = playing;
        } else {
            if (playing != null) playing.unregisterCallback(mediaCallback);
            if (best != null) {
                best.registerCallback(mediaCallback, handler);
                sessionPlayFailed = false;
            }
        }
        playing = best;
        liveMeta = bestMeta;
        liveState = bestState;
        showNowPlaying();
    }

    /** The device's "on" dot: visible while the HDMI device reports connected (on), hidden in standby or unplugged. */
    private void showDeviceState(String inputId, int state) {
        View dot = deviceDots.get(inputId);
        if (dot == null) return;
        boolean on = state == android.media.tv.TvInputManager.INPUT_STATE_CONNECTED;
        if (on == (dot.getVisibility() == View.VISIBLE)) return;
        if (on) {
            dot.setScaleX(0f);
            dot.setScaleY(0f);
            dot.setVisibility(View.VISIBLE);
            dot.animate().scaleX(1f).scaleY(1f).setInterpolator(Motion.FAST_SPATIAL).setDuration(Motion.FAST_SPATIAL_MS).start();
        } else {
            dot.animate().scaleX(0f).scaleY(0f).setInterpolator(Motion.FAST_EFFECTS).setDuration(Motion.FAST_EFFECTS_MS)
                    .withEndAction(() -> dot.setVisibility(View.GONE)).start();
        }
    }

    // The last thing that played, kept after its app lets the session go (YouTube stops as soon as you leave it),
    // with whatever the app gave us to get back to it: an item id/uri or the session's own activity when it posts
    // one. When neither is exposed, restore the app's task and resume only its matching item and saved position.
    // The fields follow every session callback, also while another app has the screen; views are touched on Home only.
    private static final long REMEMBER_MS = 6 * 3_600_000L;
    private static final long RESUME_CHECK_MS = 1500;
    private boolean listening;               // the active-sessions listener is registered (until onDestroy)
    private boolean foreground;              // between onResume and onPause: the card may be drawn
    private MediaMetadata liveMeta;          // what the picked session last reported (one fetch per pick, then callbacks)
    private PlaybackState liveState;
    private CharSequence lastTitle, lastArtist;
    private Bitmap lastArt, shownArt;
    private String lastPkg, lastItem, lastMediaId, lastMediaUri;
    private PendingIntent lastSessionActivity;
    private int lastState;
    private float lastSpeed;
    private long lastPosition, lastUpdateTime, lastDuration, lastSeenAt;
    private boolean wasActive, sessionPlayFailed;
    private MediaResume pendingResume;
    private final Runnable expire = () -> {
        forget();
        if (foreground && nowCard != null) showNowPlaying();
    };
    // play() went to a session that only said it could play: if nothing is playing after a moment, go on to the app.
    private final Runnable checkResumed = () -> {
        if (!foreground) return;
        PlaybackState state = playing != null ? playing.getPlaybackState() : null;
        if (state != null && (state.getState() == PlaybackState.STATE_PLAYING || state.getState() == PlaybackState.STATE_BUFFERING)) return;
        sessionPlayFailed = true;
        resumeRemembered();
    };

    /** A paused song keeps its card this long, then the card fades away. */
    private static final long PAUSE_TIMEOUT_MS = 60_000L;
    private long pausedSince;
    private final Runnable pauseExpired = this::showNowPlaying;

    /**
     * The card appears while a music app plays (Spotify, YouTube Music, ...), stays one minute after a pause, and
     * fades away then or as soon as the app ends its session.
     */
    private void showNowPlaying() {
        MediaMetadata m = playing != null ? liveMeta : null;
        PlaybackState st = playing != null ? liveState : null;
        int state = st != null ? st.getState() : PlaybackState.STATE_NONE;
        boolean running = state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING;
        boolean active = m != null && (running || state == PlaybackState.STATE_PAUSED);
        if (active) remember(m, st);
        else if (wasActive) freeze();
        wasActive = active;
        handler.removeCallbacks(pauseExpired);
        long now = System.currentTimeMillis();
        if (!active || running) pausedSince = 0;
        else if (pausedSince == 0) pausedSince = now;
        boolean show = active && (running || now - pausedSince < PAUSE_TIMEOUT_MS);
        if (show && !running) handler.postDelayed(pauseExpired, PAUSE_TIMEOUT_MS - (now - pausedSince));
        if (!foreground || nowCard == null) return;
        if (!show || showingApps) {
            if (nowCard.getVisibility() == View.VISIBLE) {
                // Focus on a control that is going away would be lost: hand it to the dock first.
                if (nowCard.hasFocus() && dock.getChildCount() > 0) dock.getChildAt(0).requestFocus();
                nowCard.animate().alpha(0f).translationY(dp(10)).setInterpolator(Motion.DEFAULT_EFFECTS)
                        .setDuration(Motion.DEFAULT_EFFECTS_MS).withEndAction(() -> nowCard.setVisibility(View.GONE)).start();
            }
            hideLyrics();
            return;
        }
        if (running) handler.removeCallbacks(checkResumed);
        nowTitle.setText(lastTitle);
        nowArtist.setText(lastArtist);
        showArt();
        nowProgress.setVisibility(lastDuration > 0 ? View.VISIBLE : View.GONE);
        nowProgress.setState(st.getPosition(), st.getLastPositionUpdateTime(), st.getPlaybackSpeed(), lastDuration, running);
        nowButton.setImageResource(running ? R.drawable.ic_pause : R.drawable.ic_play);
        nowPrevious.setVisibility(View.VISIBLE);
        nowNext.setVisibility(View.VISIBLE);
        styleNowPlaying();
        updateLyrics();
        // Cancel a pending fade-out first: its end action would otherwise hide the card again.
        nowCard.animate().cancel();
        if (nowCard.getVisibility() != View.VISIBLE || nowCard.getAlpha() < 1f) {
            nowCard.setAlpha(0f);
            nowCard.setTranslationY(dp(10));
            nowCard.setVisibility(View.VISIBLE);
            nowCard.animate().alpha(1f).translationY(0).setInterpolator(Motion.DEFAULT_SPATIAL).setDuration(Motion.DEFAULT_SPATIAL_MS).start();
        }
    }

    // ---- lyrics ----

    /** A new song asks LRCLIB once; the same song keeps its lines and only re-syncs (a seek, a pause, a resume). */
    private void updateLyrics() {
        if (lyricsBox == null) return;
        if (lastDuration <= 0 || TextUtils.isEmpty(lastTitle) || TextUtils.isEmpty(lastArtist)) {
            lyricsKey = null;
            lyrics = null;
            hideLyrics();
            return;
        }
        String key = Lyrics.key(lastTitle, lastArtist, lastDuration);
        if (!key.equals(lyricsKey)) {
            lyricsKey = key;
            lyrics = null;
            lyricIndex = -2;
            hideLyrics();
            Lyrics.find(lastTitle, lastArtist, lastAlbum, lastDuration, found -> {
                if (!key.equals(lyricsKey)) return;   // the song changed while LRCLIB answered
                lyrics = found;
                lyricIndex = -2;
                tickLyrics();
            });
            return;
        }
        tickLyrics();
    }

    /** Shows the line at the current position, then waits for the next line's start (at most a second). */
    private void tickLyrics() {
        handler.removeCallbacks(lyricTick);
        if (!foreground || showingApps || lyrics == null || !wasActive) {
            if (lyrics == null) hideLyrics();
            return;
        }
        long position = rememberedPosition();
        int index = lyrics.indexAt(position);
        showLyricLine(index);
        if (lastState != PlaybackState.STATE_PLAYING) return;
        long wait = 1000;
        if (index + 1 < lyrics.times.length) {
            float speed = lastSpeed > 0 ? lastSpeed : 1f;
            wait = Math.min(wait, (long) ((lyrics.times[index + 1] - position) / speed) + 20);
        }
        handler.postDelayed(lyricTick, Math.max(50, wait));
    }

    private void showLyricLine(int index) {
        if (index == lyricIndex && lyricsBox.getVisibility() == View.VISIBLE) return;
        boolean moved = lyricIndex != -2 && index != lyricIndex;
        lyricIndex = index;
        String now = index >= 0 ? lyrics.lines[index] : "";
        String next = index + 1 < lyrics.lines.length ? lyrics.lines[index + 1] : "";
        CharSequence nowText = now.isEmpty() ? "\u266A" : now;   // an instrumental break, or before the first line
        if (lyricsBox.getVisibility() != View.VISIBLE || lyricsBox.getAlpha() < 1f) {   // also cancels a fade-out
            lyricNow.setText(nowText);
            lyricNext.setText(next);
            lyricsBox.animate().cancel();
            lyricsBox.setAlpha(0f);
            lyricsBox.setTranslationY(dp(10));
            lyricsBox.setVisibility(View.VISIBLE);
            lyricsBox.animate().alpha(1f).translationY(0).setInterpolator(Motion.DEFAULT_SPATIAL)
                    .setDuration(Motion.DEFAULT_SPATIAL_MS).start();
            return;
        }
        if (!moved) return;
        // The sung line lifts away; the next one moves up into its place.
        lyricNow.animate().cancel();
        lyricNow.animate().alpha(0f).translationY(-dp(6)).setInterpolator(Motion.FAST_EFFECTS)
                .setDuration(Motion.FAST_EFFECTS_MS).withEndAction(() -> {
                    lyricNow.setText(nowText);
                    lyricNext.setText(next);
                    lyricNow.setTranslationY(dp(10));
                    lyricNow.animate().alpha(1f).translationY(0).setInterpolator(Motion.FAST_SPATIAL)
                            .setDuration(Motion.FAST_SPATIAL_MS).start();
                }).start();
    }

    private void hideLyrics() {
        handler.removeCallbacks(lyricTick);
        if (lyricsBox == null || lyricsBox.getVisibility() != View.VISIBLE) return;
        lyricIndex = -2;
        lyricsBox.animate().cancel();
        lyricsBox.animate().alpha(0f).setInterpolator(Motion.FAST_EFFECTS).setDuration(Motion.FAST_EFFECTS_MS)
                .withEndAction(() -> lyricsBox.setVisibility(View.GONE)).start();
    }

    /**
     * Note what the live session shows, on every callback, so the card can bring it back once the session is gone.
     * A session reports several times a second, so anything that costs a binder or PackageManager call (the session
     * activity, the app label standing in for a missing artist) or copies the art is done once per item only.
     */
    private void remember(MediaMetadata m, PlaybackState st) {
        CharSequence title = m.getText(MediaMetadata.METADATA_KEY_TITLE);
        CharSequence artist = m.getText(MediaMetadata.METADATA_KEY_ARTIST);
        if (artist == null) artist = m.getText(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        String pkg = playing.getPackageName();
        String item = pkg + "|" + m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID) + "|" + title + "|" + artist + "|"
                + m.getText(MediaMetadata.METADATA_KEY_ALBUM);
        if (!item.equals(lastItem)) {
            lastItem = item;
            lastTitle = title != null ? title : "";
            lastAlbum = m.getText(MediaMetadata.METADATA_KEY_ALBUM);
            lastArtist = artist != null ? artist : appLabel(pkg);
            lastPkg = pkg;
            lastSessionActivity = playing.getSessionActivity();
            lastArt = null;
        }
        // The art copies made the card flicker: fetch it for a new item only, or until it arrives for the current one.
        if (lastArt == null) {
            Bitmap art = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (art == null) art = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
            lastArt = art;
        }
        lastMediaId = m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        lastMediaUri = m.getString(MediaMetadata.METADATA_KEY_MEDIA_URI);
        lastDuration = m.getLong(MediaMetadata.METADATA_KEY_DURATION);
        lastState = st.getState();
        lastPosition = st.getPosition();
        lastUpdateTime = st.getLastPositionUpdateTime();
        lastSpeed = st.getPlaybackSpeed();
        lastSeenAt = System.currentTimeMillis();
        if (lastState == PlaybackState.STATE_PLAYING || lastState == PlaybackState.STATE_BUFFERING) sessionPlayFailed = false;
        handler.removeCallbacks(expire);
    }

    /** The session stopped or went away: pin the position it had at this moment and start the 6 h clock. */
    private void freeze() {
        lastPosition = rememberedPosition();
        lastState = PlaybackState.STATE_PAUSED;
        lastSpeed = 0f;
        lastUpdateTime = android.os.SystemClock.elapsedRealtime();
        lastSeenAt = System.currentTimeMillis();
        sessionPlayFailed = false;
        handler.removeCallbacks(expire);
        handler.postDelayed(expire, REMEMBER_MS);
    }

    /** Where the remembered item is now: the last reported position, run forward while it was playing, within its length. */
    private long rememberedPosition() {
        long p = lastPosition;
        if (lastState == PlaybackState.STATE_PLAYING) {
            p += (long) ((android.os.SystemClock.elapsedRealtime() - lastUpdateTime) * lastSpeed);
        }
        if (lastDuration > 0) p = Math.min(p, lastDuration);
        return Math.max(0, p);
    }

    /** Six hours on: nothing to come back to, and no artwork or app intent kept around (the view lets go of it too). */
    private void forget() {
        lastPkg = lastItem = lastMediaId = lastMediaUri = null;
        lastTitle = lastArtist = null;
        lastArt = shownArt = null;
        if (nowArt != null) nowArt.setImageBitmap(null);
        lastSessionActivity = null;
        lastPosition = lastDuration = 0;
        handler.removeCallbacks(expire);
    }

    private void showArt() {
        if (shownArt == lastArt) return;
        nowArt.setImageBitmap(lastArt);
        shownArt = lastArt;
    }

    private void togglePlayback() {
        if (playing == null) return;
        PlaybackState st = playing.getPlaybackState();
        boolean running = st != null
                && (st.getState() == PlaybackState.STATE_PLAYING || st.getState() == PlaybackState.STATE_BUFFERING);
        if (running) playing.getTransportControls().pause();
        else resumeRemembered();
    }

    /**
     * Play the remembered item the most direct way its app still allows, in this order: the session itself if it
     * quietly came back (keeps playing in the background), a deep link to the exact item where we can read its id,
     * the session's own activity for apps whose ids we cannot read, and last the existing app task with a bounded
     * request to resume the matching title and position. Never substitute a search result for the remembered video.
     */
    private void resumeRemembered() {
        if (lastPkg == null) return;
        handler.removeCallbacks(checkResumed);
        PlaybackState st = playing != null && lastPkg.equals(playing.getPackageName()) ? playing.getPlaybackState() : null;
        if (!sessionPlayFailed && st != null && st.getState() != PlaybackState.STATE_PLAYING
                && (st.getActions() & (PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PLAY_PAUSE)) != 0) {
            playing.getTransportControls().play();
            handler.postDelayed(checkResumed, RESUME_CHECK_MS);
            return;
        }
        Intent deep = resumeIntent(lastPkg, lastMediaId, lastMediaUri, rememberedPosition());
        if (deep != null && pm.resolveActivity(deep, 0) != null) {
            launch(deep);
            return;
        }
        if (lastSessionActivity != null) {
            try {
                prepareResume();
                lastSessionActivity.send();
                pendingResume.start();
                return;
            } catch (PendingIntent.CanceledException gone) {
                if (pendingResume != null) pendingResume.cancel();
                lastSessionActivity = null;
            }
        }
        Intent back = launchIntent(lastPkg);
        if (back != null) {
            prepareResume();
            // Reuse the existing task without asking the app to reset its playback screen.
            back.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            launch(back);
            pendingResume.start();
        }
    }

    private void prepareResume() {
        if (pendingResume != null) pendingResume.cancel();
        pendingResume = new MediaResume(this, handler, lastPkg, lastTitle, rememberedPosition());
    }

    private static final String YOUTUBE = "com.google.android.youtube.tv";
    // An 11-character YouTube video id: after a watch?v= / youtu.be/ / embed/ marker in a URL, or standing alone in
    // anything that is not a URL. A bare token must carry a digit, capital, '-' or '_' so that an ordinary word is not
    // taken for an id ("recommended" and "googlevideo" are 11 letters too). Checked on the JVM with the same patterns:
    //   dQw4w9WgXcQ, yt:video:dQw4w9WgXcQ, watch?v=.., watch?feature=share&v=..&t=10, youtu.be/.., /embed/.. -> the id
    //   recommended, PL<34-char playlist id>, spotify:track:.., https://r3---sn-abc.googlevideo.com/.. -> nothing
    private static final Pattern YOUTUBE_URL_ID = Pattern.compile("(?:[?&]v=|youtu\\.be/|/embed/|/v/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])");
    private static final Pattern YOUTUBE_BARE_ID = Pattern.compile("(?<![A-Za-z0-9_-])(?=[a-z]*[A-Z0-9_-])([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])");

    /**
     * A deep link to the remembered item for the apps whose ids we know how to read, or null to leave it to the
     * session's own activity or task restoration. Measured on the TV on 2026-10-18, neither app we care most about
     * gives us an item id, so for both this returns null:
     *   Spotify  posts neither METADATA_KEY_MEDIA_ID nor MEDIA_URI (only display icon, duration, album-art uri,
     *            advertisement, album, title, artist, album art) and has no session activity.
     *   YouTube  (com.google.android.youtube.tv) posts only DURATION, an empty ALBUM and TITLE (ARTIST/ART possibly
     *            filtered); no MEDIA_ID, no MEDIA_URI, no session activity, empty extras, null queue.
     * The branches below are kept for apps or builds that do post such ids; their formats are UNVERIFIED:
     *   "spotify:track:<22 chars>" style URIs are opened as is; an 11-character YouTube video id, bare or inside a
     *   watch / youtu.be URL, is opened as https://www.youtube.com/watch?v=<id> with &t=<seconds> when a position is
     *   known; any other https URL is opened in the same app.
     */
    static Intent resumeIntent(String pkg, String mediaId, String mediaUri, long positionMs) {
        String[] keys = {mediaUri, mediaId};
        for (String k : keys) {
            if (k != null && k.startsWith("spotify:")) return view(pkg, k);
        }
        if (YOUTUBE.equals(pkg)) {
            String id = youtubeId(mediaUri);
            if (id == null) id = youtubeId(mediaId);
            if (id != null) {
                String url = "https://www.youtube.com/watch?v=" + id;
                if (positionMs > 0) url += "&t=" + positionMs / 1000;
                return view(pkg, url);
            }
        }
        for (String k : keys) {
            if (k != null && k.startsWith("https://")) return view(pkg, k);
        }
        return null;
    }

    private static Intent view(String pkg, String uri) {
        return new Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(pkg);
    }

    private static String youtubeId(String s) {
        if (s == null || s.isEmpty()) return null;
        Matcher m = (s.contains("://") ? YOUTUBE_URL_ID : YOUTUBE_BARE_ID).matcher(s);
        return m.find() ? m.group(1) : null;
    }

    private CharSequence appLabel(String pkg) {
        try {
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    // ---- motion ----

    private void arrive(View v, int index) {
        v.setAlpha(0f);
        v.setTranslationY(dp(18));
        v.animate().alpha(1f).translationY(0).setStartDelay(40L * index).setInterpolator(Motion.DEFAULT_SPATIAL).setDuration(Motion.DEFAULT_SPATIAL_MS).start();
    }

    // ---- helpers ----

    /** Google Sans Flex at a given weight, standard terminals (axes 'wght', 'opsz'; 'ROND' 0); falls back to sans-serif. */
    private Typeface font(int requested) {
        int weight = requested <= 400 ? 300 : requested <= 650 ? 560 : requested <= 790 ? 760 : 820;
        Typeface t = fonts.get(weight);
        if (t == null) {
            try {
                t = new Typeface.Builder(getAssets(), "fonts/GoogleSansFlex.ttf")
                        .setFontVariationSettings("'wght' " + weight + ", 'opsz' 24, 'ROND' 0")
                        .build();
            } catch (RuntimeException e) {
                t = null;
            }
            if (t == null) t = Typeface.create("sans-serif", weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
            fonts.put(weight, t);
        }
        return t;
    }

    private TextView text(CharSequence value, float sp, int color, int weight) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(font(weight));
        return t;
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    private FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
    static void beep(boolean start) {
        final int rate = 44100;
        double[] notes = start ? new double[] {880.0, 1318.5} : new double[] {1318.5, 880.0};   // A5 and E6
        float amp = start ? 0.8f : 0.55f;
        int len = rate * 26 / 100;
        short[] pcm = new short[len];
        for (int k = 0; k < notes.length; k++) {
            int from = k * rate * 8 / 100;   // second note 80 ms after the first
            for (int i = from; i < len; i++) {
                double t = (i - from) / (double) rate;
                double env = Math.min(1.0, t / 0.004) * Math.exp(-t / 0.07);   // quick attack, bell-like decay
                double w = Math.sin(2 * Math.PI * notes[k] * t) + 0.25 * Math.sin(4 * Math.PI * notes[k] * t);
                int v = pcm[i] + (int) (w / 1.25 * env * amp * 32767 * 0.7);
                pcm[i] = (short) Math.max(-32768, Math.min(32767, v));
            }
        }
        try {
            android.media.AudioTrack track = new android.media.AudioTrack.Builder()
                    .setAudioAttributes(new android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(new android.media.AudioFormat.Builder().setSampleRate(rate)
                            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(android.media.AudioTrack.MODE_STATIC).setBufferSizeInBytes(len * 2).build();
            track.write(pcm, 0, len);
            track.play();
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(track::release, 1000);
        } catch (RuntimeException ignored) {
        }
    }

}
