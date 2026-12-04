/**
 * Which saved login belongs to which site, as strict as the phone (Domains.kt): websites match by
 * registrable domain (accounts.google.com and google.com match; google.com.evil.io is evil.io and
 * matches nothing), using the same Public Suffix List. Only http(s) addresses are sites.
 */

let rules = new Set();
let wildcards = new Set();
let exceptions = new Set();
let loaded = false;

export const APP_SCHEME = 'androidapp://';

/** IDN to ASCII ("münchen.de" to "xn--mnchen-3ya.de"), lower case, as java.net.IDN does it. */
export function ascii(s) {
  const t = s.toLowerCase();
  if (/^[\x00-\x7f]*$/.test(t)) return t;
  try {
    const h = new URL('http://' + t).hostname;
    return h || t;
  } catch (e) {
    return t;
  }
}

/** Loads the Public Suffix List (one rule per line). */
export function load(text) {
  const r = new Set(), w = new Set(), e = new Set();
  for (const raw of text.split('\n')) {
    const line = raw.trim().split(' ')[0];
    if (!line || line.startsWith('//')) continue;
    if (line.startsWith('!')) e.add(ascii(line.slice(1)));
    else if (line.startsWith('*.')) w.add(ascii(line.slice(2)));
    else r.add(ascii(line));
  }
  rules = r; wildcards = w; exceptions = e;
  loaded = true;
}

function isIp(h) { return /^[\d.]+$/.test(h) || h.includes(':'); }

/** The part a person registers: "google.com" for accounts.google.com, "bbc.co.uk" for www.bbc.co.uk. */
export function registrable(hostIn) {
  const host = ascii(hostIn.trim().replace(/\.+$/, ''));
  if (!host) return null;
  if (!loaded) return host;
  if (isIp(host) || !host.includes('.')) return host;
  const labels = host.split('.');
  let suffixLen = 1;
  for (let i = 0; i < labels.length; i++) {
    const candidate = labels.slice(i).join('.');
    if (exceptions.has(candidate)) { suffixLen = labels.length - i - 1; break; }
    const parent = i + 1 < labels.length ? labels.slice(i + 1).join('.') : '';
    const n = labels.length - i;
    if (rules.has(candidate) || (parent && wildcards.has(parent))) {
      if (n > suffixLen) suffixLen = n;
    }
  }
  if (suffixLen >= labels.length) return null;
  return labels.slice(labels.length - suffixLen - 1).join('.');
}

/** The host of a saved address (https:// assumed when there's none); null for anything not http(s). */
export function hostOf(uri) {
  const u = (uri || '').trim();
  if (!u || u.startsWith(APP_SCHEME)) return null;
  const m = /^([a-zA-Z][a-zA-Z0-9+.-]*):(.?)/.exec(u);
  if (m) {
    const scheme = m[1].toLowerCase();
    const next = m[2];
    const isPort = next.length > 0 && next[0] >= '0' && next[0] <= '9';
    if (!isPort && !((scheme === 'http' || scheme === 'https') && u.slice(m.index + scheme.length).startsWith('://'))) return null;
  }
  const withScheme = u.includes('://') ? u : 'https://' + u;
  const afterScheme = withScheme.slice(withScheme.indexOf('://') + 3);
  const authority = afterScheme.split('/')[0].split('?')[0].split('#')[0];
  const noUser = authority.slice(authority.lastIndexOf('@') + 1);
  const host = noUser.startsWith('[') ? noUser.split(']')[0].replace(/^\[+/, '') : noUser.split(':')[0];
  const h = host.toLowerCase().replace(/\.+$/, '');
  return h || null;
}

export function appPackage(uri) {
  const t = (uri || '').trim();
  if (!t.startsWith(APP_SCHEME)) return null;
  const p = t.slice(APP_SCHEME.length).replace(/\/+$/, '');
  return p || null;
}

export function isWeb(uri) { return hostOf(uri) != null; }

/** What to show for a saved address: the host for a site, the package for an app. */
export function displayHost(uri) {
  const a = appPackage(uri);
  if (a) return a;
  const h = hostOf(uri);
  return h ? h.replace(/^www\./, '') : uri;
}

/** Does one saved address ({ value, match }) fit the site [webHost]? */
export function matchesUri(saved, webHost) {
  const match = saved.match || 'BASE';
  if (match === 'NEVER') return false;
  if (appPackage(saved.value) != null) return false;
  if (!webHost) return false;
  const want = webHost.toLowerCase().replace(/\.+$/, '');
  const have = hostOf(saved.value);
  if (!have) return false;
  if (match === 'BASE') {
    const a = registrable(have), b = registrable(want);
    return a == null || b == null ? have === want : a === b;
  }
  return have === want;
}

/** Does any of a login's addresses fit the site? */
export function matches(item, webHost) {
  return !!(item.login && (item.login.uris || []).some((u) => matchesUri(u, webHost)));
}
