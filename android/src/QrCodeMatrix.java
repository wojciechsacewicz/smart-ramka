package app.smartramka;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.util.EnumMap;
import java.util.Map;

final class QrCodeMatrix {
  private QrCodeMatrix() {}

  static boolean[][] encode(String content) throws WriterException {
    if (content == null || content.isEmpty()) {
      throw new IllegalArgumentException("QR content must not be empty");
    }
    Map<EncodeHintType, Object> hints = new EnumMap<EncodeHintType, Object>(EncodeHintType.class);
    hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
    hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
    hints.put(EncodeHintType.MARGIN, Integer.valueOf(0));
    BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints);
    int width = matrix.getWidth();
    int height = matrix.getHeight();
    boolean[][] grid = new boolean[height][width];
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        grid[y][x] = matrix.get(x, y);
      }
    }
    return grid;
  }

  static String[] toRows(String content) throws WriterException {
    boolean[][] grid = encode(content);
    String[] rows = new String[grid.length];
    for (int y = 0; y < grid.length; y++) {
      StringBuilder line = new StringBuilder(grid[y].length);
      for (int x = 0; x < grid[y].length; x++) {
        line.append(grid[y][x] ? '1' : '0');
      }
      rows[y] = line.toString();
    }
    return rows;
  }
}
