// Build the game (web/build.js) and copy an offline copy into the Android app's assets.
// The web build loads fonts from Google Fonts; the Android copy uses the bundled fonts in web/fonts.
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');
const root = path.join(__dirname, '..');
const web = path.join(root, 'web');
const out = path.join(root, 'android', 'app', 'src', 'main', 'assets', 'www');

execFileSync(process.execPath, [path.join(web, 'build.js')], { stdio: 'inherit' });
let html = fs.readFileSync(path.join(web, 'slipkins.html'), 'utf8');
const fontLinks = /<link rel="preconnect" href="https:\/\/fonts\.googleapis\.com">\s*<link rel="preconnect" href="https:\/\/fonts\.gstatic\.com" crossorigin>\s*<link href="https:\/\/fonts\.googleapis\.com[^"]*" rel="stylesheet">/;
if (!fontLinks.test(html)) { console.error('Google Fonts links not found in slipkins.html'); process.exit(1); }
html = html.replace(fontLinks, '<link rel="stylesheet" href="fonts/fonts.css">');
const remote = html.match(/https?:\/\/[^"'\s)]+/g) || [];
const bad = remote.filter(u => !/w3\.org/.test(u));
if (bad.length) { console.error('Remote URLs left in the Android copy:', bad); process.exit(1); }

fs.rmSync(out, { recursive: true, force: true });
fs.mkdirSync(path.join(out, 'fonts'), { recursive: true });
fs.writeFileSync(path.join(out, 'index.html'), html);
for (const f of fs.readdirSync(path.join(web, 'fonts'))) fs.copyFileSync(path.join(web, 'fonts', f), path.join(out, 'fonts', f));
console.log('Android assets written to', path.relative(root, out));
