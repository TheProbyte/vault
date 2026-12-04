// Sets the built manifest's version (the build's number) and, for published builds, where Zen looks
// for updates.   node manifest.mjs path/to/manifest.json 0.1.7 [https://…/updates.json]
import fs from 'fs';
const [file, version, updateUrl] = process.argv.slice(2);
const m = JSON.parse(fs.readFileSync(file, 'utf8'));
m.version = version;
if (updateUrl) m.browser_specific_settings.gecko.update_url = updateUrl;
fs.writeFileSync(file, JSON.stringify(m, null, 2) + '\n');
