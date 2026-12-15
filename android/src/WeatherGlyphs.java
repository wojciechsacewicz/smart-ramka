package app.smartramka;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.RadialGradient;

final class WeatherGlyphs {
  private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path cloud = new Path();
  private final Path moon = new Path();
  private final Path bolt = new Path();
  private final Shader mist = new LinearGradient(0, -25, 4, 25,
      new int[]{0xFFFFFFFF, 0xFFF9FCFF, 0xFFBED9F8}, null, Shader.TileMode.CLAMP);
  private final Shader sun = new RadialGradient(-7, -13, 40,
      new int[]{0xFFFFF498, 0xFFFFCD24, 0xFFFF9005}, null, Shader.TileMode.CLAMP);
  private final Shader lunar = new LinearGradient(0, -30, 0, 32, 0xFFFFFFFF, 0xFFFFDB86, Shader.TileMode.CLAMP);
  private final Shader rain = new LinearGradient(0, 20, 0, 42, 0xFF92F0FF, 0xFF2EAAFF, Shader.TileMode.CLAMP);
  private final Path sparkle = new Path();

  WeatherGlyphs() {
    stroke.setStyle(Paint.Style.STROKE);
    stroke.setStrokeCap(Paint.Cap.ROUND);
    cloud.moveTo(-26, 24);
    cloud.cubicTo(-50, 24, -51, -10, -29, -12);
    cloud.cubicTo(-22, -39, 15, -38, 21, -11);
    cloud.cubicTo(48, -13, 51, 24, 26, 24);
    cloud.close();
    sparkle.moveTo(0, -1);
    sparkle.quadTo(.12f, -.12f, .86f, 0);
    sparkle.quadTo(.12f, .12f, 0, 1);
    sparkle.quadTo(-.12f, .12f, -.86f, 0);
    sparkle.quadTo(-.12f, -.12f, 0, -1);
    moon.moveTo(-9, -34);
    moon.cubicTo(-54, -13, -17, 58, 31, 16);
    moon.cubicTo(2, 19, -20, -8, -9, -34);
    moon.close();
    bolt.moveTo(3, 5);
    bolt.lineTo(-15, 29);
    bolt.lineTo(-3, 29);
    bolt.lineTo(-8, 48);
    bolt.lineTo(15, 20);
    bolt.lineTo(3, 20);
    bolt.lineTo(10, 5);
    bolt.close();
  }

  void draw(Canvas c, int code, boolean day, float cx, float cy, float size) {
    fill.setColor(0xFFFFFFFF);
    c.save();
    c.translate(cx, cy);
    c.scale(size / 100, size / 100);
    if (code <= 2) {
      c.save();
      if (code == 2) {
        c.translate(18, -17);
        c.scale(0.73f, 0.73f);
      }
      if (day) {
        fill.setShader(sun);
        c.drawCircle(0, 0, 24, fill);
        fill.setShader(null);
        stroke.setColor(0xFFFFD541);
        stroke.setStrokeWidth(6);
        for (int i = 0; i < 8; i++) {
          c.drawLine(0, -33, 0, -41, stroke);
          c.rotate(45);
        }
      } else {
        fill.setShader(lunar);
        c.drawPath(moon, fill);
        fill.setShader(null);
        sparkle(c, 10, -12, 14);
        sparkle(c, 29, -29, 8);
      }
      c.restore();
    }
    if (code >= 2) {
      c.save();
      if (code == 2) {
        c.translate(-7, 12);
        c.scale(0.88f, 0.88f);
      } else if (code >= 45) c.translate(0, -11);
      if (code == 3) {
        c.save();
        c.translate(13, -12);
        c.scale(0.81f, 0.81f);
        fill.setColor(0xA8AFCBEA);
        c.drawPath(cloud, fill);
        c.restore();
        c.translate(-5, 7);
        c.scale(0.92f, 0.92f);
      }
      fill.setColor(0xFFFFFFFF);
      fill.setShader(mist);
      c.drawPath(cloud, fill);
      fill.setShader(null);
      c.restore();
    }
    if (code == 45 || code == 48) {
      stroke.setColor(0xD5FFFFFF);
      stroke.setStrokeWidth(5);
      c.drawLine(-32, 24, 33, 24, stroke);
      c.drawLine(-21, 36, 20, 36, stroke);
    } else if (code >= 95) {
      fill.setShader(sun);
      c.drawPath(bolt, fill);
      fill.setShader(null);
    } else if (code >= 71 && code <= 77 || code == 85 || code == 86) {
      for (int i = -1; i <= 1; i++) star(c, i * 23, i == 0 ? 36 : 27, 8, 4);
    } else if (code >= 51) {
      stroke.setShader(rain);
      stroke.setStrokeWidth(7);
      for (int i = -1; i <= 1; i++) c.drawLine(i * 21 + 4, 23, i * 21 - 3, i == 0 ? 43 : 37, stroke);
      stroke.setShader(null);
    }
    c.restore();
  }

  private void sparkle(Canvas c, float x, float y, float radius) {
    c.save();
    c.translate(x, y);
    c.scale(radius, radius);
    c.drawPath(sparkle, fill);
    c.restore();
  }

  private void star(Canvas c, float x, float y, float radius, float width) {
    stroke.setStrokeWidth(width);
    stroke.setColor(0xFFE0F6FF);
    c.save();
    c.translate(x, y);
    for (int i = 0; i < 3; i++) {
      c.drawLine(0, -radius, 0, radius, stroke);
      c.rotate(60);
    }
    c.restore();
  }
}
