package app.smartramka;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.io.File;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

public class MainActivity extends Activity {
  static final String TAG = "SmartRamka";
  static final long EXIT_HOLD_MS = 1500;
  static final long NAV_CHECK_MS = 5000;
  static final long NAV_REBIND_MS = 1000;
  static final float EXIT_SLOP_PX = 60;
  private static final long WEATHER_CHECK_SEC = 300;

  private final Handler handler = new Handler(Looper.getMainLooper());
  private final Handler rebindHandler = new Handler(Looper.getMainLooper());
  private final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor();
  private final Object serverLock = new Object();

  private FrameLayout rootLayout;
  private StandByView standByView;
  private NoteComposerDialog noteComposer;
  private Glass.Editor editorMaterial;
  private Forecast previousForecast;
  private int syncedRevision = -1;
  private boolean syncedFromLegacy;
  private boolean photoLoading;
  private boolean resumed;
  private volatile boolean destroyed;
  private long nextPhotoAt;
  private FrameModels.WeatherData renderedWeather;
  private FrameModels.WeatherLocation activeWeatherLocation;
  private long renderedHour;
  private boolean savingNote;
  private LocalStore localStore;
  private volatile LocalPanelServer panelServer;
  private WeatherClient weatherClient;
  private File legacyPhotoCacheDir;
  private RemoteControlServer remoteServer;

  private FrameModels.SettingsData latestSettings;
  private List<String> currentPhotoIds;
  private boolean currentPhotosLegacy;
  private int photoCursor;
  private long currentPhotoIntervalMs = 3L * 60 * 60 * 1000;
  private boolean currentIsDay;

  private final int[] exitIds = new int[2];
  private final float[] exitX = new float[2];
  private final float[] exitY = new float[2];
  private boolean exitArmed;

  private final BroadcastReceiver networkChange = new BroadcastReceiver() {
    @Override public void onReceive(Context context, Intent intent) {
      if (wifiConnected()) refreshWeatherNow(false);
    }
  };

  private final Runnable minuteTick = new Runnable() {
    @Override public void run() {
      updateBrightness();
      if (standByView != null) standByView.onMinuteTick();
      scheduleNextMinuteTick();
    }
  };

  private final Runnable photoRotate = new Runnable() {
    @Override public void run() {
      loadNextPhoto();
    }
  };

  private final Runnable showControls = new Runnable() {
    @Override public void run() {
      exitArmed = false;
      Log.i(TAG, "Two-finger hold: opening controls");
      FrameDialog.show(new AlertDialog.Builder(MainActivity.this, currentIsDay
          ? android.R.style.Theme_Material_Light_Dialog_Alert : android.R.style.Theme_Material_Dialog_Alert)
          .setTitle("Smart Ramka " + Deployment.VERSION + (Deployment.LAN_CONTROL
              ? " · " + RemoteControlServer.localLanIp() + ":" + RemoteControlServer.PORT : ""))
          .setItems(new String[] {
              FrameRegion.text("Ekran główny Androida", "Android home"),
              FrameRegion.text("Ustawienia", "Settings"),
              FrameRegion.text("Ustawienia Wi-Fi", "Wi-Fi settings"),
              FrameRegion.text("Odśwież dane", "Refresh"),
              FrameRegion.text("Połącz telefon", "Connect phone")
          }, (dialog, which) -> {
            if (which == 0) openLauncher();
            else if (which == 1) startActivity(new Intent(Settings.ACTION_SETTINGS));
            else if (which == 2) openWifiSettings();
            else if (which == 3) refreshAllNow();
            else openPairingFlow();
          })
          .setNegativeButton(FrameRegion.text("Powrót do ramki", "Back to frame"), null).create(), currentIsDay);
    }
  };

  private void openPairingFlow() {
    LocalPanelServer server = panelServer;
    if (server == null) {
      Toast.makeText(this,
          FrameRegion.text("Panel lokalny jest jeszcze uruchamiany…", "Local panel is still starting…"),
          Toast.LENGTH_SHORT).show();
      return;
    }
    if (!io.isShutdown()) {
      io.execute(() -> server.showPairing(MainActivity.this));
    }
  }

  private void updateBrightness() {
    float target = new NightBrightness(System.currentTimeMillis()).level();
    WindowManager.LayoutParams attributes = getWindow().getAttributes();
    if (Float.compare(attributes.screenBrightness, target) == 0) return;
    attributes.screenBrightness = target;
    getWindow().setAttributes(attributes);
  }

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    try {
      FrameRegion.current = new FrameRegion(
          new JSONObject(getSharedPreferences("screen_schedule", 0).getString("region", "{}")));
    } catch (JSONException ignored) {}
    updateBrightness();
    applyHomeFlag(getIntent());
    keepNavigationEnabled();
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
    ScreenSchedule.apply(this);

    weatherClient = new WeatherClient(this);
    legacyPhotoCacheDir = new File(getCacheDir(), "photos");

    standByView = new StandByView(this, new StandByView.Listener() {
      @Override public void onOpenNoteComposer() { openNoteComposer(); }
      @Override public void onClearNote() { saveNoteAsync(latestSettings, null, null, null); }
      @Override public void onThemeChanged(boolean isDay) {
        currentIsDay = isDay;
      }
    });

    rootLayout = new FrameLayout(this);
    rootLayout.addView(standByView, new FrameLayout.LayoutParams(-1, -1));
    setContentView(rootLayout);

    @SuppressWarnings("deprecation")
    IntentFilter connectivity = new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION);
    registerReceiver(networkChange, connectivity);

    if (Deployment.LAN_CONTROL) {
      remoteServer = new RemoteControlServer(this);
      remoteServer.start();
    }

    scheduleNextMinuteTick();
    io.execute(this::initializeOfflineServices);
    io.scheduleWithFixedDelay(() -> refreshWeather(false), WEATHER_CHECK_SEC, WEATHER_CHECK_SEC, TimeUnit.SECONDS);
    if (!Deployment.UPDATER.isEmpty()) signalOtaHealth();
  }

  private void initializeOfflineServices() {
    if (destroyed) return;
    presentWeather(weatherClient.cached(null));
    try {
      LocalStore store = new LocalStore(new File(getFilesDir(), "local"));
      localStore = store;
      syncLocalSettings(true);
      LocalPanelServer server = new LocalPanelServer(MainActivity.this, store, this::onLocalStoreChanged);
      synchronized (serverLock) {
        if (destroyed) {
          server.stop();
          return;
        }
        panelServer = server;
      }
      server.start();
    } catch (Exception e) {
      Log.e(TAG, "Offline service init failed: " + e.getMessage());
    }
    refreshWeather(false);
  }

  private void onLocalStoreChanged() {
    if (destroyed || io.isShutdown()) return;
    io.execute(() -> {
      boolean locationChanged = syncLocalSettings(false);
      refreshWeather(locationChanged);
    });
  }

  private void scheduleNextMinuteTick() {
    handler.removeCallbacks(minuteTick);
    long wait = 60_000L - (System.currentTimeMillis() % 60_000L) + 25L;
    handler.postDelayed(minuteTick, wait);
  }

  private void refreshAllNow() {
    if (destroyed || io.isShutdown()) return;
    io.execute(() -> {
      syncLocalSettings(true);
      refreshWeather(true);
    });
  }

  private void refreshLocalAndWeatherNow() {
    if (destroyed || io.isShutdown()) return;
    io.execute(() -> {
      boolean locationChanged = syncLocalSettings(false);
      refreshWeather(locationChanged);
    });
  }

  private void refreshWeatherNow(boolean force) {
    if (destroyed || io.isShutdown()) return;
    io.execute(() -> refreshWeather(force));
  }

  private void presentWeather(FrameModels.WeatherData w) {
    if (destroyed) return;
    long hour = System.currentTimeMillis() / 3_600_000L;
    if (w != null && (renderedWeather == null || w.updatedAt != renderedWeather.updatedAt
        || w.stale != renderedWeather.stale || hour != renderedHour
        || !w.city.equals(renderedWeather.city) || !w.timezone.equals(renderedWeather.timezone))) {
      renderedWeather = w;
      renderedHour = hour;
      Forecast renderer = new Forecast(getAssets(), w, previousForecast);
      previousForecast = renderer;
      handler.post(() -> {
        if (destroyed || isDestroyed()) return;
        editorMaterial = renderer.editor;
        if (standByView != null) standByView.setWeather(w, renderer);
      });
    }
  }

  private boolean syncLocalSettings(boolean force) {
    LocalStore store = localStore;
    if (destroyed || store == null) return false;
    try {
      JSONObject root = store.settings();
      FrameModels.SettingsData local = FrameModels.parseSettings(root);
      FrameModels.SettingsData s = recoverTransitionIfNeeded(local);
      if (!force && s.revision == syncedRevision && s.legacyPhotoFallback == syncedFromLegacy
          && activeWeatherLocation != null && activeWeatherLocation.samePlace(s.weatherLocation)
          && FrameRegion.current.json.equals(s.region.json)) {
        return false;
      }

      if (!s.preserveLegacySleepPrefs) {
        applyNativeSleepPrefs(s);
      }
      boolean regionChanged = !FrameRegion.current.json.equals(s.region.json);
      if (regionChanged) {
        FrameRegion.current = s.region;
        previousForecast = null;
        renderedWeather = null;
        handler.post(this::updateBrightness);
      }
      boolean locationChanged = activeWeatherLocation != null && !activeWeatherLocation.samePlace(s.weatherLocation);
      activeWeatherLocation = s.weatherLocation;
      if (locationChanged) {
        previousForecast = null;
        renderedWeather = null;
      }
      syncedRevision = s.revision;
      syncedFromLegacy = s.legacyPhotoFallback;
      handler.post(() -> {
        if (!destroyed && !isDestroyed()) applySettingsOnUi(s);
      });
      return locationChanged || regionChanged;
    } catch (Exception e) {
      Log.w(TAG, "syncLocalSettings failed: " + e.getMessage());
      return false;
    }
  }

  private FrameModels.SettingsData recoverTransitionIfNeeded(FrameModels.SettingsData local) {
    if (local.revision > 0 || !local.needsSetup || !local.photoIds.isEmpty()) {
      return local;
    }
    SharedPreferences prefs = getSharedPreferences("screen_schedule", 0);
    String legacyRegion = prefs.getString("region", null);
    String legacyDisplay = prefs.getString("display_json", null);
    FrameModels.WeatherLocation legacyLocation = weatherClient.cachedLocation();
    List<String> legacyPhotos = LocalPhotoLoader.listLegacyPhotoIds(legacyPhotoCacheDir);
    return FrameModels.mergeLegacyTransition(local, legacyRegion, legacyDisplay, legacyLocation, legacyPhotos);
  }

  private void refreshWeather(boolean force) {
    if (destroyed) return;
    FrameModels.WeatherLocation location = activeWeatherLocation != null
        ? activeWeatherLocation : FrameModels.WeatherLocation.DEFAULT;
    if (!force && renderedWeather != null && renderedWeather.fresh(System.currentTimeMillis())
        && renderedWeather.matchesLocation(location)) {
      return;
    }
    FrameModels.WeatherData w = weatherClient.fetch(location);
    if (w == null) w = weatherClient.cached(location);
    if (w == null) {
      renderedWeather = null;
      previousForecast = null;
      handler.post(() -> {
        if (destroyed || isDestroyed()) return;
        editorMaterial = null;
        if (standByView != null) standByView.weatherFailed();
      });
    } else {
      presentWeather(w);
    }
  }

  private boolean applyNativeSleepPrefs(FrameModels.SettingsData s) {
    try {
      DisplayPreferences parsed = DisplayPreferences.fromDisplay(s.rawDisplay);
      if (parsed.persist(this, s.revision, s.region)) {
        handler.post(() -> ScreenSchedule.apply(this));
        return true;
      }
    } catch (JSONException e) {
      Log.w(TAG, "Sleep prefs validation failed: " + e.getMessage());
    }
    return false;
  }

  private void applySettingsOnUi(FrameModels.SettingsData s) {
    latestSettings = s;
    if (standByView != null) standByView.setSettings(s);

    boolean photosChanged = currentPhotoIds == null
        || currentPhotosLegacy != s.legacyPhotoFallback
        || !currentPhotoIds.equals(s.photoIds)
        || currentPhotoIntervalMs != s.intervalMs;
    if (photosChanged) {
      currentPhotoIds = s.photoIds;
      currentPhotosLegacy = s.legacyPhotoFallback;
      currentPhotoIntervalMs = s.intervalMs;
      photoCursor = 0;
      handler.removeCallbacks(photoRotate);
      nextPhotoAt = 0;
      if (currentPhotoIds.isEmpty()) standByView.setPhoto(null);
      else loadNextPhoto();
    }
  }

  private void schedulePhoto() {
    handler.removeCallbacks(photoRotate);
    if (resumed && !photoLoading && currentPhotoIds != null && !currentPhotoIds.isEmpty()
        && nextPhotoAt != Long.MAX_VALUE) {
      handler.postDelayed(photoRotate, Math.max(0, nextPhotoAt - SystemClock.elapsedRealtime()));
    }
  }

  private void loadNextPhoto() {
    List<String> ids = currentPhotoIds;
    boolean legacy = currentPhotosLegacy;
    if (!resumed || photoLoading || ids == null || ids.isEmpty()) return;
    photoLoading = true;
    String assetId = ids.get(photoCursor);
    photoCursor = (photoCursor + 1) % ids.size();
    io.execute(() -> {
      Bitmap bmp = LocalPhotoLoader.decodeAsset(localStore, assetId, legacyPhotoCacheDir, legacy);
      handler.post(() -> {
        photoLoading = false;
        if (destroyed || isDestroyed()) {
          if (bmp != null) bmp.recycle();
          return;
        }
        if (ids == currentPhotoIds && legacy == currentPhotosLegacy) {
          if (bmp != null) standByView.setPhoto(bmp);
          long delay = bmp == null ? Math.min(60_000L, Math.max(15_000L, currentPhotoIntervalMs)) : currentPhotoIntervalMs;
          nextPhotoAt = bmp != null && ids.size() == 1 ? Long.MAX_VALUE : SystemClock.elapsedRealtime() + delay;
        } else if (bmp != null) {
          bmp.recycle();
        }
        schedulePhoto();
      });
    });
  }

  private void openNoteComposer() {
    if (savingNote || noteComposer != null || latestSettings == null) return;
    final FrameModels.SettingsData opened = latestSettings;
    standByView.setExternalModalOpen(true);
    noteComposer = new NoteComposerDialog(this, currentIsDay, editorMaterial, new NoteComposerDialog.Listener() {
      @Override public void onSaveNote(String text, Bitmap drawing, String expiresAt) {
        saveNoteAsync(opened, text, drawing, expiresAt);
      }
      @Override public void onDismiss() { closeNoteComposer(); }
    });
    noteComposer.setAlpha(0f);
    rootLayout.addView(noteComposer, new FrameLayout.LayoutParams(-1, -1));
    noteComposer.animate().alpha(1f).setDuration(180).start();
  }

  private void closeNoteComposer() {
    if (savingNote || noteComposer == null) return;
    final View closing = noteComposer;
    noteComposer = null;
    closing.setEnabled(false);
    closing.animate().alpha(0f).translationY(16).setDuration(175).withEndAction(() -> {
      rootLayout.removeView(closing);
      if (standByView != null) standByView.setExternalModalOpen(false);
    }).start();
  }

  private void saveNoteAsync(FrameModels.SettingsData base, String text, Bitmap drawing, String expiresAt) {
    if (savingNote || destroyed) {
      if (drawing != null) drawing.recycle();
      return;
    }
    savingNote = true;
    if (noteComposer != null) noteComposer.setSaving(true);
    io.execute(() -> {
      String url = null;
      if (drawing != null) {
        try {
          url = LocalPhotoLoader.encodeBitmapDataUrl(drawing);
        } catch (RuntimeException | OutOfMemoryError e) {
          Log.w(TAG, "Drawing compression failed");
        } finally {
          drawing.recycle();
        }
      }
      FrameModels.FrameNote nextNote = text == null && drawing == null ? null
          : new FrameModels.FrameNote(text, url, expiresAt);
      persistNote(base, nextNote, drawing == null || DrawingLimits.acceptsUrl(url));
    });
  }

  private void persistNote(FrameModels.SettingsData base, FrameModels.FrameNote nextNote, boolean valid) {
    FrameModels.SettingsData updated = null;
    boolean stale = false;
    if (valid && localStore != null) {
      try {
        String legacy = base.revision == 0
            ? getSharedPreferences("screen_schedule", 0).getString("display_json", null) : null;
        updated = NoteEdit.save(localStore, base, nextNote, legacy);
      } catch (LocalStore.Conflict conflict) {
        stale = true;
      } catch (Exception e) {
        Log.w(TAG, "saveNote failed: " + e.getMessage());
      }
    }
    if (updated != null) {
      syncedRevision = updated.revision;
      syncedFromLegacy = updated.legacyPhotoFallback;
      if (!updated.preserveLegacySleepPrefs) {
        applyNativeSleepPrefs(updated);
      }
    }
    FrameModels.SettingsData refreshed = updated;
    if (refreshed == null && localStore != null) {
      try {
        refreshed = recoverTransitionIfNeeded(FrameModels.parseSettings(localStore.settings()));
      } catch (Exception ignored) {}
    }
    final boolean conflict = stale;
    final FrameModels.SettingsData finalUpdated = updated;
    final FrameModels.SettingsData finalRefreshed = refreshed;
    handler.post(() -> {
      if (destroyed || isDestroyed()) return;
      savingNote = false;
      if (finalRefreshed != null) applySettingsOnUi(finalRefreshed);
      if (finalUpdated != null) {
        if (nextNote != null) standByView.closeWeatherOverlay();
        closeNoteComposer();
      } else {
        if (noteComposer != null) noteComposer.setSaving(false);
        if (conflict && finalRefreshed != null) {
          showNoteConflict(finalRefreshed, nextNote);
          return;
        }
        Toast.makeText(this,
            FrameRegion.text("Nie potwierdzono zapisu. Sprawdź karteczkę i spróbuj ponownie.",
                "Save unconfirmed. Check the note and try again."),
            Toast.LENGTH_LONG).show();
      }
    });
  }

  private void showNoteConflict(FrameModels.SettingsData refreshed, FrameModels.FrameNote draft) {
    if (draft == null) {
      Toast.makeText(this, FrameRegion.text("Dane się zmieniły. Sprawdź karteczkę i ponownie wybierz kosz.",
          "Settings changed. Check the note and tap the trash icon again."), Toast.LENGTH_LONG).show();
      return;
    }
    NoteComposerDialog editor = noteComposer;
    FrameDialog.show(new AlertDialog.Builder(this, currentIsDay
        ? android.R.style.Theme_Material_Light_Dialog_Alert : android.R.style.Theme_Material_Dialog_Alert)
        .setTitle(FrameRegion.text("Dane się zmieniły", "Settings changed"))
        .setMessage(FrameRegion.text("Szkic nie został zapisany. Zastąpić aktualną karteczkę szkicem?",
            "Your draft wasn’t saved. Replace the current note with your draft?"))
        .setNegativeButton(FrameRegion.text("Wróć do szkicu", "Back to draft"), null)
        .setPositiveButton(FrameRegion.text("Zastąp", "Replace"), (dialog, which) -> {
          if (destroyed || savingNote || editor == null || editor != noteComposer) return;
          savingNote = true;
          editor.setSaving(true);
          io.execute(() -> persistNote(refreshed, draft, true));
        }).create(), currentIsDay);
  }

  StandByView standByView() { return standByView; }

  void remoteReload() { refreshAllNow(); }

  void remoteDebug(boolean reset, Boolean day, Boolean morning, Boolean winter, Boolean center, Boolean perf) {
    if (standByView == null) return;
    if (reset) standByView.clearDebugOverrides();
    standByView.setDebugOverrides(day, morning, winter, center, perf);
  }

  @Override
  protected void onResume() {
    super.onResume();
    resumed = true;
    schedulePhoto();
    updateBrightness();
    ScreenSchedule.apply(this);
    NavigationService.setDashboardVisible(true);
    if (standByView != null) standByView.resumeLoop();
    scheduleNextMinuteTick();
    refreshLocalAndWeatherNow();
  }

  @Override
  protected void onPause() {
    resumed = false;
    handler.removeCallbacks(photoRotate);
    cancelExit();
    NavigationService.setDashboardVisible(false);
    if (standByView != null) standByView.pauseLoop();
    handler.removeCallbacks(minuteTick);
    super.onPause();
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    ScreenSchedule.apply(this);
    applyHomeFlag(intent);
  }

  @Override
  protected void onDestroy() {
    destroyed = true;
    LocalPanelServer server;
    synchronized (serverLock) {
      server = panelServer;
      panelServer = null;
    }
    if (server != null) server.stop();
    if (remoteServer != null) remoteServer.stop();
    io.shutdownNow();
    unregisterReceiver(networkChange);
    handler.removeCallbacksAndMessages(null);
    rebindHandler.removeCallbacksAndMessages(null);
    super.onDestroy();
  }

  private boolean wifiConnected() {
    ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
    @SuppressWarnings("deprecation")
    NetworkInfo n = cm != null ? cm.getNetworkInfo(ConnectivityManager.TYPE_WIFI) : null;
    return n != null && n.isConnected();
  }

  private void signalOtaHealth() {
    try {
      int version = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
      Intent signal = new Intent(Deployment.UPDATER + ".HEALTH");
      signal.setClassName(Deployment.UPDATER, Deployment.UPDATER + ".OtaHealthReceiver");
      signal.putExtra("versionCode", version);
      sendBroadcast(signal);
    } catch (PackageManager.NameNotFoundException ignored) {}
  }

  private void openWifiSettings() {
    try { startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS)); }
    catch (Exception e) { startActivity(new Intent(Settings.ACTION_SETTINGS)); }
  }

  private void openLauncher() {
    Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
    for (ResolveInfo info : getPackageManager().queryIntentActivities(home, 0)) {
      String pkg = info.activityInfo.packageName;
      if (pkg.equals(getPackageName()) || pkg.equals("com.android.settings")) continue;
      startActivity(new Intent(home).setComponent(new ComponentName(pkg, info.activityInfo.name)));
      return;
    }
    startActivity(new Intent(Settings.ACTION_SETTINGS));
  }

  private void keepNavigationEnabled() {
    if (checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) return;
    String cur = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
    String others = withoutNavigation(cur);
    if (!isNavigationListed(cur)) {
      setNavigationServices(others.isEmpty() ? navigationService() : others + ":" + navigationService());
      return;
    }
    int enabled = Settings.Secure.getInt(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0);
    if (enabled != 1) {
      setAccessibilityEnabled();
      return;
    }
    handler.postDelayed(() -> {
      if (NavigationService.isConnected()) return;
      setNavigationServices(others);
      rebindHandler.postDelayed(() -> setNavigationServices(cur), NAV_REBIND_MS);
    }, NAV_CHECK_MS);
  }

  private String navigationService() { return getPackageName() + "/" + NavigationService.class.getName(); }

  private boolean isNavigationEntry(String entry) {
    return new ComponentName(this, NavigationService.class).equals(ComponentName.unflattenFromString(entry));
  }

  private boolean isNavigationListed(String services) {
    if (services == null) return false;
    for (String entry : services.split(":")) {
      if (isNavigationEntry(entry)) return true;
    }
    return false;
  }

  private String withoutNavigation(String services) {
    if (services == null) return "";
    StringBuilder rest = new StringBuilder();
    for (String entry : services.split(":")) {
      if (entry.isEmpty() || isNavigationEntry(entry)) continue;
      if (rest.length() > 0) rest.append(':');
      rest.append(entry);
    }
    return rest.toString();
  }

  private void setNavigationServices(String services) {
    try {
      Settings.Secure.putString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, services);
      if (Settings.Secure.getInt(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
        Settings.Secure.putString(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, "1");
      }
    } catch (SecurityException ignored) {}
  }

  private void setAccessibilityEnabled() {
    try { Settings.Secure.putString(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, "1"); }
    catch (SecurityException ignored) {}
  }

  private void applyHomeFlag(Intent intent) {
    if (intent == null || !intent.hasExtra("home")) return;
    boolean home = intent.getBooleanExtra("home", false);
    getPackageManager().setComponentEnabledSetting(new ComponentName(this, getPackageName() + ".Home"),
        home ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
        PackageManager.DONT_KILL_APP);
  }

  @Override
  public boolean dispatchTouchEvent(MotionEvent e) {
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_POINTER_DOWN:
        if (e.getPointerCount() == 2) {
          for (int i = 0; i < 2; i++) {
            exitIds[i] = e.getPointerId(i);
            exitX[i] = e.getX(i);
            exitY[i] = e.getY(i);
          }
          exitArmed = true;
          handler.removeCallbacks(showControls);
          handler.postDelayed(showControls, EXIT_HOLD_MS);
        } else {
          cancelExit();
        }
        break;
      case MotionEvent.ACTION_MOVE:
        if (exitArmed) {
          for (int i = 0; i < 2; i++) {
            int idx = e.findPointerIndex(exitIds[i]);
            if (idx < 0 || Math.hypot(e.getX(idx) - exitX[i], e.getY(idx) - exitY[i]) > EXIT_SLOP_PX) {
              cancelExit();
              break;
            }
          }
        }
        break;
      case MotionEvent.ACTION_POINTER_UP:
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL:
        cancelExit();
        break;
      default:
        break;
    }
    return super.dispatchTouchEvent(e);
  }

  private void cancelExit() {
    if (!exitArmed) return;
    exitArmed = false;
    handler.removeCallbacks(showControls);
  }

  @Override
  public void onWindowFocusChanged(boolean hasFocus) {
    super.onWindowFocusChanged(hasFocus);
    if (hasFocus) hideSystemUi();
  }

  private void hideSystemUi() {
    getWindow().getDecorView().setSystemUiVisibility(
        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
  }

  @Override
  public void onBackPressed() {
    if (noteComposer != null) {
      noteComposer.requestClose();
    } else if (standByView != null) {
      standByView.weatherBack();
    }
  }
}
