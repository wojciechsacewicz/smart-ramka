package app.smartramka;

import java.nio.ByteBuffer;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

final class DrawingLimits {
  static final String PREFIX = "data:image/png;base64,";

  static boolean acceptsUrl(String value) {
    return value != null && value.length() <= LocalSettingsSchema.NOTE_MAX_DRAWING
        && value.length() > PREFIX.length() && value.startsWith(PREFIX);
  }

  static boolean acceptsSize(int width, int height) {
    return width > 0 && height > 0 && width <= 2048 && height <= 2048
        && width * height <= 1024 * 1024;
  }

  static boolean validDrawing(String url) {
    if (!acceptsUrl(url)) return false;
    int length = url.length() - PREFIX.length();
    if (length % 4 != 0) return false;
    int padding = url.endsWith("==") ? 2 : url.endsWith("=") ? 1 : 0;
    byte[] bytes = new byte[length / 4 * 3 - padding];
    int bits = 0, pending = 0, count = 0;
    for (int i = PREFIX.length(); i < url.length() - padding; i++) {
      int digit = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".indexOf(url.charAt(i));
      if (digit < 0) return false;
      pending = (pending << 6) | digit;
      bits += 6;
      if (bits >= 8) {
        bits -= 8;
        bytes[count++] = (byte) (pending >>> bits);
      }
    }
    return (pending & ((1 << bits) - 1)) == 0 && acceptsPng(bytes);
  }

  static boolean acceptsPng(byte[] bytes) {
    if (bytes.length < 45) return false;
    ByteBuffer png = ByteBuffer.wrap(bytes);
    if (png.getLong() != 0x89504e470d0a1a0aL || png.getInt() != 13 || png.getInt() != 0x49484452) return false;
    int width = png.getInt(), height = png.getInt();
    int color = bytes[25] & 255;
    int[] channels = {1, 0, 3, 0, 2, 0, 4};
    if (!acceptsSize(width, height) || color >= channels.length || channels[color] == 0
        || bytes[24] != 8 || bytes[26] != 0 || bytes[27] != 0 || bytes[28] != 0) return false;

    CRC32 crc = new CRC32();
    ByteBuffer compressed = ByteBuffer.allocate(bytes.length);
    boolean sawData = false, ended = false;
    for (int offset = 8; offset <= bytes.length - 12;) {
      int length = png.getInt(offset);
      if (length < 0 || length > bytes.length - offset - 12) return false;
      int end = offset + 8 + length;
      crc.reset();
      crc.update(bytes, offset + 4, length + 4);
      if ((int) crc.getValue() != png.getInt(end)) return false;
      int type = png.getInt(offset + 4);
      if (type == 0x49454e44) {
        return length == 0 && end + 4 == bytes.length && sawData
            && validRows(compressed, 1 + width * channels[color], height);
      }
      if (type == 0x49444154) {
        if (ended) return false;
        sawData = true;
        compressed.put(bytes, offset + 8, length);
      } else if (offset != 8) {
        for (int i = 0; i < 4; i++) {
          int c = bytes[offset + 4 + i];
          if (i != 2 && c >= 'a' && c <= 'z') continue;
          if (i == 0 || c < 'A' || c > 'Z') return false;
        }
        ended = sawData;
      }
      offset = end + 4;
    }
    return false;
  }

  private static boolean validRows(ByteBuffer compressed, int stride, int height) {
    Inflater inflater = new Inflater();
    try {
      inflater.setInput(compressed.array(), 0, compressed.position());
      byte[] row = new byte[stride];
      for (int y = 0; y < height; y++) {
        for (int offset = 0; offset < stride;) {
          int read = inflater.inflate(row, offset, stride - offset);
          if (read == 0) return false;
          offset += read;
        }
        if ((row[0] & 255) > 4) return false;
      }
      return inflater.inflate(row) == 0 && inflater.finished() && inflater.getRemaining() == 0;
    } catch (DataFormatException e) {
      return false;
    } finally {
      inflater.end();
    }
  }
}
