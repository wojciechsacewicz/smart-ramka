package app.smartramka;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

final class LocalZipStreamValidator {
  static final long MAX_CENTRAL_DIRECTORY_BYTES = 64L * 1024L * 1024L;
  static final long DEFLATE_OVERHEAD_MARGIN = 65_536L;

  private static final int STREAM_BUFFER_SIZE = 16 * 1024;
  private static final int INFLATE_BUFFER_SIZE = 16 * 1024;
  private static final int MAX_ZIP64_EXTENSIBLE_BYTES = 65_536;

  private static final long LFH_SIG = 0x04034b50L;
  private static final long DD_SIG = 0x08074b50L;
  private static final long CDH_SIG = 0x02014b50L;
  private static final long ZIP64_EOCD_SIG = 0x06064b50L;
  private static final long ZIP64_LOCATOR_SIG = 0x07064b50L;
  private static final long EOCD_SIG = 0x06054b50L;

  private static final int FLAG_ENCRYPTED = 0x0001;
  private static final int FLAG_DATA_DESCRIPTOR = 0x0008;
  private static final int FLAG_STRONG_ENCRYPTED = 0x0040;
  private static final int FLAG_MASKED_LOCAL_HEADER = 0x2000;
  private static final int FORBIDDEN_FLAGS = FLAG_ENCRYPTED | FLAG_STRONG_ENCRYPTED | FLAG_MASKED_LOCAL_HEADER;

  private static final int METHOD_STORED = 0;
  private static final int METHOD_DEFLATED = 8;

  private static final int UINT16_MAX = 0xFFFF;
  private static final long UINT32_MAX = 0xFFFFFFFFL;

  private LocalZipStreamValidator() {}

  interface EntryConsumer {
    void onEntry(String name, PayloadReader payload) throws IOException;
  }

  interface ByteSink {
    void write(byte[] buf, int off, int len) throws IOException;
  }

  private static final class LocalRecord {
    final long localHeaderOffset;
    final int method;
    final int flags;
    final int crc32;
    final long compressedSize;
    final long uncompressedSize;
    final boolean isDirectory;
    boolean seenInCd;

    LocalRecord(
        long localHeaderOffset,
        int method,
        int flags,
        int crc32,
        long compressedSize,
        long uncompressedSize,
        boolean isDirectory) {
      this.localHeaderOffset = localHeaderOffset;
      this.method = method;
      this.flags = flags;
      this.crc32 = crc32;
      this.compressedSize = compressedSize;
      this.uncompressedSize = uncompressedSize;
      this.isDirectory = isDirectory;
    }
  }

  interface PayloadReader {
    void readPayload(ByteSink sink, long maxUncompressedBytes) throws IOException;
  }

  static void streamAndValidate(InputStream in, int maxNameLength, EntryConsumer consumer) throws IOException {
    CountingBufferedStream stream = new CountingBufferedStream(in);
    Map<String, LocalRecord> localRecords = new HashMap<String, LocalRecord>();
    byte[] fixedLfh = new byte[30];
    byte[] fixedCdh = new byte[46];
    byte[] sigBuf = new byte[4];
    byte[] outBuf = new byte[INFLATE_BUFFER_SIZE];
    CRC32 crc = new CRC32();
    Inflater inflater = new Inflater(true);

    try {
      while (true) {
        int peeked = stream.peek(sigBuf, 4);
        if (peeked == 0) {
          throw invalidBackup("Truncated ZIP archive: missing central directory");
        }
        if (peeked < 4) {
          throw invalidBackup("Truncated ZIP archive header");
        }
        long sig = readU32(sigBuf, 0);
        if (sig != LFH_SIG) {
          break;
        }

        long localHeaderOffset = stream.position();
        stream.readFully(fixedLfh, 0, 30);

        int versionNeeded = readU16(fixedLfh, 4);
        int gpFlags = readU16(fixedLfh, 6);
        int method = readU16(fixedLfh, 8);
        int lfhCrc = readS32(fixedLfh, 14);
        long rawCompressedSize = readU32(fixedLfh, 18);
        long rawUncompressedSize = readU32(fixedLfh, 22);
        int nameLen = readU16(fixedLfh, 26);
        int extraLen = readU16(fixedLfh, 28);

        if ((gpFlags & FORBIDDEN_FLAGS) != 0) {
          throw invalidBackup("Encrypted ZIP entry is not supported");
        }
        if (method != METHOD_STORED && method != METHOD_DEFLATED) {
          throw invalidBackup("Unsupported ZIP compression method: " + method);
        }
        boolean hasDataDescriptor = (gpFlags & FLAG_DATA_DESCRIPTOR) != 0;
        if (method == METHOD_STORED && hasDataDescriptor) {
          throw invalidBackup("Stored ZIP entry cannot use data descriptor");
        }
        if (nameLen == 0 || nameLen > maxNameLength) {
          throw invalidBackup("Unsafe ZIP entry path");
        }

        byte[] nameBytes = new byte[nameLen];
        stream.readFully(nameBytes, 0, nameLen);
        String name = decodeSafeAsciiName(nameBytes);

        byte[] extraBytes = extraLen > 0 ? new byte[extraLen] : null;
        if (extraLen > 0) {
          stream.readFully(extraBytes, 0, extraLen);
        }

        LocalExtraInfo extraInfo = parseLocalExtra(
            extraBytes, rawUncompressedSize, rawCompressedSize, hasDataDescriptor);
        long declaredCompressedSize = extraInfo.compressedSize;
        long declaredUncompressedSize = extraInfo.uncompressedSize;

        if (!hasDataDescriptor && method == METHOD_STORED
            && declaredCompressedSize != declaredUncompressedSize) {
          throw invalidBackup("Stored ZIP entry size mismatch: " + name);
        }

        boolean isDirectory = name.endsWith("/");
        if (localRecords.containsKey(name)) throw invalidBackup("Duplicate ZIP entry: " + name);
        consumer.onEntry(name, (sink, maxUncompressedBytes) -> {
          if (localRecords.containsKey(name)) throw new IllegalStateException("Payload already consumed");
          crc.reset();

          long actualCompressed;
          long actualUncompressed;

          if (method == METHOD_STORED) {
            if (declaredUncompressedSize > maxUncompressedBytes) {
              throw new LocalStore.BackupException("body_too_large", "Backup entry exceeds size limit");
            }
            actualUncompressed = readStoredPayload(stream, declaredCompressedSize, crc, outBuf, sink);
            actualCompressed = declaredCompressedSize;
          } else {
            long maxCompressedBytes = maxUncompressedBytes > Long.MAX_VALUE - DEFLATE_OVERHEAD_MARGIN
                ? Long.MAX_VALUE
                : maxUncompressedBytes + DEFLATE_OVERHEAD_MARGIN;
            if (!hasDataDescriptor) {
              if (declaredUncompressedSize > maxUncompressedBytes) {
                throw new LocalStore.BackupException("body_too_large", "Backup entry exceeds size limit");
              }
              if (declaredCompressedSize > maxCompressedBytes) {
                throw new LocalStore.BackupException("body_too_large", "Backup entry exceeds size limit");
              }
            }
            long[] counts = readDeflatedPayload(
                stream, inflater, crc, outBuf, sink, name, maxUncompressedBytes, maxCompressedBytes);
            actualCompressed = counts[0];
            actualUncompressed = counts[1];
          }

          int actualCrc = (int) crc.getValue();
          if (!hasDataDescriptor) {
            if (actualCrc != lfhCrc) {
              throw invalidBackup("CRC-32 mismatch for ZIP entry: " + name);
            }
            if (actualCompressed != declaredCompressedSize
                || actualUncompressed != declaredUncompressedSize) {
              throw invalidBackup("ZIP entry size mismatch for: " + name);
            }
          } else {
            if (lfhCrc != 0 && lfhCrc != actualCrc) {
              throw invalidBackup("Local header CRC mismatch for ZIP entry: " + name);
            }
            if (rawCompressedSize != 0L && rawCompressedSize != UINT32_MAX
                && rawCompressedSize != actualCompressed) {
              throw invalidBackup("Local header compressed size mismatch for ZIP entry: " + name);
            }
            if (rawUncompressedSize != 0L && rawUncompressedSize != UINT32_MAX
                && rawUncompressedSize != actualUncompressed) {
              throw invalidBackup("Local header uncompressed size mismatch for ZIP entry: " + name);
            }
            consumeAndValidateDataDescriptor(
                stream,
                name,
                versionNeeded,
                extraInfo.hasZip64Extra,
                actualCrc,
                actualCompressed,
                actualUncompressed);
          }

          localRecords.put(name, new LocalRecord(localHeaderOffset, method, gpFlags,
              actualCrc, actualCompressed, actualUncompressed, isDirectory));
        });
        if (!localRecords.containsKey(name)) throw new IllegalStateException("Payload not consumed");
      }

      validateCentralDirectoryAndEocd(stream, localRecords, maxNameLength, fixedCdh, sigBuf);
    } finally {
      inflater.end();
    }
  }

  private static long readStoredPayload(
      CountingBufferedStream stream,
      long length,
      CRC32 crc,
      byte[] buf,
      ByteSink sink) throws IOException {
    long remaining = length;
    while (remaining > 0L) {
      int chunk = (int) Math.min(buf.length, remaining);
      stream.readFully(buf, 0, chunk);
      crc.update(buf, 0, chunk);
      if (sink != null) {
        sink.write(buf, 0, chunk);
      }
      remaining -= chunk;
    }
    return length;
  }

  private static long[] readDeflatedPayload(
      CountingBufferedStream stream,
      Inflater inflater,
      CRC32 crc,
      byte[] outBuf,
      ByteSink sink,
      String name,
      long maxUncompressedBytes,
      long maxCompressedBytes) throws IOException {
    inflater.reset();
    long actualCompressed = 0L;
    long actualUncompressed = 0L;
    int fed = 0;

    try {
      while (!inflater.finished()) {
        if (inflater.needsInput()) {
          if (fed > 0) {
            stream.consume(fed);
            actualCompressed += fed;
            fed = 0;
            if (actualCompressed > maxCompressedBytes) {
              throw new LocalStore.BackupException("body_too_large", "Backup entry exceeds size limit");
            }
          }
          int avail = stream.fillIfEmpty();
          if (avail <= 0) {
            throw invalidBackup("Truncated compressed ZIP entry: " + name);
          }
          inflater.setInput(stream.buffer(), stream.bufferPos(), avail);
          fed = avail;
        }
        if (inflater.needsDictionary()) {
          throw invalidBackup("Unsupported preset dictionary in ZIP entry: " + name);
        }
        int outN = inflater.inflate(outBuf);
        if (outN > 0) {
          actualUncompressed += outN;
          if (actualUncompressed > maxUncompressedBytes) {
            throw new LocalStore.BackupException("body_too_large", "Backup entry exceeds size limit");
          }
          crc.update(outBuf, 0, outN);
          if (sink != null) {
            sink.write(outBuf, 0, outN);
          }
        } else if (inflater.needsDictionary()) {
          throw invalidBackup("Unsupported preset dictionary in ZIP entry: " + name);
        } else if (!inflater.finished() && !inflater.needsInput()) {
          throw invalidBackup("Corrupt deflate stream in ZIP entry: " + name);
        }
      }
      if (fed > 0) {
        int consumed = fed - inflater.getRemaining();
        stream.consume(consumed);
        actualCompressed += consumed;
        if (actualCompressed > maxCompressedBytes) {
          throw new LocalStore.BackupException("body_too_large", "Backup entry exceeds size limit");
        }
      }
    } catch (DataFormatException e) {
      throw invalidBackup("Corrupt compressed ZIP entry " + name + ": " + e.getMessage());
    }
    return new long[] { actualCompressed, actualUncompressed };
  }

  private static void consumeAndValidateDataDescriptor(
      CountingBufferedStream stream,
      String name,
      int versionNeeded,
      boolean hasZip64Extra,
      int actualCrc,
      long actualCompressed,
      long actualUncompressed) throws IOException {
    byte[] peek = new byte[28];
    int avail = stream.peek(peek, peek.length);
    boolean mustBe64 = hasZip64Extra || actualCompressed >= UINT32_MAX || actualUncompressed >= UINT32_MAX;
    boolean mayBe64 = mustBe64 || versionNeeded >= 45;

    if (mayBe64) {
      if (matchesDd64WithSig(peek, avail, actualCrc, actualCompressed, actualUncompressed)) {
        stream.consume(24);
        return;
      }
      if (matchesDd64NoSig(peek, avail, actualCrc, actualCompressed, actualUncompressed)) {
        stream.consume(20);
        return;
      }
      if (mustBe64) {
        throw invalidBackup("Invalid or truncated ZIP64 data descriptor for: " + name);
      }
    }

    if (matchesDd32WithSig(peek, avail, actualCrc, actualCompressed, actualUncompressed)) {
      stream.consume(16);
      return;
    }
    if (matchesDd32NoSig(peek, avail, actualCrc, actualCompressed, actualUncompressed)) {
      stream.consume(12);
      return;
    }
    throw invalidBackup("Invalid or truncated ZIP data descriptor for: " + name);
  }

  private static boolean matchesDd64WithSig(byte[] b, int avail, int crc, long csize, long usize) {
    return avail >= 28
        && readU32(b, 0) == DD_SIG
        && readS32(b, 4) == crc
        && readS64(b, 8) == csize
        && readS64(b, 16) == usize
        && isFollowingRecordSig(b, 24);
  }

  private static boolean matchesDd64NoSig(byte[] b, int avail, int crc, long csize, long usize) {
    return avail >= 24
        && readS32(b, 0) == crc
        && readS64(b, 4) == csize
        && readS64(b, 12) == usize
        && isFollowingRecordSig(b, 20);
  }

  private static boolean matchesDd32WithSig(byte[] b, int avail, int crc, long csize, long usize) {
    return avail >= 20
        && readU32(b, 0) == DD_SIG
        && readS32(b, 4) == crc
        && readU32(b, 8) == csize
        && readU32(b, 12) == usize
        && isFollowingRecordSig(b, 16);
  }

  private static boolean matchesDd32NoSig(byte[] b, int avail, int crc, long csize, long usize) {
    return avail >= 16
        && readS32(b, 0) == crc
        && readU32(b, 4) == csize
        && readU32(b, 8) == usize
        && isFollowingRecordSig(b, 12);
  }

  private static boolean isFollowingRecordSig(byte[] b, int off) {
    long sig = readU32(b, off);
    return sig == LFH_SIG || sig == CDH_SIG;
  }

  private static void validateCentralDirectoryAndEocd(
      CountingBufferedStream stream,
      Map<String, LocalRecord> localRecords,
      int maxNameLength,
      byte[] fixedCdh,
      byte[] sigBuf) throws IOException {
    long actualCdOffset = stream.position();
    long actualCdSize = 0L;
    long cdEntryCount = 0L;

    while (true) {
      int peeked = stream.peek(sigBuf, 4);
      if (peeked < 4) {
        throw invalidBackup("Truncated ZIP archive: missing end of central directory");
      }
      long sig = readU32(sigBuf, 0);
      if (sig != CDH_SIG) {
        break;
      }

      stream.readFully(fixedCdh, 0, 46);
      int versionMadeBy = readU16(fixedCdh, 4);
      int gpFlags = readU16(fixedCdh, 8);
      int method = readU16(fixedCdh, 10);
      int cdCrc = readS32(fixedCdh, 16);
      long cdCompressedSize = readU32(fixedCdh, 20);
      long cdUncompressedSize = readU32(fixedCdh, 24);
      int nameLen = readU16(fixedCdh, 28);
      int extraLen = readU16(fixedCdh, 30);
      int commentLen = readU16(fixedCdh, 32);
      int diskStart = readU16(fixedCdh, 34);
      int externalAttr = readS32(fixedCdh, 38);
      long cdLocalOffset = readU32(fixedCdh, 42);

      actualCdSize += 46L + nameLen + extraLen + commentLen;
      if (actualCdSize > MAX_CENTRAL_DIRECTORY_BYTES) {
        throw new LocalStore.BackupException("body_too_large", "ZIP central directory exceeds safety limit");
      }

      if ((gpFlags & FORBIDDEN_FLAGS) != 0) {
        throw invalidBackup("Encrypted ZIP central directory entry is not supported");
      }

      int hostOs = (versionMadeBy >>> 8) & 0xFF;
      int unixMode = (externalAttr >>> 16) & 0170000;
      if (hostOs == 3 && unixMode == 0120000) {
        throw invalidBackup("Symlink entry is not allowed in backup ZIP");
      }

      if (nameLen == 0 || nameLen > maxNameLength) {
        throw invalidBackup("Unsafe ZIP entry path in central directory");
      }
      byte[] nameBytes = new byte[nameLen];
      stream.readFully(nameBytes, 0, nameLen);
      String name = decodeSafeAsciiName(nameBytes);

      byte[] extraBytes = extraLen > 0 ? new byte[extraLen] : null;
      if (extraLen > 0) {
        stream.readFully(extraBytes, 0, extraLen);
      }

      CdExtraInfo cdExtra = parseCdExtra(
          extraBytes, cdUncompressedSize, cdCompressedSize, cdLocalOffset, diskStart);
      if (cdExtra.diskStart != 0L) {
        throw invalidBackup("Multi-disk ZIP archives are not supported");
      }

      if (commentLen > 0) {
        stream.skipExact(commentLen);
      }

      boolean cdIsDir = name.endsWith("/")
          || (hostOs == 3 && unixMode == 0040000)
          || (hostOs == 0 && (externalAttr & 0x10) != 0);

      LocalRecord local = localRecords.get(name);
      if (local == null) {
        throw invalidBackup("Central directory entry missing from local headers: " + name);
      }
      if (local.seenInCd) {
        throw invalidBackup("Duplicate central directory entry: " + name);
      }
      if (local.isDirectory != cdIsDir) {
        throw invalidBackup("Directory attribute mismatch in central directory for: " + name);
      }
      if (local.localHeaderOffset != cdExtra.localHeaderOffset) {
        throw invalidBackup("Local header offset mismatch in central directory for: " + name);
      }
      if (local.flags != gpFlags) throw invalidBackup("ZIP flags mismatch for " + name);
      if (local.method != method) {
        throw invalidBackup("Compression method mismatch in central directory for: " + name);
      }
      if (local.crc32 != cdCrc) {
        throw invalidBackup("CRC-32 mismatch in central directory for: " + name);
      }
      if (local.compressedSize != cdExtra.compressedSize
          || local.uncompressedSize != cdExtra.uncompressedSize) {
        throw invalidBackup("Entry size mismatch in central directory for: " + name);
      }

      local.seenInCd = true;
      cdEntryCount++;
    }

    if (cdEntryCount != localRecords.size()) {
      throw invalidBackup("ZIP central directory entry count mismatch");
    }

    int nextPeek = stream.peek(sigBuf, 4);
    if (nextPeek < 4) {
      throw invalidBackup("Truncated ZIP archive: missing end of central directory");
    }
    long nextSig = readU32(sigBuf, 0);
    boolean hasZip64Eocd = false;

    if (nextSig == ZIP64_EOCD_SIG) {
      hasZip64Eocd = true;
      long zip64EocdOffset = stream.position();
      byte[] z64 = new byte[56];
      stream.readFully(z64, 0, 56);

      long z64Size = readS64(z64, 4);
      if (z64Size < 44L || z64Size > MAX_ZIP64_EXTENSIBLE_BYTES) {
        throw invalidBackup("Invalid ZIP64 end of central directory size");
      }
      long z64Disk = readU32(z64, 16);
      long z64CdDisk = readU32(z64, 20);
      long z64DiskEntries = readS64(z64, 24);
      long z64TotalEntries = readS64(z64, 32);
      long z64CdSize = readS64(z64, 40);
      long z64CdOffset = readS64(z64, 48);

      if (z64Disk != 0L || z64CdDisk != 0L) {
        throw invalidBackup("Multi-disk ZIP64 archives are not supported");
      }
      if (z64DiskEntries != cdEntryCount || z64TotalEntries != cdEntryCount) {
        throw invalidBackup("ZIP64 end of central directory entry count mismatch");
      }
      if (z64CdSize != actualCdSize || z64CdOffset != actualCdOffset) {
        throw invalidBackup("ZIP64 end of central directory offset or size mismatch");
      }
      if (z64Size > 44L) {
        stream.skipExact(z64Size - 44L);
      }

      byte[] locator = new byte[20];
      stream.readFully(locator, 0, 20);
      if (readU32(locator, 0) != ZIP64_LOCATOR_SIG) {
        throw invalidBackup("Missing ZIP64 end of central directory locator");
      }
      if (readU32(locator, 4) != 0L || readU32(locator, 16) != 1L) {
        throw invalidBackup("Multi-disk ZIP64 locator is not supported");
      }
      if (readS64(locator, 8) != zip64EocdOffset) {
        throw invalidBackup("ZIP64 locator offset mismatch");
      }

      nextPeek = stream.peek(sigBuf, 4);
      if (nextPeek < 4) {
        throw invalidBackup("Truncated ZIP64 archive: missing end of central directory");
      }
      nextSig = readU32(sigBuf, 0);
    }

    if (nextSig != EOCD_SIG) {
      throw invalidBackup("Invalid or missing ZIP end of central directory");
    }

    byte[] eocd = new byte[22];
    stream.readFully(eocd, 0, 22);
    int diskNum = readU16(eocd, 4);
    int cdDisk = readU16(eocd, 6);
    int diskEntries = readU16(eocd, 8);
    int totalEntries = readU16(eocd, 10);
    long eocdCdSize = readU32(eocd, 12);
    long eocdCdOffset = readU32(eocd, 16);
    int commentLen = readU16(eocd, 20);

    if (hasZip64Eocd) {
      if ((diskNum != 0 && diskNum != UINT16_MAX) || (cdDisk != 0 && cdDisk != UINT16_MAX)) {
        throw invalidBackup("Multi-disk ZIP archives are not supported");
      }
      if ((diskEntries != UINT16_MAX && diskEntries != cdEntryCount)
          || (totalEntries != UINT16_MAX && totalEntries != cdEntryCount)) {
        throw invalidBackup("ZIP end of central directory entry count mismatch");
      }
      if ((eocdCdSize != UINT32_MAX && eocdCdSize != actualCdSize)
          || (eocdCdOffset != UINT32_MAX && eocdCdOffset != actualCdOffset)) {
        throw invalidBackup("ZIP end of central directory offset or size mismatch");
      }
    } else {
      if (diskNum != 0 || cdDisk != 0) {
        throw invalidBackup("Multi-disk ZIP archives are not supported");
      }
      if (cdEntryCount >= UINT16_MAX || diskEntries != cdEntryCount || totalEntries != cdEntryCount) {
        throw invalidBackup("ZIP end of central directory entry count mismatch");
      }
      if (actualCdSize >= UINT32_MAX || actualCdOffset >= UINT32_MAX
          || eocdCdSize != actualCdSize || eocdCdOffset != actualCdOffset) {
        throw invalidBackup("ZIP end of central directory offset or size mismatch");
      }
    }

    if (commentLen > 0) {
      stream.skipExact(commentLen);
    }
    if (stream.hasMoreBytes()) {
      throw invalidBackup("Unexpected trailing data after ZIP end of central directory");
    }
  }

  private static LocalExtraInfo parseLocalExtra(
      byte[] extra,
      long rawUncompressedSize,
      long rawCompressedSize,
      boolean hasDataDescriptor) throws LocalStore.BackupException {
    boolean needUncompressed = !hasDataDescriptor && rawUncompressedSize == UINT32_MAX;
    boolean needCompressed = !hasDataDescriptor && rawCompressedSize == UINT32_MAX;
    boolean hasZip64 = false;
    long uncompressedSize = rawUncompressedSize;
    long compressedSize = rawCompressedSize;

    if (extra != null) {
      int pos = 0;
      while (pos < extra.length) {
        if (pos + 4 > extra.length) {
          throw invalidBackup("Truncated ZIP local extra field");
        }
        int id = readU16(extra, pos);
        int size = readU16(extra, pos + 2);
        pos += 4;
        if (pos + size > extra.length) {
          throw invalidBackup("Truncated ZIP local extra field payload");
        }
        if (id == 0x0001) {
          if (hasZip64) throw invalidBackup("Duplicate ZIP64 local extra field");
          hasZip64 = true;
          if (hasDataDescriptor) {
            if (size != 0 && size != 16) {
              throw invalidBackup("Invalid ZIP64 extra field for data-descriptor entry");
            }
          } else if (needUncompressed && needCompressed) {
            if (size < 16) {
              throw invalidBackup("Truncated ZIP64 local extra field sizes");
            }
            uncompressedSize = requireNonNegative64(readS64(extra, pos), "uncompressed size");
            compressedSize = requireNonNegative64(readS64(extra, pos + 8), "compressed size");
          } else if (needUncompressed || needCompressed) {
            if (size >= 16) {
              long z64Uncompressed = requireNonNegative64(readS64(extra, pos), "uncompressed size");
              long z64Compressed = requireNonNegative64(readS64(extra, pos + 8), "compressed size");
              if (!needUncompressed && z64Uncompressed != rawUncompressedSize) {
                throw invalidBackup("Inconsistent ZIP64 local uncompressed size");
              }
              if (!needCompressed && z64Compressed != rawCompressedSize) {
                throw invalidBackup("Inconsistent ZIP64 local compressed size");
              }
              uncompressedSize = z64Uncompressed;
              compressedSize = z64Compressed;
            } else if (size == 8) {
              long val = requireNonNegative64(readS64(extra, pos), "entry size");
              if (needUncompressed) uncompressedSize = val;
              else compressedSize = val;
            } else {
              throw invalidBackup("Truncated ZIP64 local extra field size");
            }
          }
        }
        pos += size;
      }
    }

    if ((needUncompressed || needCompressed) && !hasZip64) {
      throw invalidBackup("Missing ZIP64 extra field in local header");
    }
    return new LocalExtraInfo(hasZip64, uncompressedSize, compressedSize);
  }

  private static CdExtraInfo parseCdExtra(
      byte[] extra,
      long rawUncompressedSize,
      long rawCompressedSize,
      long rawLocalOffset,
      int rawDiskStart) throws LocalStore.BackupException {
    boolean needUncompressed = rawUncompressedSize == UINT32_MAX;
    boolean needCompressed = rawCompressedSize == UINT32_MAX;
    boolean needOffset = rawLocalOffset == UINT32_MAX;
    boolean needDisk = rawDiskStart == UINT16_MAX;
    boolean needAny = needUncompressed || needCompressed || needOffset || needDisk;

    long uncompressedSize = rawUncompressedSize;
    long compressedSize = rawCompressedSize;
    long localOffset = rawLocalOffset;
    long diskStart = rawDiskStart;
    boolean foundZip64 = false;

    if (extra != null) {
      int pos = 0;
      while (pos < extra.length) {
        if (pos + 4 > extra.length) {
          throw invalidBackup("Truncated ZIP central directory extra field");
        }
        int id = readU16(extra, pos);
        int size = readU16(extra, pos + 2);
        pos += 4;
        if (pos + size > extra.length) {
          throw invalidBackup("Truncated ZIP central directory extra field payload");
        }
        if (id == 0x0001 && needAny) {
          if (foundZip64) throw invalidBackup("Duplicate ZIP64 directory extra field");
          foundZip64 = true;
          int cur = pos;
          int end = pos + size;
          if (needUncompressed) {
            if (cur + 8 > end) throw invalidBackup("Truncated ZIP64 central directory uncompressed size");
            uncompressedSize = requireNonNegative64(readS64(extra, cur), "uncompressed size");
            cur += 8;
          }
          if (needCompressed) {
            if (cur + 8 > end) throw invalidBackup("Truncated ZIP64 central directory compressed size");
            compressedSize = requireNonNegative64(readS64(extra, cur), "compressed size");
            cur += 8;
          }
          if (needOffset) {
            if (cur + 8 > end) throw invalidBackup("Truncated ZIP64 central directory offset");
            localOffset = requireNonNegative64(readS64(extra, cur), "local header offset");
            cur += 8;
          }
          if (needDisk) {
            if (cur + 4 > end) throw invalidBackup("Truncated ZIP64 central directory disk start");
            diskStart = readU32(extra, cur);
          }
        }
        pos += size;
      }
    }

    if (needAny && !foundZip64) {
      throw invalidBackup("Missing ZIP64 extra field in central directory");
    }
    return new CdExtraInfo(uncompressedSize, compressedSize, localOffset, diskStart);
  }

  private static String decodeSafeAsciiName(byte[] bytes) throws LocalStore.BackupException {
    for (int i = 0; i < bytes.length; i++) {
      int b = bytes[i] & 0xFF;
      if (b < 0x20 || b >= 0x7F) {
        throw invalidBackup("Unsafe ZIP entry path");
      }
    }
    return new String(bytes, StandardCharsets.US_ASCII);
  }

  private static long requireNonNegative64(long value, String label) throws LocalStore.BackupException {
    if (value < 0L) {
      throw invalidBackup("ZIP64 " + label + " exceeds signed 64-bit bounds");
    }
    return value;
  }

  private static int readU16(byte[] b, int off) {
    return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
  }

  private static int readS32(byte[] b, int off) {
    return (b[off] & 0xFF)
        | ((b[off + 1] & 0xFF) << 8)
        | ((b[off + 2] & 0xFF) << 16)
        | ((b[off + 3] & 0xFF) << 24);
  }

  private static long readU32(byte[] b, int off) {
    return readS32(b, off) & 0xFFFFFFFFL;
  }

  private static long readS64(byte[] b, int off) {
    return (b[off] & 0xFFL)
        | ((b[off + 1] & 0xFFL) << 8)
        | ((b[off + 2] & 0xFFL) << 16)
        | ((b[off + 3] & 0xFFL) << 24)
        | ((b[off + 4] & 0xFFL) << 32)
        | ((b[off + 5] & 0xFFL) << 40)
        | ((b[off + 6] & 0xFFL) << 48)
        | ((b[off + 7] & 0xFFL) << 56);
  }

  private static LocalStore.BackupException invalidBackup(String detail) {
    return new LocalStore.BackupException("invalid_backup", detail);
  }

  private static final class LocalExtraInfo {
    final boolean hasZip64Extra;
    final long uncompressedSize;
    final long compressedSize;

    LocalExtraInfo(boolean hasZip64Extra, long uncompressedSize, long compressedSize) {
      this.hasZip64Extra = hasZip64Extra;
      this.uncompressedSize = uncompressedSize;
      this.compressedSize = compressedSize;
    }
  }

  private static final class CdExtraInfo {
    final long uncompressedSize;
    final long compressedSize;
    final long localHeaderOffset;
    final long diskStart;

    CdExtraInfo(long uncompressedSize, long compressedSize, long localHeaderOffset, long diskStart) {
      this.uncompressedSize = uncompressedSize;
      this.compressedSize = compressedSize;
      this.localHeaderOffset = localHeaderOffset;
      this.diskStart = diskStart;
    }
  }

  private static final class CountingBufferedStream {
    private final InputStream in;
    private final byte[] buf = new byte[STREAM_BUFFER_SIZE];
    private int pos;
    private int limit;
    private long totalConsumed;
    private boolean eof;

    CountingBufferedStream(InputStream in) {
      this.in = in;
    }

    long position() {
      return totalConsumed;
    }

    byte[] buffer() {
      return buf;
    }

    int bufferPos() {
      return pos;
    }

    void consume(int count) {
      pos += count;
      totalConsumed += count;
      if (pos == limit) {
        pos = 0;
        limit = 0;
      }
    }

    int fillIfEmpty() throws IOException {
      if (pos < limit) {
        return limit - pos;
      }
      if (eof) {
        return -1;
      }
      pos = 0;
      limit = 0;
      while (true) {
        int n = in.read(buf, 0, buf.length);
        if (n < 0) {
          eof = true;
          return -1;
        }
        if (n > 0) {
          limit = n;
          return n;
        }
      }
    }

    int peek(byte[] dst, int maxLen) throws IOException {
      if (maxLen > buf.length) {
        throw new IllegalArgumentException("Peek exceeds buffer size");
      }
      int avail = limit - pos;
      if (avail < maxLen && !eof) {
        if (pos > 0) {
          if (avail > 0) {
            System.arraycopy(buf, pos, buf, 0, avail);
          }
          pos = 0;
          limit = avail;
        }
        while (limit < maxLen) {
          int n = in.read(buf, limit, buf.length - limit);
          if (n < 0) {
            eof = true;
            break;
          }
          limit += n;
        }
        avail = limit - pos;
      }
      int toCopy = Math.min(avail, maxLen);
      if (toCopy > 0) {
        System.arraycopy(buf, pos, dst, 0, toCopy);
      }
      return toCopy;
    }

    void readFully(byte[] dst, int off, int len) throws IOException {
      int remaining = len;
      int dstPos = off;
      while (remaining > 0) {
        int avail = fillIfEmpty();
        if (avail <= 0) {
          throw invalidBackup("Unexpected end of ZIP archive");
        }
        int take = Math.min(avail, remaining);
        System.arraycopy(buf, pos, dst, dstPos, take);
        consume(take);
        dstPos += take;
        remaining -= take;
      }
    }

    void skipExact(long count) throws IOException {
      long remaining = count;
      while (remaining > 0L) {
        int avail = fillIfEmpty();
        if (avail <= 0) {
          throw invalidBackup("Unexpected end of ZIP archive");
        }
        int take = (int) Math.min(avail, remaining);
        consume(take);
        remaining -= take;
      }
    }

    boolean hasMoreBytes() throws IOException {
      return fillIfEmpty() > 0;
    }
  }

  interface ManifestFileVerifier {
    void onManifestFile(String path, String sha256) throws LocalStore.BackupException;
  }

  static void verifyManifestFileStreamed(
      File manifestFile,
      int expectedVersion,
      int expectedFileCount,
      ManifestFileVerifier verifier) throws IOException {
    try (BufferedInputStream bis = new BufferedInputStream(new FileInputStream(manifestFile), 8192)) {
      StreamingManifestParser parser = new StreamingManifestParser(bis);
      parser.parseAndVerify(expectedVersion, expectedFileCount, verifier);
    }
  }

  private static final class StreamingManifestParser {
    private static final int MAX_KEY_CHARS = 128;
    private static final int MAX_VALUE_CHARS = 128;

    private final InputStream in;
    private int lookahead = -2;

    StreamingManifestParser(InputStream in) {
      this.in = in;
    }

    void parseAndVerify(int expectedVersion, int expectedFileCount, ManifestFileVerifier verifier)
        throws IOException {
      expectChar('{');
      skipWs();
      if (peekByte() == '}') {
        throw invalidBackup("Invalid manifest fields");
      }

      boolean seenVersion = false;
      boolean seenFiles = false;
      int topLevelKeys = 0;

      while (true) {
        String key = readJsonString(MAX_KEY_CHARS);
        topLevelKeys++;
        skipWs();
        expectChar(':');
        skipWs();

        if ("version".equals(key)) {
          if (seenVersion) {
            throw invalidBackup("Duplicate manifest field: version");
          }
          seenVersion = true;
          double ver = readJsonNumber();
          if (ver != expectedVersion) {
            throw invalidBackup("Unsupported manifest version");
          }
        } else if ("files".equals(key)) {
          if (seenFiles) {
            throw invalidBackup("Duplicate manifest field: files");
          }
          seenFiles = true;
          readFilesObject(expectedFileCount, verifier);
        } else {
          throw invalidBackup("Invalid manifest fields");
        }

        skipWs();
        int next = peekByte();
        if (next == ',') {
          readByte();
          skipWs();
        } else if (next == '}') {
          readByte();
          break;
        } else {
          throw invalidBackup("Malformed manifest JSON");
        }
      }

      skipWs();
      if (readByte() != -1) {
        throw invalidBackup("Trailing data in manifest JSON");
      }
      if (!seenVersion || !seenFiles || topLevelKeys != 2) {
        throw invalidBackup("Invalid manifest fields");
      }
    }

    private void readFilesObject(int expectedFileCount, ManifestFileVerifier verifier) throws IOException {
      expectChar('{');
      skipWs();
      int count = 0;
      if (peekByte() == '}') {
        readByte();
      } else {
        while (true) {
          String path = readJsonString(MAX_KEY_CHARS);
          skipWs();
          expectChar(':');
          skipWs();
          if (peekByte() != '"') {
            throw invalidBackup("Invalid hash type in manifest for " + path);
          }
          String hash = readJsonString(MAX_VALUE_CHARS);
          verifier.onManifestFile(path, hash);
          count++;
          skipWs();
          int next = peekByte();
          if (next == ',') {
            readByte();
            skipWs();
          } else if (next == '}') {
            readByte();
            break;
          } else {
            throw invalidBackup("Malformed manifest files JSON");
          }
        }
      }
      if (count != expectedFileCount) {
        throw invalidBackup("Backup file set does not match manifest");
      }
    }

    private double readJsonNumber() throws IOException {
      StringBuilder sb = new StringBuilder(16);
      int b = peekByte();
      if (b == '-') {
        sb.append((char) readByte());
        b = peekByte();
      }
      if (b == '0') {
        sb.append((char) readByte());
      } else if (b >= '1' && b <= '9') {
        while ((b = peekByte()) >= '0' && b <= '9') {
          if (sb.length() >= 32) throw invalidBackup("Unsupported manifest version");
          sb.append((char) readByte());
        }
      } else {
        throw invalidBackup("Unsupported manifest version");
      }
      if (peekByte() == '.') {
        sb.append((char) readByte());
        int fracDigits = 0;
        while ((b = peekByte()) >= '0' && b <= '9') {
          if (sb.length() >= 32) throw invalidBackup("Unsupported manifest version");
          sb.append((char) readByte());
          fracDigits++;
        }
        if (fracDigits == 0) throw invalidBackup("Malformed manifest JSON");
      }
      b = peekByte();
      if (b == 'e' || b == 'E') {
        sb.append((char) readByte());
        b = peekByte();
        if (b == '+' || b == '-') {
          sb.append((char) readByte());
        }
        int expDigits = 0;
        while ((b = peekByte()) >= '0' && b <= '9') {
          if (sb.length() >= 32) throw invalidBackup("Unsupported manifest version");
          sb.append((char) readByte());
          expDigits++;
        }
        if (expDigits == 0) throw invalidBackup("Malformed manifest JSON");
      }
      try {
        double parsed = Double.parseDouble(sb.toString());
        if (Double.isNaN(parsed) || Double.isInfinite(parsed)) {
          throw invalidBackup("Unsupported manifest version");
        }
        return parsed;
      } catch (NumberFormatException e) {
        throw invalidBackup("Malformed manifest JSON");
      }
    }

    private String readJsonString(int maxChars) throws IOException {
      expectChar('"');
      StringBuilder sb = new StringBuilder(64);
      while (true) {
        int b = readByte();
        if (b < 0) {
          throw invalidBackup("Unterminated string in manifest JSON");
        }
        if (b == '"') {
          return sb.toString();
        }
        if (b < 0x20) {
          throw invalidBackup("Unescaped control character in manifest JSON");
        }
        char ch;
        if (b == '\\') {
          int esc = readByte();
          switch (esc) {
            case '"': ch = '"'; break;
            case '\\': ch = '\\'; break;
            case '/': ch = '/'; break;
            case 'b': ch = '\b'; break;
            case 'f': ch = '\f'; break;
            case 'n': ch = '\n'; break;
            case 'r': ch = '\r'; break;
            case 't': ch = '\t'; break;
            case 'u': ch = readHex4(); break;
            default: throw invalidBackup("Invalid escape in manifest JSON");
          }
        } else if (b < 0x80) {
          ch = (char) b;
        } else {
          throw invalidBackup("Unexpected non-ASCII byte in manifest JSON");
        }
        if (sb.length() >= maxChars) {
          throw invalidBackup("Manifest string exceeds allowed length");
        }
        sb.append(ch);
      }
    }

    private char readHex4() throws IOException {
      int code = 0;
      for (int i = 0; i < 4; i++) {
        int b = readByte();
        int digit;
        if (b >= '0' && b <= '9') digit = b - '0';
        else if (b >= 'a' && b <= 'f') digit = 10 + (b - 'a');
        else if (b >= 'A' && b <= 'F') digit = 10 + (b - 'A');
        else throw invalidBackup("Invalid unicode escape in manifest JSON");
        code = (code << 4) | digit;
      }
      return (char) code;
    }

    private void expectChar(char expected) throws IOException {
      skipWs();
      int b = readByte();
      if (b != expected) {
        throw invalidBackup("Malformed manifest JSON");
      }
    }

    private void skipWs() throws IOException {
      while (true) {
        int b = peekByte();
        if (b == ' ' || b == '\t' || b == '\r' || b == '\n') {
          readByte();
        } else {
          return;
        }
      }
    }

    private int peekByte() throws IOException {
      if (lookahead == -2) {
        lookahead = in.read();
      }
      return lookahead;
    }

    private int readByte() throws IOException {
      if (lookahead != -2) {
        int b = lookahead;
        lookahead = -2;
        return b;
      }
      return in.read();
    }
  }
}
