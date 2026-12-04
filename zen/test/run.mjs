// Vault for Zen's checks, run in Node (no packages): the browser side must agree with the phone's own
// code on every line of app/build/zen-fixture/ (made by ZenFixtureTest), and with the published vectors.
//   node zen/test/run.mjs [path/to/argon2.wasm]
import fs from 'fs';
import path from 'path';
import { fileURLToPath } from 'url';
import { argon2id } from '../src/lib/argon2.js';
import * as vf from '../src/lib/vaultfile.js';
import * as totp from '../src/lib/totp.js';
import * as domains from '../src/lib/domains.js';
import * as search from '../src/lib/search.js';
import * as tiles from '../src/lib/tiles.js';

const here = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(here, '../..');
const wasmPath = process.argv[2] || path.join(root, 'zen/build/ext/argon2.wasm');
const fixture = path.join(root, 'app/build/zen-fixture');

let failed = 0, passed = 0;
async function check(name, fn) {
  try { await fn(); passed++; console.log('ok   ' + name); }
  catch (e) { failed++; console.log('FAIL ' + name + '\n     ' + (e && e.stack || e)); }
}
function eq(a, b, what) {
  const x = JSON.stringify(a), y = JSON.stringify(b);
  if (x !== y) throw new Error((what || '') + '\n     got      ' + x + '\n     expected ' + y);
}
const hex = (b) => Buffer.from(b).toString('hex');
const fill = (n, v) => new Uint8Array(n).fill(v);

const module = new WebAssembly.Module(fs.readFileSync(wasmPath));
domains.load(fs.readFileSync(path.join(root, 'app/src/main/assets/psl.txt'), 'utf8'));
const expect = JSON.parse(fs.readFileSync(path.join(fixture, 'expect.json'), 'utf8'));
const fileBytes = new Uint8Array(fs.readFileSync(path.join(fixture, 'fixture.vault')));
const data = JSON.parse(expect.json);
const live = data.items.filter((i) => i.deleted == null);

await check('argon2.wasm asks for nothing from outside', () => eq(WebAssembly.Module.imports(module), []));

await check('Argon2id matches RFC 9106 (5.3)', () => {
  const out = argon2id(module, { password: fill(32, 1), salt: fill(16, 2), secret: fill(8, 3), ad: fill(12, 4),
    memoryKiB: 32, iterations: 3, parallelism: 4, length: 32 });
  eq(hex(out), '0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659');
});

await check("opens the phone's own backup, item for item", async () => {
  const f = vf.decode(fileBytes);
  eq(f.kdf.memoryKiB, 65536, 'memory');
  const key = await vf.unlock(f, expect.password, module);
  const got = await vf.readItems(f, key);
  eq(got, data);
});

await check('a wrong password is refused as wrong', async () => {
  const f = vf.decode(fileBytes);
  try { await vf.unlock(f, expect.password + 'x', module); } catch (e) { if (e instanceof vf.WrongPassword) return; throw e; }
  throw new Error('opened with the wrong password');
});

await check('one changed byte in the items refuses to open', async () => {
  const f = vf.decode(fileBytes);
  const key = await vf.unlock(f, expect.password, module);
  const b = fileBytes.slice(); b[b.length - 20] ^= 1;
  try { await vf.readItems(vf.decode(b), key); } catch (e) { if (e instanceof vf.Damaged) return; throw e; }
  throw new Error('opened a changed file');
});

await check('a changed header refuses to open the items', async () => {
  const f = vf.decode(fileBytes);
  const key = await vf.unlock(f, expect.password, module);
  const b = fileBytes.slice(); b[b.length - f.body.length - 1] ^= 1; // the last byte of the header (bio length)
  let opened = false;
  try { await vf.readItems(vf.decode(b), key); opened = true; } catch (e) { /* refused, as it should */ }
  if (opened) throw new Error('header change went unnoticed');
});

await check('anything else is not a vault', () => {
  for (const b of [new Uint8Array(0), new TextEncoder().encode('hello'), fileBytes.slice(0, 40)]) {
    try { vf.decode(b); throw new Error('accepted'); } catch (e) { if (!(e instanceof vf.Damaged)) throw e; }
  }
});

await check('2FA codes match the phone', async () => {
  for (const t of expect.totp) {
    const p = totp.parse(t.totp);
    for (const [ms, c] of t.codes) eq(await totp.code(p, ms), c, t.totp + ' at ' + ms);
  }
});

await check('2FA codes match RFC 6238', async () => {
  const sec = (s) => new TextEncoder().encode(s);
  const cases = [['SHA-1', '12345678901234567890', [[59, '94287082'], [1111111109, '07081804'], [20000000000, '65353130']]],
    ['SHA-256', '12345678901234567890123456789012', [[59, '46119246'], [1234567890, '91819424']]],
    ['SHA-512', '1234567890123456789012345678901234567890123456789012345678901234', [[59, '90693936'], [2000000000, '38618901']]]];
  for (const [alg, s, v] of cases) for (const [t, c] of v)
    eq(await totp.code({ secret: sec(s), digits: 8, period: 30, algorithm: alg }, t * 1000), c, alg + ' ' + t);
});

await check('site parts match the phone', () => { for (const [h, r] of expect.registrable) eq(domains.registrable(h), r, h); });
await check('saved addresses read the same', () => { for (const [u, h] of expect.hostOf) eq(domains.hostOf(u), h, u); });
await check('the same logins fit the same sites', () => {
  for (const [site, ids] of expect.matches) eq(live.filter((i) => domains.matches(i, site)).map((i) => i.id), ids, site);
});
await check('search finds the same, in the same order', () => {
  for (const [q, ids] of expect.search) eq(search.matches(live, q).map((i) => i.id), ids, q);
});

await check('tiles: initials, colours and logos', () => {
  eq(tiles.initials('Epic Games'), 'EG'); eq(tiles.initials('FreeSound'), 'FS'); eq(tiles.initials('netflix'), 'N');
  if (tiles.letterColor('Acme Bank') === '#C9553F') throw new Error('brick');
  const idx = tiles.readLogoIndex(fs.readFileSync(path.join(root, 'app/src/main/assets/logos/index.tsv'), 'utf8'));
  eq(tiles.tileFor(live.find((i) => i.name === 'GitHub'), idx), { logo: 'github' });
  eq(tiles.tileFor({ name: 'Made-up Visa', card: { brand: 'Visa' } }, idx), { logo: 'visa' });
  eq(tiles.tileFor({ name: 'Wi-Fi at home' }, idx).letters, 'WF');
});

console.log(`\n${passed} passed, ${failed} failed`);
process.exit(failed ? 1 : 0);
