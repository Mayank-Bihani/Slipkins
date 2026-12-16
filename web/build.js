// Solve every level, fill in par and demo direction, and write slipkins.html.
const fs = require('fs');
const E = require('./engine.js');
const LV = require('./levels.js');
let ok = true;
const ids = new Set();
const out = LV.map((L, i) => {
  const W = L.g[0].length;
  if (!L.g.every(r => r.length === W)) { console.log('ragged', i); ok = false; }
  if (!L.id || ids.has(L.id)) { console.log('missing or repeated id', i); ok = false; }
  ids.add(L.id);
  if (!(Number.isInteger(L.w) && L.w >= 0 && L.w <= 11)) { console.log('bad world', i); ok = false; }
  const s = E.solve(L.g, L.cr);
  console.log(String(i + 1).padStart(2), L.n.padEnd(16), 'w' + (L.w + 1), 'len', s.len, s.sol, 'states', s.states, 'dead', s.dead);
  if (s.len < 1) { ok = false; console.log('  UNSOLVABLE'); }
  // replay the solution through the same slide() the page uses
  let cr = L.cr; for (const d of s.sol) { const r = E.slide(L.g, cr, d); if (r.fell.length) ok = false; cr = r.cr; }
  if (!E.won(L.g, cr)) { ok = false; console.log('  replay failed'); }
  const o = { id: L.id, w: L.w, n: L.n, tip: L.tip, g: L.g, cr: L.cr, par: s.len };
  if (L.demo) o.demo = s.sol[0];
  if (L.hard) o.hard = true;
  return o;
});
if (!ok) { console.log('BUILD FAILED'); process.exit(1); }
const eng = fs.readFileSync(__dirname + '/engine.js', 'utf8').replace(/if \(typeof module[\s\S]*$/, '');
let html = fs.readFileSync(__dirname + '/page.html', 'utf8');
html = html.replace('/*ENGINE*/', () => eng).replace('/*LEVELS*/', () => JSON.stringify(out));
fs.writeFileSync(__dirname + '/slipkins.html', html);
console.log('wrote slipkins.html', html.length, 'bytes,', out.length, 'levels');
