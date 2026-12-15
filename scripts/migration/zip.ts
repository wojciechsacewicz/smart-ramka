import { randomBytes } from 'node:crypto';
import {
  chmodSync,
  closeSync,
  constants,
  existsSync,
  fstatSync,
  fsyncSync,
  linkSync,
  mkdirSync,
  openSync,
  readSync,
  renameSync,
  statfsSync,
  unlinkSync,
  writeSync,
} from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { crc32, deflateRawSync, inflateRawSync } from 'node:zlib';
import { MIGRATION_LIMITS, MigrationError } from './schema.ts';

const ALLOWED_FILE_ENTRY_RE =
  /^(?:manifest\.json|settings\.json|assets\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\.jpg)$/;
const ALLOWED_DIR_ENTRY = 'assets/';

const LFH_SIG = 0x04034b50;
const CDH_SIG = 0x02014b50;
const EOCD_SIG = 0x06054b50;
const ZIP64_EOCD_SIG = 0x06064b50;
const ZIP64_LOCATOR_SIG = 0x07064b50;

const MAX_CENTRAL_DIRECTORY_BYTES = 64 * 1024 * 1024;
const DEFLATE_OVERHEAD_MARGIN = 65_536;
const COPY_CHUNK_BYTES = 64 * 1024;
const UINT32_MAX = 0xffffffff;
const UINT16_MAX = 0xffff;

export interface ZipEntryMeta {
  name: string;
  method: number;
  crc32: number;
  compressedSize: number;
  uncompressedSize: number;
  localHeaderOffset: number;
}

export interface OpenBackupZip {
  readonly entries: ReadonlyMap<string, ZipEntryMeta>;
  readonly mode: number;
  readonly fileSize: number;
  readonly totalUncompressedBytes: number;
  readEntry(name: string): Uint8Array;
  close(): void;
}

export function maxBytesForEntry(entryName: string): number {
  if (entryName === 'manifest.json') return MIGRATION_LIMITS.maxManifestBytes;
  if (entryName === 'settings.json') return MIGRATION_LIMITS.maxSettingsBytes;
  return MIGRATION_LIMITS.maxAssetBytes;
}

export function validateArchiveFileEntryPath(entryPath: string): void {
  if (!ALLOWED_FILE_ENTRY_RE.test(entryPath)) {
    throw new MigrationError('invalid_archive_entry', `Disallowed archive entry path: ${JSON.stringify(entryPath)}`);
  }
}

function findExistingAncestor(dirPath: string): string {
  let current = resolve(dirPath);
  while (!existsSync(current)) {
    const parent = dirname(current);
    if (parent === current) break;
    current = parent;
  }
  return current;
}

export function assertDiskSpace(
  targetDir: string,
  requiredBytes: number,
  reserveBytes: number = MIGRATION_LIMITS.diskReserveBytes,
): void {
  const existing = findExistingAncestor(targetDir);
  const stats = statfsSync(existing);
  const available = BigInt(stats.bavail) * BigInt(stats.bsize);
  const needed = BigInt(Math.max(0, Math.ceil(requiredBytes))) + BigInt(Math.max(0, Math.ceil(reserveBytes)));
  if (available < needed) {
    throw new MigrationError(
      'insufficient_disk_space',
      `Insufficient disk space in ${existing}: need ${needed.toString()} bytes (including ${reserveBytes} byte safety reserve), only ${available.toString()} bytes available.`,
    );
  }
}

function writeAllSync(fd: number, data: Uint8Array): void {
  let offset = 0;
  while (offset < data.byteLength) {
    const written = writeSync(fd, data, offset, data.byteLength - offset);
    if (written <= 0) {
      throw new MigrationError('write_failed', 'Short write while saving backup archive.');
    }
    offset += written;
  }
}

function readExactSync(fd: number, length: number, position: number): Buffer {
  const buf = Buffer.allocUnsafe(length);
  let offset = 0;
  while (offset < length) {
    const n = readSync(fd, buf, offset, length - offset, position + offset);
    if (n <= 0) {
      throw new MigrationError('invalid_archive', 'Unexpected end of file while reading ZIP archive.');
    }
    offset += n;
  }
  return buf;
}

function copyFileExclusive(srcPath: string, dstPath: string): void {
  const srcFd = openSync(srcPath, 'r');
  let dstFd: number;
  try {
    dstFd = openSync(dstPath, constants.O_CREAT | constants.O_EXCL | constants.O_WRONLY, 0o600);
  } catch (error) {
    closeSync(srcFd);
    if ((error as NodeJS.ErrnoException).code === 'EEXIST') {
      throw new MigrationError(
        'output_exists',
        `Refusing to overwrite existing file: ${dstPath}. Choose another path or pass --force.`,
      );
    }
    throw error;
  }
  const chunk = Buffer.allocUnsafe(COPY_CHUNK_BYTES);
  try {
    while (true) {
      const n = readSync(srcFd, chunk, 0, chunk.length, null);
      if (n <= 0) break;
      writeAllSync(dstFd, chunk.subarray(0, n));
    }
    fsyncSync(dstFd);
  } catch (error) {
    try {
      closeSync(dstFd);
    } catch {}
    try {
      unlinkSync(dstPath);
    } catch {}
    throw error;
  } finally {
    closeSync(srcFd);
  }
  closeSync(dstFd);
  chmodSync(dstPath, 0o600);
}

interface WrittenEntryRecord {
  nameBytes: Buffer;
  method: number;
  crc: number;
  compressedSize: number;
  uncompressedSize: number;
  localHeaderOffset: number;
}

export class BackupZipWriter {
  private readonly resolvedOut: string;
  private readonly tempPath: string;
  private readonly force: boolean;
  private fd: number | null;
  private offset = 0;
  private readonly records: WrittenEntryRecord[] = [];
  private readonly seen = new Set<string>();
  private finalized = false;

  constructor(
    outPath: string,
    options: { force?: boolean; estimatedBytes?: number; reserveBytes?: number } = {},
  ) {
    this.resolvedOut = resolve(outPath);
    this.force = Boolean(options.force);
    if (!this.force && existsSync(this.resolvedOut)) {
      throw new MigrationError(
        'output_exists',
        `Refusing to overwrite existing file: ${this.resolvedOut}. Choose another path or pass --force.`,
      );
    }
    const parent = dirname(this.resolvedOut);
    mkdirSync(parent, { recursive: true });
    assertDiskSpace(parent, options.estimatedBytes ?? 0, options.reserveBytes ?? MIGRATION_LIMITS.diskReserveBytes);

    this.tempPath = join(parent, `.ramka-backup-${randomBytes(8).toString('hex')}.tmp`);
    try {
      this.fd = openSync(this.tempPath, constants.O_CREAT | constants.O_EXCL | constants.O_WRONLY, 0o600);
    } catch (error) {
      throw new MigrationError(
        'write_failed',
        `Failed to create temporary backup file in ${parent}: ${(error as Error).message}`,
      );
    }
  }

  addEntry(name: string, data: Uint8Array, compress: boolean): void {
    if (this.fd === null || this.finalized) {
      throw new MigrationError('write_failed', 'BackupZipWriter is already closed.');
    }
    validateArchiveFileEntryPath(name);
    if (this.seen.has(name)) {
      throw new MigrationError('duplicate_archive_entry', `Duplicate ZIP entry: ${name}`);
    }
    const maxAllowed = maxBytesForEntry(name);
    if (data.byteLength > maxAllowed) {
      throw new MigrationError(
        'archive_entry_too_large',
        `Entry ${name} (${data.byteLength} bytes) exceeds limit (${maxAllowed} bytes).`,
      );
    }
    this.seen.add(name);

    const nameBytes = Buffer.from(name, 'utf8');
    const crc = crc32(data) >>> 0;
    const payload = compress ? deflateRawSync(data) : data;
    const method = compress ? 8 : 0;
    const localHeaderOffset = this.offset;

    const header = Buffer.alloc(30 + nameBytes.length);
    header.writeUInt32LE(LFH_SIG, 0);
    header.writeUInt16LE(20, 4);
    header.writeUInt16LE(0x0800, 6);
    header.writeUInt16LE(method, 8);
    header.writeUInt16LE(0, 10);
    header.writeUInt16LE(0x0021, 12);
    header.writeUInt32LE(crc, 14);
    header.writeUInt32LE(payload.byteLength, 18);
    header.writeUInt32LE(data.byteLength, 22);
    header.writeUInt16LE(nameBytes.length, 26);
    header.writeUInt16LE(0, 28);
    nameBytes.copy(header, 30);

    writeAllSync(this.fd, header);
    writeAllSync(this.fd, payload);
    this.offset += header.byteLength + payload.byteLength;

    this.records.push({
      nameBytes,
      method,
      crc,
      compressedSize: payload.byteLength,
      uncompressedSize: data.byteLength,
      localHeaderOffset,
    });
  }

  commit(): void {
    if (this.fd === null || this.finalized) {
      throw new MigrationError('write_failed', 'BackupZipWriter is already closed.');
    }
    if (this.records.length === 0) {
      this.abort();
      throw new MigrationError('empty_archive', 'Refusing to create an empty backup archive.');
    }

    try {
      const cdOffset = this.offset;
      let cdSize = 0;

      for (const rec of this.records) {
        const needsZip64Offset = rec.localHeaderOffset >= UINT32_MAX;
        const extraLen = needsZip64Offset ? 12 : 0;
        const cd = Buffer.alloc(46 + rec.nameBytes.length + extraLen);
        cd.writeUInt32LE(CDH_SIG, 0);
        cd.writeUInt16LE((3 << 8) | (needsZip64Offset ? 45 : 20), 4);
        cd.writeUInt16LE(needsZip64Offset ? 45 : 20, 6);
        cd.writeUInt16LE(0x0800, 8);
        cd.writeUInt16LE(rec.method, 10);
        cd.writeUInt16LE(0, 12);
        cd.writeUInt16LE(0x0021, 14);
        cd.writeUInt32LE(rec.crc, 16);
        cd.writeUInt32LE(rec.compressedSize, 20);
        cd.writeUInt32LE(rec.uncompressedSize, 24);
        cd.writeUInt16LE(rec.nameBytes.length, 28);
        cd.writeUInt16LE(extraLen, 30);
        cd.writeUInt16LE(0, 32);
        cd.writeUInt16LE(0, 34);
        cd.writeUInt16LE(0, 36);
        cd.writeUInt32LE((0o100600 << 16) >>> 0, 38);
        cd.writeUInt32LE(needsZip64Offset ? UINT32_MAX : rec.localHeaderOffset, 42);
        rec.nameBytes.copy(cd, 46);
        if (needsZip64Offset) {
          const extraStart = 46 + rec.nameBytes.length;
          cd.writeUInt16LE(0x0001, extraStart);
          cd.writeUInt16LE(8, extraStart + 2);
          cd.writeBigUInt64LE(BigInt(rec.localHeaderOffset), extraStart + 4);
        }
        writeAllSync(this.fd, cd);
        cdSize += cd.byteLength;
      }

      this.offset += cdSize;
      const needsZip64 =
        this.records.length >= UINT16_MAX || cdOffset >= UINT32_MAX || cdSize >= UINT32_MAX;

      if (needsZip64) {
        const zip64EocdOffset = this.offset;
        const zip64Eocd = Buffer.alloc(56);
        zip64Eocd.writeUInt32LE(ZIP64_EOCD_SIG, 0);
        zip64Eocd.writeBigUInt64LE(44n, 4);
        zip64Eocd.writeUInt16LE(45, 12);
        zip64Eocd.writeUInt16LE(45, 14);
        zip64Eocd.writeUInt32LE(0, 16);
        zip64Eocd.writeUInt32LE(0, 20);
        zip64Eocd.writeBigUInt64LE(BigInt(this.records.length), 24);
        zip64Eocd.writeBigUInt64LE(BigInt(this.records.length), 32);
        zip64Eocd.writeBigUInt64LE(BigInt(cdSize), 40);
        zip64Eocd.writeBigUInt64LE(BigInt(cdOffset), 48);
        writeAllSync(this.fd, zip64Eocd);

        const locator = Buffer.alloc(20);
        locator.writeUInt32LE(ZIP64_LOCATOR_SIG, 0);
        locator.writeUInt32LE(0, 4);
        locator.writeBigUInt64LE(BigInt(zip64EocdOffset), 8);
        locator.writeUInt32LE(1, 16);
        writeAllSync(this.fd, locator);
      }

      const eocd = Buffer.alloc(22);
      eocd.writeUInt32LE(EOCD_SIG, 0);
      eocd.writeUInt16LE(0, 4);
      eocd.writeUInt16LE(0, 6);
      eocd.writeUInt16LE(Math.min(this.records.length, UINT16_MAX), 8);
      eocd.writeUInt16LE(Math.min(this.records.length, UINT16_MAX), 10);
      eocd.writeUInt32LE(cdSize >= UINT32_MAX ? UINT32_MAX : cdSize, 12);
      eocd.writeUInt32LE(cdOffset >= UINT32_MAX ? UINT32_MAX : cdOffset, 16);
      eocd.writeUInt16LE(0, 20);
      writeAllSync(this.fd, eocd);

      fsyncSync(this.fd);
      closeSync(this.fd);
      this.fd = null;
      chmodSync(this.tempPath, 0o600);

      if (this.force) {
        renameSync(this.tempPath, this.resolvedOut);
      } else {
        try {
          linkSync(this.tempPath, this.resolvedOut);
        } catch (error) {
          const code = (error as NodeJS.ErrnoException).code;
          if (code === 'EEXIST') {
            throw new MigrationError(
              'output_exists',
              `Refusing to overwrite existing file: ${this.resolvedOut}. Choose another path or pass --force.`,
            );
          }
          if (code === 'EPERM' || code === 'ENOTSUP' || code === 'EXDEV') {
            copyFileExclusive(this.tempPath, this.resolvedOut);
          } else {
            throw error;
          }
        }
        try {
          unlinkSync(this.tempPath);
        } catch {}
      }
      this.finalized = true;
    } catch (error) {
      this.abort();
      throw error;
    }
  }

  abort(): void {
    if (this.fd !== null) {
      try {
        closeSync(this.fd);
      } catch {}
      this.fd = null;
    }
    if (!this.finalized) {
      try {
        unlinkSync(this.tempPath);
      } catch {}
    }
  }
}

export function createBackupZip(
  outPath: string,
  entries: Map<string, Uint8Array>,
  options: { force?: boolean; reserveBytes?: number } = {},
): void {
  let estimatedBytes = 1024;
  for (const data of entries.values()) {
    estimatedBytes += data.byteLength + 128;
  }
  const writer = new BackupZipWriter(outPath, {
    force: options.force,
    estimatedBytes,
    reserveBytes: options.reserveBytes,
  });
  try {
    const names = [...entries.keys()].sort();
    for (const name of names) {
      writer.addEntry(name, entries.get(name)!, !name.endsWith('.jpg'));
    }
    writer.commit();
  } catch (error) {
    writer.abort();
    throw error;
  }
}

function toSafeNumber(value: bigint, label: string): number {
  if (value < 0n || value > BigInt(Number.MAX_SAFE_INTEGER)) {
    throw new MigrationError('invalid_archive', `ZIP ${label} exceeds safe integer bounds.`);
  }
  return Number(value);
}

function parseZip64Extra(
  extra: Buffer,
  needUncompressed: boolean,
  needCompressed: boolean,
  needOffset: boolean,
): { uncompressedSize?: number; compressedSize?: number; localHeaderOffset?: number } {
  let pos = 0;
  while (pos + 4 <= extra.length) {
    const headerId = extra.readUInt16LE(pos);
    const dataSize = extra.readUInt16LE(pos + 2);
    pos += 4;
    if (pos + dataSize > extra.length) break;
    if (headerId === 0x0001) {
      let cur = pos;
      const out: { uncompressedSize?: number; compressedSize?: number; localHeaderOffset?: number } = {};
      if (needUncompressed) {
        if (cur + 8 > pos + dataSize) throw new MigrationError('invalid_archive', 'Truncated ZIP64 uncompressed size.');
        out.uncompressedSize = toSafeNumber(extra.readBigUInt64LE(cur), 'uncompressed size');
        cur += 8;
      }
      if (needCompressed) {
        if (cur + 8 > pos + dataSize) throw new MigrationError('invalid_archive', 'Truncated ZIP64 compressed size.');
        out.compressedSize = toSafeNumber(extra.readBigUInt64LE(cur), 'compressed size');
        cur += 8;
      }
      if (needOffset) {
        if (cur + 8 > pos + dataSize) throw new MigrationError('invalid_archive', 'Truncated ZIP64 local header offset.');
        out.localHeaderOffset = toSafeNumber(extra.readBigUInt64LE(cur), 'local header offset');
      }
      return out;
    }
    pos += dataSize;
  }
  throw new MigrationError('invalid_archive', 'Missing ZIP64 extra field for 64-bit entry.');
}

export function openBackupZip(
  zipPath: string,
  options: { maxTotalBytes?: number } = {},
): OpenBackupZip {
  const resolved = resolve(zipPath);
  if (!existsSync(resolved)) {
    throw new MigrationError('archive_not_found', `Backup archive not found: ${resolved}`);
  }
  const fd = openSync(resolved, 'r');
  try {
    const stat = fstatSync(fd);
    if (!stat.isFile()) {
      throw new MigrationError('invalid_archive', `Backup path is not a regular file: ${resolved}`);
    }
    const fileSize = stat.size;
    if (fileSize < 22) {
      throw new MigrationError('invalid_archive', 'File is too small to be a valid ZIP archive.');
    }

    const tailLen = Math.min(fileSize, 65_557);
    const tailStart = fileSize - tailLen;
    const tail = readExactSync(fd, tailLen, tailStart);

    let eocdOffsetInTail = -1;
    for (let pos = tailLen - 22; pos >= 0; pos--) {
      if (tail.readUInt32LE(pos) === EOCD_SIG) {
        const commentLen = tail.readUInt16LE(pos + 20);
        if (pos + 22 + commentLen === tailLen) {
          eocdOffsetInTail = pos;
          break;
        }
      }
    }
    if (eocdOffsetInTail < 0) {
      throw new MigrationError('invalid_archive', 'ZIP End of Central Directory record not found.');
    }

    const eocdFilePos = tailStart + eocdOffsetInTail;
    const diskNumber = tail.readUInt16LE(eocdOffsetInTail + 4);
    const cdDisk = tail.readUInt16LE(eocdOffsetInTail + 6);
    if (diskNumber !== 0 || cdDisk !== 0) {
      throw new MigrationError('invalid_archive', 'Multi-disk ZIP archives are not supported.');
    }

    let totalEntries = tail.readUInt16LE(eocdOffsetInTail + 10);
    let cdSize = tail.readUInt32LE(eocdOffsetInTail + 12);
    let cdOffset = tail.readUInt32LE(eocdOffsetInTail + 16);

    if (eocdFilePos >= 20) {
      const locatorBuf = readExactSync(fd, 20, eocdFilePos - 20);
      if (locatorBuf.readUInt32LE(0) === ZIP64_LOCATOR_SIG) {
        const zip64Offset = toSafeNumber(locatorBuf.readBigUInt64LE(8), 'ZIP64 EOCD offset');
        if (zip64Offset + 56 > eocdFilePos - 20) {
          throw new MigrationError('invalid_archive', 'Invalid ZIP64 EOCD offset.');
        }
        const z64 = readExactSync(fd, 56, zip64Offset);
        if (z64.readUInt32LE(0) !== ZIP64_EOCD_SIG) {
          throw new MigrationError('invalid_archive', 'Invalid ZIP64 EOCD signature.');
        }
        totalEntries = toSafeNumber(z64.readBigUInt64LE(32), 'ZIP64 entry count');
        cdSize = toSafeNumber(z64.readBigUInt64LE(40), 'ZIP64 central directory size');
        cdOffset = toSafeNumber(z64.readBigUInt64LE(48), 'ZIP64 central directory offset');
      }
    }

    if (cdSize > MAX_CENTRAL_DIRECTORY_BYTES) {
      throw new MigrationError('archive_too_large', 'ZIP central directory exceeds safety limit.');
    }
    if (cdOffset + cdSize > eocdFilePos) {
      throw new MigrationError('invalid_archive', 'ZIP central directory extends past end of archive.');
    }

    const cdBuf = readExactSync(fd, cdSize, cdOffset);
    const entries = new Map<string, ZipEntryMeta>();
    const seen = new Set<string>();
    let totalUncompressedBytes = 0;
    let pos = 0;
    let parsedCount = 0;

    while (pos < cdSize) {
      if (pos + 46 > cdSize || cdBuf.readUInt32LE(pos) !== CDH_SIG) {
        throw new MigrationError('invalid_archive', 'Corrupted ZIP central directory entry.');
      }
      const versionMadeBy = cdBuf.readUInt16LE(pos + 4);
      const gpFlags = cdBuf.readUInt16LE(pos + 8);
      const method = cdBuf.readUInt16LE(pos + 10);
      const entryCrc = cdBuf.readUInt32LE(pos + 16);
      let compressedSize = cdBuf.readUInt32LE(pos + 20);
      let uncompressedSize = cdBuf.readUInt32LE(pos + 24);
      const nameLen = cdBuf.readUInt16LE(pos + 28);
      const extraLen = cdBuf.readUInt16LE(pos + 30);
      const commentLen = cdBuf.readUInt16LE(pos + 32);
      const externalAttr = cdBuf.readUInt32LE(pos + 38);
      let localHeaderOffset = cdBuf.readUInt32LE(pos + 42);

      const nextPos = pos + 46 + nameLen + extraLen + commentLen;
      if (nextPos > cdSize) {
        throw new MigrationError('invalid_archive', 'Truncated ZIP central directory entry.');
      }

      const name = cdBuf.subarray(pos + 46, pos + 46 + nameLen).toString('utf8');
      const extra = cdBuf.subarray(pos + 46 + nameLen, pos + 46 + nameLen + extraLen);
      pos = nextPos;
      parsedCount++;

      if ((gpFlags & 0x0001) !== 0) {
        throw new MigrationError('invalid_archive_entry', `Encrypted ZIP entry is not supported: ${name}`);
      }

      const hostOs = versionMadeBy >>> 8;
      const unixMode = (externalAttr >>> 16) & 0o170000;
      if (hostOs === 3 && unixMode === 0o120000) {
        throw new MigrationError('invalid_archive_entry', `Symlink entry is not allowed in backup ZIP: ${name}`);
      }

      if (seen.has(name)) {
        throw new MigrationError('duplicate_archive_entry', `Duplicate ZIP entry detected: ${name}`);
      }
      seen.add(name);

      if (
        uncompressedSize === UINT32_MAX ||
        compressedSize === UINT32_MAX ||
        localHeaderOffset === UINT32_MAX
      ) {
        const z64 = parseZip64Extra(
          extra,
          uncompressedSize === UINT32_MAX,
          compressedSize === UINT32_MAX,
          localHeaderOffset === UINT32_MAX,
        );
        if (z64.uncompressedSize !== undefined) uncompressedSize = z64.uncompressedSize;
        if (z64.compressedSize !== undefined) compressedSize = z64.compressedSize;
        if (z64.localHeaderOffset !== undefined) localHeaderOffset = z64.localHeaderOffset;
      }

      const isDir =
        name.endsWith('/') ||
        (hostOs === 3 && unixMode === 0o040000) ||
        (hostOs === 0 && (externalAttr & 0x10) !== 0);

      if (name === ALLOWED_DIR_ENTRY) {
        if (uncompressedSize !== 0 || compressedSize !== 0) {
          throw new MigrationError('invalid_archive_entry', 'Directory entry assets/ must have size 0.');
        }
        continue;
      }
      if (isDir) {
        throw new MigrationError('invalid_archive_entry', `Unexpected directory entry in backup ZIP: ${name}`);
      }

      validateArchiveFileEntryPath(name);

      if (method !== 0 && method !== 8) {
        throw new MigrationError('invalid_archive_entry', `Unsupported ZIP compression method (${method}) for ${name}.`);
      }

      const maxAllowed = maxBytesForEntry(name);
      if (uncompressedSize > maxAllowed) {
        throw new MigrationError(
          'archive_entry_too_large',
          `ZIP entry ${name} size (${uncompressedSize} bytes) exceeds limit (${maxAllowed} bytes).`,
        );
      }
      if (compressedSize > maxAllowed + DEFLATE_OVERHEAD_MARGIN) {
        throw new MigrationError(
          'archive_entry_too_large',
          `ZIP entry ${name} compressed size (${compressedSize} bytes) exceeds limit.`,
        );
      }
      if (localHeaderOffset >= cdOffset) {
        throw new MigrationError('invalid_archive', `ZIP entry ${name} has invalid local header offset.`);
      }

      totalUncompressedBytes += uncompressedSize;
      if (options.maxTotalBytes !== undefined && totalUncompressedBytes > options.maxTotalBytes) {
        throw new MigrationError('archive_too_large', 'Total uncompressed archive size exceeds safety limit.');
      }

      entries.set(name, {
        name,
        method,
        crc32: entryCrc,
        compressedSize,
        uncompressedSize,
        localHeaderOffset,
      });
    }

    if (parsedCount !== totalEntries) {
      throw new MigrationError('invalid_archive', 'ZIP central directory entry count mismatch.');
    }

    let closed = false;
    return {
      entries,
      mode: stat.mode & 0o777,
      fileSize,
      totalUncompressedBytes,
      readEntry(name: string): Uint8Array {
        if (closed) {
          throw new MigrationError('invalid_archive', 'ZIP archive reader is already closed.');
        }
        const meta = entries.get(name);
        if (!meta) {
          throw new MigrationError('archive_entry_missing', `ZIP entry not found: ${name}`);
        }
        if (meta.localHeaderOffset + 30 > cdOffset) {
          throw new MigrationError('invalid_archive', `Truncated local header for ${name}.`);
        }
        const lfh = readExactSync(fd, 30, meta.localHeaderOffset);
        if (lfh.readUInt32LE(0) !== LFH_SIG) {
          throw new MigrationError('invalid_archive', `Invalid local header signature for ${name}.`);
        }
        const lfhMethod = lfh.readUInt16LE(8);
        if (lfhMethod !== meta.method) {
          throw new MigrationError('invalid_archive', `Compression method mismatch for ${name}.`);
        }
        const lfhNameLen = lfh.readUInt16LE(26);
        const lfhExtraLen = lfh.readUInt16LE(28);
        const nameStart = meta.localHeaderOffset + 30;
        const dataStart = nameStart + lfhNameLen + lfhExtraLen;
        if (dataStart + meta.compressedSize > cdOffset) {
          throw new MigrationError('invalid_archive', `ZIP entry ${name} payload extends past central directory.`);
        }
        const lfhName = readExactSync(fd, lfhNameLen, nameStart).toString('utf8');
        if (lfhName !== meta.name) {
          throw new MigrationError('invalid_archive', `Local header filename mismatch for ${name}.`);
        }

        // Sizes and CRC come from the central directory so Java ZipOutputStream data descriptors (bit 3) work natively.
        const compressed = meta.compressedSize === 0
          ? Buffer.alloc(0)
          : readExactSync(fd, meta.compressedSize, dataStart);
        const maxAllowed = maxBytesForEntry(name);
        let data: Buffer;
        if (meta.method === 0) {
          if (compressed.byteLength !== meta.uncompressedSize) {
            throw new MigrationError('invalid_archive', `Stored entry ${name} size mismatch.`);
          }
          data = compressed;
        } else {
          try {
            data = inflateRawSync(compressed, { maxOutputLength: maxAllowed });
          } catch (error) {
            if ((error as NodeJS.ErrnoException).code === 'ERR_BUFFER_TOO_LARGE') {
              throw new MigrationError(
                'archive_entry_too_large',
                `Decompressed entry ${name} exceeds limit (${maxAllowed} bytes).`,
              );
            }
            throw new MigrationError('invalid_archive', `Failed to decompress ZIP entry ${name}: ${(error as Error).message}`);
          }
          if (data.byteLength !== meta.uncompressedSize) {
            throw new MigrationError('invalid_archive', `Decompressed entry ${name} size does not match header.`);
          }
        }
        if ((crc32(data) >>> 0) !== meta.crc32) {
          throw new MigrationError('invalid_archive', `CRC-32 mismatch for ZIP entry ${name}.`);
        }
        return new Uint8Array(data.buffer, data.byteOffset, data.byteLength);
      },
      close(): void {
        if (!closed) {
          closed = true;
          closeSync(fd);
        }
      },
    };
  } catch (error) {
    try {
      closeSync(fd);
    } catch {}
    throw error;
  }
}

export function readBackupZip(
  zipPath: string,
  options: { maxTotalBytes?: number } = {},
): { entries: Map<string, Uint8Array>; mode: number } {
  const archive = openBackupZip(zipPath, options);
  try {
    const entries = new Map<string, Uint8Array>();
    for (const name of archive.entries.keys()) {
      entries.set(name, archive.readEntry(name));
    }
    return { entries, mode: archive.mode };
  } finally {
    archive.close();
  }
}
