/**
 * What an item's tile shows, in the phone's order (AppIcons.look): your own picture, an icon you
 * made, a logo picked by hand, a built-in logo found by its site, card brand or name, else its
 * initials in its own colour (IconStyle.letterColor).
 */
import { hostOf, registrable } from './domains.js';

/** The badge swatches' first 8 (Badge.COLORS): the colours letters are drawn in. */
export const HUED = ['#E2702F', '#E8B53A', '#3E9E94', '#C9553F', '#9AA04A', '#4F7FBF', '#8E62AE', '#D46F8F'];
const NO_LOGO = 'none';

export function norm(s) { return (s || '').toLowerCase().replace(/[^a-z0-9]/g, ''); }

/** Java's String.hashCode, so a name gets the same colour here as on the phone. */
function javaHash(s) {
  let h = 0;
  for (let i = 0; i < s.length; i++) h = (Math.imul(h, 31) + s.charCodeAt(i)) | 0;
  return h;
}

/** The item's own colour for its letters; never brick, which means danger. */
export function letterColor(name) {
  const i = ((javaHash(norm(name)) % 7) + 7) % 7;
  return HUED[i >= 3 ? i + 1 : i];
}

/** The words in a name, with "FreeSound" and "PayPal" counted as two (Badge.words). */
export function words(name) {
  return (name || '').trim().split(/[\s_\-./·]+/u)
    .flatMap((w) => w.split(/(?<=\p{Ll})(?=\p{Lu})/u)).filter((w) => w);
}

/** 2 initials: "Epic Games" is EG, "FreeSound" is FS, "Netflix" is N. */
export function initials(name) {
  const out = [];
  for (const w of words(name)) {
    const ch = [...w].find((c) => /[\p{L}\p{N}]/u.test(c));
    if (ch) out.push(ch.toUpperCase());
    if (out.length === 2) break;
  }
  if (out.length) return out.join('');
  const first = [...(name || '')].find((c) => /[\p{L}\p{N}]/u.test(c));
  return first ? first.toUpperCase() : '•';
}

// ---- Built-in logos (assets/logos, the same files as the phone's) ----

const GENERIC = new Set(['app', 'apps', 'mobile', 'android', 'www', 'web', 'my', 'login', 'signin', 'account', 'accounts',
  'online', 'the', 'com', 'net', 'org', 'mail', 'email', 'home', 'secure', 'auth', 'id']);
const EVERYDAY = new Set(['passport', 'note', 'notes', 'vault', 'files', 'file', 'home', 'wifi', 'email', 'mail', 'bank',
  'work', 'school', 'phone', 'card', 'license', 'pin', 'code', 'key', 'keys', 'password', 'passwords', 'wallet', 'router',
  'door', 'alarm', 'garage', 'safe', 'insurance', 'doctor', 'health', 'car', 'gym', 'music', 'photos', 'cloud', 'games',
  'shop', 'store', 'news', 'maps', 'drive', 'travel', 'movies', 'books', 'chat', 'camera']);
const LEADING = new Set(['line', 'credit', 'family', 'personal', 'main', 'backup', 'test', 'joint', 'savings', 'checking',
  'debit', 'gift', 'rewards', 'member', 'office', 'guest', 'kids', 'planner', 'server', 'wedding', 'church', 'state',
  'city', 'county', 'portal', 'student', 'library', 'old', 'new']);
const BRANDS = { amex: 'americanexpress', mc: 'mastercard', master: 'mastercard' };

/** Reads index.tsv: { bySlug: slug → { title, color }, byKey: search word → slug }. */
export function readLogoIndex(text) {
  const bySlug = new Map(), byKey = new Map();
  for (const line of text.split('\n')) {
    const p = line.split('\t');
    if (p.length < 4) continue;
    bySlug.set(p[0], { title: p[1], color: '#' + p[2].trim() });
    for (const k of p[3].trim().split(',')) if (k && !byKey.has(k)) byKey.set(k, p[0]);
  }
  return { bySlug, byKey };
}

/** LogoMatch.best: by the site first, then the card brand, then the name. */
export function bestLogo(byKey, name, domains, cardBrand = '') {
  for (const dom of domains) {
    let s = byKey.get(norm(dom));
    if (s) return s;
    const label = norm(dom.split('.')[0]);
    if (label && !GENERIC.has(label) && (s = byKey.get(label))) return s;
  }
  const b = norm(cardBrand);
  if (b) { const s = byKey.get(BRANDS[b] || b); if (s) return s; }
  const n = norm(name);
  if (n.length >= 3 && !EVERYDAY.has(n)) { const s = byKey.get(n); if (s) return s; }
  const ws = (name || '').split(/[^\p{L}\p{N}]+/u).filter((w) => w);
  for (let k = ws.length - 1; k >= 1; k--) {
    const lead = norm(ws.slice(0, k).join(''));
    if (lead.length >= 4 && !EVERYDAY.has(lead) && !GENERIC.has(lead) && !LEADING.has(lead)) {
      const s = byKey.get(lead);
      if (s) return s;
    }
  }
  return null;
}

/** The tile for [item]: { picture } | { badge } | { logo: slug } | { letters, color }. */
export function tileFor(item, logoIndex) {
  if (item.picture) return { picture: item.picture };
  if (item.badge && item.badge.text) return { badge: item.badge };
  if (item.logo === NO_LOGO) return letters(item);
  if (item.logo && logoIndex && logoIndex.bySlug.has(item.logo)) return { logo: item.logo };
  if (logoIndex) {
    const uris = ((item.login && item.login.uris) || []).map((u) => u.value);
    const domains = [...new Set(uris.map(hostOf).filter(Boolean).map(registrable).filter(Boolean))];
    const slug = bestLogo(logoIndex.byKey, item.name, domains, (item.card && item.card.brand) || '');
    if (slug) return { logo: slug };
  }
  return letters(item);
}

function letters(item) { return { letters: initials(item.name), color: letterColor(item.name) }; }
