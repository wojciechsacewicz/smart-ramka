package app.smartramka;

enum WeatherScene {
  CLEAR(0x00000000, 0x16001038),
  LIGHT_CLOUD(0x18153A68, 0x2A102346),
  CLOUD(0x40344C68, 0xA600163A),
  FOG(0x6693A3AF, 0x9E21364C),
  DRIZZLE(0x52415F79, 0xA8102341),
  RAIN(0x6B1B4164, 0xB0091D3D),
  FREEZING(0x65486E92, 0xA7143253),
  SNOW(0x555180AF, 0x9B173455),
  STORM(0x85342657, 0xBD150F35);

  final int dayTint, nightTint;

  WeatherScene(int dayTint, int nightTint) {
    this.dayTint = dayTint;
    this.nightTint = nightTint;
  }

  static WeatherScene forCode(int code) {
    if (code == 0) return CLEAR;
    if (code == 1 || code == 2) return LIGHT_CLOUD;
    if (code == 45 || code == 48) return FOG;
    if (code == 56 || code == 57 || code == 66 || code == 67) return FREEZING;
    if (code >= 51 && code <= 55) return DRIZZLE;
    if (code >= 61 && code <= 65 || code >= 80 && code <= 82) return RAIN;
    if (code >= 71 && code <= 77 || code == 85 || code == 86) return SNOW;
    if (code >= 95) return STORM;
    return CLOUD;
  }
}
