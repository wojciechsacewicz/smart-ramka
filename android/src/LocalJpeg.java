package app.smartramka;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

final class LocalJpeg {
  static final int MAX_ASSET_BYTES = 1048576;
  static final int MAX_IMAGE_EDGE = 2560;
  static final int MAX_IMAGE_PIXELS = 3200000;
  private static final int MIN_JPEG_BYTES = 14;

  private LocalJpeg() {}

  static int[] validate(byte[] bytes) throws LocalStore.ValidationException {
    if (bytes == null) throw new LocalStore.ValidationException("invalid_image", "Missing image bytes");
    if (bytes.length > MAX_ASSET_BYTES) {
      throw new LocalStore.ValidationException("body_too_large", "Image exceeds maximum size");
    }
    if (bytes.length < MIN_JPEG_BYTES
        || (bytes[0] & 0xFF) != 0xFF || (bytes[1] & 0xFF) != 0xD8
        || (bytes[bytes.length - 2] & 0xFF) != 0xFF || (bytes[bytes.length - 1] & 0xFF) != 0xD9) {
      throw new LocalStore.ValidationException("invalid_image", "Invalid JPEG header or trailer");
    }
    int offset = 2;
    while (offset + 4 < bytes.length) {
      if ((bytes[offset++] & 0xFF) != 0xFF) {
        throw new LocalStore.ValidationException("invalid_image", "Invalid JPEG marker");
      }
      while (offset < bytes.length && (bytes[offset] & 0xFF) == 0xFF) offset++;
      if (offset >= bytes.length) break;
      int marker = bytes[offset++] & 0xFF;
      if (marker == 0xDA || marker == 0xD9) break;
      if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) continue;
      if (offset + 2 > bytes.length) break;
      int length = ((bytes[offset] & 0xFF) << 8) | (bytes[offset + 1] & 0xFF);
      if (length < 2 || offset + length > bytes.length) break;
      if (marker == 0xC0 || marker == 0xC1 || marker == 0xC2) {
        if (length < 8) break;
        int height = ((bytes[offset + 3] & 0xFF) << 8) | (bytes[offset + 4] & 0xFF);
        int width = ((bytes[offset + 5] & 0xFF) << 8) | (bytes[offset + 6] & 0xFF);
        return checkDimensions(width, height);
      }
      offset += length;
    }
    throw new LocalStore.ValidationException("invalid_image", "Missing JPEG frame header");
  }

  static int[] validate(File file) throws IOException {
    if (file == null || !file.isFile()) {
      throw new LocalStore.ValidationException("invalid_image", "Missing image file");
    }
    long size = file.length();
    if (size > MAX_ASSET_BYTES) {
      throw new LocalStore.ValidationException("body_too_large", "Image exceeds maximum size");
    }
    if (size < MIN_JPEG_BYTES) {
      throw new LocalStore.ValidationException("invalid_image", "Image too small");
    }
    try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
      int b0 = raf.read();
      int b1 = raf.read();
      if (b0 != 0xFF || b1 != 0xD8) {
        throw new LocalStore.ValidationException("invalid_image", "Invalid JPEG SOI");
      }
      raf.seek(size - 2);
      int e0 = raf.read();
      int e1 = raf.read();
      if (e0 != 0xFF || e1 != 0xD9) {
        throw new LocalStore.ValidationException("invalid_image", "Invalid JPEG EOI");
      }
      long offset = 2;
      raf.seek(offset);
      byte[] sof = new byte[7];
      while (offset + 4 < size) {
        int prefix = raf.read();
        offset++;
        if (prefix != 0xFF) {
          throw new LocalStore.ValidationException("invalid_image", "Invalid JPEG marker");
        }
        int marker = raf.read();
        offset++;
        while (marker == 0xFF && offset < size) {
          marker = raf.read();
          offset++;
        }
        if (marker < 0 || marker == 0xDA || marker == 0xD9) break;
        if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) continue;
        if (offset + 2 > size) break;
        int hi = raf.read();
        int lo = raf.read();
        if (hi < 0 || lo < 0) break;
        int length = (hi << 8) | lo;
        if (length < 2 || offset + length > size) break;
        if (marker == 0xC0 || marker == 0xC1 || marker == 0xC2) {
          if (length < 8) break;
          raf.readFully(sof, 0, 5);
          int height = ((sof[1] & 0xFF) << 8) | (sof[2] & 0xFF);
          int width = ((sof[3] & 0xFF) << 8) | (sof[4] & 0xFF);
          return checkDimensions(width, height);
        }
        offset += length;
        raf.seek(offset);
      }
    }
    throw new LocalStore.ValidationException("invalid_image", "Missing JPEG frame header");
  }

  private static int[] checkDimensions(int width, int height) throws LocalStore.ValidationException {
    if (width < 1 || height < 1 || width > MAX_IMAGE_EDGE || height > MAX_IMAGE_EDGE
        || (long) width * (long) height > MAX_IMAGE_PIXELS) {
      throw new LocalStore.ValidationException("image_dimensions", "Image dimensions out of bounds");
    }
    return new int[] { width, height };
  }
}
