// Has Mozilla sign Vault for Zen as an unlisted add-on (it isn't listed on addons.mozilla.org; only
// people with the file can install it), then saves the signed file. Node's own fetch and crypto only.
//   AMO_JWT_ISSUER=… AMO_JWT_SECRET=… node amo.mjs vault-zen.zip vault-zen-0.1.N.xpi
import fs from 'fs';
import crypto from 'crypto';

const API = 'https://addons.mozilla.org/api/v5';
const [zipPath, outPath] = process.argv.slice(2);
const issuer = process.env.AMO_JWT_ISSUER;
const secret = process.env.AMO_JWT_SECRET;
if (!zipPath || !outPath || !issuer || !secret) { console.error('usage: AMO_JWT_ISSUER=… AMO_JWT_SECRET=… node amo.mjs in.zip out.xpi'); process.exit(2); }

const b64url = (b) => Buffer.from(b).toString('base64url');
/** A fresh token for each request: Mozilla allows at most 5 minutes. */
function token() {
  const now = Math.floor(Date.now() / 1000);
  const head = b64url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const body = b64url(JSON.stringify({ iss: issuer, jti: crypto.randomUUID(), iat: now, exp: now + 60 }));
  const sig = crypto.createHmac('sha256', secret).update(head + '.' + body).digest('base64url');
  return head + '.' + body + '.' + sig;
}

async function call(method, path, body, { raw = false, ok404 = false } = {}) {
  const headers = { Authorization: 'JWT ' + token() };
  let payload = body;
  if (body && !(body instanceof FormData)) { headers['Content-Type'] = 'application/json'; payload = JSON.stringify(body); }
  const url = path.startsWith('https://') ? path : API + path;
  for (let attempt = 1; ; attempt++) {
    const r = await fetch(url, { method, headers, body: payload });
    if (ok404 && r.status === 404) return null;
    if ((r.status === 429 || r.status >= 500) && attempt < 5) { await sleep(attempt * 10000); headers.Authorization = 'JWT ' + token(); continue; }
    if (!r.ok) throw new Error(`${method} ${path}: ${r.status} ${(await r.text()).slice(0, 2000)}`);
    return raw ? Buffer.from(await r.arrayBuffer()) : r.json();
  }
}
const sleep = (ms) => new Promise((res) => setTimeout(res, ms));

const manifest = JSON.parse(fs.readFileSync(new URL('../src/manifest.json', import.meta.url), 'utf8'));
const guid = manifest.browser_specific_settings.gecko.id;

// 1. Upload, and wait for Mozilla's checks.
const form = new FormData();
form.append('upload', new Blob([fs.readFileSync(zipPath)], { type: 'application/zip' }), 'vault-zen.zip');
form.append('channel', 'unlisted');
let up = await call('POST', '/addons/upload/', form);
for (let i = 0; !up.processed; i++) {
  if (i > 60) throw new Error('Mozilla took too long to check the upload');
  await sleep(5000);
  up = await call('GET', `/addons/upload/${up.uuid}/`);
}
if (!up.valid) {
  console.error(JSON.stringify(up.validation && up.validation.messages || up.validation, null, 2));
  throw new Error('Mozilla turned the upload down (above: why)');
}
console.log(`Checked by Mozilla: version ${up.version}`);

// 2. A new version of Vault for Zen, or Vault for Zen itself the first time.
const existing = await call('GET', `/addons/addon/${encodeURIComponent(guid)}/`, null, { ok404: true });
let version;
if (existing) {
  version = await call('POST', `/addons/addon/${encodeURIComponent(guid)}/versions/`, { upload: up.uuid });
} else {
  const made = await call('POST', '/addons/addon/', { version: { upload: up.uuid } });
  version = made.latest_unlisted_version || made.current_version || made.version;
  if (!version || !version.id) {
    const list = await call('GET', `/addons/addon/${encodeURIComponent(guid)}/versions/?filter=all_with_unlisted`);
    version = list.results.find((v) => v.version === up.version);
  }
}
console.log(`Submitted version ${version.version} (${version.id})`);

// 3. Wait for the signature, then fetch the signed file.
let v = version;
for (let i = 0; !(v.file && v.file.status === 'public' && v.file.url); i++) {
  if (v.file && v.file.status === 'disabled') throw new Error('Mozilla rejected this version');
  if (i > 120) throw new Error('Mozilla took too long to sign it');
  await sleep(10000);
  v = await call('GET', `/addons/addon/${encodeURIComponent(guid)}/versions/${v.id}/`);
}
fs.writeFileSync(outPath, await call('GET', v.file.url, null, { raw: true }));
console.log(`Signed: ${outPath} (${fs.statSync(outPath).size} bytes)`);
