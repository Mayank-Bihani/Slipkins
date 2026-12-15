// Candidate level search: random boards, solved by BFS, filtered and pruned to the fewest pieces.
const E = require('./engine.js');
const tierArg = process.argv[2];
const seedArg = +(process.argv[3] || 1);
let seed = seedArg;
const rnd = () => { seed = (seed * 1103515245 + 12345) & 0x7fffffff; return seed / 0x7fffffff; };
const ri = (a, b) => a + Math.floor(rnd() * (b - a + 1));

// cr: creature colours, ne: nest colours
const T = {
  t2: { W: 5, H: 6, rocks: [3, 5], cr: [0], ne: [0], len: [3, 3] },
  t3: { W: 6, H: 7, rocks: [4, 7], cr: [0], ne: [0], len: [5, 6] },
  t4: { W: 6, H: 7, rocks: [2, 5], cr: [0, 0], ne: [0, 0], len: [4, 5] },
  t5: { W: 6, H: 7, rocks: [3, 6], cr: [0, 1], ne: [0, 1], len: [5, 6] },
  t6: { W: 6, H: 8, rocks: [4, 7], cr: [0, 1], ne: [0, 1], len: [7, 9] },
  t7: { W: 6, H: 7, rocks: [2, 5], holes: [2, 4], cr: [0], ne: [0], len: [4, 5] },
  t8: { W: 6, H: 7, rocks: [2, 5], holes: [1, 3], cr: [0, 1], ne: [0, 1], len: [6, 7] },
  t9: { W: 6, H: 8, rocks: [3, 6], holes: [3, 6], cr: [0, 1], ne: [0, 1], len: [8, 10] },
  t10: { W: 6, H: 7, rocks: [1, 4], moss: [1, 2], cr: [0], ne: [0], len: [4, 5] },
  t11: { W: 6, H: 8, rocks: [2, 5], moss: [1, 3], holes: [1, 3], cr: [0, 1], ne: [0, 1], len: [6, 8] },
  t12: { W: 7, H: 8, rocks: [3, 6], moss: [2, 3], holes: [2, 4], cr: [0, 1], ne: [0, 1], len: [9, 11] },
  t13: { W: 6, H: 7, rocks: [2, 5], dye: [1, 1], dyeC: [1], cr: [0], ne: [1], len: [4, 5] },
  t14: { W: 6, H: 8, rocks: [3, 6], dye: [2, 2], dyeC: [0, 1], cr: [1, 0], ne: [0, 1], len: [6, 8] },
  t15: { W: 7, H: 8, rocks: [3, 6], holes: [1, 3], moss: [1, 2], dye: [1, 2], dyeC: [2, 0], cr: [0, 1], ne: [2, 1], len: [8, 10] },
  t16: { W: 6, H: 8, rocks: [3, 6], cr: [0, 1, 2], ne: [0, 1, 2], len: [7, 9] },
  t17: { W: 6, H: 8, rocks: [3, 6], holes: [1, 3], moss: [1, 2], cr: [0, 1, 2], ne: [0, 1, 2], len: [8, 12] },
  t18: { W: 6, H: 8, rocks: [3, 6], holes: [1, 3], moss: [1, 2], dye: [1, 1], dyeC: [1], cr: [0, 0, 2], ne: [0, 1, 2], len: [9, 14] },
  t18b: { W: 6, H: 8, rocks: [3, 6], holes: [1, 2], moss: [0, 1], dye: [1, 1], dyeC: [2], cr: [0, 1, 1], ne: [0, 1, 2], len: [9, 14] },
};

function make(t) {
  const g = Array.from({ length: t.H }, () => Array(t.W).fill('.'));
  const free = [];
  for (let y = 0; y < t.H; y++) for (let x = 0; x < t.W; x++) free.push([x, y]);
  const take = () => free.splice(ri(0, free.length - 1), 1)[0];
  const put = (ch, n) => { for (let i = 0; i < n; i++) { const [x, y] = take(); g[y][x] = ch; } };
  put('#', ri(...t.rocks));
  if (t.holes) put('o', ri(...t.holes));
  if (t.moss) put('m', ri(...t.moss));
  if (t.dye) { const n = ri(...t.dye); for (let i = 0; i < n; i++) { const [x, y] = take(); g[y][x] = 'XYZ'[t.dyeC[i % t.dyeC.length]]; } }
  t.ne.forEach(c => { const [x, y] = take(); g[y][x] = '123'[c]; });
  const cr = t.cr.map(c => { const [x, y] = take(); return [x, y, c]; });
  return { g: g.map(r => r.join('')), cr };
}

const metric = (L) => { const s = E.solve(L.g, L.cr); return s; };
function setTile(g, x, y, ch) { const r = g[y].split(''); r[x] = ch; return g.map((row, i) => i === y ? r.join('') : row); }

function has(L, t) { const j = L.g.join(''); return (!t.holes || j.includes('o')) && (!t.moss || j.includes('m')) && (!t.dye || /[XYZ]/.test(j)); }
function prune(L, base, t) {
  // remove pieces that change neither the shortest length nor make it much easier
  let cur = L, changed = true;
  while (changed) {
    changed = false;
    for (let y = 0; y < cur.g.length && !changed; y++) for (let x = 0; x < cur.g[0].length && !changed; x++) {
      const ch = cur.g[y][x]; if (!'#om'.includes(ch)) continue;
      const g2 = setTile(cur.g, x, y, '.'); const s = E.solve(g2, cur.cr);
      const C = { g: g2, cr: cur.cr };
      if (s.len === base.len && s.dead / s.states >= base.dead / base.states * 0.9 && has(C, t) && needs(C, s)) { cur = C; changed = true; }
    }
  }
  return cur;
}

function needs(L, s) {
  const j = L.g.join('');
  for (const ch of ['m', 'X', 'Y', 'Z']) {
    if (!j.includes(ch)) continue;
    const s2 = E.solve(L.g.map(r => r.split(ch).join('.')), L.cr);
    if (s2.len !== -1 && s2.len <= s.len) return false;
  }
  if (j.includes('o')) {
    // a hole must be a live threat somewhere on the best route
    let cr = L.cr, threats = 0;
    for (const d of s.sol + '-') {
      for (const e of 'UDLR') { const r = E.slide(L.g, cr, e); if (r.fell.length) threats++; }
      if (d !== '-') cr = E.slide(L.g, cr, d).cr;
    }
    if (threats < 2) return false;
  }
  return true;
}

const t = T[tierArg]; const found = [];
for (let it = 0; it < (+process.argv[4]||6000) && found.length < 12; it++) {
  const L = make(t);
  // nothing starts on a nest
  if (L.cr.some(([x, y]) => '123'.includes(L.g[y][x]))) continue;
  const s = metric(L);
  if (s.len < t.len[0] || s.len > t.len[1]) continue;
  if (!has(L, t) || !needs(L, s)) continue;
  const P = prune(L, s, t); const sp = metric(P);
  if (sp.len < t.len[0] || !needs(P, sp) || !has(P, t)) continue;
  const kk = JSON.stringify(P); if (found.some(f => JSON.stringify(f.L) === kk)) continue;
  const score = sp.len + 8 * sp.dead / sp.states;
  found.push({ L: P, s: sp, score });
}
found.sort((a, b) => b.score - a.score);
for (const f of found.slice(0, 4)) {
  console.log(JSON.stringify({ g: f.L.g, cr: f.L.cr }), 'len', f.s.len, f.s.sol, 'states', f.s.states, 'dead', f.s.dead, 'score', f.score.toFixed(2));
  console.log(f.L.g.map((r, y) => r.split('').map((c, x) => { const k = f.L.cr.find(o => o[0] === x && o[1] === y); return k ? 'abc'[k[2]] : c; }).join(' ')).join('\n'));
}
