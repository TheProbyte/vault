// Photographs Vault for Zen's pages over the test vault and tries the fill on sample login pages,
// in Chromium, with the stand-in for Zen's APIs (shim.js). For looking at, not part of the build:
// it needs Playwright, which Vault doesn't depend on.
//   ./gradlew testReleaseUnitTest && zen/build.sh   (the test vault, and the built extension)
//   python3 -m http.server 8765 --bind 127.0.0.1    (from the repo's top folder)
//   node zen/test/preview/look.cjs out/
const { chromium } = require('playwright');
const fs = require('fs');
const path = require('path');

const OUT = path.resolve(process.argv[2] || 'zen-look') + '/';
const BASE = 'http://127.0.0.1:8765/zen/test/preview/popup.html';
const PW = 'correct horse battery staple · ünïcode';
fs.mkdirSync(OUT, { recursive: true });

const FORMS = {
  simple: ['<form><input name=email type=email><input name=pw type=password><button>Go</button></form>', 'email=sam pw=pw123'],
  honeypot: ['<form><input name=trap style="position:absolute;left:-9999px;width:1px;height:1px"><input name=hide style="display:none"><input name=login><input type=search name=q><input type=password name=p></form>', 'trap= hide= login=sam q= p=pw123'],
  signup: ['<form><input name=username autocomplete=username><input type=password autocomplete=new-password name=np><input type=password autocomplete=new-password name=np2></form>', 'username= np= np2='],
  change: ['<form><input name=user><input type=password autocomplete=new-password name=np><input type=password name=cur autocomplete=current-password></form>', 'user=sam np= cur=pw123'],
  step1: ['<form><input name=search placeholder=Search><input name=identifier type=email autocomplete=username></form>', 'search= identifier=sam'],
  step2: ['<form><input type=password name=p autocomplete=current-password></form>', 'p=pw123'],
  twoforms: ['<form><input name=q placeholder="Search site"></form><form><input name=phone_or_email><input type=password name=pass></form>', 'q= phone_or_email=sam pass=pw123'],
};

(async () => {
  const b = await chromium.launch();
  const errors = [];
  async function open(q, w = 380, hgt = 590) {
    const ctx = await b.newContext({ viewport: { width: w, height: hgt }, deviceScaleFactor: 1 });
    await ctx.grantPermissions(['clipboard-read', 'clipboard-write']);
    const p = await ctx.newPage();
    p.on('pageerror', (e) => errors.push(q + ': ' + e.message));
    p.on('console', (m) => { if (m.type() === 'error') errors.push(q + ' console: ' + m.text()); });
    await p.goto(BASE + q);
    await p.waitForTimeout(700);
    return p;
  }
  const shot = (p, name) => p.screenshot({ path: OUT + name + '.png' });
  const unlock = async (p) => { await p.fill('input.secret', PW); await p.click('button.lens.main'); await p.waitForSelector('.row', { timeout: 20000 }); await p.waitForTimeout(800); };
  const find = async (p, q) => { await p.fill('.searchbar input', q); await p.waitForTimeout(200); await p.keyboard.press('Enter'); await p.waitForTimeout(700); };

  let p = await open('?empty');
  await shot(p, '01-empty');
  p = await open('');
  await shot(p, '02-locked');
  await p.fill('input.secret', 'not it'); await p.click('button.lens.main'); await p.waitForTimeout(2500);
  await shot(p, '03-wrong');
  await unlock(p);
  await shot(p, '04-list');
  await p.mouse.wheel(0, 400); await p.waitForTimeout(400);
  await shot(p, '05-scrolled');
  await p.fill('.searchbar input', 'gthb'); await p.waitForTimeout(300);
  await shot(p, '06-search');
  await p.fill('.searchbar input', 'zzz'); await p.waitForTimeout(300);
  await shot(p, '07-nothing');
  await p.fill('.searchbar input', ''); await p.waitForTimeout(300);
  await p.click('.row >> nth=0'); await p.waitForTimeout(700);
  await shot(p, '08-item');
  await p.click('.sheet .field >> nth=1'); await p.waitForTimeout(500);
  await shot(p, '09-copied');
  for (const [q, name] of [['visa', '10-card'], ['me', '11-identity'], ['wi-fi', '12-note'], ['google', '13-google']]) {
    await p.keyboard.press('Escape'); await p.waitForTimeout(400);
    await find(p, q);
    await shot(p, name);
  }
  p = await open('?page=https://example.com/');
  await unlock(p);
  await shot(p, '14-other-site');
  p = await open('?view=load&empty', 1000, 700);
  await shot(p, '15-load');

  // The fill key: locked first, so it asks; once unlocked, the one login for the page is filled and its
  // 2FA code copied, and the popup closes.
  p = await open('?quick');
  await shot(p, '16-key-locked');
  await p.fill('input.secret', PW); await p.click('button.lens.main');
  await p.waitForFunction(() => __preview.closed, null, { timeout: 20000 }).catch(() => {});
  const q = await p.evaluate(async () => ({ closed: __preview.closed, filled: __preview.filled, badge: __preview.badge, clip: await navigator.clipboard.readText() }));
  const codeOk = /^\d{6}$/.test(q.clip);
  console.log((q.closed && q.filled === 1 && q.badge === '2FA' && codeOk ? 'ok   ' : 'FAIL ') + 'fill key: unlock, fill, copy the 2FA code ' + JSON.stringify({ ...q, clip: codeOk ? '6 digits' : q.clip }));
  if (!(q.closed && q.filled === 1 && q.badge === '2FA' && codeOk)) errors.push('fill key');
  // Two logins could fit (none here does twice), or none: the list shows, nothing is filled.
  p = await open('?quick&page=https://example.org/');
  await p.fill('input.secret', PW); await p.click('button.lens.main'); await p.waitForSelector('.row', { timeout: 20000 }); await p.waitForTimeout(500);
  const none = await p.evaluate(() => ({ closed: __preview.closed, filled: __preview.filled }));
  console.log((!none.closed && none.filled === 0 ? 'ok   ' : 'FAIL ') + 'fill key on a site with nothing saved: shows the list');
  if (none.closed || none.filled) errors.push('fill key, nothing saved');
  await shot(p, '17-key-nothing');

  // The fill, on sample pages: [what it filled] must read as expected.
  const src = fs.readFileSync(path.join(__dirname, '../../src/lib/fill.js'), 'utf8').replace('export function', 'function');
  p = await b.newPage();
  let bad = 0;
  for (const [name, [html, want]] of Object.entries(FORMS)) {
    await p.route('https://site.test/' + name, (r) => r.fulfill({ contentType: 'text/html', body: '<!doctype html><body>' + html + '</body>' }));
    await p.goto('https://site.test/' + name);
    await p.evaluate(([s]) => { const f = eval('(' + s + ')'); return f('https://site.test', 'sam', 'pw123'); }, [src]);
    const got = await p.evaluate(() => [...document.querySelectorAll('input')].map((i) => i.name + '=' + i.value).join(' '));
    if (got !== want) bad++;
    console.log((got === want ? 'ok   ' : 'FAIL ') + 'fill ' + name + (got === want ? '' : '\n     got ' + got + '\n     want ' + want));
  }
  const moved = await p.evaluate(([s]) => { const f = eval('(' + s + ')'); return f('https://other.test', 'sam', 'pw').why; }, [src]);
  console.log((moved === 'moved' ? 'ok   ' : 'FAIL ') + 'fill refuses a page that moved on');
  // When nothing is typed, the reason names what's missing: [page, username, password, why].
  const WHYS = [['step1', '', 'pw', 'nouser'], ['step2', 'sam', '', 'nopassword'], ['simple', '', '', 'empty'],
    ['signup', 'sam', 'pw', 'newpassword'], ['twoforms', '', '', 'empty']];
  for (const [name, u, pw, want] of WHYS) {
    await p.goto('https://site.test/' + name);
    const got = await p.evaluate(([s, u, pw]) => { const f = eval('(' + s + ')'); return f('https://site.test', u, pw).why; }, [src, u, pw]);
    if (got !== want) bad++;
    console.log((got === want ? 'ok   ' : 'FAIL ') + 'nothing filled on ' + name + ' says ' + want + (got === want ? '' : ' (got ' + got + ')'));
  }
  console.log(errors.join('\n') || 'no page errors');
  console.log('Pictures in ' + OUT);
  await b.close();
  process.exit(bad || errors.length || moved !== 'moved' ? 1 : 0);
})();
