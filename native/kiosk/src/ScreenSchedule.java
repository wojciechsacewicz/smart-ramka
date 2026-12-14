package app.smartramka;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;
import android.view.WindowManager;

final class ScreenSchedule {
  private static final int NIGHT_TIMEOUT = 15000;
  private static final String ORIGINAL = "original_screen_timeout";

  static boolean apply(Context context) {
    SharedPreferences prefs = context.getSharedPreferences("screen_schedule", Context.MODE_PRIVATE);
    boolean enabled = prefs.getBoolean("enabled", true);
    NightHours hours = new NightHours(enabled ? prefs.getInt("start_minute", 0) : 0, enabled ? prefs.getInt("end_minute", 420) : 420,
        java.util.TimeZone.getTimeZone(prefs.getString("timezone", "Europe/Warsaw")));
    long now = System.currentTimeMillis();
    boolean night = enabled && hours.asleep(now);
    AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
    PendingIntent alarm = PendingIntent.getBroadcast(context, 7,
        new Intent(context, ScreenScheduleReceiver.class).setAction("app.smartramka.SCREEN_BOUNDARY"),
        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    long next = hours.nextBoundary(now);
    if (enabled) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarm);
    else alarms.cancel(alarm);
    if (context instanceof Activity) {
      if (night) ((Activity) context).getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
      else ((Activity) context).getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    if (!Settings.System.canWrite(context)) {
      Log.e(MainActivity.TAG, "Screen schedule requires WRITE_SETTINGS access");
      return false;
    }
    try {
      int current = Settings.System.getInt(context.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, 60000);
      if (night) {
        if (!prefs.contains(ORIGINAL) && !prefs.edit().putInt(ORIGINAL, current).commit()) return false;
        if (!Settings.System.putInt(context.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, NIGHT_TIMEOUT)
            || Settings.System.getInt(context.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, -1) != NIGHT_TIMEOUT) {
          Log.e(MainActivity.TAG, "Night screen timeout could not be applied");
          return false;
        }
      } else if (prefs.contains(ORIGINAL)) {
        boolean restored = current != NIGHT_TIMEOUT || Settings.System.putInt(context.getContentResolver(),
            Settings.System.SCREEN_OFF_TIMEOUT, prefs.getInt(ORIGINAL, 60000));
        if (!restored || !prefs.edit().remove(ORIGINAL).commit()) return false;
      }
      Log.i(MainActivity.TAG, "SCREEN_SCHEDULE night=" + night + " next=" + next);
      return true;
    } catch (SecurityException denied) {
      Log.e(MainActivity.TAG, "Screen settings access was revoked", denied);
      return false;
    }
  }

  @SuppressWarnings("deprecation")
  static void boundary(Context context) {
    apply(context);
    SharedPreferences prefs = context.getSharedPreferences("screen_schedule", Context.MODE_PRIVATE);
    boolean enabled = prefs.getBoolean("enabled", true);
    NightHours hours = new NightHours(enabled ? prefs.getInt("start_minute", 0) : 0, enabled ? prefs.getInt("end_minute", 420) : 420,
        java.util.TimeZone.getTimeZone(prefs.getString("timezone", "Europe/Warsaw")));
    if (enabled && !hours.asleep(System.currentTimeMillis())) {
      PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
      PowerManager.WakeLock wake = power.newWakeLock(
          PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP,
          "SmartRamka:morning");
      wake.acquire(10000);
    }
    context.startActivity(new Intent(context, MainActivity.class)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
  }
}
