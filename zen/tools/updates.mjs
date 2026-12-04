// The file installed copies of Vault for Zen check for a newer version (manifest update_url).
//   node updates.mjs vault-zen-0.1.N.xpi https://…/vault-zen-0.1.N.xpi > vault-zen-updates.json
import fs from 'fs';
import crypto from 'crypto';
const [file, link] = process.argv.slice(2);
const version = /vault-zen-(\d+\.\d+\.\d+)\.xpi$/.exec(file)[1];
const hash = crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
const id = JSON.parse(fs.readFileSync(new URL('../src/manifest.json', import.meta.url), 'utf8')).browser_specific_settings.gecko.id;
process.stdout.write(JSON.stringify({ addons: { [id]: { updates: [{ version, update_link: link, update_hash: 'sha256:' + hash }] } } }, null, 2) + '\n');
