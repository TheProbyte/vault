/**
 * The popup: Vault's list (what fits the page you're on first), an item's page as glass over it,
 * the locked dial's quieter cousin, and the first-run steps. Secrets arrive one item at a time, only
 * when you open it, and go when the popup closes.
 */
import { h, glyph, star, tile, drawLogos, send, unlockForm } from '../lib/ui.js';
import * as search from '../lib/search.js';
import * as totp from '../lib/totp.js';
import { ago } from '../lib/words.js';
import { hostOf, appPackage } from '../lib/domains.js';

const app = document.getElementById('app');
let tabId = null;
let model = null;
let query = '';
let sel = 0;
let shown = [];
let rowsBox = null;
let searchInput = null;
let sheet = null;
let ticker = null;
let clipPill = null;
let clipTick = null;
const shapes = {};
/** Opened by the fill key or Fill with Vault: fill straight away if exactly one login fits. */
let quickFill = false;

function openLoad() {
  browser.tabs.create({ url: browser.runtime.getURL('load/load.html') });
  window.close();
}

function padlock() {
  const ns = 'http://www.w3.org/2000/svg';
  const s = document.createElementNS(ns, 'svg');
  s.setAttribute('viewBox', '28 26 52 54');
  s.setAttribute('class', 'padlock');
  const add = (d, a) => { const p = document.createElementNS(ns, 'path'); p.setAttribute('d', d); for (const k in a) p.setAttribute(k, a[k]); s.append(p); };
  add('M42,50 V43 A12,12 0 0,1 66,43 V50', { stroke: '#E2702F', 'stroke-width': '5', 'stroke-linecap': 'round', fill: 'none' });
  add('M38,50 H70 A4,4 0 0,1 74,54 V72 A4,4 0 0,1 70,76 H38 A4,4 0 0,1 34,72 V54 A4,4 0 0,1 38,50 Z', { fill: '#E8B53A' });
  add('M54,57 a4,4 0 1,0 0.01,0 Z M52.2,62 h3.6 l1,8 h-5.6 Z', { fill: '#0D0B09' });
  return s;
}

// ---- Before there's a vault ----

function showEmpty() {
  const step = (n, a, b) => h('li', {}, h('span', { text: n }), h('span', {}, a, h('div', { class: 'dim', text: b })));
  app.replaceChildren(h('section', { class: 'view' }, h('div', { class: 'center' },
    padlock(),
    h('h1', { text: 'Vault' }),
    h('div', { class: 'say', text: 'Bring your vault over from your phone' }),
    h('ol', { class: 'pane steps' },
      step('1', 'On your phone: Settings › Backup and import', 'Turn on Automatic backups and pick a folder.'),
      step('2', 'Sync that folder to this computer', 'Syncthing does it over your Wi-Fi.'),
      step('3', 'Choose vault-backup.vault from it', 'It stays locked until you unlock it here.')),
    h('button', { class: 'lens main wide', onclick: openLoad }, glyph('file'), 'Choose your vault file'))));
}

// ---- Locked ----

function showLocked(st) {
  stopTicker();
  const form = unlockForm(() => showList(true));
  const when = st.fileTime || st.loadedAt;
  app.replaceChildren(h('section', { class: 'view' }, h('div', { class: 'center' },
    padlock(),
    h('h1', { text: 'Vault' }),
    h('div', { class: 'say', text: when ? 'Your vault from ' + ago(when) : 'Locked' }),
    form.el,
    h('button', { class: 'link-quiet', text: 'Load a newer copy', onclick: openLoad }))));
  form.focus();
}

// ---- The list ----

async function showList(entering) {
  const [r, st] = await Promise.all([send('list', { tabId }), send('state')]);
  if (!r || r.locked) return showLocked(st);
  let missed = null;
  if (quickFill) {
    quickFill = false;
    const fit = r.items.filter((i) => i.fits);
    if (fit.length === 1) {
      const f = await send('fill', { id: fit[0].id, tabId });
      if (f && f.ok) { window.close(); return; }
      missed = f;
    }
  }
  model = r;
  query = '';
  sel = 0;
  const page = r.page;
  const fits = r.items.filter((i) => i.fits).length;
  const say = page && page.web
    ? (fits ? `On ${page.shown} · ${fits} ${fits === 1 ? 'login' : 'logins'}` : `Nothing saved for ${page.shown}`)
    : `${r.items.length} items · from ${ago(st.fileTime || st.loadedAt)}`;
  rowsBox = h('div', { class: 'scroll' });
  searchInput = h('input', { type: 'text', placeholder: `Search ${r.items.length} items`, spellcheck: 'false', autocomplete: 'off',
    'aria-label': 'Search', oninput: () => { query = searchInput.value; sel = 0; renderRows(false); } });
  const view = h('section', { class: 'view' },
    h('div', { class: 'head' }, h('h1', { text: 'Vault' }), h('div', { class: 'say', text: say })),
    rowsBox,
    h('div', { class: 'dock' },
      h('button', { class: 'lens round', title: 'Lock', 'aria-label': 'Lock', onclick: lockNow }, glyph('lock')),
      h('label', { class: 'searchbar' }, glyph('search'), searchInput),
      h('button', { class: 'lens round', title: 'Load a newer copy', 'aria-label': 'Load a newer copy', onclick: openLoad }, glyph('update'))));
  app.replaceChildren(view);
  clipPill = null;
  renderRows(entering);
  searchInput.focus();
  if (st.clipAt && st.clipAt > Date.now()) showClip(st.clipAt);
  if (missed) note((WHY[missed.why] || (() => "Couldn't fill it"))(missed));
}

async function lockNow() {
  await send('lock');
  showLocked(await send('state'));
}

const byName = (a, b) => a.name.toLowerCase().localeCompare(b.name.toLowerCase());

function renderRows(entering) {
  rowsBox.replaceChildren();
  shown = [];
  const items = model.items;
  const q = query.trim();
  let n = 0;
  const add = (it, canFill = true) => {
    const r = row(it, canFill);
    if (entering && n < 14) { r.classList.add('rise'); r.style.animationDelay = n * 22 + 'ms'; }
    n++;
    rowsBox.append(r);
  };
  if (q) {
    const found = search.matches(items, q);
    if (!found.length) {
      rowsBox.append(h('div', { class: 'nothing' }, h('b', { text: 'Nothing called that' }), 'Try fewer letters, or part of the site.'));
    }
    found.forEach((it) => add(it));
  } else {
    const here = items.filter((i) => i.fits).sort(byName);
    if (here.length) {
      rowsBox.append(h('div', { class: 'chip here', text: 'On this site' }));
      here.forEach((it) => add(it));
    }
    let letter = null;
    for (const it of [...items].sort(byName)) {
      const first = (it.name.trim()[0] || '#').toUpperCase();
      const l = /\p{L}/u.test(first) ? first : '#';
      if (l !== letter) { letter = l; rowsBox.append(h('div', { class: 'chip', text: l })); }
      add(it, false);
    }
    if (!items.length) rowsBox.append(h('div', { class: 'nothing' }, h('b', { text: 'Nothing here yet' }), 'Add logins on your phone, then load the new copy.'));
  }
  mark();
  wantLogos();
}

function row(it, canFill) {
  const kids = [tile(it.tile), h('div', { class: 'words' }, h('div', { class: 'name', text: it.name || 'No name' }), it.sub ? h('div', { class: 'sub', text: it.sub }) : null)];
  if (it.favorite) { const s = star(); s.setAttribute('class', 'fav'); kids.push(s); }
  if (it.fits && canFill) kids.push(h('button', { class: 'lens main fill', title: 'Fill this login' + (fillKey ? ' (' + fillKey + ')' : ''), onclick: (e) => { e.stopPropagation(); fill(it.id); } }, glyph('fill'), 'Fill'));
  const r = h('div', { class: 'row', role: 'button', tabindex: '-1' }, ...kids);
  r.addEventListener('click', () => openItem(it.id));
  const at = shown.length;
  r.addEventListener('mousemove', () => { if (at !== sel) { sel = at; mark(false); } });
  shown.push(it);
  return r;
}

function mark(scroll = true) {
  rowsBox.querySelectorAll('.row').forEach((r, i) => {
    const on = i === sel;
    r.classList.toggle('sel', on);
    if (on && scroll) r.scrollIntoView({ block: 'nearest' });
  });
}

async function wantLogos() {
  const want = [...new Set([...app.querySelectorAll('.tile[data-logo]')].map((t) => t.dataset.logo))].filter((s) => !shapes[s]);
  if (want.length) Object.assign(shapes, await send('logoShapes', { slugs: want }));
  drawLogos(app, shapes);
}

// ---- Filling ----

const WHY = {
  othersite: (r) => `This login is for ${r.site}, not ${r.page}`,
  insecure: (r) => `${r.page} isn't a secure page, so Vault won't fill it`,
  notsite: () => 'Vault fills websites only',
  noaccess: () => 'Open Vault from the toolbar on this page to fill it',
  nofields: () => "Couldn't find where to type here. Copy it instead.",
  nouser: () => 'No email or username is saved for this login. Add one on your phone.',
  nopassword: () => 'No password is saved for this login. Add one on your phone.',
  empty: () => 'Nothing to type is saved for this login yet.',
  newpassword: () => "This page makes a new password, so Vault won't fill it.",
  moved: () => 'The page changed. Try again.',
  none: () => 'Nothing to fill',
};

async function fill(id) {
  const r = await send('fill', { id, tabId });
  if (r && r.locked) return showLocked(await send('state'));
  if (r && r.ok) { window.close(); return; }
  note((WHY[r && r.why] || (() => "Couldn't fill it"))(r || {}));
}

// ---- An item's page ----

async function openItem(id) {
  const r = await send('item', { id });
  if (r && r.locked) return showLocked(await send('state'));
  if (!r || !r.item) return;
  const it = r.item;
  const fits = !!(model && model.items.find((i) => i.id === id && i.fits));
  stopTicker();
  const tone = r.tile.color || (r.tile.badge && r.tile.badge.color) || (r.tile.logo && shapes[r.tile.logo] && shapes[r.tile.logo].color) || '#E2702F';
  const glow = h('div', { class: 'glow' });
  glow.style.setProperty('--tone', tone);
  const sub = [it.folder, it.favorite ? '★ Favorite' : ''].filter(Boolean).join(' · ') || kindWord(it.kind);
  const panes = h('div', { class: 'scroll' });
  for (const group of fieldsOf(it)) if (group.length) panes.append(h('div', { class: 'pane fields' }, ...group));
  if (it.updated) panes.append(h('div', { class: 'changed', text: 'Changed ' + ago(it.updated) }));
  const copier = (label, value) => h('button', { class: 'lens main grow', onclick: (e) => copy(value, null, null, e.currentTarget) }, glyph('copy'), label);
  const main = fits ? h('button', { class: 'lens main grow', onclick: () => fill(id) }, glyph('fill'), 'Fill on this page')
    : it.login && it.login.password ? copier('Copy password', it.login.password)
      : it.card && it.card.number ? copier('Copy number', it.card.number.replace(/\s/g, ''))
        : it.kind === 'NOTE' && it.notes ? copier('Copy note', it.notes)
          : h('div', { class: 'grow' });
  if (!main.classList.contains('lens')) main.style.flex = '1';
  const view = h('section', { class: 'view sheet' }, glow,
    h('div', { class: 'itemhead' }, tile(r.tile, true), h('div', {}, h('h1', { text: it.name || 'No name' }), h('div', { class: 'sub', text: sub }))),
    panes,
    h('div', { class: 'dock' }, h('button', { class: 'lens round', title: 'Back', 'aria-label': 'Back', onclick: closeItem }, glyph('back')), main));
  sheet = view;
  app.append(view);
  drawLogos(view, shapes);
  wantLogos();
  requestAnimationFrame(() => view.classList.add('in'));
  main.focus && main.focus();
}

function closeItem() {
  if (!sheet) return;
  stopTicker();
  const s = sheet;
  sheet = null;
  s.classList.remove('in');
  setTimeout(() => s.remove(), 260);
  if (searchInput) searchInput.focus();
}

function kindWord(k) { return { LOGIN: 'Login', NOTE: 'Note', CARD: 'Card', IDENTITY: 'Identity' }[k] || 'Item'; }

/** The item's fields in panes, as on its phone page: what you sign in with, then the rest, then notes. */
function fieldsOf(it) {
  const main = [], more = [], notes = [], past = [];
  const l = it.login;
  if (l) {
    if (l.username) main.push(field('Username', l.username));
    if (l.password) main.push(secret('Password', l.password));
    const t = totp.parse(l.totp);
    if (t) main.push(code(t));
    else if (l.totp) main.push(field('2FA', 'Saved, but not a code Vault can make', { copy: false }));
    for (const u of l.uris || []) {
      const app = appPackage(u.value);
      if (app) main.push(field('App', app));
      else if (hostOf(u.value)) main.push(field('Website', u.value, { open: u.value }));
      else main.push(field('Address', u.value));
    }
  }
  const c = it.card;
  if (c) {
    if (c.holder) main.push(field('Cardholder', c.holder));
    if (c.number) main.push(secret('Number', c.number, (s) => s.replace(/\s/g, '').replace(/(.{4})/g, '$1 ').trim()));
    const exp = [c.expMonth ? c.expMonth.padStart(2, '0') : '', c.expYear].filter(Boolean).join(' / ');
    if (exp) main.push(field('Expires', exp));
    if (c.code) main.push(secret('Security code', c.code));
    if (c.brand) main.push(field('Brand', c.brand));
  }
  if (it.identity) for (const [k, v] of Object.entries(it.identity)) {
    if (v) main.push(field(k.replace(/([a-z])([A-Z])/g, '$1 $2').replace(/^./, (ch) => ch.toUpperCase()), String(v)));
  }
  for (const f of it.fields || []) {
    const name = f.name || 'Field';
    if (f.type === 'HIDDEN') more.push(secret(name, f.value));
    else if (f.type === 'BOOLEAN') more.push(field(name, f.value === 'true' ? 'Yes' : 'No', { copy: false }));
    else more.push(field(name, f.value));
  }
  if (it.notes) notes.push(field('Notes', it.notes));
  for (const p of it.history || []) past.push(secret('Used until ' + (p.date ? ago(p.date) : 'a while ago'), p.password));
  return [main, more, notes, past];
}

function field(caption, value, opts = {}) {
  const cap = h('div', { class: 'cap', text: caption });
  const kids = [h('div', { class: 'words' }, cap, h('div', { class: 'val', text: value }))];
  if (opts.open) kids.push(h('a', { class: 'link', href: '#', text: 'Open', onclick: (e) => { e.preventDefault(); e.stopPropagation(); send('openSite', { url: opts.open }); window.close(); } }));
  const copyable = opts.copy !== false;
  if (copyable) kids.push(h('span', { class: 'act', title: 'Copy' }, glyph('copy')));
  const el = h('div', { class: 'field' }, ...kids);
  if (copyable) el.addEventListener('click', () => copy(value, cap, caption));
  else el.style.cursor = 'default';
  return el;
}

/** A secret: dots until you hold the eye; a click anywhere on it copies it. */
function secret(caption, value, show = (s) => s) {
  const cap = h('div', { class: 'cap', text: caption + ' · hold to see' });
  const dots = '•'.repeat(Math.min(Math.max(value.length, 8), 18));
  const val = h('div', { class: 'val mono', text: dots });
  const eye = h('span', { class: 'act', title: 'Hold to see' }, glyph('eye'));
  const hide = () => { val.textContent = dots; };
  eye.addEventListener('pointerdown', (e) => { e.preventDefault(); e.stopPropagation(); val.textContent = show(value); eye.setPointerCapture(e.pointerId); });
  eye.addEventListener('pointerup', hide);
  eye.addEventListener('pointercancel', hide);
  eye.addEventListener('click', (e) => e.stopPropagation());
  const el = h('div', { class: 'field' }, h('div', { class: 'words' }, cap, val), eye, h('span', { class: 'act', title: 'Copy' }, glyph('copy')));
  el.addEventListener('click', () => copy(value, cap, caption + ' · hold to see'));
  return el;
}

/** The 2FA code, with a ring running down to the next one. Click: copied. */
function code(t) {
  const cap = h('div', { class: 'cap', text: '2FA code' });
  const val = h('div', { class: 'val code', text: '' });
  const ns = 'http://www.w3.org/2000/svg';
  const ring = document.createElementNS(ns, 'svg');
  ring.setAttribute('viewBox', '0 0 34 34');
  ring.setAttribute('class', 'ring');
  const C = 2 * Math.PI * 14;
  for (const cls of ['track', 'left']) {
    const c = document.createElementNS(ns, 'circle');
    c.setAttribute('cx', '17'); c.setAttribute('cy', '17'); c.setAttribute('r', '14'); c.setAttribute('class', cls);
    if (cls === 'left') c.setAttribute('stroke-dasharray', String(C));
    ring.append(c);
  }
  let now = '';
  const spaced = (s) => s.length === 6 ? s.slice(0, 3) + ' ' + s.slice(3) : s.length === 8 ? s.slice(0, 4) + ' ' + s.slice(4) : s;
  async function tick() {
    const c = await totp.code(t);
    if (c !== now) { now = c; val.textContent = spaced(c); }
    const left = totp.remaining(t);
    ring.lastChild.setAttribute('stroke-dashoffset', String(C * (1 - left / t.period)));
    ring.classList.toggle('late', left <= 5);
  }
  tick();
  ticker = setInterval(tick, 1000);
  const el = h('div', { class: 'field' }, h('div', { class: 'words' }, cap, val), ring);
  el.addEventListener('click', () => copy(now, cap, '2FA code'));
  return el;
}

function stopTicker() { if (ticker) clearInterval(ticker); ticker = null; }

// ---- Copying ----

async function copy(value, cap, caption, button) {
  try { await navigator.clipboard.writeText(value); } catch (e) { note("Couldn't copy it"); return; }
  const r = await send('copied');
  if (cap) {
    cap.textContent = 'Copied';
    cap.classList.add('done');
    setTimeout(() => { cap.textContent = caption; cap.classList.remove('done'); }, 1400);
  }
  if (button) {
    const old = [...button.childNodes];
    button.replaceChildren(glyph('check'), 'Copied');
    setTimeout(() => button.replaceChildren(...old), 1400);
  }
  showClip(r.clearsAt);
}

function pill() {
  if (clipPill && clipPill.isConnected) return clipPill;
  clipPill = h('div', { class: 'clip' });
  app.append(clipPill);
  return clipPill;
}

/** The copied secret's ring, draining until the clipboard is cleared; click to clear it now. */
function showClip(at) {
  const p = pill();
  p.classList.remove('warn');
  const ns = 'http://www.w3.org/2000/svg';
  const ring = document.createElementNS(ns, 'svg');
  ring.setAttribute('viewBox', '0 0 34 34');
  ring.setAttribute('class', 'ring');
  const C = 2 * Math.PI * 14;
  for (const cls of ['track', 'left']) {
    const c = document.createElementNS(ns, 'circle');
    c.setAttribute('cx', '17'); c.setAttribute('cy', '17'); c.setAttribute('r', '14'); c.setAttribute('class', cls);
    if (cls === 'left') c.setAttribute('stroke-dasharray', String(C));
    ring.append(c);
  }
  const words = h('span');
  p.replaceChildren(ring, words);
  p.onclick = async () => { await send('clearClip'); hideClip(); };
  const total = 60000;
  const tick = () => {
    const left = at - Date.now();
    if (left <= 0) { hideClip(); return; }
    words.textContent = `Copied · clears in ${Math.ceil(left / 1000)} s`;
    ring.lastChild.setAttribute('stroke-dashoffset', String(C * (1 - left / total)));
  };
  tick();
  clearInterval(clipTick);
  clipTick = setInterval(tick, 1000);
  requestAnimationFrame(() => p.classList.add('in'));
}

function hideClip() {
  clearInterval(clipTick);
  if (clipPill) clipPill.classList.remove('in');
}

/** A short note in the same place, in orange: why something didn't happen. */
function note(text) {
  const p = pill();
  clearInterval(clipTick);
  p.onclick = () => p.classList.remove('in');
  p.classList.add('warn');
  p.replaceChildren(text);
  requestAnimationFrame(() => p.classList.add('in'));
  setTimeout(() => { if (p.textContent === text) p.classList.remove('in'); }, 3600);
}

// ---- Keys ----

document.addEventListener('keydown', (e) => {
  if (sheet) {
    if (e.key === 'Escape' || (e.key === 'Backspace' && document.activeElement.tagName !== 'INPUT')) { e.preventDefault(); closeItem(); }
    return;
  }
  if (!rowsBox || !rowsBox.isConnected) return;
  if (e.key === 'ArrowDown') { e.preventDefault(); sel = Math.min(sel + 1, shown.length - 1); mark(); }
  else if (e.key === 'ArrowUp') { e.preventDefault(); sel = Math.max(sel - 1, 0); mark(); }
  else if (e.key === 'Enter') {
    const it = shown[sel];
    if (!it) return;
    e.preventDefault();
    if (it.fits) fill(it.id); else openItem(it.id);
  } else if (e.key === 'Escape') {
    if (query) { e.preventDefault(); searchInput.value = ''; query = ''; sel = 0; renderRows(false); }
  }
});

let fillKey = '';

async function start() {
  try { fillKey = ((await browser.commands.getAll()).find((c) => c.name === 'fill') || {}).shortcut || ''; } catch (e) { fillKey = ''; }
  quickFill = (await send('takeQuick')).quick;
  try {
    const [tab] = await browser.tabs.query({ active: true, currentWindow: true });
    tabId = tab ? tab.id : null;
  } catch (e) { tabId = null; }
  const st = await send('state');
  if (!st.loaded) return showEmpty();
  if (!st.unlocked) return showLocked(st);
  return showList(true);
}

start();
