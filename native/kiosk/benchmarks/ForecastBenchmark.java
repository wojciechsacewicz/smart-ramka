package app.smartramka;

import android.app.Activity;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.MotionEvent;
import java.io.File;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowSystemClock;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, qualifiers = "w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ForecastBenchmark {
  private static String payload(int temperature, int nextHour, boolean day) throws Exception {
    JSONObject current = new JSONObject().put("at", "2026-12-14T09:30:00Z").put("code", 2)
        .put("isDay", day).put("temperature", temperature).put("feelsLike", 2).put("windKmh", 12);
    JSONArray days = new JSONArray(), hours = new JSONArray();
    int[] codes = {2, 61, 71, 3, 45, 0, 1};
    for (int i = 0; i < codes.length; i++) {
      String date = "2026-12-" + (14 + i);
      days.put(new JSONObject().put("date", date).put("code", codes[i]).put("low", 1-i%5)
          .put("high", 5-i%4).put("precipitationProbability", i == 1 ? 80 : 0)
          .put("sunrise", date + "T07:00:00Z").put("sunset", date + "T14:30:00Z"));
      for (int h = 0; h < 24; h++) {
        hours.put(new JSONObject().put("at", date + String.format(Locale.US, "T%02d:00:00Z", h))
            .put("code", codes[i]).put("temperature", i == 0 && h == 10 ? nextHour : 5 - Math.abs(12-h)/2)
            .put("precipitationProbability", i == 1 ? 60 : 0));
      }
    }
    JSONObject data = new JSONObject().put("current", current).put("daily", days).put("hourly", hours);
    return new JSONObject().put("data", data).toString();
  }

  private static CloudApiClient.WeatherData week(int temperature, int nextHour, boolean day) throws Exception {
    return CloudApiClient.parseWeather(new JSONObject(payload(temperature, nextHour, day)));
  }

  private static Forecast render(CloudApiClient.WeatherData w, Forecast previous) {
    return new Forecast(RuntimeEnvironment.getApplication().getAssets(), w, previous);
  }

  private static Bitmap draw(Forecast f) {
    Bitmap bitmap = Bitmap.createBitmap(1280, 800, Bitmap.Config.ARGB_8888);
    f.draw(new Canvas(bitmap), 10000);
    return bitmap;
  }

  private static void measure(String name, CloudApiClient.WeatherData a, CloudApiClient.WeatherData b, boolean reuse) {
    ThreadMXBean clock = ManagementFactory.getThreadMXBean();
    long[] samples = new long[15];
    Forecast previous = null;
    for (int i = -4; i < samples.length; i++) {
      long start = clock.getCurrentThreadCpuTime();
      previous = render(i % 2 == 0 ? a : b, reuse ? previous : null);
      if (i >= 0) samples[i] = clock.getCurrentThreadCpuTime() - start;
    }
    Arrays.sort(samples);
    System.out.printf(Locale.US, "%s median thread CPU %.3f ms%n", name, samples[7] / 1e6);
  }

  private static void refresh(boolean reuse) throws Exception {
    String[] bodies = {payload(4, 3, true), payload(4, 6, true)};
    Bitmap screen = Bitmap.createBitmap(1280, 800, Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(screen);
    ThreadMXBean clock = ManagementFactory.getThreadMXBean();
    long[] samples = new long[15];
    Forecast previous = null;
    for (int i = -4; i < samples.length; i++) {
      long start = clock.getCurrentThreadCpuTime();
      CloudApiClient.WeatherData w = CloudApiClient.parseWeather(new JSONObject(bodies[i & 1]));
      previous = render(w, reuse ? previous : null);
      previous.draw(canvas, 10000);
      if (i >= 0) samples[i] = clock.getCurrentThreadCpuTime() - start;
    }
    Arrays.sort(samples);
    System.out.printf(Locale.US, "JSON to pixels, reuse=%s, median CPU %.3f ms%n", reuse, samples[7] / 1e6);
  }

  private static void tick(int ms) {
    for (int i = 0; i < ms; i += 16) {
      ShadowSystemClock.advanceBy(Duration.ofMillis(16));
      Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
  }

  private static void tap(StandByView view, int x, int y) {
    view.onTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, y, 0));
    view.onTouchEvent(MotionEvent.obtain(0, 20, MotionEvent.ACTION_UP, x, y, 0));
  }

  @Test public void refreshAndExplore() throws Exception {
    AssetManager assets = RuntimeEnvironment.getApplication().getAssets();
    assets.getClass().getMethod("addAssetPath", String.class).invoke(assets, new File("build/base.apk").getAbsolutePath());
    CloudApiClient.WeatherData a = week(4, 3, true), b = week(4, 6, true), c = week(5, 6, true);
    refresh(false);
    refresh(true);
    measure("Full rebuild", a, b, false);
    measure("Hourly change", a, b, true);
    measure("Current temperature change", b, c, true);
    Forecast previous = render(a, null);
    for (CloudApiClient.WeatherData next : new CloudApiClient.WeatherData[]{b, c, week(5, 6, false), a}) {
      Forecast updated = render(next, previous);
      Bitmap frame = draw(updated);
      Assert.assertTrue(frame.sameAs(draw(render(next, null))));
      Assert.assertFalse(frame.sameAs(draw(previous)));
      previous = updated;
    }

    ShadowChoreographer.setPaused(true);
    ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
    Activity host = Robolectric.buildActivity(Activity.class).setup().get();
    StandByView view = new StandByView(host, new StandByView.Listener() {
      public void onOpenNoteComposer() { Assert.fail(); }
      public void onClearNote() { Assert.fail(); }
      public void onThemeChanged(boolean day) {}
    });
    view.setDebugOverrides(false, false, false, false, false);
    view.setWeather(a, previous);
    host.setContentView(view);
    view.layout(0, 0, 1280, 800);
    tap(view, 400, 300);
    tick(512);
    JSONObject stats = new JSONObject();
    view.appendFrameStats(stats);
    Assert.assertEquals("forecast", stats.getString("screen"));
    int frames = stats.getInt("sampleFrames");
    tick(2000);
    view.appendFrameStats(stats);
    Assert.assertEquals(frames, stats.getInt("sampleFrames"));
    tap(view, 700, 190);
    tick(1000);
    view.appendFrameStats(stats);
    Assert.assertTrue(stats.getInt("sampleFrames") > frames);
    view.weatherBack();
    tick(11000);
    view.appendFrameStats(stats);
    Assert.assertEquals("forecast", stats.getString("screen"));
    tick(20000);
    view.appendFrameStats(stats);
    Assert.assertEquals("clock", stats.getString("screen"));
    tap(view, 400, 300);
    tick(11000);
    view.appendFrameStats(stats);
    Assert.assertEquals("clock", stats.getString("screen"));
  }
}
