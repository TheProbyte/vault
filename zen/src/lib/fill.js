/**
 * Runs inside the page, in its top frame only, after you picked a login: fills the username and
 * password into the visible fields of the login form. It checks the page is still the site that was
 * matched (it can't have moved on since), fills nothing hidden, and sends nothing anywhere.
 * Must stay self-contained: the browser copies this one function into the page.
 */
export function fillPage(expectedOrigin, username, password) {
  if (location.origin !== expectedOrigin) return { ok: false, why: 'moved' };
  const shown = (el) => {
    if (el.disabled || el.readOnly) return false;
    const r = el.getBoundingClientRect();
    if (r.width < 2 || r.height < 2) return false;
    const s = getComputedStyle(el);
    return s.visibility !== 'hidden' && s.display !== 'none' && parseFloat(s.opacity || '1') > 0.1;
  };
  const textual = (el) => ['text', 'email', 'tel', ''].includes((el.getAttribute('type') || '').toLowerCase()) || el.type === 'text' || el.type === 'email';
  const inputs = [...document.querySelectorAll('input')].filter(shown);
  const set = (el, v) => {
    el.focus();
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
    setter.call(el, v);
    el.dispatchEvent(new Event('input', { bubbles: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
  };
  const looksLikeUser = (el) => {
    const ac = (el.autocomplete || '').toLowerCase();
    const words = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
    if (ac.includes('username') || ac === 'email') return 3;
    if (el.type === 'email') return 2;
    if (/user|email|login|account|identifier|phone/.test(words)) return 2;
    return 1;
  };
  const filled = [];
  const passwords = inputs.filter((el) => el.type === 'password');
  // The current password, never a new one or its confirmation (a sign-up page gets nothing).
  const pw = passwords.find((el) => (el.autocomplete || '').includes('current-password'))
    || passwords.find((el) => !(el.autocomplete || '').includes('new-password'));
  if (passwords.length && !pw) return { ok: false, why: 'newpassword' };
  let userField = null;
  const before = (a, b) => !!(a.compareDocumentPosition(b) & Node.DOCUMENT_POSITION_FOLLOWING);
  if (pw) {
    const scope = pw.form ? inputs.filter((el) => el.form === pw.form) : inputs;
    const candidates = scope.filter((el) => textual(el) && before(el, pw));
    candidates.sort((a, b) => looksLikeUser(b) - looksLikeUser(a) || (before(a, b) ? 1 : -1));
    userField = candidates[0] || null;
  } else {
    // A first step that asks only for the username (the password comes on the next page).
    const candidates = inputs.filter((el) => textual(el) && looksLikeUser(el) >= 2);
    const focused = document.activeElement;
    userField = (focused && candidates.includes(focused)) ? focused : candidates[0] || null;
  }
  if (userField && username) { set(userField, username); filled.push('username'); }
  if (pw && password) { set(pw, password); filled.push('password'); }
  if (filled.length) return { ok: true, filled };
  // Nothing typed: say why, so it isn't taken for the page's fault when the login is missing something.
  if (!pw && userField) return { ok: false, why: 'nouser' };
  if (pw && !password) return { ok: false, why: userField && !username ? 'empty' : 'nopassword' };
  return { ok: false, why: 'nofields' };
}
