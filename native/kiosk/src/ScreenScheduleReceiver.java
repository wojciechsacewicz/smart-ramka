package app.smartramka;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class ScreenScheduleReceiver extends BroadcastReceiver {
  @Override public void onReceive(Context context, Intent intent) {
    ScreenSchedule.boundary(context);
  }
}
