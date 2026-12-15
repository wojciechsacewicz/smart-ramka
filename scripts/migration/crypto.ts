import { createHash } from 'node:crypto';
import { z } from 'zod';
import { MIGRATION_LIMITS, MigrationError } from './schema.ts';

const TOKEN_43_RE = /^[A-Za-z0-9_-]{43}$/;
const BASE64URL_RE = /^[A-Za-z0-9_-]+$/;
const BASE64_STD_RE = /^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/;

const decryptedAssetSchema = z.object({
  data: z.string().min(4).max(MIGRATION_LIMITS.maxBase64AssetChars),
});

export function sha256Hex(data: Uint8Array | string): string {
  return createHash('sha256').update(data).digest('hex');
}

export function parseSecretToken(raw: string, label: string, cookieName?: string): string {
  let value = raw.trim();
  if (cookieName) {
    if (/^cookie\s*:/i.test(value)) {
      value = value.replace(/^cookie\s*:/i, '').trim();
    }
    if (value.startsWith(`${cookieName}=`)) {
      value = value.slice(cookieName.length + 1).split(';')[0].trim();
    }
  }
  if (!TOKEN_43_RE.test(value)) {
    throw new MigrationError(
      'invalid_secret_format',
      `${label} must be a 43-character unpadded base64url token (value redacted).`,
    );
  }
  return value;
}

function decodeBase64Url(value: string, label: string): Uint8Array<ArrayBuffer> {
  if (!BASE64URL_RE.test(value)) {
    throw new MigrationError('invalid_encoding', `Invalid base64url encoding in ${label}.`);
  }
  const padded = value.replace(/-/g, '+').replace(/_/g, '/');
  const buf = Buffer.from(padded, 'base64');
  const out = new Uint8Array(new ArrayBuffer(buf.byteLength));
  out.set(buf);
  return out;
}

function encodeBase64Url(bytes: Uint8Array): string {
  return Buffer.from(bytes).toString('base64url');
}

export async function importAesKey(base64urlKey: string): Promise<CryptoKey> {
  const token = parseSecretToken(base64urlKey, 'SETTINGS_ENCRYPTION_KEY');
  const raw = decodeBase64Url(token, 'SETTINGS_ENCRYPTION_KEY');
  if (raw.byteLength !== 32) {
    throw new MigrationError('invalid_secret_format', 'SETTINGS_ENCRYPTION_KEY must decode to 32 bytes.');
  }
  return crypto.subtle.importKey('raw', raw, 'AES-GCM', false, ['encrypt', 'decrypt']);
}

export async function decryptWorkerAsset(key: CryptoKey, assetId: string, cipher: string): Promise<Uint8Array> {
  const parts = cipher.split('.');
  if (parts.length !== 3 || parts[0] !== 'v1' || !parts[1] || !parts[2]) {
    throw new MigrationError('asset_decrypt_failed', `Asset ${assetId} has an unsupported ciphertext envelope.`);
  }
  let iv: Uint8Array<ArrayBuffer>;
  let ciphertext: Uint8Array<ArrayBuffer>;
  try {
    iv = decodeBase64Url(parts[1], `asset ${assetId} IV`);
    ciphertext = decodeBase64Url(parts[2], `asset ${assetId} ciphertext`);
  } catch {
    throw new MigrationError('asset_decrypt_failed', `Asset ${assetId} has corrupted base64url encoding.`);
  }
  if (iv.byteLength !== 12) {
    throw new MigrationError('asset_decrypt_failed', `Asset ${assetId} has invalid AES-GCM IV length.`);
  }
  let plaintext: ArrayBuffer;
  try {
    plaintext = await crypto.subtle.decrypt(
      {
        name: 'AES-GCM',
        iv,
        additionalData: new TextEncoder().encode(`ramka:v1:asset:${assetId}`),
      },
      key,
      ciphertext,
    );
  } catch {
    throw new MigrationError(
      'asset_decrypt_failed',
      `Failed to decrypt asset ${assetId}. Verify SETTINGS_ENCRYPTION_KEY matches this D1 database.`,
    );
  }
  let payload: z.infer<typeof decryptedAssetSchema>;
  try {
    const parsedJson: unknown = JSON.parse(new TextDecoder().decode(plaintext));
    payload = decryptedAssetSchema.parse(parsedJson);
  } catch {
    throw new MigrationError('asset_decrypt_failed', `Decrypted payload for asset ${assetId} has invalid JSON shape.`);
  }
  if (!BASE64_STD_RE.test(payload.data)) {
    throw new MigrationError('asset_decrypt_failed', `Decrypted payload for asset ${assetId} has invalid base64 data.`);
  }
  return new Uint8Array(Buffer.from(payload.data, 'base64'));
}

export async function encryptWorkerAsset(key: CryptoKey, assetId: string, jpeg: Uint8Array): Promise<string> {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const payload = JSON.stringify({ data: Buffer.from(jpeg).toString('base64') });
  const ciphertext = await crypto.subtle.encrypt(
    {
      name: 'AES-GCM',
      iv,
      additionalData: new TextEncoder().encode(`ramka:v1:asset:${assetId}`),
    },
    key,
    new TextEncoder().encode(payload),
  );
  return `v1.${encodeBase64Url(iv)}.${encodeBase64Url(new Uint8Array(ciphertext))}`;
}
