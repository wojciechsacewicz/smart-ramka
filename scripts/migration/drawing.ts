import { crc32, inflateSync } from 'node:zlib';

const prefix = 'data:image/png;base64,';

export function validDrawing(url: string): boolean {
  if (url.length > 120_000 || !url.startsWith(prefix)) return false;
  const encoded = url.slice(prefix.length);
  const png = Buffer.from(encoded, 'base64');
  if (png.toString('base64') !== encoded || png.length < 45 ||
      png.readBigUInt64BE() !== 0x89504e470d0a1a0an || png.readUInt32BE(8) !== 13 ||
      png.toString('latin1', 12, 16) !== 'IHDR') return false;

  const width = png.readUInt32BE(16);
  const height = png.readUInt32BE(20);
  const channels = [1, 0, 3, 0, 2, 0, 4][png[25]];
  if (!width || !height || width > 2048 || height > 2048 || width * height > 1024 * 1024 ||
      !channels || png[24] !== 8 || png[26] || png[27] || png[28]) return false;

  const chunks: Buffer[] = [];
  let ended = false;
  for (let offset = 8; offset + 12 <= png.length;) {
    const length = png.readUInt32BE(offset);
    const end = offset + 8 + length;
    if (end + 4 > png.length ||
        crc32(png.subarray(offset + 4, end)) !== png.readUInt32BE(end)) return false;
    const type = png.toString('latin1', offset + 4, offset + 8);
    if (type === 'IEND') {
      if (length || end + 4 !== png.length || !chunks.length) return false;
      const stride = 1 + width * channels;
      const expected = height * stride;
      const data = Buffer.concat(chunks);
      try {
        const { buffer, engine } = inflateSync(data, { info: true, maxOutputLength: expected }) as unknown as {
          buffer: Buffer;
          engine: { bytesWritten: number };
        };
        if (engine.bytesWritten !== data.length || buffer.length !== expected) return false;
        for (let row = 0; row < expected; row += stride) if (buffer[row] > 4) return false;
        return true;
      } catch {
        return false;
      }
    }
    if (type === 'IDAT') {
      if (ended) return false;
      chunks.push(png.subarray(offset + 8, end));
    } else if (offset !== 8) {
      if (!/^[a-z][A-Za-z][A-Z][A-Za-z]$/.test(type)) return false;
      ended = chunks.length > 0;
    }
    offset = end + 4;
  }
  return false;
}
