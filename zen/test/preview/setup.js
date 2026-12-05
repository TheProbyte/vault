// Loads the test vault into the stand-in storage ("locked"), unless ?empty is given.
import './shim.js';
import '/zen/build/ext/background.js';
const params = new URLSearchParams(location.search);
if (!params.has('empty')) {
  const bytes = new Uint8Array(await (await fetch('/app/build/zen-fixture/fixture.vault')).arrayBuffer());
  let s = ''; for (const b of bytes) s += String.fromCharCode(b);
  await browser.storage.local.set({ file: btoa(s), fileName: 'vault-backup.vault', fileTime: Date.now() - 3 * 3600e3, loadedAt: Date.now() });
}
// ?quick: as if the fill key was pressed on the page.
if (params.has('quick')) __preview.command('fill');
if (params.get('view') === 'load') {
  document.getElementById('loadcss').disabled = false;
  await import('/zen/build/ext/load/load.js');
} else {
  await import('/zen/build/ext/popup/popup.js');
}
