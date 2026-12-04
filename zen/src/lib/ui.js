/** The pieces Vault's pages are built from, made as elements (never from HTML text). */

export function h(tag, props = {}, ...kids) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (v == null || v === false) continue;
    if (k === 'class') el.className = v;
    else if (k === 'text') el.textContent = v;
    else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else el.setAttribute(k, v === true ? '' : v);
  }
  for (const kid of kids.flat()) if (kid != null && kid !== false) el.append(kid);
  return el;
}

const NS = 'http://www.w3.org/2000/svg';
function svg(viewBox, cls) { const s = document.createElementNS(NS, 'svg'); s.setAttribute('viewBox', viewBox); if (cls) s.setAttribute('class', cls); return s; }
function path(d, attrs = {}) { const p = document.createElementNS(NS, 'path'); p.setAttribute('d', d); for (const [k, v] of Object.entries(attrs)) p.setAttribute(k, v); return p; }

/** Hand-drawn line glyphs, the phone's set (Glyphs.kt) in spirit: 24 by 24, round ends. */
const GLYPHS = {
  lock: ['M7 11V8a5 5 0 0 1 10 0v3', 'M6.5 11h11a1.5 1.5 0 0 1 1.5 1.5v6a1.5 1.5 0 0 1-1.5 1.5h-11A1.5 1.5 0 0 1 5 18.5v-6A1.5 1.5 0 0 1 6.5 11z', 'M12 14.5v2.5'],
  back: ['M14.5 6l-6 6 6 6'],
  copy: ['M9 9.5A1.5 1.5 0 0 1 10.5 8h7A1.5 1.5 0 0 1 19 9.5v9a1.5 1.5 0 0 1-1.5 1.5h-7A1.5 1.5 0 0 1 9 18.5z', 'M15 8V5.5A1.5 1.5 0 0 0 13.5 4h-7A1.5 1.5 0 0 0 5 5.5v9A1.5 1.5 0 0 0 6.5 16H9'],
  eye: ['M2.5 12s3.5-6.5 9.5-6.5S21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z', 'M12 9.2a2.8 2.8 0 1 1 0 5.6 2.8 2.8 0 0 1 0-5.6z'],
  update: ['M12 4v10', 'M8 10.5l4 4 4-4', 'M5 15.5v2A2.5 2.5 0 0 0 7.5 20h9a2.5 2.5 0 0 0 2.5-2.5v-2'],
  search: ['M10.5 4.5a6 6 0 1 1 0 12 6 6 0 0 1 0-12z', 'M15 15l4.5 4.5'],
  check: ['M5 12.5l4.5 4.5L19 7.5'],
  open: ['M14 5h5v5', 'M19 5l-8 8', 'M17 14v3.5a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 5 17.5v-9A1.5 1.5 0 0 1 6.5 7H10'],
  fill: ['M4 7.5A1.5 1.5 0 0 1 5.5 6h13A1.5 1.5 0 0 1 20 7.5v9a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 16.5z', 'M8 12h.01', 'M12 12h.01', 'M16 12h.01'],
  close: ['M7 7l10 10', 'M17 7L7 17'],
  file: ['M7 3.5h6.5L18 8v11a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 6 19V5a1.5 1.5 0 0 1 1-1.5z', 'M13 3.5V8h5'],
};

export function glyph(name) {
  const s = svg('0 0 24 24', 'glyph');
  for (const d of GLYPHS[name]) s.append(path(d));
  if (name === 'fill') s.querySelectorAll('path').forEach((p, i) => { if (i > 0) p.setAttribute('stroke-width', '3'); });
  return s;
}

export function star() {
  const s = svg('0 0 24 24');
  s.append(path('M12 3.8l2.4 5 5.4.6-4 3.7 1.1 5.4L12 15.8l-4.9 2.7 1.1-5.4-4-3.7 5.4-.6z', { fill: 'currentColor' }));
  return s;
}

/** A logo's colour made readable on dark glass: dark marks (GitHub's, Apple's) turn cream. */
function onGlass(hex) {
  const n = parseInt(hex.slice(1), 16);
  const r = (n >> 16) & 255, g = (n >> 8) & 255, b = n & 255;
  const lum = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255;
  return lum < 0.22 ? '#F3E7D3' : hex;
}

const FONTS = { serif: 'Fraunces, Georgia, serif', sans: 'Outfit, sans-serif', mono: "'Space Mono', monospace" };

/** An item's tile. Logos arrive later ([shapes]); until then it shows nothing rather than guess. */
export function tile(t, big = false) {
  const el = h('div', { class: 'tile' + (big ? ' big' : '') });
  if (t.picture) {
    el.append(h('img', { src: 'data:image/webp;base64,' + t.picture, alt: '' }));
  } else if (t.badge) {
    const b = t.badge;
    el.textContent = b.text.length > 3 ? b.text.slice(0, 3) : b.text;
    el.style.fontFamily = FONTS[b.font] || FONTS.serif;
    el.style.fontSize = (big ? 20 : 15) - Math.max(0, b.text.length - 2) * 2 + 'px';
    if (b.look === 'fill') { el.classList.add('badge-fill'); el.style.background = b.color; }
    else if (b.look === 'line') { el.classList.add('badge-line'); el.style.boxShadow = 'inset 0 0 0 2px ' + b.color; el.style.color = b.color; }
    else { el.style.background = b.color + '33'; el.style.color = b.color; }
  } else if (t.logo) {
    el.dataset.logo = t.logo;
  } else {
    el.textContent = t.letters;
    el.style.color = t.color;
  }
  return el;
}

/** Draws the logos for every tile under [root] that's waiting for one. */
export function drawLogos(root, shapes) {
  for (const el of root.querySelectorAll('.tile[data-logo]')) {
    const s = shapes[el.dataset.logo];
    if (!s || el.firstChild) continue;
    const v = svg('0 0 24 24');
    v.append(path(s.path, { fill: onGlass(s.color) }));
    el.append(v);
  }
}

export function send(type, extra = {}) { return browser.runtime.sendMessage({ type, ...extra }); }

/**
 * The unlock form: the master password, then Unlock. Wrong: it shudders and says so.
 * [done] runs once it's open.
 */
export function unlockForm(done) {
  const input = h('input', { class: 'secret', type: 'password', placeholder: 'Master password', autocomplete: 'off',
    spellcheck: 'false', autocapitalize: 'off', 'aria-label': 'Master password' });
  const note = h('div', { class: 'note' });
  const btn = h('button', { class: 'lens main wide', text: 'Unlock' });
  const well = h('div', { class: 'well' }, glyph('lock'), input);
  const box = h('div', { class: 'unlock' }, well, btn, note);
  let busy = false;
  async function go() {
    if (busy || !input.value) { input.focus(); return; }
    busy = true;
    btn.textContent = 'Opening…';
    box.classList.add('busy');
    note.textContent = '';
    const r = await send('unlock', { password: input.value });
    busy = false;
    box.classList.remove('busy');
    btn.textContent = 'Unlock';
    if (r && r.ok) { input.value = ''; done(); return; }
    input.select();
    well.classList.remove('shudder'); void well.offsetWidth; well.classList.add('shudder');
    note.textContent = r && r.why === 'wrong' ? "That's not it. Try again."
      : r && r.why === 'damaged' ? "This copy of your vault is damaged. Load it again from your phone's backup folder."
      : "Couldn't open it" + (r && r.message ? ': ' + r.message : '.');
  }
  btn.addEventListener('click', go);
  input.addEventListener('keydown', (e) => { if (e.key === 'Enter') go(); });
  return { el: box, focus: () => input.focus() };
}
