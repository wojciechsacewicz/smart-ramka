package app.smartramka;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

final class UiIcons {
  enum Kind {
    BACK,
    CLOSE,
    PEN,
    ERASER,
    UNDO,
    REDO,
    TRASH,
    PIN,
    CLOCK,
    INFINITY,
    SNOWFLAKE,
  }

  static Drawable drawable(Kind kind, int sizePx, int color) {
    return new VectorIconDrawable(kind, sizePx, color);
  }

  private static Paint strokePaint() {
    Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    stroke.setStyle(Paint.Style.STROKE);
    stroke.setStrokeCap(Paint.Cap.ROUND);
    stroke.setStrokeJoin(Paint.Join.ROUND);
    stroke.setStrokeWidth(2.15f);
    return stroke;
  }

  private final Paint stroke = strokePaint();
  private final Path path = new Path();
  private final RectF rect = new RectF();

  void draw(Canvas c, Kind kind, float cx, float cy, float size, int color) {
    stroke.setColor(color);
    c.save();
    c.translate(cx - size * 0.5f, cy - size * 0.5f);
    c.scale(size / 24f, size / 24f);
    render24(c, kind, stroke, path, rect);
    c.restore();
  }

  private static final class VectorIconDrawable extends Drawable {
    private final Kind kind;
    private final int sizePx;
    private final Paint stroke = strokePaint();
    private final Path path = new Path();
    private final RectF rect = new RectF();

    VectorIconDrawable(Kind kind, int sizePx, int color) {
      this.kind = kind;
      this.sizePx = sizePx;
      stroke.setColor(color);
      setBounds(0, 0, sizePx, sizePx);
    }

    @Override public int getIntrinsicWidth() { return sizePx; }
    @Override public int getIntrinsicHeight() { return sizePx; }

    @Override public void draw(Canvas c) {
      c.save();
      c.translate(getBounds().left, getBounds().top);
      float sx = getBounds().width() / 24f;
      float sy = getBounds().height() / 24f;
      c.scale(sx, sy);
      render24(c, kind, stroke, path, rect);
      c.restore();
    }

    @Override public void setAlpha(int alpha) {
      stroke.setAlpha(alpha);
      invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter colorFilter) {
      stroke.setColorFilter(colorFilter);
      invalidateSelf();
    }

    @Override @SuppressWarnings("deprecation")
    public int getOpacity() { return PixelFormat.TRANSLUCENT; }
  }

  private static void render24(Canvas c, Kind kind, Paint stroke, Path p, RectF r) {
    p.rewind();
    stroke.setStrokeWidth(2.2f);
    switch (kind) {
      case BACK:
        stroke.setStrokeWidth(2.8f);
        p.moveTo(15.7f, 4);
        p.lineTo(7.7f, 12);
        p.lineTo(15.7f, 20);
        break;
      case CLOSE:
        stroke.setStrokeWidth(2.5f);
        p.moveTo(5.8f, 5.8f);
        p.lineTo(18.2f, 18.2f);
        p.moveTo(18.2f, 5.8f);
        p.lineTo(5.8f, 18.2f);
        break;
      case PEN:
        stroke.setStyle(Paint.Style.FILL);
        p.moveTo(2, 22);
        p.lineTo(3.5f, 16);
        p.lineTo(14, 5.5f);
        p.lineTo(18.5f, 10);
        p.lineTo(8, 20.5f);
        p.close();
        p.moveTo(15.3f, 4.2f);
        p.lineTo(17, 2.5f);
        p.cubicTo(19, .5f, 23.5f, 5, 21.5f, 7);
        p.lineTo(19.8f, 8.7f);
        p.close();
        break;
      case ERASER:
        c.rotate(43, 12, 12);
        r.set(6.6f, 1.8f, 17.4f, 22.2f);
        c.drawRoundRect(r, 2.7f, 2.7f, stroke);
        stroke.setStyle(Paint.Style.FILL);
        c.drawRoundRect(6.6f, 2, 17.4f, 14, 1.4f, 1.4f, stroke);
        break;
      case UNDO:
      case REDO:
        if (kind == Kind.REDO) c.scale(-1, 1, 12, 12);
        p.moveTo(9, 4);
        p.lineTo(3, 9.5f);
        p.lineTo(9, 15);
        p.moveTo(4, 9.5f);
        p.lineTo(15, 9.5f);
        p.cubicTo(23, 9.5f, 23, 20, 15, 20);
        p.lineTo(12, 20);
        break;
      case TRASH:
        stroke.setStrokeWidth(1.95f);
        p.moveTo(3.5f, 6);
        p.lineTo(20.5f, 6);
        p.moveTo(9, 6);
        p.quadTo(9, 2.5f, 11, 2.5f);
        p.lineTo(13, 2.5f);
        p.quadTo(15, 2.5f, 15, 6);
        p.moveTo(5.5f, 6);
        p.lineTo(6.3f, 19);
        p.quadTo(6.5f, 21.5f, 9, 21.5f);
        p.lineTo(15, 21.5f);
        p.quadTo(17.5f, 21.5f, 17.7f, 19);
        p.lineTo(18.5f, 6);
        p.moveTo(10, 10);
        p.lineTo(10.3f, 17.4f);
        p.moveTo(14, 10);
        p.lineTo(13.7f, 17.4f);
        break;
      case PIN:
        c.rotate(42, 12, 12);
        stroke.setStyle(Paint.Style.FILL);
        c.drawRoundRect(6, 1, 18, 4.5f, 1.75f, 1.75f, stroke);
        p.moveTo(8.5f, 4);
        p.lineTo(15.5f, 4);
        p.lineTo(16.2f, 10);
        p.quadTo(20, 12, 19.5f, 15);
        p.lineTo(13.3f, 15);
        p.lineTo(12, 24);
        p.lineTo(10.7f, 15);
        p.lineTo(4.5f, 15);
        p.quadTo(4, 12, 7.8f, 10);
        p.close();
        break;
      case CLOCK:
        stroke.setStrokeWidth(2);
        c.drawCircle(12, 12, 9.3f, stroke);
        p.moveTo(12, 6.2f);
        p.lineTo(12, 12);
        p.lineTo(16, 14.5f);
        break;
      case INFINITY:
        stroke.setStrokeWidth(2.4f);
        p.moveTo(6.5f, 7);
        p.cubicTo(.3f, 7, .3f, 17, 6.5f, 17);
        p.cubicTo(11, 17, 13, 7, 17.5f, 7);
        p.cubicTo(23.7f, 7, 23.7f, 17, 17.5f, 17);
        p.cubicTo(13, 17, 11, 7, 6.5f, 7);
        break;
      case SNOWFLAKE:
        stroke.setStrokeWidth(1.8f);
        for (int i = 0; i < 6; i++) {
          c.drawLine(12, 12, 12, 1.4f, stroke);
          c.drawLine(9.3f, 3.4f, 12, 6, stroke);
          c.drawLine(14.7f, 3.4f, 12, 6, stroke);
          c.rotate(60, 12, 12);
        }
        return;
    }
    c.drawPath(p, stroke);
    stroke.setStyle(Paint.Style.STROKE);
  }
}
