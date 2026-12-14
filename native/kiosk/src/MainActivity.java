package app.smartramka;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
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
  private static final long CLOUD_POLL_SEC = 300; // 5 minutes

  private final Handler handler = new Handler(Looper.getMainLooper());
  private final Handler rebindHandler = new Handler(Looper.getMainLooper());
  private final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor();

  private FrameLayout rootLayout;
  private StandByView standByView;
  private NoteComposerDialog noteComposer;
  private Glass.Editor editorMaterial;
  private Forecast previousForecast;
  private int syncedRevision = -1;
  private boolean photoLoading;
  private boolean resumed;
  private long nextPhotoAt;
  private CloudApiClient.WeatherData renderedWeather;
  private long renderedHour;
  private boolean savingNote;
  private PairingDialog pairing;
  private CloudApiClient api;
  private RemoteControlServer remoteServer;

  private CloudApiClient.SettingsData latestSettings;
  private List<String> currentPhotoIds;
  private int photoCursor;
  private long currentPhotoIntervalMs = 3L * 60 * 60 * 1000;
  private boolean currentIsDay;

  private final int[] exitIds = new int[2];
  private final float[] exitX = new float[2];
  private final float[] exitY = new float[2];
  private boolean exitArmed;

  private final BroadcastReceiver networkChange = new BroadcastReceiver() {
    @Override public void onReceive(Context context, Intent intent) {
      if (wifiConnected()) refreshCloudNow();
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
          .setItems(new String[] {FrameRegion.text("Ekran główny Androida", "Android home"), FrameRegion.text("Ustawienia", "Settings"), FrameRegion.text("Ustawienia Wi-Fi", "Wi-Fi settings"), FrameRegion.text("Odśwież dane", "Refresh"), FrameRegion.text("Połącz telefon", "Connect phone")},
              (dialog, which) -> {
                if (which == 0) openLauncher();
                else if (which == 1) startActivity(new Intent(Settings.ACTION_SETTINGS));
                else if (which == 2) openWifiSettings();
                else if (which == 3) refreshCloudNow();
                else {
                  pairing = new PairingDialog(MainActivity.this, api, io, handler);
                  pairing.show();
                }
              })
          .setNegativeButton(FrameRegion.text("Powrót do ramki", "Back to frame"), null).create(), currentIsDay);
    }
  };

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
      FrameRegion.current = new FrameRegion(new JSONObject(getSharedPreferences("screen_schedule", 0).getString("region", "{}")));
    } catch (JSONException ignored) {}
    updateBrightness();
    applyHomeFlag(getIntent());
    keepNavigationEnabled();
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
    ScreenSchedule.apply(this);

    api = new CloudApiClient(this);
    standByView = new StandByView(this, new StandByView.Listener() {
      @Override public void onOpenNoteComposer() { openNoteComposer(); }
      @Override public void onClearNote() { saveNoteAsync(null); }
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
    io.execute(() -> presentWeather(api.cachedWeather()));
    io.scheduleWithFixedDelay(this::pollCloudSync, CLOUD_POLL_SEC, CLOUD_POLL_SEC, TimeUnit.SECONDS);
    if (!Deployment.UPDATER.isEmpty()) signalOtaHealth();
  }

  private void scheduleNextMinuteTick() {
    handler.removeCallbacks(minuteTick);
    long wait = 60_000L - (System.currentTimeMillis() % 60_000L) + 25L;
    handler.postDelayed(minuteTick, wait);
  }

  private void refreshCloudNow() {
    io.execute(this::pollCloudSync);
  }

  private void presentWeather(CloudApiClient.WeatherData w) {
    long hour = System.currentTimeMillis() / 3_600_000L;
    if (w != null && (renderedWeather == null || w.updatedAt != renderedWeather.updatedAt
        || w.stale != renderedWeather.stale || hour != renderedHour)) {
      renderedWeather = w;
      renderedHour = hour;
      Forecast renderer = new Forecast(getAssets(), w, previousForecast);
      previousForecast = renderer;
      handler.post(() -> {
        editorMaterial = renderer.editor;
        if (standByView != null) standByView.setWeather(w, renderer);
      });
    }
  }

  private void pollCloudSync() {
    CloudApiClient.SettingsData s = api.fetchSettings(syncedRevision);
    if (s != null) {
      if (applyNativeSleepPrefs(s)) {
        if (!FrameRegion.current.json.equals(s.region.json)) {
          FrameRegion.current = s.region;
          previousForecast = null;
          renderedWeather = null;
          handler.post(this::updateBrightness);
        }
        syncedRevision = s.revision;
        api.retainPhotos(s.photoIds);
        handler.post(() -> applySettingsOnUi(s));
      }
    }
    if (s == null && renderedWeather != null && renderedWeather.fresh(System.currentTimeMillis())) return;
    CloudApiClient.WeatherData w = api.fetchWeather();
    if (w == null) w = api.cachedWeather();
    if (w == null) {
      renderedWeather = null;
      previousForecast = null;
      handler.post(() -> {
        editorMaterial = null;
        standByView.weatherFailed();
      });
    } else presentWeather(w);
  }

  private boolean applyNativeSleepPrefs(CloudApiClient.SettingsData s) {
    try {
      DisplayPreferences parsed = DisplayPreferences.fromCloud(s.rawDisplay);
      if (parsed.persist(this, s.revision, s.region)) {
        handler.post(() -> ScreenSchedule.apply(this));
        return true;
      }
    } catch (JSONException ignored) {}
    return false;
  }

  private void applySettingsOnUi(CloudApiClient.SettingsData s) {
    latestSettings = s;
    if (standByView != null) standByView.setSettings(s);

    boolean photosChanged = currentPhotoIds == null || !currentPhotoIds.equals(s.photoIds)
        || currentPhotoIntervalMs != s.intervalMs;
    if (photosChanged) {
      currentPhotoIds = s.photoIds;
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
      handler.postDelayed(photoRotate, Math.max(0, nextPhotoAt - android.os.SystemClock.elapsedRealtime()));
    }
  }

  private void loadNextPhoto() {
    List<String> ids = currentPhotoIds;
    if (!resumed || photoLoading || ids == null || ids.isEmpty()) return;
    photoLoading = true;
    String assetId = ids.get(photoCursor);
    photoCursor = (photoCursor + 1) % ids.size();
    io.execute(() -> {
      Bitmap bmp = api.fetchPhoto(assetId);
      handler.post(() -> {
        photoLoading = false;
        if (ids == currentPhotoIds) {
          if (bmp != null) standByView.setPhoto(bmp);
          long delay = bmp == null ? Math.min(60_000L, Math.max(15_000L, currentPhotoIntervalMs)) : currentPhotoIntervalMs;
          nextPhotoAt = bmp != null && ids.size() == 1 ? Long.MAX_VALUE : android.os.SystemClock.elapsedRealtime() + delay;
        } else if (bmp != null) bmp.recycle();
        schedulePhoto();
      });
    });
  }

  private void openNoteComposer() {
    if (savingNote || noteComposer != null) return;
    standByView.setExternalModalOpen(true);
    noteComposer = new NoteComposerDialog(this, currentIsDay, editorMaterial, new NoteComposerDialog.Listener() {
      @Override public void onSaveNote(CloudApiClient.FrameNote note) { saveNoteAsync(note); }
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

  private void saveNoteAsync(CloudApiClient.FrameNote nextNote) {
    if (savingNote) return;
    savingNote = true;
    if (noteComposer != null) noteComposer.setSaving(true);
    CloudApiClient.SettingsData current = latestSettings;
    io.execute(() -> {
      CloudApiClient.SettingsData updated = api.saveNote(current != null ? current : api.fetchSettings(), nextNote);
      CloudApiClient.SettingsData refreshed = updated == null ? api.fetchSettings() : updated;
      handler.post(() -> {
        if (isDestroyed()) return;
        savingNote = false;
        if (refreshed != null) applySettingsOnUi(refreshed);
        if (updated != null) {
          if (nextNote != null) standByView.closeWeatherOverlay();
          closeNoteComposer();
        } else {
          if (noteComposer != null) noteComposer.setSaving(false);
          android.widget.Toast.makeText(this, FrameRegion.text("Nie potwierdzono zapisu. Sprawdź karteczkę i spróbuj ponownie.", "Save unconfirmed. Check the note and try again."),
              android.widget.Toast.LENGTH_LONG).show();
        }
      });
    });
  }

  // --- RemoteControlServer hooks ---

  StandByView standByView() { return standByView; }

  void remoteReload() { refreshCloudNow(); }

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
    refreshCloudNow();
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
    if (remoteServer != null) remoteServer.stop();
    if (pairing != null) pairing.dismiss();
    io.shutdownNow();
    unregisterReceiver(networkChange);
    handler.removeCallbacksAndMessages(null);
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
