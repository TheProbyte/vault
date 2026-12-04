/**
 * The vault file, read exactly as the phone writes it (VaultFile.kt): a small header (format, Argon2
 * settings, salt, the vault key sealed by the master password, maybe a fingerprint copy), then the
 * items as one AES-256-GCM blob with the header as associated data. Read only: Zen never writes one.
 */
import { argon2id } from './argon2.js';

const MAGIC = [0x56, 0x4c, 0x54, 0x31]; // "VLT1"
const FORMAT = 1;
const NONCE = 12;
const PW_AAD = new TextEncoder().encode('vault-key/password');

export class WrongPassword extends Error { constructor() { super("That's not it"); } }
export class Damaged extends Error { constructor(why) { super(why || "This file isn't a Vault backup, or it's damaged"); } }

/** Splits a .vault file into its parts. Throws [Damaged] for anything that isn't one. */
export function decode(bytes) {
  try {
    const b = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
    const v = new DataView(b.buffer, b.byteOffset, b.byteLength);
    let i = 0;
    for (let j = 0; j < 4; j++) if (b[i++] !== MAGIC[j]) throw new Damaged();
    if (b[i++] !== FORMAT) throw new Damaged('This vault was made by a newer Vault. Update Vault for Zen.');
    const memoryKiB = v.getInt32(i); i += 4;
    const iterations = v.getInt32(i); i += 4;
    const parallelism = b[i++];
    if (memoryKiB < 8 || memoryKiB > 4 * 1024 * 1024 || iterations < 1 || iterations > 100 || parallelism < 1) throw new Damaged();
    const saltLen = b[i++];
    const salt = b.slice(i, i + saltLen); i += saltLen;
    const pwLen = v.getUint16(i); i += 2;
    const passwordWrapped = b.slice(i, i + pwLen); i += pwLen;
    const bioLen = v.getUint16(i); i += 2;
    i += bioLen;
    if (salt.length !== saltLen || passwordWrapped.length !== pwLen || i > b.length) throw new Damaged();
    const header = b.slice(0, i);
    const body = b.slice(i);
    if (body.length < NONCE + 16) throw new Damaged();
    return { kdf: { memoryKiB, iterations, parallelism, salt }, passwordWrapped, header, body };
  } catch (e) {
    if (e instanceof Damaged) throw e;
    throw new Damaged();
  }
}

async function open(keyBytes, sealed, aad) {
  const key = await crypto.subtle.importKey('raw', keyBytes, 'AES-GCM', false, ['decrypt']);
  const plain = await crypto.subtle.decrypt(
    { name: 'AES-GCM', iv: sealed.slice(0, NONCE), additionalData: aad, tagLength: 128 }, key, sealed.slice(NONCE));
  return new Uint8Array(plain);
}

/** The vault key, from the master password. Slow on purpose (Argon2id, as the file says). */
export async function unlock(file, password, argon2Module) {
  const pw = new TextEncoder().encode(password);
  let pk;
  try {
    pk = argon2id(argon2Module, {
      password: pw, salt: file.kdf.salt, memoryKiB: file.kdf.memoryKiB,
      iterations: file.kdf.iterations, parallelism: file.kdf.parallelism, length: 32,
    });
  } finally {
    pw.fill(0);
  }
  try {
    return await open(pk, file.passwordWrapped, PW_AAD);
  } catch (e) {
    throw new WrongPassword();
  } finally {
    pk.fill(0);
  }
}

/** The items, as the phone saved them ({ v, items, folders }). Throws [Damaged] if a byte changed. */
export async function readItems(file, vaultKey) {
  let plain;
  try {
    plain = await open(vaultKey, file.body, file.header);
  } catch (e) {
    throw new Damaged();
  }
  try {
    return JSON.parse(new TextDecoder().decode(plain));
  } finally {
    plain.fill(0);
  }
}
