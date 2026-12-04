/** 2FA codes (RFC 6238), from an otpauth://totp/… address or a bare Base32 secret, as Totp.kt reads them. */

export function base32(s) {
  const clean = s.toUpperCase().replace(/[ \-=]/g, '');
  if (!clean) return null;
  const out = [];
  let buffer = 0, bits = 0;
  for (const ch of clean) {
    let v;
    if (ch >= 'A' && ch <= 'Z') v = ch.charCodeAt(0) - 65;
    else if (ch >= '2' && ch <= '7') v = ch.charCodeAt(0) - 50 + 26;
    else return null;
    buffer = ((buffer << 5) | v) & 0xffff;
    bits += 5;
    if (bits >= 8) { out.push((buffer >> (bits - 8)) & 0xff); bits -= 8; }
  }
  return out.length ? new Uint8Array(out) : null;
}

/** What's in a login's 2FA field, or null if it isn't a usable code. */
export function parse(text) {
  try {
    const t = (text || '').trim();
    if (!t) return null;
    if (t.toLowerCase().startsWith('otpauth://')) {
      const q = t.includes('?') ? t.slice(t.indexOf('?') + 1) : '';
      const params = {};
      for (const p of q.split('&')) {
        const eq = p.indexOf('=');
        const k = (eq < 0 ? p : p.slice(0, eq)).toLowerCase();
        const v = eq < 0 ? '' : decodeURIComponent(p.slice(eq + 1).replace(/\+/g, ' '));
        params[k] = v;
      }
      if (!t.slice(10).toLowerCase().startsWith('totp')) return null;
      if (params.secret == null) return null;
      const secret = base32(params.secret);
      if (!secret) return null;
      const d = parseInt(params.digits, 10);
      const per = parseInt(params.period, 10);
      const alg = (params.algorithm || '').toUpperCase();
      return {
        secret,
        digits: /^\d+$/.test(params.digits || '') && d >= 6 && d <= 10 ? d : 6,
        period: /^\d+$/.test(params.period || '') && per >= 1 && per <= 300 ? per : 30,
        algorithm: alg === 'SHA256' ? 'SHA-256' : alg === 'SHA512' ? 'SHA-512' : 'SHA-1',
      };
    }
    if (t.toLowerCase().startsWith('steam://')) return null;
    const secret = base32(t);
    return secret ? { secret, digits: 6, period: 30, algorithm: 'SHA-1' } : null;
  } catch (e) {
    return null;
  }
}

/** The code at [ms] (milliseconds since 1970). */
export async function code(t, ms = Date.now()) {
  let counter = Math.floor(Math.floor(ms / 1000) / t.period);
  const msg = new Uint8Array(8);
  for (let i = 7; i >= 0; i--) { msg[i] = counter % 256; counter = Math.floor(counter / 256); }
  const key = await crypto.subtle.importKey('raw', t.secret, { name: 'HMAC', hash: t.algorithm }, false, ['sign']);
  const h = new Uint8Array(await crypto.subtle.sign('HMAC', key, msg));
  const o = h[h.length - 1] & 0x0f;
  const bin = ((h[o] & 0x7f) * 2 ** 24) + (h[o + 1] << 16) + (h[o + 2] << 8) + h[o + 3];
  return String(bin % 10 ** t.digits).padStart(t.digits, '0');
}

/** Seconds until the code changes. */
export function remaining(t, ms = Date.now()) {
  const s = ms / 1000;
  return t.period - (s % t.period);
}
