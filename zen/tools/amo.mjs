// Has Mozilla sign Vault for Zen as an unlisted add-on (it isn't listed on addons.mozilla.org; only
// people with the file can install it), then saves the signed file as vault-zen-<version>.xpi. Node's
// own fetch and crypto only.
//   AMO_JWT_ISSUER=… AMO_JWT_SECRET=… SAME_SINCE=<run> node amo.mjs vault-zen.zip
// SAME_SINCE: the first build with the add-on exactly as it is now. A version Mozilla already has from
// that build or later is the same add-on, so it's fetched (or waited for) rather than sent again.
// Mozilla usually signs in minutes but sometimes takes longer: then this says so and ends without a
// file, and a later build fetches it.
// FETCH_ONLY=1: never sends anything; only fetches the signed file if Mozilla has finished (no zip needed).
import fs from 'fs';
import crypto from 'crypto';

const API = 'https://addons.mozilla.org/api/v5';
const [zipPath] = process.argv.slice(2);
const sameSince = parseInt(process.env.SAME_SINCE || '0', 10) || Infinity;
const fetchOnly = process.env.FETCH_ONLY === '1';
// Spaces or a line break picked up when pasting the secrets into GitHub are left out.
const issuer = (process.env.AMO_JWT_ISSUER || '').trim();
const secret = (process.env.AMO_JWT_SECRET || '').trim();
if ((!zipPath && !fetchOnly) || !issuer || !secret) { console.error('usage: AMO_JWT_ISSUER=… AMO_JWT_SECRET=… SAME_SINCE=<run> node amo.mjs in.zip'); process.exit(2); }
// Mozilla's keys look like user:12345678:123 and 64 letters and digits. Says only whether they do.
if (!/^user:\d+:\d+$/.test(issuer)) console.log('::warning::AMO_JWT_ISSUER doesn\'t look like a JWT issuer (user:12345678:123).');
if (!/^[0-9a-f]{64}$/i.test(secret)) console.log('::warning::AMO_JWT_SECRET doesn\'t look like a JWT secret (64 letters and digits). Copy it again from addons.mozilla.org › API keys.');

const b64url = (b) => Buffer.from(b).toString('base64url');
/** A fresh token for each request: Mozilla allows at most 5 minutes. */
function token() {
  const now = Math.floor(Date.now() / 1000);
  const head = b64url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const body = b64url(JSON.stringify({ iss: issuer, jti: crypto.randomUUID(), iat: now, exp: now + 60 }));
  const sig = crypto.createHmac('sha256', secret).update(head + '.' + body).digest('base64url');
  return head + '.' + body + '.' + sig;
}

async function call(method, path, body, { raw = false } = {}) {
  const headers = { Authorization: 'JWT ' + token() };
  let payload = body;
  if (body && !(body instanceof FormData)) { headers['Content-Type'] = 'application/json'; payload = JSON.stringify(body); }
  const url = path.startsWith('https://') ? path : API + path;
  for (let attempt = 1; ; attempt++) {
    const r = await fetch(url, { method, headers, body: payload });
    if ((r.status === 429 || r.status >= 500) && attempt < 5) { await sleep(attempt * 10000); headers.Authorization = 'JWT ' + token(); continue; }
    if (!r.ok) {
      const text = (await r.text()).slice(0, 2000);
      if (r.status === 401 && /decoding signature/.test(text)) {
        console.log('::error::Mozilla knows the key (AMO_JWT_ISSUER) but not the secret it was signed with: AMO_JWT_SECRET is not that key\'s JWT secret. Copy it again from addons.mozilla.org › API keys (if you made new keys since, both secrets need the new pair).');
      }
      throw new Error(`${method} ${path}: ${r.status} ${text}`);
    }
    return raw ? Buffer.from(await r.arrayBuffer()) : r.json();
  }
}
const sleep = (ms) => new Promise((res) => setTimeout(res, ms));

const manifest = JSON.parse(fs.readFileSync(new URL('../src/manifest.json', import.meta.url), 'utf8'));
const guid = manifest.browser_specific_settings.gecko.id;

const addon = `/addons/addon/${encodeURIComponent(guid)}`;
const run = (v) => parseInt(String(v.version).split('.').pop(), 10);

/** Waits up to [minutes] for Mozilla's signature; the signed version, or null if it isn't ready yet. */
async function signed(v, minutes) {
  const until = Date.now() + minutes * 60000;
  while (!(v.file && v.file.status === 'public' && v.file.url)) {
    if (v.file && v.file.status === 'disabled') throw new Error(`Mozilla turned down version ${v.version}. Look at it on addons.mozilla.org › Developer Hub.`);
    if (Date.now() > until) return null;
    await sleep(15000);
    v = await call('GET', `${addon}/versions/${v.id}/`);
  }
  return v;
}

/** A version Mozilla already has of the add-on as it is now, if any (the newest). */
async function already() {
  if (!isFinite(sameSince)) return null;
  let list;
  try { list = await call('GET', `${addon}/versions/?filter=all_with_unlisted&page_size=50`); } catch (e) { return null; } // not on Mozilla's side yet
  const same = (list.results || []).filter((v) => run(v) >= sameSince && !(v.file && v.file.status === 'disabled'));
  same.sort((a, b) => run(b) - run(a));
  return same.find((v) => v.file && v.file.status === 'public') || same[0] || null;
}

let version = await already();
let minutes = fetchOnly ? 0 : 10;
if (!version && fetchOnly) {
  console.log('Mozilla has no version of Vault for Zen as it is now.');
  process.exit(0);
}
if (version) {
  console.log(`Mozilla already has this add-on as version ${version.version} (${version.file && version.file.status})`);
} else {
  // Upload, and wait for Mozilla's checks.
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
  // One call makes Vault for Zen on Mozilla's side the first time, and a new version after.
  version = (await call('PUT', `${addon}/`, { version: { upload: up.uuid } })).version;
  console.log(`Submitted version ${version.version} (${version.id})`);
  minutes = 25;
}

const v = await signed(version, minutes);
if (!v) {
  console.log(`::warning::Mozilla is still signing Vault for Zen ${version.version}. The next build picks it up once it's ready (installed copies update then).`);
  process.exit(0);
}
const out = `vault-zen-${v.version}.xpi`;
fs.writeFileSync(out, await call('GET', v.file.url, null, { raw: true }));
console.log(`Signed: ${out} (${fs.statSync(out).size} bytes)`);
if (process.env.GITHUB_OUTPUT) fs.appendFileSync(process.env.GITHUB_OUTPUT, `xpi=${out}\n`);
