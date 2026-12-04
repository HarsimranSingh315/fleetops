/**
 * Session protection for the server-side store (ID-2, ADR-0018).
 *
 * - The session ID from the cookie is stored only as a SHA-256 hash, so a copy of the database can't be
 *   turned back into a working cookie.
 * - Session contents (including access and refresh tokens) are encrypted with AES-256-GCM before they
 *   reach the database. The key comes from the website's environment (WEB_SESSION_ENCRYPTION_KEY) and is
 *   never stored with the data. The session ID hash is bound in as associated data, so a ciphertext copied
 *   onto another row won't decrypt.
 */
import { createCipheriv, createDecipheriv, createHash, randomBytes } from "node:crypto";

const VERSION = 1;
const IV_BYTES = 12;
const TAG_BYTES = 16;

export function hashSessionId(id: string): string {
  return createHash("sha256").update(id, "utf8").digest("hex");
}

/** Reads a 32-byte key given as 64 hex characters; refuses anything else. */
export function parseKey(hex: string | undefined): Buffer {
  if (!hex || !/^[0-9a-fA-F]{64}$/.test(hex)) {
    throw new Error("WEB_SESSION_ENCRYPTION_KEY must be 64 hex characters (openssl rand -hex 32)");
  }
  return Buffer.from(hex, "hex");
}

/** version (1 byte) | IV (12) | auth tag (16) | ciphertext */
export function encrypt(plaintext: string, key: Buffer, idHash: string): Buffer {
  const iv = randomBytes(IV_BYTES);
  const cipher = createCipheriv("aes-256-gcm", key, iv, { authTagLength: TAG_BYTES });
  cipher.setAAD(Buffer.from(idHash, "utf8"));
  const body = Buffer.concat([cipher.update(plaintext, "utf8"), cipher.final()]);
  return Buffer.concat([Buffer.from([VERSION]), iv, cipher.getAuthTag(), body]);
}

/** Throws if the data was changed, belongs to another session, or was made with another key. */
export function decrypt(blob: Buffer, key: Buffer, idHash: string): string {
  if (blob.length < 1 + IV_BYTES + TAG_BYTES || blob[0] !== VERSION) {
    throw new Error("Unknown session data format");
  }
  const iv = blob.subarray(1, 1 + IV_BYTES);
  const tag = blob.subarray(1 + IV_BYTES, 1 + IV_BYTES + TAG_BYTES);
  const body = blob.subarray(1 + IV_BYTES + TAG_BYTES);
  const decipher = createDecipheriv("aes-256-gcm", key, iv, { authTagLength: TAG_BYTES });
  decipher.setAAD(Buffer.from(idHash, "utf8"));
  decipher.setAuthTag(tag);
  return Buffer.concat([decipher.update(body), decipher.final()]).toString("utf8");
}
