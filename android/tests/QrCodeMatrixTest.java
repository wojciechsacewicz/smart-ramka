package app.smartramka;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

public final class QrCodeMatrixTest {
  private static int assertions;

  private static void check(boolean condition) {
    assertions++;
    if (!condition) throw new AssertionError("Assertion #" + assertions + " failed");
  }

  public static void main(String[] args) throws Exception {
    String url = "http://192.168.1.42:8480/#pair=abcdefghijklmnopqrstuv.ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_abcde";
    boolean[][] grid = QrCodeMatrix.encode(url);
    check(grid.length >= 21);
    check(grid.length == grid[0].length);
    check(grid[0][0] && grid[0][6] && grid[6][0] && grid[6][6]);

    int quiet = 4;
    int scale = 4;
    int side = (grid.length + quiet * 2) * scale;
    int[] pixels = new int[side * side];
    for (int i = 0; i < pixels.length; i++) pixels[i] = 0xFFFFFFFF;
    for (int y = 0; y < grid.length; y++) {
      for (int x = 0; x < grid[y].length; x++) {
        if (!grid[y][x]) continue;
        for (int dy = 0; dy < scale; dy++) {
          for (int dx = 0; dx < scale; dx++) {
            int px = (x + quiet) * scale + dx;
            int py = (y + quiet) * scale + dy;
            pixels[py * side + px] = 0xFF000000;
          }
        }
      }
    }
    BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(side, side, pixels)));
    Result decoded = new QRCodeReader().decode(bitmap);
    check(url.equals(decoded.getText()));

    String[] rows = QrCodeMatrix.toRows(url);
    check(rows.length == grid.length);
    check(rows[0].matches("[01]+"));

    try {
      QrCodeMatrix.encode("");
      throw new AssertionError("Empty QR content should fail");
    } catch (IllegalArgumentException expected) {
      assertions++;
    }

    System.out.println(assertions + " QR matrix assertions passed");
  }
}
