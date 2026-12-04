/**
 * Argon2id in the browser: Argon2's own reference code, built into WebAssembly (zen/argon2). A fresh
 * instance for every unlock; everything it held is wiped before it's let go.
 */

/** Argon2 asks for this much memory at most here (the phone uses 64 MiB). */
const MAX_KIB = 1024 * 1024;

/** [module] is the compiled argon2.wasm. Returns the key as bytes. */
export function argon2id(module, { password, salt, memoryKiB, iterations, parallelism, length = 32, secret, ad }) {
  if (memoryKiB > MAX_KIB) throw new Error('This vault asks for more memory than the browser can give it.');
  const e = new WebAssembly.Instance(module, {}).exports;
  const put = (bytes) => {
    const b = bytes || new Uint8Array(0);
    const at = e.zen_alloc(Math.max(1, b.length));
    new Uint8Array(e.memory.buffer, at, b.length).set(b);
    return [at, b.length];
  };
  try {
    const [pw, pwLen] = put(password);
    const [s, sLen] = put(salt);
    const [k, kLen] = put(secret);
    const [a, aLen] = put(ad);
    const out = e.zen_alloc(length);
    if (!out) throw new Error('Not enough memory to unlock.');
    const r = e.zen_argon2id(pw, pwLen, s, sLen, k, kLen, a, aLen, iterations, memoryKiB, parallelism, out, length);
    if (r !== 0) throw new Error('Argon2 refused (' + r + ')');
    return new Uint8Array(e.memory.buffer, out, length).slice();
  } finally {
    e.zen_wipe();
  }
}
