/**
 * Search that forgives, as the phone's (Search.kt): every word has to match something (the name, the
 * username, a site, the folder), as the start of a word, inside it, its letters in order ("gthb" finds
 * GitHub), or one typo away ("amazom"). Better matches first.
 */
import { displayHost } from './domains.js';

const SPLIT = /[ .@/-]/;

export function words(q) { return q.toLowerCase().split(SPLIT).filter((w) => w.trim()); }

export function matches(items, query) {
  const ws = words(query);
  if (!ws.length) return items;
  return items.map((it) => [it, score(it, ws)]).filter((p) => p[1] > 0)
    .sort((a, b) => b[1] - a[1] || cmp(a[0].name.toLowerCase(), b[0].name.toLowerCase()))
    .map((p) => p[0]);
}

function cmp(a, b) { return a < b ? -1 : a > b ? 1 : 0; }

export function score(item, ws) {
  const name = (item.name || '').toLowerCase();
  const user = ((item.login && item.login.username) || '').toLowerCase();
  const sites = ((item.login && item.login.uris) || []).map((u) => displayHost(u.value).toLowerCase());
  const folder = (item.folder || '').toLowerCase();
  let total = 0;
  for (const w of ws) {
    let best = 0;
    best = Math.max(best, field(name, w, 100));
    best = Math.max(best, field(user, w, 55));
    for (const s of sites) best = Math.max(best, field(s, w, 70));
    if (folder) best = Math.max(best, field(folder, w, 35));
    if (best === 0) return 0;
    total += best;
  }
  if (item.favorite) total += 3;
  return total;
}

const div = (a, b) => Math.trunc(a / b);

function field(text, w, weight) {
  if (!text) return 0;
  const tokens = text.split(/[ .@/\-_]/).filter((t) => t);
  if (text.startsWith(w)) return weight;
  if (tokens.some((t) => t.startsWith(w))) return div(weight * 9, 10);
  if (text.includes(w)) return div(weight * 7, 10);
  if (w.length >= 3 && (tokens.some((t) => inOrder(t, w)) || inOrder(text.replace(/ /g, ''), w))) return div(weight * 4, 10);
  if (w.length >= 4 && tokens.some((t) => oneTypo(t.slice(0, w.length + 1), w) || oneTypo(t.slice(0, w.length), w))) return div(weight * 35, 100);
  return 0;
}

export function inOrder(text, w) {
  let i = 0;
  for (let k = 0; k < text.length; k++) if (i < w.length && text[k] === w[i]) i++;
  return i === w.length && text[0] === w[0];
}

export function oneTypo(a, b) {
  if (a === b) return true;
  if (Math.abs(a.length - b.length) > 1) return false;
  let i = 0, j = 0, edits = 0;
  while (i < a.length && j < b.length) {
    if (a[i] === b[j]) { i++; j++; continue; }
    if (++edits > 1) return false;
    if (a.length > b.length) i++;
    else if (a.length < b.length) j++;
    else if (i + 1 < a.length && j + 1 < b.length && a[i] === b[j + 1] && a[i + 1] === b[j]) { i += 2; j += 2; }
    else { i++; j++; }
  }
  edits += (a.length - i) + (b.length - j);
  return edits <= 1;
}
