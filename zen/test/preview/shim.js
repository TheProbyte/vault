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
  scripting: { executeScript: async () => [{ result: { ok: true, filled: ['username', 'password'] } }] },
};
globalThis.__preview = { pageUrl };
