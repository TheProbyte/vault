/** How items read in the list, as on the phone (Model.kt): the line under the name, the site. */
import { appPackage, displayHost, registrable } from './domains.js';

const FILLER = new Set(['com', 'org', 'net', 'io', 'co', 'app', 'apps', 'android', 'mobile', 'client', 'www']);

export function site(item) {
  const u = item.login && item.login.uris && item.login.uris[0];
  return u ? displayHost(u.value) : '';
}

/** The site, left out when the name already says it (Facebook at facebook.com). */
export function quietSite(item) {
  const s = site(item);
  if (!s) return '';
  const n = (item.name || '').toLowerCase().replace(/[^\p{L}\p{N}]/gu, '');
  if (n.length < 3) return s;
  const u = item.login.uris[0].value || '';
  const words = appPackage(u) ? s.toLowerCase().split('.').filter((w) => !FILLER.has(w))
    : [(registrable(s) || s).toLowerCase().split('.')[0]];
  const said = words.map((w) => w.replace(/[^\p{L}\p{N}]/gu, '')).some((w) => (w.length >= 3 && n.includes(w)) || (n.length >= 4 && w.includes(n)));
  return said ? '' : s;
}

/** The line under the name in the list. Never a secret. */
export function subline(item) {
  if (item.kind === 'CARD' && item.card) {
    const last = (item.card.number || '').replace(/\D/g, '').slice(-4);
    return [item.card.brand, last ? '•••• ' + last : ''].filter(Boolean).join(' · ') || 'Card';
  }
  if (item.kind === 'NOTE') return 'Note';
  if (item.kind === 'IDENTITY') return 'Identity';
  const user = (item.login && item.login.username) || '';
  return [user, quietSite(item)].filter(Boolean).join(' · ');
}
