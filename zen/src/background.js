/**
 * Vault for Zen's keeper. It holds the vault file (still locked, as the phone wrote it) in the
 * extension's storage, and while it's unlocked, the vault key in memory only (storage.session,
 * gone when Zen closes). It answers only Vault's own pages, never a website, and fills only the page
 * you're on, after you picked a login for that very site. It never goes online: there's no network
 * permission, and the pages' rules allow nothing but Vault's own files.
 */
import * as vf from './lib/vaultfile.js';
import * as domains from './lib/domains.js';
import { tileFor, readLogoIndex } from './lib/tiles.js';
import { subline, site } from './lib/items.js';
import { fillPage } from './lib/fill.js';
import * as totp from './lib/totp.js';

/** Away from the computer this long (or it locks), and it locks too. */
const IDLE_SEC = 10 * 60;
/** Not used for this long: locked. */
const UNUSED_MS = 60 * 60 * 1000;
/** A copied password or code is cleared after this long, as on the phone. */
const CLIP_MS = 60 * 1000;

const own = browser.runtime.getURL('');
let argon2 = null;
let pslReady = false;
let logoIndex = null;
let logoPaths = null;
/** The items while unlocked (dropped on lock, or when Zen puts this page to sleep). */
let open = null;

// ---- Locking ----

browser.idle.setDetectionInterval(IDLE_SEC);
browser.idle.onStateChanged.addListener((state) => { if (state !== 'active') lock(); });
browser.alarms.create('expiry', { periodInMinutes: 1 });
browser.alarms.onAlarm.addListener((a) => {
  if (a.name === 'expiry') expired();
  if (a.name === 'clip') clearClip();
});

async function lock() {
  open = null;
  await browser.storage.session.remove(['key', 'lastUsed']);
  await clearClip();
}

/** Checked before anything is shown or filled: timers can be held back while the computer sleeps. */
async function expired() {
  const s = await browser.storage.session.get(['key', 'lastUsed']);
  if (!s.key) return true;
  if (Date.now() - (s.lastUsed || 0) > UNUSED_MS) { await lock(); return true; }
  return false;
}

async function touch() { await browser.storage.session.set({ lastUsed: Date.now() }); }

// ---- The clipboard ----

async function copied() {
  const at = Date.now() + CLIP_MS;
  await browser.storage.session.set({ clipAt: at });
  browser.alarms.create('clip', { when: at });
  setTimeout(clearClip, CLIP_MS + 50);
  return { clearsAt: at };
}

async function clearClip() {
  const s = await browser.storage.session.get('clipAt');
  if (!s.clipAt) return;
  await browser.storage.session.remove('clipAt');
  browser.alarms.clear('clip');
  browser.action.setBadgeText({ text: '' });
  // This may also clear something copied after it; that's the trade, as on the phone.
  try { await navigator.clipboard.writeText(''); } catch (e) {
    try {
      const t = document.createElement('textarea');
      t.value = ' ';
      document.body.appendChild(t);
      t.select();
      document.execCommand('copy');
      t.remove();
    } catch (e2) { /* nothing more to try */ }
  }
}

// ---- The file and the items ----

const b64 = {
  to(bytes) { let s = ''; for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode(...bytes.subarray(i, i + 0x8000)); return btoa(s); },
  from(text) { const s = atob(text); const b = new Uint8Array(s.length); for (let i = 0; i < s.length; i++) b[i] = s.charCodeAt(i); return b; },
};

async function stored() {
  const s = await browser.storage.local.get(['file', 'fileName', 'fileTime', 'loadedAt']);
  return s.file ? { file: vf.decode(b64.from(s.file)), fileName: s.fileName, fileTime: s.fileTime, loadedAt: s.loadedAt } : null;
}

async function wasm() {
  if (!argon2) argon2 = await WebAssembly.compileStreaming(fetch(browser.runtime.getURL('argon2.wasm')));
  return argon2;
}

async function psl() {
  if (pslReady) return;
  domains.load(await (await fetch(browser.runtime.getURL('psl.txt'))).text());
  pslReady = true;
}

async function logos() {
  if (!logoIndex) logoIndex = readLogoIndex(await (await fetch(browser.runtime.getURL('logos/index.tsv'))).text());
  return logoIndex;
}

/** The open items, or null when locked. */
async function items() {
  if (await expired()) return null;
  if (open) return open;
  const s = await browser.storage.session.get('key');
  const st = await stored();
  if (!s.key || !st) return null;
  try {
    open = await vf.readItems(st.file, b64.from(s.key));
  } catch (e) {
    await lock();
    return null;
  }
  return open;
}

async function state() {
  const s = await browser.storage.local.get(['fileName', 'fileTime', 'loadedAt']);
  const unlocked = !!(await items());
  const c = await browser.storage.session.get('clipAt');
  return { loaded: !!s.loadedAt, fileName: s.fileName, fileTime: s.fileTime, loadedAt: s.loadedAt, unlocked, clipAt: c.clipAt || 0 };
}

/** A new copy of the vault file, picked on the load page. It stays unlocked if the same key opens it. */
async function load({ bytes, name, lastModified }) {
  const b = b64.from(bytes);
  const file = vf.decode(b); // throws Damaged for anything else
  const s = await browser.storage.session.get('key');
  let kept = false, count = 0;
  if (s.key && !(await expired())) {
    try { const d = await vf.readItems(file, b64.from(s.key)); open = d; kept = true; count = d.items.filter((i) => i.deleted == null).length; } catch (e) { kept = false; }
  }
  await browser.storage.local.set({ file: bytes, fileName: name, fileTime: lastModified, loadedAt: Date.now() });
  if (!kept) await lock();
  return { ok: true, kept, count };
}

async function unlock({ password }) {
  const st = await stored();
  if (!st) return { ok: false, why: 'none' };
  try {
    const key = await vf.unlock(st.file, password, await wasm());
    open = await vf.readItems(st.file, key);
    await browser.storage.session.set({ key: b64.to(key), lastUsed: Date.now() });
    key.fill(0);
    return { ok: true };
  } catch (e) {
    if (e instanceof vf.WrongPassword) return { ok: false, why: 'wrong' };
    if (e instanceof vf.Damaged) return { ok: false, why: 'damaged' };
    return { ok: false, why: 'error', message: String(e && e.message || e) };
  }
}

/** Where the page you're on is, if Vault may see it (you opened Vault on it). */
async function pageOf(tabId) {
  if (tabId == null) return null;
  try {
    const tab = await browser.tabs.get(tabId);
    if (!tab.url) return null;
    const u = new URL(tab.url);
    if (u.protocol !== 'http:' && u.protocol !== 'https:') return { web: false };
    return { web: true, host: u.hostname, origin: u.origin, secure: u.protocol === 'https:', shown: u.hostname.replace(/^www\./, '') };
  } catch (e) {
    return null;
  }
}

/** The list: everything but secrets (names, usernames, sites, tiles), and which fit the page. */
async function list({ tabId }) {
  const d = await items();
  if (!d) return { locked: true };
  await touch();
  await psl();
  const idx = await logos();
  const page = await pageOf(tabId);
  const live = d.items.filter((i) => i.deleted == null);
  const out = live.map((i) => ({
    id: i.id, kind: i.kind, name: i.name, folder: i.folder || '', favorite: !!i.favorite,
    login: i.login ? { username: i.login.username, uris: (i.login.uris || []).map((u) => ({ value: u.value, match: u.match })) } : null,
    sub: subline(i), site: site(i), tile: tileFor(i, idx), totp: !!(i.login && i.login.totp),
    fits: !!(page && page.web && i.kind === 'LOGIN' && domains.matches(i, page.host)),
  }));
  return { items: out, page, folders: d.folders || [] };
}

/** One item, whole (its passkeys left out: they stay on the phone). */
async function item({ id }) {
  const d = await items();
  if (!d) return { locked: true };
  await touch();
  const i = d.items.find((x) => x.id === id);
  if (!i) return { gone: true };
  const copy = JSON.parse(JSON.stringify(i));
  if (copy.login) delete copy.login.passkeys;
  return { item: copy, tile: tileFor(i, await logos()) };
}

/**
 * After a fill, the login's 2FA code goes on the clipboard, ready for the next page (cleared after
 * 60 s, like anything copied). The toolbar button says 2FA while it's there.
 */
async function copyCode(login) {
  const t = totp.parse(login.totp);
  if (!t) return false;
  try { await navigator.clipboard.writeText(await totp.code(t)); } catch (e) { return false; }
  await copied();
  browser.action.setBadgeBackgroundColor({ color: '#3E9E94' });
  browser.action.setBadgeText({ text: '2FA' });
  return true;
}

async function fill({ id, tabId }) {
  const d = await items();
  if (!d) return { locked: true };
  await touch();
  await psl();
  const i = d.items.find((x) => x.id === id && x.deleted == null);
  if (!i || !i.login) return { ok: false, why: 'none' };
  const page = await pageOf(tabId);
  if (!page) return { ok: false, why: 'noaccess' };
  if (!page.web) return { ok: false, why: 'notsite' };
  const fitting = (i.login.uris || []).filter((u) => domains.matchesUri(u, page.host));
  if (!fitting.length) return { ok: false, why: 'othersite', site: site(i), page: page.shown };
  // Saved for the https site, and this page isn't secure: nothing is filled.
  if (!page.secure && fitting.every((u) => !/^http:/i.test(u.value.trim()))) return { ok: false, why: 'insecure', page: page.shown };
  try {
    const [r] = await browser.scripting.executeScript({
      target: { tabId, frameIds: [0] }, func: fillPage, args: [page.origin, i.login.username || '', i.login.password || ''],
    });
    if (!(r && r.result && r.result.ok)) return { ok: false, why: (r && r.result && r.result.why) || 'nofields' };
    return { ...r.result, code: await copyCode(i.login) };
  } catch (e) {
    return { ok: false, why: 'noaccess' };
  }
}

/** Shapes of built-in logos, read from paths.tsv once, only for the ones asked for. */
async function logoShapes({ slugs }) {
  const idx = await logos();
  if (!logoPaths) {
    logoPaths = new Map();
    const text = await (await fetch(browser.runtime.getURL('logos/paths.tsv'))).text();
    for (const line of text.split('\n')) { const t = line.indexOf('\t'); if (t > 0) logoPaths.set(line.slice(0, t), line.slice(t + 1).trim()); }
  }
  const out = {};
  for (const s of slugs || []) if (logoPaths.has(s)) out[s] = { path: logoPaths.get(s), color: (idx.bySlug.get(s) || {}).color || '#F3E7D3' };
  return out;
}

async function openSite({ url }) {
  if (domains.hostOf(url) == null) return { ok: false };
  const u = /^https?:\/\//i.test(url.trim()) ? url.trim() : 'https://' + url.trim();
  await browser.tabs.create({ url: u });
  return { ok: true };
}

// ---- One key, or a right click: fill this page ----
// The popup opens straight away (it can only be opened right as the key is pressed) and fills on its
// own when exactly one login fits the page; otherwise it shows them, or asks to unlock first.

let quickAt = 0;
function quick() {
  quickAt = Date.now();
  browser.action.openPopup().catch(() => {});
}
browser.commands.onCommand.addListener((name) => { if (name === 'fill') quick(); });
browser.menus.onClicked.addListener((info) => { if (info.menuItemId === 'fill') quick(); });
browser.menus.removeAll().then(() => browser.menus.create({ id: 'fill', title: 'Fill with Vault', contexts: ['editable', 'password'] }));

async function takeQuick() {
  const q = Date.now() - quickAt < 10000;
  quickAt = 0;
  return { quick: q };
}

const handlers = { state, load, unlock, takeQuick, lock: async () => { await lock(); return { ok: true }; }, list, item, fill, copied,
  clearClip: async () => { await clearClip(); return { ok: true }; }, logoShapes, openSite };

browser.runtime.onMessage.addListener((msg, sender) => {
  // Only Vault's own pages: never a website, never another extension.
  if (sender.id !== browser.runtime.id || typeof sender.url !== 'string' || !sender.url.startsWith(own)) return undefined;
  const h = msg && handlers[msg.type];
  if (!h) return undefined;
  return h(msg).catch((e) => ({ ok: false, why: 'error', message: String(e && e.message || e) }));
});
