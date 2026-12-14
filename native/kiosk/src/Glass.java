package app.smartramka;

import android.graphics.*;

final class Glass {
  private static final float[] BEND = new float[128];

  static {
    for (int i = 0; i < BEND.length; i++) {
      double slope = 1 - Math.max(.001, i / 127.0);
      double height = Math.pow(1 - Math.pow(slope, 4), .25);
      double incident = Math.atan(Math.pow(slope / height, 3));
      double refracted = Math.asin(Math.sin(incident) / 1.5);
      BEND[i] = (float)(Math.tan(incident - refracted) * (1.3 + height));
    }
  }

  static final class Editor {
    final Bitmap sky, track, tools, close;
    final Bitmap[] thumbs = new Bitmap[4];

    Editor(Bitmap sky, boolean day) {
      this.sky = sky;
      Glass lens = new Glass(sky);
      int width = GlassSegments.WIDTH, height = GlassSegments.HEIGHT, inset = GlassSegments.INSET;
      int start = 1128 - width*thumbs.length - 2*inset;
      track = lens.capsule(new RectF(start, 584, 1128, 584 + height + 2*inset), day);
      tools = lens.capsule(new RectF(24, 14, 1256, 86), day);
      close = lens.capsule(new RectF(1076, 142, 1128, 194), day);
      for (int i = 0; i < thumbs.length; i++) {
        int left = start + inset + width*i;
        thumbs[i] = lens.capsule(new RectF(left, 589, left + width, 589 + height), day);
      }
    }
  }

  private final int[] pixels;
  private final int width, height;

  Glass(Bitmap sky) {
    width = sky.getWidth();
    height = sky.getHeight();
    pixels = new int[width * height];
    sky.getPixels(pixels, 0, width, 0, 0, width, height);
  }

  private static int blend(int a, int b, int t) {
    int rb = ((a & 0xFF00FF)*(256-t) + (b & 0xFF00FF)*t) >>> 8;
    int g = ((a & 0xFF00)*(256-t) + (b & 0xFF00)*t) >>> 8;
    return (rb & 0xFF00FF) | (g & 0xFF00);
  }

  private int sample(float x, float y) {
    float u = Math.max(0, Math.min(width-1.001f, x * width / 1280));
    float v = Math.max(0, Math.min(height-1.001f, y * height / 800));
    int offset = (int)v * width + (int)u;
    int fx = (int)((u-(int)u)*256), fy = (int)((v-(int)v)*256);
    return blend(blend(pixels[offset], pixels[offset+1], fx),
        blend(pixels[offset+width], pixels[offset+width+1], fx), fy);
  }

  Bitmap capsule(RectF box, boolean light) {
    int w = Math.round(box.width()), h = Math.round(box.height());
    int[] out = new int[w * h];
    float r = h / 2f, band = r * .42f;
    for (int y = 0; y < h; y++) {
      for (int x = 0; x < w; x++) {
        float dx = x + .5f - Math.max(r, Math.min(w - r, x + .5f));
        float dy = y + .5f - r;
        float len = (float)Math.sqrt(dx * dx + dy * dy);
        float d = r - len;
        if (d <= -.5f) continue;
        float bend = d >= band ? 0 : band * BEND[Math.max(0, (int)(127 * d / band))] / Math.max(1, len);
        int color = sample(box.left + x - dx * bend, box.top + y - dy * bend);
        float vertical = dy / Math.max(1, len);
        float rim = Math.max(0, 1 - d / 2.2f) * (.13f + .72f * vertical * vertical);
        float glint = Math.max(0, 1 - Math.abs(d - 4) / 4) * .09f;
        float mix = light ? .68f : .52f;
        float shine = Math.min(1, rim + glint + .05f * (1 - y / (float)h));
        float base = (1 - mix) * (1 - shine);
        float white = 255 * shine + (light ? 255 : 4) * mix * (1 - shine);
        out[y*w+x] = Color.argb(Math.round(255 * Math.min(1, d + .5f)),
            (int)(white + Color.red(color) * base),
            (int)(white + Color.green(color) * base + (light ? 0 : 13 * (1 - shine))),
            (int)(white + Color.blue(color) * base + (light ? 0 : 27 * (1 - shine))));
      }
    }
    return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888);
  }

  void draw(Canvas c, RectF box) {
    Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    shadow.setColor(0x24041429);
    shadow.setShadowLayer(10, 0, 4, 0x66041224);
    c.drawRoundRect(box, box.height()/2, box.height()/2, shadow);
    shadow.clearShadowLayer();
    shadow.setAlpha(255);
    c.drawBitmap(capsule(box, false), box.left, box.top, shadow);
  }
}
