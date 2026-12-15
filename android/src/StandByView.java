package app.smartramka;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;

final class StandByView extends View implements Choreographer.FrameCallback {
  interface Listener {
    void onOpenNoteComposer();
    void onClearNote();
    void onThemeChanged(boolean isDay);
  }


  private static final long WEATHER_AUTO_DISMISS_MS = 10_000L;
  private static final long NOTE_CONFIRM_MS = 3_000L;
  private static final long CLOCK_ROLL_MS = 360L;
  private static final long PHOTO_FADE_MS = 700L;

  private static final String[] POLISH_DAYS = {
      "", "niedziela", "poniedziałek", "wtorek", "środa", "czwartek", "piątek", "sobota"
  };
  private static final String[] POLISH_MONTHS_GEN = {
      "stycznia", "lutego", "marca", "kwietnia", "maja", "czerwca",
      "lipca", "sierpnia", "września", "października", "listopada", "grudnia"
  };

  private final Listener listener;
  private final FrameFonts fonts;
  private final WeatherGlyphs glyphs = new WeatherGlyphs();

  // Reusable paints & geometry (0 allocations in onDraw)
  private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
  private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
  private final RectF rectF = new RectF();
  private final Rect srcRect = new Rect();
  private final Rect dstRect = new Rect();
  // Pre-rendered static bitmaps
  private Bitmap ambientNightBmp;
  private Bitmap ambientDayBmp;
  private Bitmap scrimBmp, centerScrim;
  private float oldShade = .66f, shade = .66f, oldCenterShade = .55f, centerShade = .55f;
  private final UiIcons actions = new UiIcons();
  private boolean unavailable, closePressed, downOnHome;
  // Live data
  private FrameModels.WeatherData weather;
  private FrameModels.SettingsData settings;
  private Bitmap currentPhoto;
  private Bitmap prevPhoto;
  private long photoFadeStartMs;
  private Bitmap pinnedDrawingBmp;
  private String pinnedDrawingSrc;
  private final Handler drawingHandler = new Handler(Looper.getMainLooper());
  private ScheduledThreadPoolExecutor drawingWorker;
  private Future<?> drawingTask;
  private long drawingGeneration;

  // Debug overrides (controllable via RemoteControlServer)
  private Boolean overrideDay;
  private Boolean overrideMorning;
  private Boolean overrideWinter;
  private Boolean overrideCenterClock;
  private boolean perfHudEnabled;
  private boolean externalModalOpen;

  // Clock slot-machine state
  private final char[] curDigits = {'0', '0', '0', '0'};
  private final char[] prevDigits = {'0', '0', '0', '0'};
  private final long[] digitAnimStart = {0, 0, 0, 0};
  private final float[] digitWidths = new float[10];
  private float clockSize, colonWidth;
  private final float[] slotWidths = new float[4];
  private String dateLabel = "";
  private boolean lastReportedDay;

  // Weather overlay state
  private boolean weatherOpen;
  private long weatherAnimStartMs;
  private long weatherOpenedAtMs;
  private float weatherProgress;
  private float weatherFrom;
  private Forecast forecast;
  private final Path clipNote = new Path();
  private String compactTemp = "";
  private String compactLabel = "";
  private String morningDetail = "";
  private String iceWarning;
  private final UiIcons icons = new UiIcons();

  // Pinned note + 2-step dismiss + entrance + tactile press state
  private final RectF noteCardRect = new RectF();
  private final RectF noteCancelRect = new RectF();
  private final RectF noteTrashRect = new RectF();
  private boolean noteConfirmOpen;
  private long noteConfirmStartMs;
  private boolean noteDismissing;
  private FrameModels.FrameNote departingNote;
  private long noteDismissStartMs;
  private long noteEnterStartMs;
  private String lastNoteKey;
  private boolean leaveNotePressed;
  private boolean noteCardPressed;

  private final WinterLights winter;
  private boolean daylight, morning, winterSeason;
  private StaticLayout pinnedLayout;
  private final TextPaint notePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);

  // Frame loop & Choreographer telemetry
  private boolean frameScheduled, paused;
  private final Runnable weatherTimeout = () -> {
    if (weatherOpen && !externalModalOpen && !leaveNotePressed && !closePressed
        && (forecast == null || !forecast.tracking())) closeWeatherOverlay();
  };

  private void scheduleWeatherTimeout() {
    removeCallbacks(weatherTimeout);
    if (!paused && weatherOpen && !externalModalOpen) {
      long delay = forecast != null && forecast.explored() ? 30_000L : WEATHER_AUTO_DISMISS_MS;
      postDelayed(weatherTimeout, Math.max(0, weatherOpenedAtMs + delay - SystemClock.uptimeMillis()));
    }
  }
  private long lastFrameNanos;
  private final float[] frameDeltas = new float[180];
  private final float[] sorted = new float[180];
  private int frameDeltaCount;
  private int frameDeltaIdx;
  private long lastHudUpdateMs;
  private volatile int measuredFps;
  private volatile float measuredAvgMs;
  private volatile float measuredP95Ms;
  private String hudText = FrameRegion.text("Pomiar…", "Measuring…");

  StandByView(Context context, Listener listener) {
    super(context);
    this.listener = listener;
    winter = new WinterLights(context.getAssets());
    fonts = FrameFonts.get(context.getAssets());
    textPaint.setTypeface(fonts.text);
    strokePaint.setStyle(Paint.Style.STROKE);
    strokePaint.setStrokeCap(Paint.Cap.ROUND);

    notePaint.setTypeface(fonts.text);
    notePaint.setTextSize(28);
    syncClock(System.currentTimeMillis(), false);
  }

  @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
    super.onSizeChanged(w, h, oldw, oldh);
    if (w <= 0 || h <= 0) return;
    buildStaticBitmaps(w, h);
  }

  private Bitmap ambient(String name, int tint) {
    try (java.io.InputStream stream = getContext().getAssets().open(name)) {
      android.graphics.BitmapFactory.Options options = new android.graphics.BitmapFactory.Options();
      options.inSampleSize = 2;
      options.inMutable = true;
      Bitmap result = android.graphics.BitmapFactory.decodeStream(stream, null, options);
      new Canvas(result).drawColor(tint);
      return result;
    } catch (java.io.IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private void buildStaticBitmaps(int w, int h) {
    if (ambientNightBmp != null) ambientNightBmp.recycle();
    if (ambientDayBmp != null) ambientDayBmp.recycle();
    if (scrimBmp != null) scrimBmp.recycle();

    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    ambientNightBmp = ambient("sky-night.jpg", 0x44020C25);
    ambientDayBmp = ambient("sky-day.jpg", 0x22052D58);

    if (centerScrim != null) centerScrim.recycle();
    int scrimH = Math.max(1, (int) (h * 0.46f));
    scrimBmp = Bitmap.createBitmap(1, scrimH, Bitmap.Config.ARGB_8888);
    Canvas sc = new Canvas(scrimBmp);
    p.setShader(new LinearGradient(0, 0, 0, scrimH,
        new int[]{0x00000000, 0xB8000000}, null, Shader.TileMode.CLAMP));
    sc.drawPaint(p);
    centerScrim = Bitmap.createBitmap(320, 200, Bitmap.Config.ARGB_8888);
    p.setShader(new RadialGradient(160, 100, 160, new int[]{0xBA000000, 0x90000000, 0},
        new float[]{0, .45f, 1}, Shader.TileMode.CLAMP));
    new Canvas(centerScrim).drawPaint(p);
  }



  void weatherFailed() {
    unavailable = true;
    if (weather != null && weather.expired(System.currentTimeMillis())) {
      weather = null;
      forecast = null;
    }
    if (forecast != null) forecast.markStale();
    invalidate();
  }

  void setWeather(FrameModels.WeatherData w, Forecast forecast) {
    if (weatherOpen && this.forecast != null) forecast.restore(this.forecast);
    unavailable = w.stale;
    this.forecast = forecast;
    if (weatherOpen) {
      scheduleWeatherTimeout();
      ensureFrameLoop();
    }
    compactTemp = FrameModels.formatTemp(w.currentTemp);
    compactLabel = FrameModels.weatherLabel(w.currentCode, w.currentIsDay);
    morningDetail = FrameRegion.text("Odczuwalna ", "Feels like ") + FrameModels.formatTemp(w.feelsLike);
    String rain = FrameModels.rainSummary(w);
    if (!FrameRegion.text("Bez opadów", "No rain").equals(rain)) morningDetail += "   ·   " + rain;
    iceWarning = FrameModels.detectIceRisk(w);
    this.weather = w;
    syncClock(System.currentTimeMillis(), false);
    invalidate();
  }

  void setSettings(FrameModels.SettingsData s) {
    boolean prevFit = settings != null && settings.fitContain;
    syncClock(System.currentTimeMillis(), false);
    FrameModels.FrameNote note = s != null ? s.note : null;
    if (note == null && activeNote() != null && !noteDismissing) {
      departingNote = activeNote();
      noteDismissing = true;
      noteDismissStartMs = SystemClock.uptimeMillis();
    } else if (note != null) {
      noteDismissing = false;
      departingNote = null;
    }
    this.settings = s;
    if (currentPhoto != null && prevFit != (s != null && s.fitContain)) {
      shade = contrast(currentPhoto, false);
      centerShade = contrast(currentPhoto, true);
    }
    noteConfirmOpen = false;
    if (noteDismissing) {
      ensureFrameLoop();
      invalidate();
      return;
    }
    String nextKey = note == null ? null
        : (note.text != null ? "T:" + note.text : "D:" + (note.drawingDataUrl != null ? note.drawingDataUrl.hashCode() : 0));
    if (nextKey != null && !nextKey.equals(lastNoteKey)) {
      noteEnterStartMs = SystemClock.uptimeMillis();
    }
    if (note == null || note.text == null) pinnedLayout = null;
    else if (!nextKey.equals(lastNoteKey)) {
      pinnedLayout = new StaticLayout(note.text, notePaint, 328, Layout.Alignment.ALIGN_NORMAL, 1.2f, 0, false);
    }
    lastNoteKey = nextKey;
    loadDrawing(note == null ? null : note.drawingDataUrl);
    ensureFrameLoop();
    invalidate();
  }

  private void loadDrawing(String source) {
    if (drawingWorker == null || java.util.Objects.equals(source, pinnedDrawingSrc)) return;
    long generation = ++drawingGeneration;
    if (drawingTask != null) drawingTask.cancel(false);
    pinnedDrawingSrc = source;
    pinnedDrawingBmp = null;
    if (source == null) return;
    drawingTask = drawingWorker.submit(() -> {
      Bitmap result = LocalPhotoLoader.decodeDataUrlBitmap(source);
      drawingHandler.post(() -> {
        if (generation != drawingGeneration || activeNote() == null || noteDismissing) {
          if (generation == drawingGeneration) pinnedDrawingSrc = null;
          if (result != null) result.recycle();
          return;
        }
        pinnedDrawingBmp = result;
        if (result != null) {
          noteEnterStartMs = SystemClock.uptimeMillis();
          ensureFrameLoop();
        }
        invalidate();
      });
    });
  }

  private float contrast(Bitmap photo, boolean center) {
    if (photo == null) return center ? .67f : .76f;
    boolean fit = settings != null && settings.fitContain;
    float scale = fit ? Math.min(1280f / photo.getWidth(), 800f / photo.getHeight())
        : Math.max(1280f / photo.getWidth(), 800f / photo.getHeight());
    int bright = 0, total = 0, n = 0;
    for (int y = center ? 280 : 552; y < (center ? 520 : 770); y += 24) {
      for (int x = center ? 240 : 48; x < (center ? 1040 : 780); x += 32) {
        int u = (int)((x - 640) / scale + photo.getWidth() * .5f);
        int v = (int)((y - 400) / scale + photo.getHeight() * .5f);
        if (u < 0 || v < 0 || u >= photo.getWidth() || v >= photo.getHeight()) continue;
        int rgb = photo.getPixel(u, v);
        int l = (54 * (rgb >> 16 & 255) + 183 * (rgb >> 8 & 255) + 19 * (rgb & 255)) >> 8;
        total += l;
        if (l > 165) bright++;
        n++;
      }
    }
    return n == 0 ? .7f : Math.min(1, .32f + (total / 265f + bright * .9f) / n);
  }

  void setPhoto(Bitmap next) {
    if (next == currentPhoto) return;
    if (prevPhoto != null && prevPhoto != currentPhoto) prevPhoto.recycle();
    prevPhoto = currentPhoto;
    currentPhoto = next;
    oldShade = shade;
    oldCenterShade = centerShade;
    shade = contrast(next, false);
    centerShade = contrast(next, true);
    photoFadeStartMs = SystemClock.uptimeMillis();
    ensureFrameLoop();
    invalidate();
  }

  void setExternalModalOpen(boolean open) {
    externalModalOpen = open;
    frameDeltaCount = frameDeltaIdx = 0;
    lastFrameNanos = 0;
    if (!open) weatherOpenedAtMs = SystemClock.uptimeMillis();
    scheduleWeatherTimeout();
    ensureFrameLoop();
    invalidate();
  }

  void setDebugOverrides(Boolean day, Boolean morning, Boolean winter, Boolean centerClock, Boolean perf) {
    if (day != null) overrideDay = day;
    if (morning != null) overrideMorning = morning;
    if (winter != null) overrideWinter = winter;
    if (centerClock != null) overrideCenterClock = centerClock;
    if (perf != null) perfHudEnabled = perf;
    boolean isDay = isDayMode();
    if (isDay != lastReportedDay) {
      lastReportedDay = isDay;
      listener.onThemeChanged(isDay);
    }
    ensureFrameLoop();
    invalidate();
  }

  void clearDebugOverrides() {
    overrideDay = null;
    overrideMorning = null;
    overrideWinter = null;
    overrideCenterClock = null;
    ensureFrameLoop();
    invalidate();
  }

  void appendFrameStats(org.json.JSONObject o) throws org.json.JSONException {
    if (frameDeltaCount == 0) return;
    System.arraycopy(frameDeltas, 0, sorted, 0, frameDeltaCount);
    Arrays.sort(sorted, 0, frameDeltaCount);
    int late = 0, longFrames = 0;
    for (int i = 0; i < frameDeltaCount; i++) {
      if (sorted[i] > 25) late++;
      if (sorted[i] > 50) longFrames++;
    }
    o.put("screen", externalModalOpen ? "editor" : weatherOpen ? "forecast" : "clock");
    o.put("sampleFrames", frameDeltaCount);
    o.put("p99Ms", sorted[(frameDeltaCount * 99 - 1) / 100]);
    o.put("worstMs", sorted[frameDeltaCount - 1]);
    o.put("over25Ms", late);
    o.put("over50Ms", longFrames);
  }

  int getMeasuredFps() { return measuredFps; }
  float getMeasuredAvgMs() { return measuredAvgMs; }
  float getMeasuredP95Ms() { return measuredP95Ms; }

  void onMinuteTick() {
    syncClock(System.currentTimeMillis(), true);
    if (weather != null && weather.expired(System.currentTimeMillis())) weatherFailed();
    ensureFrameLoop();
    invalidate();
  }

  void resumeLoop() {
    paused = false;
    scheduleWeatherTimeout();
    lastFrameNanos = 0;
    syncClock(System.currentTimeMillis(), false);
    ensureFrameLoop();
  }

  void pauseLoop() {
    paused = true;
    removeCallbacks(weatherTimeout);
    if (frameScheduled) {
      Choreographer.getInstance().removeFrameCallback(this);
      frameScheduled = false;
    }
  }

  private boolean isDayMode() {
    return overrideDay != null ? overrideDay : daylight;
  }

  private boolean isMorningMode() {
    return overrideMorning != null ? overrideMorning : morning;
  }

  private boolean isWinterActive() {
    if (overrideWinter != null) return overrideWinter;
    String setting = settings != null ? settings.winterTheme : "auto";
    return "on".equals(setting) || !"off".equals(setting) && winterSeason;
  }

  private boolean isCenterClock() {
    if (overrideCenterClock != null) return overrideCenterClock;
    return settings != null && settings.centerClock;
  }

  private FrameModels.FrameNote activeNote() {
    if (settings == null || settings.note == null) return null;
    return settings.note.isExpired() ? null : settings.note;
  }

  private void syncClock(long nowMs, boolean animate) {
    Calendar cal = Calendar.getInstance(FrameRegion.current.zone);
    cal.setTimeInMillis(nowMs);
    daylight = new NightBrightness(nowMs).isDay();
    winterSeason = FrameModels.isWinterSeason("auto", nowMs);
    int h = cal.get(Calendar.HOUR_OF_DAY);
    morning = h < 10;
    int m = cal.get(Calendar.MINUTE);
    char[] next = {
        (char) ('0' + (h / 10)),
        (char) ('0' + (h % 10)),
        (char) ('0' + (m / 10)),
        (char) ('0' + (m % 10)),
    };
    long up = SystemClock.uptimeMillis();
    for (int i = 0; i < 4; i++) {
      if (next[i] != curDigits[i]) {
        prevDigits[i] = curDigits[i];
        curDigits[i] = next[i];
        digitAnimStart[i] = animate ? up : 0;
      }
    }
    int dow = cal.get(Calendar.DAY_OF_WEEK);
    int dom = cal.get(Calendar.DAY_OF_MONTH);
    int mon = cal.get(Calendar.MONTH);
    dateLabel = FrameRegion.current.english ? String.format(Locale.UK, "%1$tA, %1$te %1$tB", cal) : POLISH_DAYS[dow] + ", " + dom + " " + POLISH_MONTHS_GEN[mon];

    boolean day = isDayMode();
    if (day != lastReportedDay) {
      lastReportedDay = day;
      listener.onThemeChanged(day);
    }
  }

  private boolean needsContinuousFrames(long upMs) {
    if (perfHudEnabled || externalModalOpen) return true;
    if (weatherOpen) {
      if (weatherProgress < 1f || forecast != null && forecast.animating(upMs)) return true;
    } else if (isWinterActive() || weatherProgress > 0f) return true;
    if (noteConfirmOpen || noteDismissing) return true;
    if (noteEnterStartMs > 0 && upMs - noteEnterStartMs < 240L) return true;
    if (photoFadeStartMs > 0 && upMs - photoFadeStartMs < PHOTO_FADE_MS) return true;
    for (int i = 0; i < 4; i++) {
      if (digitAnimStart[i] > 0 && upMs - digitAnimStart[i] < CLOCK_ROLL_MS) return true;
    }
    return false;
  }

  private void ensureFrameLoop() {
    if (!paused && !frameScheduled && isAttachedToWindow() && needsContinuousFrames(SystemClock.uptimeMillis())) {
      frameScheduled = true;
      Choreographer.getInstance().postFrameCallback(this);
    }
  }

  @Override protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    drawingWorker = new ScheduledThreadPoolExecutor(1);
    drawingWorker.setRemoveOnCancelPolicy(true);
    FrameModels.FrameNote note = activeNote();
    loadDrawing(note == null ? null : note.drawingDataUrl);
    ensureFrameLoop();
  }

  @Override protected void onDetachedFromWindow() {
    pauseLoop();
    loadDrawing(null);
    drawingWorker.shutdownNow();
    drawingWorker = null;
    drawingTask = null;
    super.onDetachedFromWindow();
  }

  @Override public void doFrame(long frameTimeNanos) {
    frameScheduled = false;
    long upMs = SystemClock.uptimeMillis();

    // Update Choreographer frame-time telemetry
    if (lastFrameNanos > 0) {
      float dtMs = (frameTimeNanos - lastFrameNanos) / 1_000_000f;
      if (dtMs > 1f) {
        frameDeltas[frameDeltaIdx] = dtMs;
        frameDeltaIdx = (frameDeltaIdx + 1) % frameDeltas.length;
        if (frameDeltaCount < frameDeltas.length) frameDeltaCount++;

        if (upMs - lastHudUpdateMs >= 450 && frameDeltaCount >= 5) {
          float sum = 0;
          System.arraycopy(frameDeltas, 0, sorted, 0, frameDeltaCount);
          for (int i = 0; i < frameDeltaCount; i++) sum += sorted[i];
          Arrays.sort(sorted, 0, frameDeltaCount);
          measuredAvgMs = sum / frameDeltaCount;
          measuredFps = Math.min(120, Math.round(1000f / measuredAvgMs));
          measuredP95Ms = sorted[Math.min(frameDeltaCount - 1, (int) (frameDeltaCount * 0.95f))];
          if (perfHudEnabled) hudText = String.format(Locale.US, "%d fps · avg %.1fms · p95 %.1fms",
              measuredFps, measuredAvgMs, measuredP95Ms);
          lastHudUpdateMs = upMs;
        }
      }
      // Advance snow simulation only when no modal is open
      if (isWinterActive() && !weatherOpen && weatherProgress <= 0.001f && !externalModalOpen) {
        winter.advance(Math.min(dtMs / 1000f, 0.05f));
      }
    }
    lastFrameNanos = frameTimeNanos;

    // Weather overlay
    if (weatherOpen) {
      float t = Math.min(1f, (upMs - weatherAnimStartMs) / 220f);
      weatherProgress = weatherFrom + (1f - weatherFrom) * easeOutCubic(t);
    } else if (weatherProgress > 0f) {
      float t = Math.min(1f, (upMs - weatherAnimStartMs) / 180f);
      weatherProgress = weatherFrom * (1f - easeOutCubic(t));
      if (weatherProgress <= 0.005f) weatherProgress = 0f;
    }

    // Pinned note 3s auto-cancel & dismiss completion
    if (noteConfirmOpen && upMs - noteConfirmStartMs >= NOTE_CONFIRM_MS) {
      noteConfirmOpen = false;
    }
    if (noteDismissing && upMs - noteDismissStartMs >= 220L) {
      noteDismissing = false;
      departingNote = null;
      setSettings(settings);
    }

    // Recycle previous photo after crossfade completes
    if (prevPhoto != null && upMs - photoFadeStartMs >= PHOTO_FADE_MS) {
      prevPhoto.recycle();
      prevPhoto = null;
    }

    if (!externalModalOpen) invalidate();
    if (needsContinuousFrames(upMs)) {
      frameScheduled = true;
      Choreographer.getInstance().postFrameCallback(this);
    } else {
      lastFrameNanos = 0;
    }
  }

  private void openWeatherOverlay() {
    weatherFrom = weatherProgress;
    if (forecast != null) forecast.reset();
    weatherOpen = true;
    long now = SystemClock.uptimeMillis();
    weatherAnimStartMs = now;
    weatherOpenedAtMs = now;
    scheduleWeatherTimeout();
    ensureFrameLoop();
    invalidate();
  }

  void weatherBack() {
    if (weatherOpen && forecast != null && forecast.backToNow()) {
      weatherOpenedAtMs = SystemClock.uptimeMillis();
      scheduleWeatherTimeout();
      ensureFrameLoop();
      invalidate();
    } else closeWeatherOverlay();
  }

  void closeWeatherOverlay() {
    if (!weatherOpen) return;
    weatherFrom = weatherProgress;
    weatherOpen = false;
    removeCallbacks(weatherTimeout);
    weatherAnimStartMs = SystemClock.uptimeMillis();
    ensureFrameLoop();
    invalidate();
  }

  @Override public boolean onTouchEvent(MotionEvent event) {
    int action = event.getActionMasked();
    float x = event.getX();
    float y = event.getY();

    if (weatherOpen) {
      x *= 1280f / getWidth();
      y *= 800f / getHeight();
      weatherOpenedAtMs = SystemClock.uptimeMillis();
      boolean handled = forecast != null && forecast.touch(event, x, y);
      if (action == MotionEvent.ACTION_DOWN) removeCallbacks(weatherTimeout);
      if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) scheduleWeatherTimeout();
      if (handled) {
        ensureFrameLoop();
        invalidate();
        return true;
      }
    }
    if (action == MotionEvent.ACTION_DOWN) {
      closePressed = weatherOpen && Forecast.CloseTarget.accepts(x, y, false);
      downOnHome = !weatherOpen;
      leaveNotePressed = weatherOpen && Forecast.NOTE.contains(x, y);
      noteCardPressed = !weatherOpen && !noteConfirmOpen && !noteDismissing
          && activeNote() != null && noteCardRect.contains(x, y);
      if (closePressed || leaveNotePressed || noteCardPressed) invalidate();
      return true;
    }
    if (action == MotionEvent.ACTION_CANCEL) {
      downOnHome = false;
      if (closePressed || leaveNotePressed || noteCardPressed) {
        closePressed = false;
        leaveNotePressed = false;
        noteCardPressed = false;
        invalidate();
      }
      return true;
    }
    if (action != MotionEvent.ACTION_UP) return true;

    boolean wasClosePressed = closePressed;
    closePressed = false;
    boolean wasLeavePressed = leaveNotePressed;
    boolean wasNotePressed = noteCardPressed;
    leaveNotePressed = false;
    noteCardPressed = false;
    if (wasClosePressed || wasLeavePressed || wasNotePressed) invalidate();

    if (weatherOpen) {
      if (wasLeavePressed && Forecast.NOTE.contains(x, y)) {
        listener.onOpenNoteComposer();
        return true;
      }
      if (wasClosePressed && Forecast.CloseTarget.accepts(x, y, true)) {
        closeWeatherOverlay();
      }
      return true;
    }

    if (!downOnHome) return true;
    downOnHome = false;
    FrameModels.FrameNote note = activeNote();
    if (note != null && !noteDismissing) {
      if (noteConfirmOpen) {
        if (noteTrashRect.contains(x, y)) {
          noteConfirmOpen = false;
          listener.onClearNote();
          ensureFrameLoop();
          invalidate();
          return true;
        }
        if (noteCancelRect.contains(x, y) || !noteCardRect.contains(x, y)) {
          noteConfirmOpen = false;
          invalidate();
          return true;
        }
        return true;
      } else if (wasNotePressed && noteCardRect.contains(x, y)) {
        noteConfirmOpen = true;
        noteConfirmStartMs = SystemClock.uptimeMillis();
        ensureFrameLoop();
        invalidate();
        return true;
      }
    }

    openWeatherOverlay();
    return true;
  }

  @Override protected void onDraw(Canvas c) {
    int w = getWidth();
    int h = getHeight();
    if (w <= 0 || h <= 0) return;
    long upMs = SystemClock.uptimeMillis();
    boolean day = isDayMode();

    if (weatherProgress >= 1f) {
      drawWeatherOverlay(c, w, h);
      if (perfHudEnabled) drawPerfHud(c);
      return;
    }

    // 1. Background (ambient or full-bleed photos with 700ms crossfade)
    Bitmap ambient = day ? ambientDayBmp : ambientNightBmp;
    if (ambient != null && (settings == null || settings.fitContain || currentPhoto == null
        || upMs - photoFadeStartMs < PHOTO_FADE_MS)) {
      dstRect.set(0, 0, w, h);
      c.drawBitmap(ambient, null, dstRect, bmpPaint);
    }
    drawPhotos(c, w, h, upMs);

    // 2. Bottom readability scrim
    if (scrimBmp != null) {
      float t = easeOutCubic(Math.min(1f, (upMs - photoFadeStartMs) / (float)PHOTO_FADE_MS));
      if (isCenterClock()) {
        bmpPaint.setAlpha(Math.round(255 * (oldCenterShade + (centerShade - oldCenterShade)*t)));
        dstRect.set(0, 0, w, h);
        c.drawBitmap(centerScrim, null, dstRect, bmpPaint);
      } else {
        bmpPaint.setAlpha(Math.round(255 * (oldShade + (shade - oldShade)*t)));
        dstRect.set(0, h - scrimBmp.getHeight(), w, h);
        c.drawBitmap(scrimBmp, null, dstRect, bmpPaint);
      }
      bmpPaint.setAlpha(255);
    }

    // 3. Winter fairy lights & drifting snow
    if (isWinterActive()) {
      winter.draw(c, isCenterClock());
    }

    // 4. Clock + Date + Compact Weather OR Morning Brief Card
    drawHud(c, w, h, upMs, day);
    if (settings != null && settings.needsSetup) {
      textPaint.setTypeface(fonts.text);
      textPaint.setTextSize(25);
      textPaint.setTextAlign(Paint.Align.CENTER);
      textPaint.setColor(0xC5203148);
      c.drawRoundRect(w/2f-341, 124, w/2f+341, 190, 33, 33, textPaint);
      textPaint.setColor(0xFFFFFFFF);
      c.drawText(FrameRegion.text("Przytrzymaj dwa palce, aby połączyć telefon",
          "Hold two fingers here to connect your phone"), w/2f, 166, textPaint);
      textPaint.setTextAlign(Paint.Align.LEFT);
    }

    // 5. Pinned sticky note (when no modal is open)
    if (weatherProgress < 0.05f && !externalModalOpen) {
      drawPinnedNote(c, w, upMs);
    }

    // 6. Detailed Weather Overlay (smooth 60 Hz scale/slide/fade)
    if (weatherProgress > 0.005f) {
      drawWeatherOverlay(c, w, h);
    }

    // 7. Optional ?perf=1 live FPS pill
    if (perfHudEnabled) {
      drawPerfHud(c);
    }
  }

  private void drawPhotos(Canvas c, int w, int h, long upMs) {
    boolean contain = settings != null && settings.fitContain;
    if (prevPhoto != null && !prevPhoto.isRecycled()) {
      bmpPaint.setAlpha(255);
      drawScaledBitmap(c, prevPhoto, w, h, contain, bmpPaint);
    }
    if (currentPhoto != null && !currentPhoto.isRecycled()) {
      float t = photoFadeStartMs > 0 ? Math.min(1f, (upMs - photoFadeStartMs) / (float) PHOTO_FADE_MS) : 1f;
      bmpPaint.setAlpha(Math.round(easeOutCubic(t) * 255f));
      drawScaledBitmap(c, currentPhoto, w, h, contain, bmpPaint);
      bmpPaint.setAlpha(255);
    }
  }

  private void drawScaledBitmap(Canvas c, Bitmap bmp, int vw, int vh, boolean contain, Paint p) {
    int bw = bmp.getWidth();
    int bh = bmp.getHeight();
    if (bw <= 0 || bh <= 0) return;
    if (contain) {
      float scale = Math.min((float) vw / bw, (float) vh / bh);
      int dw = Math.round(bw * scale);
      int dh = Math.round(bh * scale);
      int left = (vw - dw) / 2;
      int top = (vh - dh) / 2;
      srcRect.set(0, 0, bw, bh);
      dstRect.set(left, top, left + dw, top + dh);
      c.drawBitmap(bmp, srcRect, dstRect, p);
    } else {
      float scale = Math.max((float) vw / bw, (float) vh / bh);
      int cropW = Math.round(vw / scale);
      int cropH = Math.round(vh / scale);
      int left = Math.max(0, (bw - cropW) / 2);
      int top = Math.max(0, (bh - cropH) / 2);
      srcRect.set(left, top, Math.min(bw, left + cropW), Math.min(bh, top + cropH));
      dstRect.set(0, 0, vw, vh);
      c.drawBitmap(bmp, srcRect, dstRect, p);
    }
  }

  private void drawHud(Canvas c, int w, int h, long upMs, boolean day) {
    boolean center = isCenterClock();
    boolean morning = isMorningMode();
    boolean showDate = settings == null || settings.showDate;

    float timeSize = center ? 216f : 158f;
    textPaint.setTypeface(fonts.clock);
    textPaint.setTextSize(timeSize);
    textPaint.setColor(0xFFFFFFFF);
    textPaint.setFakeBoldText(false);
    if (clockSize != timeSize) {
      clockSize = timeSize;
      colonWidth = textPaint.measureText(":");
      for (int i = 0; i < 10; i++) digitWidths[i] = textPaint.measureText("0123456789", i, i+1);
    }
    float colonGlyphW = colonWidth;
    float colonSlotW = colonGlyphW * 0.96f;
    float lineH = timeSize * 0.96f;

    // Measure each digit slot proportionally (smoothly interpolated during 360ms roll)
    // so narrow digits like '1' or '7' never leave uneven gaps.
    float totalClockW = colonSlotW;
    for (int i = 0; i < 4; i++) {
      float curW = digitWidths[curDigits[i] - '0'];
      float t = digitAnimStart[i] > 0
          ? Math.min(1f, (upMs - digitAnimStart[i]) / (float) CLOCK_ROLL_MS)
          : 1f;
      if (t < 1f) {
        float prevW = digitWidths[prevDigits[i] - '0'];
        slotWidths[i] = prevW + (curW - prevW) * easeOutCubic(t);
      } else {
        slotWidths[i] = curW;
      }
      totalClockW += slotWidths[i];
    }

    float clockLeft = center ? (w - totalClockW) * 0.5f : 48f;
    float clockBottom = center ? (h * 0.5f + lineH * 0.25f) : (h - 102f);
    float clockTop = clockBottom - lineH;

    // Draw 4 forward-rolling slot-machine digits + centered colon
    float x = clockLeft;
    for (int i = 0; i < 4; i++) {
      if (i == 2) {
        textPaint.setAlpha(224);
        float colonX = x + (colonSlotW - colonGlyphW) * 0.5f;
        c.drawText(":", colonX, clockBottom - lineH * 0.14f, textPaint);
        textPaint.setAlpha(255);
        x += colonSlotW;
      }
      drawSlotDigit(c, x, clockTop, slotWidths[i], lineH, i, upMs);
      x += slotWidths[i];
    }

    textPaint.setTypeface(fonts.text);

    // Date + daytime compact weather
    if (showDate) {
      float metaY = clockBottom + 54f;
      textPaint.setTextSize(40f);
      textPaint.setColor(0xF0FFFFFF);
      String dateStr = dateLabel;
      float dateW = textPaint.measureText(dateStr);

      boolean showCompactWeather = (!morning || center) && weather != null && !unavailable;
      String tempStr = compactTemp;
      String labelStr = compactLabel;

      float metaStartX = clockLeft;
      if (center) {
        float totalMetaW = dateW;
        if (showCompactWeather) {
          totalMetaW += 30f + 46f + 10f + textPaint.measureText(tempStr) + 12f + textPaint.measureText(labelStr);
        }
        metaStartX = (w - totalMetaW) * 0.5f;
      }

      c.drawText(dateStr, metaStartX, metaY, textPaint);
      if (showCompactWeather) {
        float wx = metaStartX + dateW + 14f;
        textPaint.setColor(0x8CFFFFFF);
        c.drawText("·", wx, metaY, textPaint);
        wx += 24f;
        glyphs.draw(c, weather.currentCode, weather.currentIsDay, wx + 20f, metaY - 13f, 40f);
        wx += 48f;
        textPaint.setColor(0xFFFFFFFF);
        c.drawText(tempStr, wx, metaY, textPaint);
        wx += textPaint.measureText(tempStr) + 12f;
        textPaint.setColor(0xE0FFFFFF);
        c.drawText(labelStr, wx, metaY, textPaint);
      }
    }

    // Morning Brief Card (< 10:00, readable from 4 meters)
    if (morning && weather != null && !center && !unavailable) {
      drawMorningCard(c, w, h, day);
    }
  }

  private void drawSlotDigit(Canvas c, float x, float top, float w, float h, int idx, long upMs) {
    float t = digitAnimStart[idx] > 0
        ? Math.min(1f, (upMs - digitAnimStart[idx]) / (float) CLOCK_ROLL_MS)
        : 1f;
    float eased = easeOutCubic(t);
    float baselineOffset = h * 0.86f;

    c.save();
    c.clipRect(x - 12f, top, x + w + 12f, top + h);
    if (eased < 1f) {
      float prevX = x + (w - digitWidths[prevDigits[idx] - '0']) * 0.5f;
      float oldY = top + baselineOffset - eased * h;
      textPaint.setAlpha(Math.round((1f - eased) * 255f));
      c.drawText(prevDigits, idx, 1, prevX, oldY, textPaint);

      float curX = x + (w - digitWidths[curDigits[idx] - '0']) * 0.5f;
      float newY = top + baselineOffset + (1f - eased) * h;
      textPaint.setAlpha(Math.round(eased * 255f));
      c.drawText(curDigits, idx, 1, curX, newY, textPaint);
      textPaint.setAlpha(255);
    } else {
      float curX = x + (w - digitWidths[curDigits[idx] - '0']) * 0.5f;
      c.drawText(curDigits, idx, 1, curX, top + baselineOffset, textPaint);
    }
    c.restore();
  }

  private void drawMorningCard(Canvas c, int w, int h, boolean day) {
    float right = w - 48f;
    float left = right - 490f;
    float top = h - (iceWarning == null ? 196f : 242f);
    rectF.set(left, top, right, h - 44f);
    fillPaint.setColor(day ? 0xD923405E : 0xDC101B2D);
    c.drawRoundRect(rectF, 36, 36, fillPaint);
    strokePaint.setColor(0x42FFFFFF);
    strokePaint.setStrokeWidth(1.2f);
    c.drawRoundRect(rectF, 36, 36, strokePaint);
    glyphs.draw(c, weather.currentCode, weather.currentIsDay, left + 61, top + 55, 66);
    textPaint.setColor(0xFFFFFFFF);
    textPaint.setTextSize(64);
    c.drawText(compactTemp, left + 108, top + 78, textPaint);
    textPaint.setTextSize(25);
    float cityWidth = textPaint.measureText(weather.city);
    if (cityWidth > 200) textPaint.setTextSize(25 * 200 / cityWidth);
    c.drawText(weather.city, right - 28 - textPaint.measureText(weather.city), top + 65, textPaint);
    textPaint.setTextSize(23);
    float width = textPaint.measureText(morningDetail);
    if (width > 434) textPaint.setTextSize(23 * 434 / width);
    c.drawText(morningDetail, left + 28, top + 123, textPaint);
    if (iceWarning != null) {
      textPaint.setTextSize(22);
      textPaint.setColor(0xFFFFE6A6);
      c.drawText(FrameRegion.text("Możliwa gołoledź", "Possible ice"), left + 28, top + 165, textPaint);
    }
  }

  private void drawPinnedNote(Canvas c, int w, long upMs) {
    FrameModels.FrameNote note = noteDismissing ? departingNote : activeNote();
    if (note == null || (note.text == null && pinnedDrawingBmp == null)) {
      noteCardRect.setEmpty();
      return;
    }

    boolean isDrawing = note.drawingDataUrl != null && pinnedDrawingBmp != null;
    float cardW = isDrawing ? 240f : 380f;
    float cardH = isDrawing ? 240f : 140f;

    StaticLayout textLayout = pinnedLayout;
    if (!isDrawing && textLayout != null) cardH = Math.max(96f, textLayout.getHeight() + 44f);

    float left = w - 48f - cardW;
    float top = isWinterActive() ? 100f : 56f;
    noteCardRect.set(left, top, left + cardW, top + cardH);

    float enterT = noteEnterStartMs > 0
        ? easeOutCubic(Math.min(1f, (upMs - noteEnterStartMs) / 220f))
        : 1f;
    float dismissT = noteDismissing ? easeOutCubic(Math.min(1f, (upMs - noteDismissStartMs) / 220f)) : 0f;
    float pressScale = noteCardPressed ? 0.96f : 1f;
    float scale = (0.92f + 0.08f * enterT) * (1f - 0.08f * dismissT) * pressScale;
    int alpha = Math.round(enterT * (1f - dismissT) * 255f);

    c.save();
    float offsetY = (1f - enterT) * -8f + dismissT * -10f;
    if (offsetY != 0f || scale != 1f) {
      c.translate(0, offsetY);
      c.scale(scale, scale, noteCardRect.centerX(), noteCardRect.centerY());
    }
    if (isDrawing) {
      c.rotate(-1.5f, noteCardRect.centerX(), noteCardRect.centerY());
    }

    if (isDrawing) {
      c.save();
      clipNote.rewind();
      clipNote.addRoundRect(noteCardRect, 20f, 20f, Path.Direction.CW);
      c.clipPath(clipNote);
      bmpPaint.setAlpha(alpha);
      c.drawBitmap(pinnedDrawingBmp, null, noteCardRect, bmpPaint);
      bmpPaint.setAlpha(255);
      c.restore();
      strokePaint.setColor((0x00000000) | (Math.round(alpha * 0.18f) << 24));
      strokePaint.setStrokeWidth(1.5f);
      c.drawRoundRect(noteCardRect, 20f, 20f, strokePaint);
    } else if (textLayout != null) {
      fillPaint.setColor((0x00FFF6D6) | (alpha << 24));
      c.drawRoundRect(noteCardRect, 20f, 20f, fillPaint);
      strokePaint.setColor((0x00D9A92E) | (Math.round(alpha * 0.55f) << 24));
      strokePaint.setStrokeWidth(1.5f);
      c.drawRoundRect(noteCardRect, 20f, 20f, strokePaint);
      c.save();
      c.translate(left + 26f, top + 22f);
      notePaint.setColor((0x001C1917) | (alpha << 24));
      textLayout.draw(c);
      c.restore();
    }

    // 2-step confirm overlay (smooth 180ms fade + circle scale; custom vector icons)
    if (noteConfirmOpen && !noteDismissing) {
      float confirmT = easeOutCubic(Math.min(1f, (upMs - noteConfirmStartMs) / 180f));
      fillPaint.setColor((0x00141210) | (Math.round(confirmT * 165f) << 24));
      c.drawRoundRect(noteCardRect, 20f, 20f, fillPaint);

      float cy = noteCardRect.centerY();
      float cx1 = noteCardRect.centerX() - 44f;
      float cx2 = noteCardRect.centerX() + 44f;
      float r = 32f * (0.88f + 0.12f * confirmT);
      noteCancelRect.set(cx1 - 32f, cy - 32f, cx1 + 32f, cy + 32f);
      noteTrashRect.set(cx2 - 32f, cy - 32f, cx2 + 32f, cy + 32f);

      int circleAlpha = Math.round(confirmT * 255f);
      // Left: Cancel circle + 3s white countdown arc + custom vector Close icon
      fillPaint.setColor((0x0022262E) | (Math.round(confirmT * 235f) << 24));
      c.drawCircle(cx1, cy, r, fillPaint);
      strokePaint.setColor((0x00FFFFFF) | (Math.round(confirmT * 56f) << 24));
      strokePaint.setStrokeWidth(3.5f);
      c.drawCircle(cx1, cy, r - 3f, strokePaint);
      float remain = Math.max(0f, 1f - (upMs - noteConfirmStartMs) / (float) NOTE_CONFIRM_MS);
      strokePaint.setColor((0x00FFFFFF) | (circleAlpha << 24));
      rectF.set(cx1 - (r - 3f), cy - (r - 3f), cx1 + (r - 3f), cy + (r - 3f));
      c.drawArc(rectF, -90f, 360f * remain, false, strokePaint);
      icons.draw(c, UiIcons.Kind.CLOSE, cx1, cy, 28f, (0x00FFFFFF) | (circleAlpha << 24));

      // Right: Red Trash button + custom vector Trash icon
      fillPaint.setColor((0x00FF453A) | (circleAlpha << 24));
      c.drawCircle(cx2, cy, r, fillPaint);
      icons.draw(c, UiIcons.Kind.TRASH, cx2, cy, 29f, (0x00FFFFFF) | (circleAlpha << 24));
    }
    c.restore();
  }

  private void drawWeatherOverlay(Canvas c, int w, int h) {
    float offset = (1f - weatherProgress) * 26f;
    c.save();
    c.translate(0, offset);
    c.scale(w / 1280f, h / 800f);
    if (weatherProgress < 1f) c.saveLayerAlpha(0, 0, 1280, 800, Math.round(255 * weatherProgress));
    if (forecast != null) forecast.draw(c, SystemClock.uptimeMillis());
    else {
      dstRect.set(0, 0, 1280, 800);
      c.drawBitmap(isDayMode() ? ambientDayBmp : ambientNightBmp, null, dstRect, bmpPaint);
      c.drawColor(0x69051C39);
      fillPaint.setColor(0x4406152B);
      c.drawRoundRect(Forecast.NOTE, 31, 31, fillPaint);
      c.drawRoundRect(Forecast.CLOSE, 31, 31, fillPaint);
      actions.draw(c, UiIcons.Kind.CLOSE, 1207, 63, 28, 0xFFFFFFFF);
      actions.draw(c, UiIcons.Kind.PEN, 997, 63, 28, 0xFFFFFFFF);
      textPaint.setTextAlign(Paint.Align.CENTER);
      textPaint.setColor(0xFFFFFFFF);
      textPaint.setTextSize(23);
      c.drawText(FrameRegion.text("Karteczka", "Note"), 1081, 71, textPaint);
      textPaint.setTextSize(42);
      c.drawText(unavailable ? FrameRegion.text("Prognoza chwilowo niedostępna", "Forecast temporarily unavailable") : FrameRegion.text("Pobieram prognozę…", "Loading forecast…"), 640, 410, textPaint);
      textPaint.setTextAlign(Paint.Align.LEFT);
    }
    if (leaveNotePressed || closePressed) {
      fillPaint.setColor(0x32FFFFFF);
      c.drawRoundRect(closePressed ? Forecast.CLOSE : Forecast.NOTE, 31, 31, fillPaint);
    }
    if (weatherProgress < 1f) c.restore();
    c.restore();
  }

  private void drawPerfHud(Canvas c) {
    textPaint.setTextSize(14f);
    float tw = textPaint.measureText(hudText);
    rectF.set(12f, 12f, 36f + tw, 40f);
    fillPaint.setColor(0xD60A0C12);
    c.drawRoundRect(rectF, 10f, 10f, fillPaint);
    strokePaint.setColor(0x2EFFFFFF);
    strokePaint.setStrokeWidth(1f);
    c.drawRoundRect(rectF, 10f, 10f, strokePaint);
    textPaint.setColor(measuredFps >= 55 ? 0xFF4CD964 : measuredFps >= 35 ? 0xFFFFD60A : 0xFFFF453A);
    c.drawText(hudText, 24f, 31f, textPaint);
  }

  private static float easeOutCubic(float t) {
    float inv = 1f - t;
    return 1f - inv * inv * inv;
  }
}
