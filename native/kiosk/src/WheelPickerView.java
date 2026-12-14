package app.smartramka;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;

/**
 * 60 Hz iPhone-style animated slot-machine drum picker (UIDatePicker aesthetic).
 * Supports 1:1 finger tracking, velocity fling with exponential deceleration,
 * rubber-banding at ends, smooth snap-to-item physics, and 3D perspective scale/alpha falloff.
 */
final class WheelPickerView extends View implements Choreographer.FrameCallback {
  interface Listener {
    void onValueChanged(int index);
  }

  private static final float ITEM_H = 54f;

  private final String[] labels;
  private final String unit;
  private final Listener listener;
  private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint unitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF pillRect = new RectF();

  private float scrollY;       // continuous scroll offset in px (index * ITEM_H)
  private float velocityY;     // px/sec
  private float targetY;
  private boolean dragging;
  private boolean snapping;
  private float lastTouchY;
  private VelocityTracker velocityTracker;
  private int selectedIndex;

  private boolean frameScheduled;
  private long lastNanos;

  WheelPickerView(Context context, Typeface tf, String[] labels, String unit, int initialIndex, boolean dayTheme, Listener listener) {
    super(context);
    this.labels = labels;
    this.unit = unit;
    this.listener = listener;
    this.selectedIndex = Math.max(0, Math.min(labels.length - 1, initialIndex));
    this.scrollY = this.selectedIndex * ITEM_H;
    this.targetY = this.scrollY;

    textPaint.setTypeface(tf);
    textPaint.setTextAlign(Paint.Align.CENTER);
    textPaint.setColor(dayTheme ? 0xFF0F172A : 0xFFFFFFFF);

    unitPaint.setTypeface(tf);
    unitPaint.setTextSize(17f);
    unitPaint.setColor(dayTheme ? 0x990F172A : 0x99FFFFFF);

    pillPaint.setColor(dayTheme ? 0x140F172A : 0x1AFFFFFF);
  }

  int getSelectedIndex() { return selectedIndex; }

  void setSelectedIndex(int idx) {
    selectedIndex = Math.max(0, Math.min(labels.length - 1, idx));
    scrollY = selectedIndex * ITEM_H;
    targetY = scrollY;
    velocityY = 0;
    snapping = false;
    invalidate();
  }

  private float maxScroll() {
    return Math.max(0f, (labels.length - 1) * ITEM_H);
  }

  @Override public boolean onTouchEvent(MotionEvent e) {
    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        dragging = true;
        snapping = false;
        velocityY = 0;
        lastTouchY = e.getY();
        if (velocityTracker != null) velocityTracker.recycle();
        velocityTracker = VelocityTracker.obtain();
        velocityTracker.addMovement(e);
        return true;

      case MotionEvent.ACTION_MOVE:
        if (velocityTracker != null) velocityTracker.addMovement(e);
        float dy = lastTouchY - e.getY();
        lastTouchY = e.getY();
        // Gentle rubber-band past boundaries
        if (scrollY < 0 || scrollY > maxScroll()) dy *= 0.35f;
        scrollY += dy;
        updateSelectedFromScroll();
        invalidate();
        return true;

      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL:
        dragging = false;
        if (velocityTracker != null) {
          velocityTracker.addMovement(e);
          velocityTracker.computeCurrentVelocity(1000, 3200f);
          velocityY = -velocityTracker.getYVelocity();
          velocityTracker.recycle();
          velocityTracker = null;
        }
        // Predict resting slot from fling velocity
        float projected = scrollY + velocityY * 0.16f;
        int snapIdx = Math.round(projected / ITEM_H);
        snapIdx = Math.max(0, Math.min(labels.length - 1, snapIdx));
        targetY = snapIdx * ITEM_H;
        snapping = true;
        startLoop();
        return true;
      default:
        return false;
    }
  }

  private void updateSelectedFromScroll() {
    int idx = Math.max(0, Math.min(labels.length - 1, Math.round(scrollY / ITEM_H)));
    if (idx != selectedIndex) {
      selectedIndex = idx;
      if (listener != null) listener.onValueChanged(selectedIndex);
    }
  }

  private void startLoop() {
    if (!frameScheduled && isAttachedToWindow()) {
      frameScheduled = true;
      lastNanos = 0;
      Choreographer.getInstance().postFrameCallback(this);
    }
  }

  @Override protected void onDetachedFromWindow() {
    if (frameScheduled) {
      Choreographer.getInstance().removeFrameCallback(this);
      frameScheduled = false;
    }
    super.onDetachedFromWindow();
  }

  @Override public void doFrame(long frameTimeNanos) {
    frameScheduled = false;
    if (dragging) return;
    float dt = lastNanos > 0 ? Math.min(0.05f, (frameTimeNanos - lastNanos) / 1_000_000_000f) : 0.016f;
    lastNanos = frameTimeNanos;

    // Critically-damped spring toward targetY
    float diff = targetY - scrollY;
    float accel = diff * 180f - velocityY * 22f;
    velocityY += accel * dt;
    scrollY += velocityY * dt;
    updateSelectedFromScroll();
    invalidate();

    if (Math.abs(diff) < 0.4f && Math.abs(velocityY) < 6f) {
      scrollY = targetY;
      velocityY = 0;
      snapping = false;
      updateSelectedFromScroll();
      invalidate();
      return;
    }

    if (snapping && isAttachedToWindow()) {
      frameScheduled = true;
      Choreographer.getInstance().postFrameCallback(this);
    }
  }

  @Override protected void onDraw(Canvas c) {
    int w = getWidth();
    int h = getHeight();
    if (w <= 0 || h <= 0) return;

    float cy = h * 0.5f;
    // Center selection pill (iOS wheel highlight)
    pillRect.set(4f, cy - ITEM_H * 0.5f, w - 4f, cy + ITEM_H * 0.5f);
    c.drawRoundRect(pillRect, 14f, 14f, pillPaint);

    float centerIdx = scrollY / ITEM_H;
    int first = Math.max(0, (int) Math.floor(centerIdx) - 3);
    int last = Math.min(labels.length - 1, (int) Math.ceil(centerIdx) + 3);

    float numCenterX = unit != null && !unit.isEmpty() ? w * 0.40f : w * 0.5f;

    for (int i = first; i <= last; i++) {
      float offset = i - centerIdx; // 0 = centered
      float absOff = Math.abs(offset);
      if (absOff > 2.6f) continue;

      // 3D drum perspective: curved vertical spacing, scale, and alpha falloff
      float angle = offset * 0.48f;
      float y = cy + (float) Math.sin(angle) * (ITEM_H * 1.95f);
      float scale = Math.max(0.72f, 1f - absOff * 0.14f);
      int alpha = Math.max(28, Math.round((1f - absOff * 0.36f) * 255f));

      textPaint.setTextSize(34f * scale);
      textPaint.setAlpha(alpha);
      c.drawText(labels[i], numCenterX, y + 12f * scale, textPaint);
    }
    textPaint.setAlpha(255);

    if (unit != null && !unit.isEmpty()) {
      c.drawText(unit, w * 0.62f, cy + 6f, unitPaint);
    }
  }
}
