// A stand-in for Zen's extension APIs, so the real popup and background can be looked at in any
// browser over the test vault (app/build/zen-fixture). For checking the design only; never shipped.
const EXT = location.origin + '/zen/build/ext/';
const mem = (store) => ({
  async get(keys) { const out = {}; for (const k of [].concat(keys || Object.keys(store))) if (k in store) out[k] = store[k]; return out; },
  async set(o) { Object.assign(store, o); },
  async remove(keys) { for (const k of [].concat(keys)) delete store[k]; },
});
const listeners = [];
const params = new URLSearchParams(location.search);
const pageUrl = params.get('page') || 'https://github.com/login';
globalThis.browser = {
  runtime: {
    id: 'vault-zen@theprobyte',
    getURL: (p) => EXT + p,
    onMessage: { addListener: (f) => listeners.push(f) },
    sendMessage: async (msg) => {
      for (const f of listeners) { const r = f(msg, { id: 'vault-zen@theprobyte', url: EXT + 'popup/popup.html' }); if (r) return r; }
    },
  },
  storage: { local: mem({}), session: mem({}) },
  idle: { setDetectionInterval() {}, onStateChanged: { addListener() {} } },
  alarms: { create() {}, clear() {}, onAlarm: { addListener() {} } },
  tabs: {
    query: async () => [{ id: 7, url: pageUrl }],
    get: async () => ({ id: 7, url: pageUrl }),
    create: async () => {},
    getCurrent: async () => null,
    remove: async () => {},
  },
  scripting: { executeScript: async () => { globalThis.__preview.filled++; return [{ result: { ok: true, filled: ['username', 'password'] } }]; } },
  action: { openPopup: async () => {}, setBadgeText: (o) => { globalThis.__preview.badge = o.text; }, setBadgeBackgroundColor() {} },
  commands: { onCommand: { addListener: (f) => commandListeners.push(f) }, getAll: async () => [{ name: 'fill', shortcut: 'Alt+Shift+L' }] },
  menus: { removeAll: async () => {}, create() {}, onClicked: { addListener() {} } },
};
const commandListeners = [];
globalThis.__preview = { pageUrl, filled: 0, badge: '', closed: false, command: (name) => commandListeners.forEach((f) => f(name)) };
// The popup closes itself after filling; here that's only noted.
window.close = () => { globalThis.__preview.closed = true; };
