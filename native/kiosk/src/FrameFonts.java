package app.smartramka;

import android.content.res.AssetManager;
import android.graphics.Typeface;

final class FrameFonts {
  private static FrameFonts instance;
  final Typeface text, bold, clock, temperature;

  static synchronized FrameFonts get(AssetManager assets) {
    if (instance == null) instance = new FrameFonts(assets);
    return instance;
  }

  private FrameFonts(AssetManager assets) {
    text = Typeface.createFromAsset(assets, "fonts/Intern-Medium.ttf");
    bold = Typeface.createFromAsset(assets, "fonts/Intern-Bold.ttf");
    clock = Typeface.createFromAsset(assets, "fonts/InternDisplay-Medium.ttf");
    temperature = Typeface.createFromAsset(assets, "fonts/Intern-Light.ttf");
  }
}
