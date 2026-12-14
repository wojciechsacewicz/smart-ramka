package app.smartramka;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.content.res.AssetManager;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import java.io.InputStream;
import java.io.IOException;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import java.util.Random;

final class WinterLights {
  private static final int[] SEQUENCE = {0, 1, 2, 3, 0, 4, 1, 2, 3, 0, 1, 4, 2};
  private static final float[] TILTS = {-.08f,.101f,-.032f,-.09f,.061f,.123f,-.033f,-.074f,.095f,.006f,-.121f,.039f,.08f};
  private final Bitmap[] lamps = new Bitmap[SEQUENCE.length];
  private final Bitmap[] snow = new Bitmap[3];
  private final Bitmap cable = Bitmap.createBitmap(1280, 108, Bitmap.Config.ARGB_8888);
  private final float[] positions = new float[SEQUENCE.length * 2];
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
  private final RectF bounds = new RectF();
  private final Flake[] flakes = new Flake[32];
  private float elapsed;

  private static final class Flake {
    float x, y, speed, radius, phase, drift;
    int alpha;
    Bitmap sprite;
  }

  WinterLights(AssetManager assets) {
    Bitmap atlas;
    try (InputStream stream = assets.open("filaments.png")) {
      atlas = BitmapFactory.decodeStream(stream);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    for (int i = 0; i < snow.length; i++) snow[i] = flake(i);
    Random random = new Random(1224);
    for (int i = 0; i < flakes.length; i++) {
      Flake f = flakes[i] = new Flake();
      int layer = i % 4 == 0 ? 2 : i % 2;
      f.sprite = snow[layer];
      f.radius = 6 + layer * 4 + random.nextFloat() * 4;
      f.x = (i + random.nextFloat()) * 1280 / flakes.length;
      f.y = random.nextFloat() * 800;
      f.speed = 22 + layer * 16 + random.nextFloat() * 16;
      f.drift = 10 + random.nextFloat() * 25;
      f.phase = random.nextFloat() * 6.28f;
      f.alpha = 135 + layer * 45;
    }
    Canvas c = new Canvas(cable);
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeCap(Paint.Cap.ROUND);
    for (int strand = 0; strand < 2; strand++) {
      Path wire = new Path();
      for (int x = 0; x <= 1280; x++) {
        float y = heightAt(x) + (strand == 0 ? 1 : -1) * 1.15f * (float)Math.sin(x * 0.30);
        if (x == 0) wire.moveTo(x, y);
        else wire.lineTo(x, y);
      }
      paint.setColor(0xE00C211F);
      paint.setStrokeWidth(3.1f);
      c.drawPath(wire, paint);
      paint.setColor(0x996E9282);
      paint.setStrokeWidth(0.9f);
      c.save();
      c.translate(0, -0.8f);
      c.drawPath(wire, paint);
      c.restore();
    }
    for (int i = 0; i < SEQUENCE.length; i++) {
      float x = (i + 0.5f) * 1280 / SEQUENCE.length;
      float y = heightAt(x);
      float tilt = (float)Math.toDegrees(TILTS[i]);
      double angle = Math.toRadians(tilt);
      positions[i * 2] = x - 30 * (float)Math.sin(angle);
      positions[i * 2 + 1] = y + 30 * (float)Math.cos(angle);
      c.save();
      c.translate(x, y);
      c.rotate(tilt);
      int left = 132 * SEQUENCE[i];
      bounds.set(-66, -36, 66, 96);
      paint.setAlpha(255);
      c.drawBitmap(atlas, new Rect(left, 0, left + 132, 132), bounds, paint);
      lamps[i] = Bitmap.createBitmap(132, 132, Bitmap.Config.ARGB_8888);
      Canvas light = new Canvas(lamps[i]);
      light.translate(66, 66);
      light.rotate(tilt);
      bounds.set(-66, -66, 66, 66);
      light.drawBitmap(atlas, new Rect(left, 132, left + 132, 264), bounds, paint);
      c.restore();
    }
    atlas.recycle();
    paint.setShader(null);
    paint.setStyle(Paint.Style.FILL);
    paint.setAlpha(255);
  }

  private static float heightAt(float x) {
    float t = x * 3 / 1280 % 1;
    return 2 + 144 * t * (1 - t);
  }

  private static double dip(double time, double duration) {
    if (time <= 0) return 0;
    return (1 - Math.exp(-time / .105)) * Math.exp(-Math.max(0, time - duration) / .091);
  }

  private Bitmap flake(int layer) {
    Bitmap b = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
    Canvas c = new Canvas(b);
    paint.setShader(new RadialGradient(24, 24, 24,
        new int[]{0xFFFFFFFF, 0xDDE6F4FF, 0x00E8F6FF},
        new float[]{0, layer == 0 ? 0.46f : 0.23f, 1}, Shader.TileMode.CLAMP));
    c.drawPaint(paint);
    paint.setShader(null);
    if (layer > 0) {
      paint.setColor(0xFAFFFFFF);
      paint.setStrokeCap(Paint.Cap.ROUND);
      paint.setStrokeWidth(3.2f);
      c.rotate(layer == 2 ? 18 : 0, 24, 24);
      for (int i = 0; i < 6; i++) {
        c.drawLine(24, 24, 24, 4, paint);
        if (layer == 2) {
          c.drawLine(24, 13, 18, 8, paint);
          c.drawLine(24, 13, 30, 8, paint);
        }
        c.rotate(60, 24, 24);
      }
    }
    paint.setAlpha(255);
    return b;
  }

  void advance(float dt) {
    elapsed += dt;
    for (Flake f : flakes) {
      f.y += f.speed * dt;
      if (f.y > 800 + f.radius) f.y = -f.radius;
    }
  }

  void draw(Canvas c, boolean center) {
    for (Flake f : flakes) {
      float x = f.x + f.drift * (float)Math.sin(elapsed * 0.63f + f.phase);
      float distance = center ? Math.abs(f.y - 400) - 108 : 520 - f.y;
      float visibility = Math.max(.10f, Math.min(1, distance / 90));
      paint.setAlpha(Math.round(f.alpha * visibility));
      bounds.set(x - f.radius, f.y - f.radius, x + f.radius, f.y + f.radius);
      c.drawBitmap(f.sprite, null, bounds, paint);
    }
    paint.setAlpha(255);
    c.drawBitmap(cable, 0, 0, paint);
    for (int i = 0; i < SEQUENCE.length; i++) {
      double phase = (elapsed + i * 2.21 + .53) % (3.35 + i * 1.73 % 2.1);
      double t = elapsed * 1.13 + i * 3.71;
      double level = (.935 + .055 * Math.sin(t * 2.4) + .01 * Math.sin(t * 7))
          * (1 - .91 * dip(phase - .24, .34) - .63 * dip(phase - 1.92 - i % 3 * .38, .18));
      paint.setAlpha((int)Math.round(255 * level));
      c.drawBitmap(lamps[i], positions[2 * i] - 66, positions[2 * i + 1] - 66, paint);
    }
    paint.setAlpha(255);
  }
}
