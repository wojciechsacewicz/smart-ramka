package app.smartramka;

import android.content.res.AssetManager;
import android.graphics.*;
import java.text.SimpleDateFormat;
import java.util.Locale;
import java.io.InputStream;
import java.io.IOException;
import java.util.Random;
import java.util.List;
import android.view.MotionEvent;
import android.os.SystemClock;
import static app.smartramka.FrameModels.formatTemp;

final class Forecast {
  static final RectF NOTE = new RectF(964, 32, 1160, 94);
  static final RectF CLOSE = new RectF(1176, 32, 1238, 94);
  static final class CloseTarget {
    static boolean accepts(float x, float y, boolean releasing) {
      int slop = releasing ? 12 : 0;
      return x >= 1168 - slop && x < 1260 + slop && y >= 12 - slop && y < 106 + slop;
    }
  }

  private static final int SOFT = 0xD6FFFFFF;
  private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
  private final WeatherGlyphs glyphs = new WeatherGlyphs();
  private final UiIcons icons = new UiIcons();
  private final Typeface face;
  private final AssetManager assets;
  private BitmapShader frost;
  private Bitmap overcast;
  Glass.Editor editor;
  private Bitmap background, current, rows, previousSky;
  private final Rect frame = new Rect(0, 0, 1280, 800);
  private final Bitmap[] daylight = new Bitmap[WeatherScene.values().length];
  private Bitmap live;
  private WeatherScene liveScene;
  private String lastUpdate;
  private boolean explored;
  private float snapDuration;
  private long sceneStart;
  private WeatherScene scene;
  private final Paint particles = new Paint(Paint.ANTI_ALIAS_FLAG);
  private FrameModels.WeatherData data;
  private final RectF daysBox = new RectF(590, 110, 1238, 513);
  private final RectF hoursBox = new RectF(42, 531, 1238, 770);
  private final RectF back = new RectF(44, 32, 202, 94);
  private final RectF selection = new RectF();
  private final Paint image = new Paint(Paint.FILTER_BITMAP_FLAG);
  private static final float STEP = 146;
  private int selected = -1;
  private float scroll, startX, startY, initialScroll, speed, lastX, target, snapFrom;
  private long lastTime, snapStart, changeStart;
  private boolean tracking, moved;
  private String heading, range, description, sunTimes, rain;
  private final Typeface thin;
  private final String[] dayNames;

  Forecast(AssetManager assets, FrameModels.WeatherData w, Forecast previous) {
    this.assets = assets;
    FrameFonts fonts = FrameFonts.get(assets);
    face = fonts.text;
    thin = fonts.temperature;
    p.setTypeface(face);
    p.setTextAlign(Paint.Align.CENTER);
    data = w;
    dayNames = previous != null && sameDates(previous.data, w) ? previous.dayNames : dayNames(w);
    scene = liveScene = WeatherScene.forCode(w.currentCode);
    if (previous != null && previous.liveScene == liveScene && previous.data.currentIsDay == w.currentIsDay) {
      live = previous.live;
      editor = previous.editor;
    } else {
      live = landscape(scene, w.currentIsDay, true);
    }
    background = live;
    for (FrameModels.WeatherDay day : w.daily) {
      WeatherScene sky = WeatherScene.forCode(day.code);
      if (daylight[sky.ordinal()] == null) {
        Bitmap cached = previous == null ? null : previous.daylight[sky.ordinal()];
        if (cached != null && cached == previous.live) cached = null;
        if (w.currentIsDay && sky == liveScene) cached = live;
        daylight[sky.ordinal()] = cached != null ? cached : landscape(sky, true, false);
      }
    }
    if (overcast != null) {
      overcast.recycle();
      overcast = null;
    }
    frost = null;
    scene = liveScene;
    if (w.stale) markStale();
    if (previous != null && dayNames == previous.dayNames && sameRows(previous.data, w)) {
      rows = previous.rows;
    } else {
      rows = Bitmap.createBitmap(648, 403, Bitmap.Config.ARGB_8888);
      Canvas c = new Canvas(rows);
      c.translate(-590, -110);
      days(c, w);
    }
    if (previous != null && sameCurrent(previous.data, w)) {
      current = previous.current;
    } else {
      current = Bitmap.createBitmap(580, 512, Bitmap.Config.ARGB_8888);
      drawCurrent(new Canvas(current), w);
    }
    reset();
  }

  private static boolean sameRows(FrameModels.WeatherData a, FrameModels.WeatherData b) {
    if (a.currentTemp != b.currentTemp) return false;
    for (int i = 0; i < a.daily.size(); i++) {
      FrameModels.WeatherDay x = a.daily.get(i), y = b.daily.get(i);
      if (x.code != y.code || x.low != y.low || x.high != y.high
          || x.precipProb != y.precipProb) return false;
    }
    return true;
  }

  private static boolean sameCurrent(FrameModels.WeatherData a, FrameModels.WeatherData b) {
    return a.city.equals(b.city) && a.currentCode == b.currentCode && a.currentIsDay == b.currentIsDay
        && a.currentTemp == b.currentTemp && a.feelsLike == b.feelsLike && a.windKmh == b.windKmh
        && (FrameModels.detectIceRisk(a) == null) == (FrameModels.detectIceRisk(b) == null);
  }

  private void drawCurrent(Canvas c, FrameModels.WeatherData w) {
    label(c, w.city, 311, 134, 43, Color.WHITE, 500);
    p.setTypeface(thin);
    label(c, formatTemp(w.currentTemp), 331, 306, 192, Color.WHITE, 505);
    p.setTypeface(face);
    String condition = FrameModels.weatherLabel(w.currentCode, w.currentIsDay);
    p.setTextSize(32);
    float width = Math.min(430, p.measureText(condition));
    glyphs.draw(c, w.currentCode, w.currentIsDay, 290 - width / 2, 363, 62);
    label(c, condition, 343, 374, 32, Color.WHITE, 430);
    String ice = FrameModels.detectIceRisk(w);
    String detail = FrameRegion.text("Odczuwalna ", "Feels like ") + formatTemp(w.feelsLike);
    if (w.windKmh >= 20) detail += FrameRegion.text("   ·   Wiatr ", "   ·   Wind ") + Math.round(w.windKmh) + " km/h";
    label(c, detail, 311, 419, 25, SOFT, 525);
    if (ice != null) {
      p.setColor(0x70052039);
      c.drawRoundRect(180, 439, 442, 490, 26, 26, p);
      icons.draw(c, UiIcons.Kind.SNOWFLAKE, 210, 464, 24, 0xFFBBE8FF);
      label(c, FrameRegion.text("Możliwa gołoledź", "Possible ice"), 328, 472, 22, Color.WHITE, 198);
    }
  }

  void markStale() {
    SimpleDateFormat time = new SimpleDateFormat("dd.MM · HH:mm", Locale.US);
    time.setTimeZone(java.util.TimeZone.getTimeZone(data.timezone));
    lastUpdate = FrameRegion.text("Ostatnia aktualizacja  ", "Last updated  ") + time.format(new java.util.Date(data.updatedAt));
  }

  private Bitmap landscape(WeatherScene kind, boolean day, boolean full) {
    scene = kind;
    Bitmap bitmap = Bitmap.createBitmap(full ? 1280 : 640, full ? 800 : 400, Bitmap.Config.ARGB_8888);
    Canvas c = new Canvas(bitmap);
    if (!full) c.scale(.5f, .5f);
    sky(c, day);
    Bitmap sky = Bitmap.createScaledBitmap(bitmap, 320, 200, true);
    if (full) editor = new Glass.Editor(sky, day);
    Glass lens = new Glass(sky);
    Bitmap soft = sky;
    for (int size = 160; size >= 40; size /= 2) {
      soft = Bitmap.createScaledBitmap(soft, size, size * 5 / 8, true);
    }
    frost = new BitmapShader(soft, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
    Matrix scale = new Matrix();
    scale.setScale(32, 32);
    frost.setLocalMatrix(scale);
    p.setFilterBitmap(true);
    panel(c, daysBox, 36);
    panel(c, hoursBox, 40);
    lens.draw(c, NOTE);
    lens.draw(c, CLOSE);
    return bitmap;
  }

  boolean explored() { return explored; }

  private void days(Canvas c, FrameModels.WeatherData w) {
    int count = w.daily.size();
    if (count == 0) { label(c, FrameRegion.text("Brak prognozy tygodniowej", "Weekly forecast unavailable"), 914, 318, 26, SOFT, 550); return; }

    double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
    for (FrameModels.WeatherDay day : w.daily) {
      min = Math.min(min, day.low);
      max = Math.max(max, day.high);
    }
    float scale = (float) (160 / Math.max(1, max - min));
    for (int i = 0; i < count; i++) {
      FrameModels.WeatherDay day = w.daily.get(i);
      float y = daysBox.top + (i + 0.5f) * daysBox.height() / count;
      if (i > 0) line(c, 618, y - daysBox.height() / (2 * count), 1210);
      p.setTextAlign(Paint.Align.LEFT);
      label(c, dayNames[i], 624, y + 9, 25, Color.WHITE, 157);
      p.setTextAlign(Paint.Align.CENTER);
      boolean wet = day.precipProb >= 30;
      glyphs.draw(c, day.code, true, wet ? 804 : 817, y, 42);
      if (wet) label(c, Math.round(day.precipProb) + "%", 848, y + 6, 16, 0xFFA8EDFF, 65);
      label(c, formatTemp(day.low), 909, y + 9, 26, SOFT, 68);
      label(c, formatTemp(day.high), 1162, y + 9, 26, Color.WHITE, 68);
      p.setColor(0x41001A36);
      c.drawRoundRect(950, y - 5, 1120, y + 5, 5, 5, p);
      float left = 950 + (float)(day.low - min) * scale;
      float right = 960 + (float)(day.high - min) * scale;
      p.setColor(Color.WHITE);
      p.setShader(new LinearGradient(left, 0, right, 0, temperatureColor(day.low),
          temperatureColor(day.high), Shader.TileMode.CLAMP));
      c.drawRoundRect(left, y - 5, right, y + 5, 5, 5, p);
      p.setShader(null);
      c.save();
      c.rotate(180, 1207, y);
      icons.draw(c, UiIcons.Kind.BACK, 1207, y, 18, 0x9FFFFFFF);
      c.restore();
      if (i == 0) {
        float x = Math.max(left + 5, Math.min(right - 5, 955 + (float)(w.currentTemp - min) * scale));
        p.setColor(0xFF234F81);
        c.drawCircle(x, y, 8, p);
        p.setColor(Color.WHITE);
        c.drawCircle(x, y, 5, p);
      }
    }
  }

  private int temperatureColor(double t) {
    return Color.HSVToColor(new float[]{(float)Math.max(6, Math.min(245, 180 - t * 5)), 0.64f, 1});
  }

  private static boolean sameDates(FrameModels.WeatherData a, FrameModels.WeatherData b) {
    if (a.daily.size() != b.daily.size()) return false;
    for (int i = 0; i < a.daily.size(); i++) {
      if (!a.daily.get(i).date.equals(b.daily.get(i).date)) return false;
    }
    return true;
  }

  private static String[] dayNames(FrameModels.WeatherData w) {
    String[] names = new String[w.daily.size()];
    SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
    SimpleDateFormat weekday = new SimpleDateFormat("EEEE", FrameRegion.locale());
    for (int i = 0; i < names.length; i++) {
      String iso = w.daily.get(i).date;
      if (i == 0) names[i] = FrameRegion.text("Dziś", "Today");
      else if (i == 1) names[i] = FrameRegion.text("Jutro", "Tomorrow");
      else {
        try {
          String name = weekday.format(date.parse(iso));
          names[i] = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        } catch (java.text.ParseException ignored) { names[i] = iso; }
      }
    }
    return names;
  }

  void restore(Forecast previous) {
    if (previous.selected >= 0) {
      String selectedDate = previous.data.daily.get(previous.selected).date;
      for (int i = 0; i < data.daily.size(); i++) {
        if (data.daily.get(i).date.equals(selectedDate)) select(i);
      }
    }
    scroll = previous.selected >= 0 && selected < 0 ? 0 : clamp(previous.scroll);
    explored = previous.explored;
    previousSky = null;
    changeStart = 0;
  }

  void reset() {
    selected = -1;
    scene = liveScene;
    background = live;
    previousSky = null;
    explored = false;
    tracking = moved = false;
    scroll = speed = 0;
    snapStart = changeStart = 0;
  }

  private List<FrameModels.WeatherHour> hours() {
    return selected < 0 ? data.hourly : data.daily.get(selected).hours;
  }

  private void select(int day) {
    selected = day;
    explored = true;
    scene = day < 0 ? liveScene : WeatherScene.forCode(data.daily.get(day).code);
    Bitmap next = day < 0 ? live : daylight[scene.ordinal()];
    if (next != background) {
      previousSky = background;
      background = next;
      sceneStart = SystemClock.uptimeMillis();
    }
    scroll = 0;
    snapStart = 0;
    changeStart = SystemClock.uptimeMillis();
    if (day < 0) return;
    FrameModels.WeatherDay d = data.daily.get(day);
    heading = dayNames[day] + ", " + d.date.substring(8) + "." + d.date.substring(5, 7);
    range = formatTemp(d.low) + " – " + formatTemp(d.high);
    description = FrameModels.weatherLabel(d.code, true);
    sunTimes = d.sunrise.isEmpty() || d.sunset.isEmpty() ? "" : FrameRegion.text("Wschód ", "Sunrise ") + d.sunrise + FrameRegion.text("   ·   Zachód ", "   ·   Sunset ") + d.sunset;
    rain = d.precipProb >= 20 ? FrameRegion.text("Szansa opadów ", "Chance of rain ") + Math.round(d.precipProb) + "%" : "";
    float row = daysBox.height() / data.daily.size();
    float top = daysBox.top + day * row;
    selection.set(599, top + 3, 1229, top + row - 3);
  }

  boolean backToNow() {
    if (selected < 0) return false;
    select(-1);
    return true;
  }

  boolean tracking() { return tracking; }

  private float clamp(float x) {
    return Math.max(0, Math.min(x, (hours().size() - 8) * STEP));
  }

  boolean touch(MotionEvent e, float x, float y) {
    int action = e.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN) {
      tracking = hoursBox.contains(x, y) || daysBox.contains(x, y) || selected >= 0 && back.contains(x, y);
      if (!tracking) return false;
      startX = lastX = x;
      startY = y;
      lastTime = e.getEventTime();
      initialScroll = scroll;
      moved = false;
      speed = 0;
      snapStart = 0;
    }
    if (!tracking) return false;
    if (action == MotionEvent.ACTION_CANCEL) {
      scroll = clamp(scroll);
      tracking = false;
      return true;
    }
    if (Math.abs(x - startX) > 9 || Math.abs(y - startY) > 9) moved = true;
    if (hoursBox.contains(startX, startY) && hours().size() > 8) {
      if (action == MotionEvent.ACTION_MOVE && moved) {
        long dt = e.getEventTime() - lastTime;
        if (dt > 0) speed = 0.35f * speed + 0.65f * (lastX - x) / dt;
        lastTime = e.getEventTime();
        lastX = x;
        explored = true;
        float raw = initialScroll + startX - x;
        float edge = clamp(raw);
        float over = raw - edge;
        scroll = edge + over * .42f / (1 + Math.abs(over) / 180);
      }
      if (action == MotionEvent.ACTION_UP) {
        float drift = e.getEventTime() - lastTime < 85 ? Math.max(-700, Math.min(700, speed * 155)) : 0;
        target = clamp(Math.round((scroll + drift) / STEP) * STEP);
        snapFrom = scroll;
        snapDuration = Math.max(165, Math.min(490, 155 + Math.abs(target-scroll)*.5f));
        snapStart = SystemClock.uptimeMillis();
      }
    } else if (action == MotionEvent.ACTION_UP && !moved) {
      if (daysBox.contains(startX, startY) && daysBox.contains(x, y)) {
        int day = (int)((y - daysBox.top) * data.daily.size() / daysBox.height());
        if (day < data.daily.size()) select(day == selected ? -1 : day);
      } else if (back.contains(startX, startY) && back.contains(x, y)) backToNow();
    }
    if (action == MotionEvent.ACTION_UP) tracking = false;
    return true;
  }

  void draw(Canvas c, long now) {
    if (previousSky != null) {
      float t = Math.min(1, (now - sceneStart) / 290f);
      if (t >= 1) previousSky = null;
      else {
        c.drawBitmap(previousSky, null, frame, image);
        image.setAlpha(Math.round(255*t));
      }
    }
    c.drawBitmap(background, null, frame, image);
    image.setAlpha(255);
    if (selected >= 0) {
      p.setColor(0x38FFFFFF);
      c.drawRoundRect(selection, 26, 26, p);
    }
    c.drawBitmap(rows, 590, 110, image);
    icons.draw(c, UiIcons.Kind.CLOSE, 1207, 63, 28, Color.WHITE);
    icons.draw(c, UiIcons.Kind.PEN, 997, 63, 28, Color.WHITE);
    label(c, FrameRegion.text("Karteczka", "Note"), 1081, 71, 23, Color.WHITE, 134);
    if (lastUpdate != null) label(c, lastUpdate, 548, 70, 21, Color.WHITE, 520);
    atmosphere(c, now);
    if (snapStart != 0) {
      float left = Math.max(0, 1 - (now - snapStart) / snapDuration);
      scroll = target + (snapFrom - target) * left * left * left;
      if (left == 0) snapStart = 0;
    }
    float t = Math.max(0, 1 - (now - changeStart) / 230f);
    c.save();
    c.translate(0, 14 * t * t * t);
    if (selected < 0) {
      c.drawBitmap(current, 0, 0, image);
    } else {
      FrameModels.WeatherDay d = data.daily.get(selected);
      p.setColor(0x68051E40);
      c.drawRoundRect(back, 31, 31, p);
      p.setStyle(Paint.Style.STROKE);
      p.setColor(0x60FFFFFF);
      c.drawRoundRect(back, 31, 31, p);
      p.setStyle(Paint.Style.FILL);
      icons.draw(c, UiIcons.Kind.BACK, 77, 63, 24, Color.WHITE);
      label(c, FrameRegion.text("Teraz", "Now"), 135, 71, 23, Color.WHITE, 92);
      label(c, heading, 311, 158, 37, Color.WHITE, 510);
      p.setTypeface(thin);
      label(c, range, 311, 270, 104, Color.WHITE, 520);
      p.setTypeface(face);
      p.setTextSize(30);
      glyphs.draw(c, d.code, true, 290 - Math.min(420, p.measureText(description)) / 2, 330, 60);
      label(c, description, 343, 340, 30, Color.WHITE, 420);
      label(c, sunTimes, 311, 401, 25, SOFT, 520);
      label(c, rain, 311, 447, 24, 0xFFB8F2FF, 480);
    }
    c.restore();
    List<FrameModels.WeatherHour> slots = hours();
    int count = slots.size();
    if (count == 0) {
      label(c, FrameRegion.text("Brak prognozy godzinowej na ten dzień", "No hourly forecast for this day"), 640, 660, 26, SOFT, 1100);
      return;
    }
    c.save();
    c.clipRect(56, 535, 1224, 762);
    float step = count < 8 ? 1168f / count : STEP;
    int first = Math.max(0, (int)(scroll / step));
    for (int i = first; i < Math.min(count, first + 10); i++) {
      FrameModels.WeatherHour h = slots.get(i);
      float x = 56 + (i + 0.5f) * step - scroll;
      boolean tomorrow = selected < 0 && !data.daily.isEmpty() && !h.date.equals(data.daily.get(0).date);
      if (tomorrow && (i == first || !slots.get(i - 1).date.equals(h.date))) {
        label(c, FrameRegion.text("Jutro", "Tomorrow"), x, 554, 16, 0xFFBAE8FF, 115);
      }
      label(c, h.localTime, x, 584, 24, SOFT, 122);
      glyphs.draw(c, h.code, h.daylight, x, 632, 62);
      label(c, h.chance, x, 681, 19, 0xFFA8EDFF, 106);
      label(c, h.degrees, x, 723, 36, Color.WHITE, 120);
    }
    c.restore();
    if (count > 8) {
      p.setColor(0x36FFFFFF);
      c.drawRoundRect(520, 744, 760, 749, 3, 3, p);
      float left = 520 + 240 * clamp(scroll) / (count * STEP);
      p.setColor(0xBEFFFFFF);
      c.drawRoundRect(left, 744, left + 240 * 8 / count, 749, 3, 3, p);
    }
  }

  private void panel(Canvas c, RectF b, float radius) {
    p.setColor(Color.WHITE);
    p.setShader(frost);
    c.drawRoundRect(b, radius, radius, p);
    p.setShader(null);
    p.setColor(0x7406284B);
    c.drawRoundRect(b, radius, radius, p);
    p.setColor(Color.WHITE);
    p.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom, 0x14FFFFFF, 0x04FFFFFF, Shader.TileMode.CLAMP));
    c.drawRoundRect(b, radius, radius, p);
    p.setShader(null);
    p.setStyle(Paint.Style.STROKE);
    p.setStrokeWidth(1.3f);
    p.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom,
        new int[]{0x42FFFFFF, 0x14FFFFFF, 0x09FFFFFF, 0x28FFFFFF}, null, Shader.TileMode.CLAMP));
    c.drawRoundRect(b, radius, radius, p);
    p.setShader(null);
    p.setStyle(Paint.Style.FILL);
  }

  private void label(Canvas c, String text, float x, float y, float size, int color, float limit) {
    p.setTextSize(size);
    float width = p.measureText(text);
    if (width > limit) p.setTextSize(size * limit / width);
    p.setColor(color);
    c.drawText(text, x, y, p);
  }

  private void line(Canvas c, float x, float y, float end) {
    p.setColor(0x36FFFFFF);
    c.drawRect(x, y, end, y + 1, p);
  }

  private void sky(Canvas c, boolean day) {
    boolean open = scene == WeatherScene.CLEAR || scene == WeatherScene.LIGHT_CLOUD;
    String asset = open ? (day ? "sky-day.jpg" : "sky-night.jpg") : "sky-overcast.jpg";
    if (scene == WeatherScene.CLEAR) {
      p.setShader(new LinearGradient(0, 0, 0, 800, day ? 0xFF075DA8 : 0xFF030D26,
          day ? 0xFF67BEF3 : 0xFF254D82, Shader.TileMode.CLAMP));
      c.drawPaint(p);
      p.setShader(null);
    } else if (!open && overcast != null) {
      c.drawBitmap(overcast, 0, 0, p);
    } else {
      try (InputStream stream = assets.open(asset)) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap sky = BitmapFactory.decodeStream(stream, null, options);
        if (sky == null) throw new IOException("Sky unavailable");
        c.drawBitmap(sky, 0, 0, p);
        if (open) sky.recycle();
        else overcast = sky;
      } catch (IOException e) {
        c.drawColor(day ? 0xFF236FAD : 0xFF102345);
      }
    }
    c.drawColor(day ? scene.dayTint : scene.nightTint);
    if (scene == WeatherScene.FOG) {
      for (int i = 0; i < 4; i++) {
        p.setShader(new LinearGradient(0, 145 + i * 165, 0, 300 + i * 165,
            new int[]{0x00FFFFFF, 0x3DDFEBF6, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
        c.drawPaint(p);
      }
    }
    if (scene == WeatherScene.STORM || day && open) {
      p.setShader(new RadialGradient(512, 36, 440,
          open ? 0x91FFF0B8 : 0x907B75FF, 0x00FFFFFF, Shader.TileMode.CLAMP));
      c.drawPaint(p);
    }
    p.setShader(new LinearGradient(0, 0, 0, 800, day ? 0x29052145 : 0x08001023,
        day ? 0x80052145 : 0x27001023, Shader.TileMode.CLAMP));
    c.drawPaint(p);
    p.setShader(null);
    if (!day && open) {
      Random random = new Random(73);
      for (int i = 0; i < 145; i++) {
        p.setColor(random.nextInt(135) << 24 | 0xFFFFFF);
        c.drawCircle(random.nextInt(1280), random.nextInt(430), random.nextFloat() + 0.4f, p);
      }
      p.setColor(Color.WHITE);
    }
  }

  private boolean precipitation() {
    return scene == WeatherScene.SNOW || scene == WeatherScene.DRIZZLE || scene == WeatherScene.RAIN
        || scene == WeatherScene.FREEZING || scene == WeatherScene.STORM;
  }

  boolean animating(long now) {
    return precipitation() || previousSky != null || snapStart != 0 || now - changeStart < 230;
  }

  private void atmosphere(Canvas c, long now) {
    if (!precipitation()) return;
    particles.setStrokeCap(Paint.Cap.ROUND);
    particles.setStrokeWidth(scene == WeatherScene.DRIZZLE ? 1 : 1.6f);
    particles.setColor(scene == WeatherScene.SNOW ? 0xA8FFFFFF : 0x60C7E9FF);
    boolean snow = scene == WeatherScene.SNOW;
    boolean mist = scene == WeatherScene.DRIZZLE;
    int count = snow ? 42 : mist ? 32 : 72;
    float length = mist ? 6 : scene == WeatherScene.STORM ? 25 : 16;
    c.save();
    c.clipRect(0, 0, 1280, 526);
    for (int i = 0; i < count; i++) {
      int period = (snow ? 7200 : mist ? 1750 : 930) + i % 6 * (snow ? 600 : 70);
      float y = ((now + i * 731L) % period) * 570f / period - 28;
      float x = (i * 193 % 1360) - y * 0.14f;
      if (x > 580 && y > 98 || y < 102 && (x > 940 || selected >= 0 && x < 220)) continue;
      if (snow) c.drawCircle(x + 13 * (float)Math.sin(y * 0.018 + i), y, 1.4f + i % 3, particles);
      else {
        c.drawLine(x, y, x - length * 0.14f, y + length, particles);
        if (scene == WeatherScene.FREEZING) c.drawCircle(x, y, 2, particles);
      }
    }
    c.restore();
  }
}
