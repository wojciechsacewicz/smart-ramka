package app.smartramka;

import android.content.Context;
import android.graphics.*;
import android.view.MotionEvent;
import android.widget.LinearLayout;

final class GlassSegments extends LinearLayout {
  static final int WIDTH = 180, HEIGHT = 62, INSET = 5;
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
  private final RectF rect = new RectF();
  private final boolean day;
  private final Glass.Editor material;
  private int selected;
  private float position, target, velocity, lift, liftSpeed;
  private long last, releaseAfter;
  private boolean held;

  GlassSegments(Context context, boolean day, Glass.Editor material) {
    super(context);
    this.day = day;
    this.material = material;
    setPadding(INSET, INSET, INSET, INSET);
    setClipChildren(false);
  }

  void select(int slot) {
    selected = slot;
    target = slot;
    if (getWidth() == 0) position = target;
    invalidate();
  }

  @Override public boolean onInterceptTouchEvent(MotionEvent e) { return true; }

  @Override public boolean onTouchEvent(MotionEvent e) {
    int action = e.getActionMasked();
    float slot = (e.getX()-INSET) / WIDTH;
    if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
      held = true;
      target = Math.max(0, Math.min(getChildCount()-1, slot-.5f));
      if (action == MotionEvent.ACTION_DOWN) {
        target = Math.round(target);
        releaseAfter = android.os.SystemClock.uptimeMillis() + 85;
      }
    } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
      held = false;
      if (action == MotionEvent.ACTION_UP && e.getY() >= -12 && e.getY() < getHeight()+12
          && e.getX() >= 0 && e.getX() < getWidth()) {
        getChildAt(Math.max(0, Math.min(getChildCount()-1, (int)slot))).performClick();
      }
      target = selected;
    }
    invalidate();
    return true;
  }

  private void advance() {
    long now = android.os.SystemClock.uptimeMillis();
    float dt = last == 0 ? .016f : Math.min(.032f, (now-last)*.001f);
    last = now;
    float up = held || now < releaseAfter ? 1 : 0;
    for (int i=0; i<3; i++) {
      velocity += ((target-position)*443 - velocity*34) * dt/3;
      position += velocity * dt/3;
      liftSpeed += ((up-lift)*(held ? 1400 : 520) - liftSpeed*(held ? 46 : 32)) * dt/3;
      lift += liftSpeed * dt/3;
    }
    if (now < releaseAfter || Math.abs(position-target)+Math.abs(up-lift) > .001f || Math.abs(velocity)+Math.abs(liftSpeed) > .02f) {
      postInvalidateOnAnimation();
    } else {
      last = 0;
      position = target;
      lift = up;
      velocity = liftSpeed = 0;
    }
  }

  @Override protected void dispatchDraw(Canvas c) {
    advance();
    int h = getHeight(), w = getWidth();
    if (material != null) c.drawBitmap(material.track, 0, 0, null);
    paint.setColor(day ? 0x210E2A50 : 0x3007142E);
    c.drawRoundRect(0, 0, w, h, h/2f, h/2f, paint);
    float step = WIDTH;
    paint.setStrokeWidth(1.5f);
    for (int i = 1; i < getChildCount(); i++) {
      float visibility = Math.min(1, Math.max(0, Math.abs(i-.5f-position)-.5f));
      paint.setColor(day ? 0x280F2445 : 0x49FFFFFF);
      paint.setAlpha(Math.round(paint.getAlpha()*visibility));
      c.drawLine(INSET+i*step, 22, INSET+i*step, h-22, paint);
    }
    float x = INSET+position*step;
    float swell = lift*5 + Math.min(7, Math.abs(velocity)*.28f);
    rect.set(x-swell, INSET-lift*4, x+step+swell, h-INSET+lift*4);
    paint.setColor(0x23031D35);
    c.drawRoundRect(rect.left, rect.top+2, rect.right, rect.bottom+3, h/2f, h/2f, paint);
    if (material != null) {
      float t = Math.max(0, Math.min(position, material.thumbs.length-1));
      int left = (int)t;
      paint.setAlpha(255);
      c.drawBitmap(material.thumbs[left], null, rect, paint);
      if (t > left) {
        paint.setAlpha(Math.round(255*(t-left)));
        c.drawBitmap(material.thumbs[left+1], null, rect, paint);
      }
    }
    paint.setColor(day ? 0xEEFFFFFF : 0x884A77B5);
    paint.setAlpha(Math.round(paint.getAlpha()*(1-.5f*lift)));
    c.drawRoundRect(rect, h/2f, h/2f, paint);
    paint.setStyle(Paint.Style.STROKE);
    paint.setColor(0x88FFFFFF);
    paint.setStrokeWidth(1.3f);
    c.drawRoundRect(rect, h/2f, h/2f, paint);
    paint.setStyle(Paint.Style.FILL);
    super.dispatchDraw(c);
  }
}
