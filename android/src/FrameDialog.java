package app.smartramka;

import android.app.AlertDialog;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.Window;
import android.view.ViewGroup;
import android.widget.TextView;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;

final class FrameDialog {
  private static void applyFont(View view, FrameFonts fonts) {
    if (view instanceof TextView) {
      TextView text = (TextView)view;
      text.setTypeface(text.getTypeface() != null && text.getTypeface().isBold() ? fonts.bold : fonts.text);
    } else if (view instanceof ViewGroup) {
      ViewGroup group = (ViewGroup)view;
      for (int i = 0; i < group.getChildCount(); i++) applyFont(group.getChildAt(i), fonts);
    }
  }

  static void show(AlertDialog dialog, boolean day) {
    Window window = dialog.getWindow();
    GradientDrawable panel = new GradientDrawable();
    panel.setColor(day ? 0xFCF4F6FA : 0xFC222C3C);
    panel.setCornerRadius(36);
    panel.setStroke(1, 0x55FFFFFF);
    window.setBackgroundDrawable(panel);
    window.setDimAmount(0.48f);
    window.setWindowAnimations(0);
    dialog.show();
    View decor = window.getDecorView();
    FrameFonts fonts = FrameFonts.get(decor.getContext().getAssets());
    applyFont(decor, fonts);
    if (dialog.getListView() != null) {
      dialog.getListView().setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
        public void onChildViewAdded(View parent, View child) { applyFont(child, fonts); }
        public void onChildViewRemoved(View parent, View child) {}
      });
    }
    decor.setClipToOutline(true);
    decor.setScaleX(0.96f);
    decor.setScaleY(0.96f);
    decor.setAlpha(0);
    decor.animate().alpha(1).scaleX(1).scaleY(1).setDuration(220)
        .setInterpolator(new DecelerateInterpolator(2)).start();
    for (int action : new int[]{AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE}) {
      Button button = dialog.getButton(action);
      if (button == null) continue;
      button.setAllCaps(false);
      button.setTextSize(19);
      button.setTextColor(day ? 0xFF0067CF : 0xFF79C0FF);
      button.setPadding(24, 8, 24, 8);
    }
  }
}
