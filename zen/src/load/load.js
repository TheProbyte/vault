/**
 * Load your vault: pick vault-backup.vault from the folder your phone's backups sync to. The file is
 * kept as it is, still locked. If Vault is unlocked and the same key opens the new copy, it stays
 * unlocked; otherwise (a new master password, say) it asks again.
 */
import { h, glyph, send, unlockForm } from '../lib/ui.js';
import { ago } from '../lib/words.js';

const app = document.getElementById('app');
const picker = h('input', { type: 'file', accept: '.vault' });
picker.addEventListener('change', () => { if (picker.files[0]) take(picker.files[0]); });

function b64(bytes) {
  let s = '';
  for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(s);
}

function show(...kids) { app.replaceChildren(h('div', { class: 'card' }, ...kids, picker)); }

async function closeTab() {
  const t = await browser.tabs.getCurrent();
  if (t) browser.tabs.remove(t.id);
}

function choose(sayText) {
  const drop = h('div', { class: 'pane drop' }, h('b', { text: 'Drop vault-backup.vault here' }), 'or choose it from the folder your phone backs up to');
  drop.addEventListener('dragover', (e) => { e.preventDefault(); drop.classList.add('over'); });
  drop.addEventListener('dragleave', () => drop.classList.remove('over'));
  drop.addEventListener('drop', (e) => { e.preventDefault(); drop.classList.remove('over'); const f = e.dataTransfer.files[0]; if (f) take(f); });
  show(
    h('h1', { text: 'Load your vault' }),
    h('div', { class: 'say', text: sayText || 'The newest copy from your phone' }),
    drop,
    h('button', { class: 'lens main wide', onclick: () => picker.click() }, glyph('file'), 'Choose the file'),
    h('div', { class: 'small', text: "It's kept in Zen as it is, locked with your master password. Nothing is sent anywhere." }));
}

async function take(file) {
  const bytes = new Uint8Array(await file.arrayBuffer());
  const r = await send('load', { bytes: b64(bytes), name: file.name, lastModified: file.lastModified });
  if (!r || !r.ok) {
    choose("That file isn't a Vault backup. Look for vault-backup.vault.");
    return;
  }
  const from = 'Your vault from ' + ago(file.lastModified);
  if (r.kept) {
    show(h('h1', { text: 'Up to date' }), h('div', { class: 'say', text: from }),
      h('div', { class: 'done', text: `${r.count} items, still unlocked.` }),
      h('button', { class: 'lens wide', onclick: closeTab }, glyph('check'), 'Done'));
    setTimeout(closeTab, 1800);
    return;
  }
  const form = unlockForm(() => {
    show(h('h1', { text: 'Unlocked' }), h('div', { class: 'say', text: from }),
      h('div', { class: 'done', text: 'Click Vault in the toolbar on any login page.' }),
      h('button', { class: 'lens wide', onclick: closeTab }, glyph('check'), 'Done'));
  });
  show(h('h1', { text: 'Loaded' }), h('div', { class: 'say', text: from }), form.el);
  form.focus();
}

choose();
