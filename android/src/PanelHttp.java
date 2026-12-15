package app.smartramka;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

final class PanelHttp {
  static final int MAX_REQUEST_LINE_BYTES = 4096;
  static final int MAX_HEADERS = 64;
  static final int MAX_HEADER_BYTES = 16 * 1024;
  static final int STREAM_BUFFER_BYTES = 8 * 1024;
  static final int MAX_IMAGE_EDGE = 4096;
  static final long MAX_IMAGE_PIXELS = 16_000_000L;

  private PanelHttp() {}

  static final class HttpException extends Exception {
    private static final long serialVersionUID = 1L;
    final int status;
    final String code;

    HttpException(int status, String code) {
      super(code);
      this.status = status;
      this.code = code;
    }
  }

  static final class RequestHead {
    final String method;
    final String path;
    final Map<String, String> query;
    final Map<String, String> headers;
    final long contentLength;
    final boolean chunked;

    RequestHead(String method, String path, Map<String, String> query, Map<String, String> headers,
        long contentLength, boolean chunked) {
      this.method = method;
      this.path = path;
      this.query = query;
      this.headers = headers;
      this.contentLength = contentLength;
      this.chunked = chunked;
    }

    String header(String name) {
      return headers.get(name.toLowerCase(Locale.US));
    }

    String cookie(String name) {
      String raw = header("cookie");
      if (raw == null || raw.isEmpty()) return null;
      String prefix = name + "=";
      for (String part : raw.split(";")) {
        String trimmed = part.trim();
        if (trimmed.startsWith(prefix)) {
          return trimmed.substring(prefix.length());
        }
      }
      return null;
    }
  }

  static RequestHead parseRequest(InputStream in) throws IOException, HttpException {
    String requestLine = readLineBounded(in, MAX_REQUEST_LINE_BYTES);
    if (requestLine == null || requestLine.isEmpty()) return null;
    String[] parts = requestLine.split(" ");
    if (parts.length != 3 || !parts[2].startsWith("HTTP/1.")) {
      throw new HttpException(400, "bad_request");
    }
    String method = parts[0];
    if (!method.matches("[A-Z]{3,10}")) {
      throw new HttpException(400, "bad_request");
    }
    String rawTarget = parts[1];
    if (!rawTarget.startsWith("/") || rawTarget.indexOf('\0') >= 0) {
      throw new HttpException(400, "bad_request");
    }
    String path = rawTarget;
    Map<String, String> query = new HashMap<String, String>();
    int q = rawTarget.indexOf('?');
    if (q >= 0) {
      path = rawTarget.substring(0, q);
      parseQuery(rawTarget.substring(q + 1), query);
    }

    Map<String, String> headers = new LinkedHashMap<String, String>();
    int totalHeaderBytes = 0;
    long contentLength = -1L;
    boolean chunked = false;
    for (int count = 0; count < MAX_HEADERS; count++) {
      String line = readLineBounded(in, MAX_HEADER_BYTES);
      if (line == null) throw new HttpException(400, "bad_request");
      if (line.isEmpty()) break;
      totalHeaderBytes += line.length() + 2;
      if (totalHeaderBytes > MAX_HEADER_BYTES) {
        throw new HttpException(431, "headers_too_large");
      }
      int colon = line.indexOf(':');
      if (colon <= 0) throw new HttpException(400, "bad_request");
      String name = line.substring(0, colon).trim().toLowerCase(Locale.US);
      String value = line.substring(colon + 1).trim();
      if ("content-length".equals(name)) {
        if (!value.matches("[0-9]+")) throw new HttpException(400, "invalid_content_length");
        long parsed;
        try {
          parsed = Long.parseLong(value);
        } catch (NumberFormatException e) {
          throw new HttpException(400, "invalid_content_length");
        }
        if (contentLength >= 0 && contentLength != parsed) {
          throw new HttpException(400, "conflicting_content_length");
        }
        contentLength = parsed;
      } else if ("transfer-encoding".equals(name)) {
        if (value.toLowerCase(Locale.US).contains("chunked")) chunked = true;
        else throw new HttpException(501, "unsupported_transfer_encoding");
      }
      if ("cookie".equals(name) && headers.containsKey(name)) {
        headers.put(name, headers.get(name) + "; " + value);
      } else {
        headers.put(name, value);
      }
      if (count == MAX_HEADERS - 1) {
        throw new HttpException(431, "headers_too_large");
      }
    }
    if (chunked && contentLength >= 0) {
      throw new HttpException(400, "conflicting_transfer_encoding");
    }
    return new RequestHead(method, path, query, headers, contentLength, chunked);
  }

  static void verifyHost(RequestHead req, String expectedHost) throws HttpException {
    String host = req.header("host");
    if (host == null || !host.equalsIgnoreCase(expectedHost)) {
      throw new HttpException(403, "host_denied");
    }
  }

  static void verifyOriginAndFetchSite(RequestHead req, String expectedOrigin, boolean unsafe, boolean isNavigation)
      throws HttpException {
    String fetchSite = req.header("sec-fetch-site");
    if (fetchSite != null && !fetchSite.isEmpty()) {
      boolean allowed = "same-origin".equalsIgnoreCase(fetchSite)
          || (isNavigation && !unsafe && "none".equalsIgnoreCase(fetchSite));
      if (!allowed) {
        throw new HttpException(403, "origin_denied");
      }
    }
    String origin = req.header("origin");
    if (unsafe) {
      if (origin == null || !origin.equalsIgnoreCase(expectedOrigin)) {
        throw new HttpException(403, "origin_denied");
      }
    } else if (origin != null && !origin.isEmpty() && !origin.equalsIgnoreCase(expectedOrigin)) {
      throw new HttpException(403, "origin_denied");
    }
  }

  static String mediaType(RequestHead req) {
    String raw = req.header("content-type");
    if (raw == null) return "";
    int semi = raw.indexOf(';');
    return (semi >= 0 ? raw.substring(0, semi) : raw).trim().toLowerCase(Locale.US);
  }

  static byte[] readBoundedBody(InputStream in, RequestHead req, int maxBytes) throws IOException, HttpException {
    if (req.chunked) {
      throw new HttpException(411, "length_required");
    }
    if (req.contentLength < 0) {
      throw new HttpException(411, "length_required");
    }
    if (req.contentLength > maxBytes) {
      throw new HttpException(413, "body_too_large");
    }
    int len = (int) req.contentLength;
    byte[] buf = new byte[len];
    int offset = 0;
    while (offset < len) {
      int n = in.read(buf, offset, len - offset);
      if (n < 0) throw new HttpException(400, "truncated_body");
      offset += n;
    }
    return buf;
  }

  static void validateJpeg(byte[] bytes) throws HttpException {
    if (bytes == null || bytes.length < 4
        || (bytes[0] & 0xFF) != 0xFF || (bytes[1] & 0xFF) != 0xD8
        || (bytes[bytes.length - 2] & 0xFF) != 0xFF || (bytes[bytes.length - 1] & 0xFF) != 0xD9) {
      throw new HttpException(422, "invalid_image");
    }
    int offset = 2;
    while (offset + 4 < bytes.length) {
      if ((bytes[offset++] & 0xFF) != 0xFF) throw new HttpException(422, "invalid_image");
      while (offset < bytes.length && (bytes[offset] & 0xFF) == 0xFF) offset++;
      if (offset >= bytes.length) break;
      int marker = bytes[offset++] & 0xFF;
      if (marker == 0xDA || marker == 0xD9) break;
      if (offset + 2 > bytes.length) break;
      int length = ((bytes[offset] & 0xFF) << 8) | (bytes[offset + 1] & 0xFF);
      if (length < 2 || offset + length > bytes.length) break;
      if (marker == 0xC0 || marker == 0xC1 || marker == 0xC2) {
        if (length < 8) break;
        int height = ((bytes[offset + 3] & 0xFF) << 8) | (bytes[offset + 4] & 0xFF);
        int width = ((bytes[offset + 5] & 0xFF) << 8) | (bytes[offset + 6] & 0xFF);
        long pixels = (long) width * (long) height;
        if (width < 1 || height < 1 || width > MAX_IMAGE_EDGE || height > MAX_IMAGE_EDGE
            || pixels > MAX_IMAGE_PIXELS) {
          throw new HttpException(422, "image_dimensions");
        }
        return;
      }
      offset += length;
    }
    throw new HttpException(422, "invalid_image");
  }

  static void writeJson(OutputStream out, int status, String jsonBody, Map<String, String> extraHeaders)
      throws IOException {
    byte[] body = jsonBody.getBytes(StandardCharsets.UTF_8);
    StringBuilder sb = new StringBuilder(384);
    sb.append("HTTP/1.1 ").append(status).append(' ').append(reasonPhrase(status)).append("\r\n");
    sb.append("Content-Type: application/json; charset=utf-8\r\n");
    sb.append("Content-Length: ").append(body.length).append("\r\n");
    sb.append("Cache-Control: private, no-store\r\n");
    sb.append("Referrer-Policy: no-referrer\r\n");
    sb.append("X-Content-Type-Options: nosniff\r\n");
    sb.append("X-Frame-Options: DENY\r\n");
    if (extraHeaders != null) {
      for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
        sb.append(entry.getKey()).append(": ").append(entry.getValue()).append("\r\n");
      }
    }
    sb.append("Connection: close\r\n\r\n");
    out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
    out.write(body);
    out.flush();
  }

  static void writeStatic(OutputStream out, int status, String contentType, byte[] body, boolean headOnly,
      String csp, boolean cacheImmutable) throws IOException {
    StringBuilder sb = new StringBuilder(512);
    sb.append("HTTP/1.1 ").append(status).append(' ').append(reasonPhrase(status)).append("\r\n");
    sb.append("Content-Type: ").append(contentType).append("\r\n");
    sb.append("Content-Length: ").append(body.length).append("\r\n");
    sb.append("Cache-Control: ").append(cacheImmutable ? "private, max-age=3600" : "private, no-store").append("\r\n");
    sb.append("Referrer-Policy: no-referrer\r\n");
    sb.append("X-Content-Type-Options: nosniff\r\n");
    sb.append("X-Frame-Options: DENY\r\n");
    if (csp != null) {
      sb.append("Content-Security-Policy: ").append(csp).append("\r\n");
      sb.append("Permissions-Policy: camera=(), microphone=(), geolocation=()\r\n");
    }
    sb.append("Connection: close\r\n\r\n");
    out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
    if (!headOnly && body.length > 0) {
      out.write(body);
    }
    out.flush();
  }

  static void writeFileStream(OutputStream out, String contentType, File file, boolean headOnly) throws IOException {
    long length = file.length();
    StringBuilder sb = new StringBuilder(320);
    sb.append("HTTP/1.1 200 OK\r\n");
    sb.append("Content-Type: ").append(contentType).append("\r\n");
    sb.append("Content-Length: ").append(length).append("\r\n");
    sb.append("Cache-Control: private, no-store\r\n");
    sb.append("Referrer-Policy: no-referrer\r\n");
    sb.append("X-Content-Type-Options: nosniff\r\n");
    sb.append("Connection: close\r\n\r\n");
    out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
    if (!headOnly) {
      byte[] buf = new byte[STREAM_BUFFER_BYTES];
      try (InputStream fis = new FileInputStream(file)) {
        int n;
        while ((n = fis.read(buf)) >= 0) {
          if (n > 0) out.write(buf, 0, n);
        }
      }
    }
    out.flush();
  }

  static void writeChunkedBackupHeaders(OutputStream out, String filename) throws IOException {
    StringBuilder sb = new StringBuilder(384);
    sb.append("HTTP/1.1 200 OK\r\n");
    sb.append("Content-Type: application/zip\r\n");
    sb.append("Content-Disposition: attachment; filename=\"").append(filename).append("\"\r\n");
    sb.append("Transfer-Encoding: chunked\r\n");
    sb.append("Cache-Control: private, no-store\r\n");
    sb.append("Referrer-Policy: no-referrer\r\n");
    sb.append("X-Content-Type-Options: nosniff\r\n");
    sb.append("Connection: close\r\n\r\n");
    out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
    out.flush();
  }

  static final class ChunkedOutputStream extends OutputStream {
    private final OutputStream out;
    private final byte[] buffer = new byte[16 * 1024];
    private int pos;
    private boolean finished;

    ChunkedOutputStream(OutputStream out) {
      this.out = out;
    }

    @Override
    public void write(int b) throws IOException {
      if (pos == buffer.length) flushChunk();
      buffer[pos++] = (byte) b;
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
      if (len <= 0) return;
      if (pos + len <= buffer.length) {
        System.arraycopy(b, off, buffer, pos, len);
        pos += len;
        return;
      }
      flushChunk();
      if (len >= buffer.length) {
        writeRawChunk(b, off, len);
      } else {
        System.arraycopy(b, off, buffer, 0, len);
        pos = len;
      }
    }

    @Override
    public void flush() throws IOException {
      flushChunk();
      out.flush();
    }

    void finish() throws IOException {
      if (finished) return;
      finished = true;
      flushChunk();
      out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
      out.flush();
    }

    private void flushChunk() throws IOException {
      if (pos == 0) return;
      writeRawChunk(buffer, 0, pos);
      pos = 0;
    }

    private void writeRawChunk(byte[] data, int off, int len) throws IOException {
      String header = Integer.toHexString(len) + "\r\n";
      out.write(header.getBytes(StandardCharsets.US_ASCII));
      out.write(data, off, len);
      out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
    }
  }

  static final class BoundedInputStream extends InputStream {
    private final InputStream in;
    private long remaining;

    BoundedInputStream(InputStream in, long exactLength) {
      this.in = in;
      this.remaining = exactLength;
    }

    @Override
    public int read() throws IOException {
      if (remaining <= 0) return -1;
      int b = in.read();
      if (b < 0) throw new EOFException("Unexpected end of stream");
      remaining--;
      return b;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      if (remaining <= 0) return -1;
      int toRead = (int) Math.min(len, remaining);
      int n = in.read(b, off, toRead);
      if (n < 0) throw new EOFException("Unexpected end of stream");
      remaining -= n;
      return n;
    }

    long remaining() {
      return remaining;
    }
  }

  static String sessionCookieHeader(String token, int maxAgeSeconds) {
    return PanelAuth.SESSION_COOKIE + "=" + token
        + "; Path=/; Max-Age=" + maxAgeSeconds + "; HttpOnly; SameSite=Strict";
  }

  static String reasonPhrase(int status) {
    switch (status) {
      case 200: return "OK";
      case 201: return "Created";
      case 202: return "Accepted";
      case 204: return "No Content";
      case 400: return "Bad Request";
      case 401: return "Unauthorized";
      case 403: return "Forbidden";
      case 404: return "Not Found";
      case 405: return "Method Not Allowed";
      case 409: return "Conflict";
      case 411: return "Length Required";
      case 413: return "Payload Too Large";
      case 415: return "Unsupported Media Type";
      case 422: return "Unprocessable Entity";
      case 429: return "Too Many Requests";
      case 431: return "Request Header Fields Too Large";
      case 500: return "Internal Server Error";
      case 501: return "Not Implemented";
      case 502: return "Bad Gateway";
      case 503: return "Service Unavailable";
      case 507: return "Insufficient Storage";
      default: return "Error";
    }
  }

  private static String readLineBounded(InputStream in, int maxBytes) throws IOException, HttpException {
    ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
    int b;
    while ((b = in.read()) != -1) {
      if (b == '\n') break;
      if (b != '\r') {
        if (buf.size() >= maxBytes) throw new HttpException(431, "line_too_long");
        buf.write(b);
      }
    }
    if (b == -1 && buf.size() == 0) return null;
    return new String(buf.toByteArray(), StandardCharsets.UTF_8);
  }

  private static void parseQuery(String qs, Map<String, String> out) {
    for (String pair : qs.split("&")) {
      if (pair.isEmpty()) continue;
      int eq = pair.indexOf('=');
      try {
        if (eq > 0) {
          out.put(URLDecoder.decode(pair.substring(0, eq), "UTF-8"),
              URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
        } else {
          out.put(URLDecoder.decode(pair, "UTF-8"), "");
        }
      } catch (Exception ignored) {}
    }
  }
}
