// Slipkins core rules: pure functions shared by the game page and the solver.
// Tiles: '#' rock, '.' ice, 'o' hole (fall = fail), 'm' snowdrift (stops a slider),
// '1','2','3' nests for colour 0,1,2, 'X','Y','Z' berry dye that recolours to 0,1,2.
// Added in v3.9: '^' 'v' '<' '>' ice arrows (turn a slider), 'p' portal pair (jump to the twin
// when it is free), 'c' cracked ice (breaks into a hole once a slider leaves it), 'b' button and
// 'g' gate (the gate is open while anything stands on a button), and push blocks.
// Entries in cr are [x, y, c]: c 0-2 is a Slipkin, 9 a push block, 8 a broken crack (a hole now),
// 7 a hole filled by a block (plain ice now). Only Slipkins slide on a swipe.
var DIRS = { U: [0, -1], D: [0, 1], L: [-1, 0], R: [1, 0] };
var NEST = '123', DYE = 'XYZ', TURN = { '^': [0, -1], 'v': [0, 1], '<': [-1, 0], '>': [1, 0] };

function hasMark(cr, x, y, c) {
  for (var j = 0; j < cr.length; j++) if (cr[j][2] === c && cr[j][0] === x && cr[j][1] === y) return true;
  return false;
}
// What a tile behaves as right now, given broken cracks, filled holes and the gate state.
function tileAt(g, cr, x, y, open) {
  var t = g[y][x];
  if (t === 'o') return hasMark(cr, x, y, 7) ? '.' : 'o';
  if (t === 'c') return hasMark(cr, x, y, 8) ? (hasMark(cr, x, y, 7) ? '.' : 'o') : 'c';
  if (t === 'g') return open ? '.' : '#';
  return t;
}
function gateOpen(g, cr) {
  for (var j = 0; j < cr.length; j++) { var o = cr[j]; if ((o[2] <= 2 || o[2] === 9) && g[o[1]][o[0]] === 'b') return true; }
  return false;
}

function slide(g, cr, d) {
  var W = g[0].length, H = g.length, dx0 = DIRS[d][0], dy0 = DIRS[d][1];
  var out = cr.map(function (o) { return o.slice(); }), n = out.length;
  var order = [];
  for (var i0 = 0; i0 < n; i0++) if (out[i0][2] <= 2) order.push(i0);
  order.sort(function (a, b) { return (cr[b][0] * dx0 + cr[b][1] * dy0) - (cr[a][0] * dx0 + cr[a][1] * dy0); });
  var cell = {};
  for (var j = 0; j < n; j++) if (out[j][2] <= 2 || out[j][2] === 9) cell[out[j][0] + ',' + out[j][1]] = j;
  var open = gateOpen(g, cr), portals = [];
  for (var py = 0; py < H; py++) for (var px = 0; px < W; px++) if (g[py][px] === 'p') portals.push([px, py]);
  var paths = [], fell = [], moved = false, loop = false, cap = 4 * W * H + 8, pushed = {};

  function run(i, dx, dy, block, delay) {
    var x = out[i][0], y = out[i][1], c = out[i][2], p = [], k, steps = 0, f = false, hit = null;
    for (k = 0; k <= delay; k++) p.push([x, y, c]);
    delete cell[x + ',' + y];
    while (true) {
      if (++steps > cap) { loop = true; break; }
      var nx = x + dx, ny = y + dy;
      if (nx < 0 || ny < 0 || nx >= W || ny >= H) break;
      var t = tileAt(g, out, nx, ny, open);
      if (t === '#') break;
      var o = cell[nx + ',' + ny];
      if (o != null) { if (!block && out[o][2] === 9 && !pushed[o]) hit = o; break; }
      if (tileAt(g, out, x, y, open) === 'c') out.push([x, y, 8]);
      x = nx; y = ny;
      if (t === 'o') {
        if (block) { c = 7; } else f = true;
        p.push([x, y, block ? 9 : c]); break;
      }
      var di = DYE.indexOf(t); if (di >= 0 && !block) c = di;
      p.push([x, y, c]);
      if (t === 'm') break;
      if (TURN[t]) { dx = TURN[t][0]; dy = TURN[t][1]; }
      else if (t === 'p' && portals.length === 2) {
        var tw = portals[0][0] === x && portals[0][1] === y ? portals[1] : portals[0];
        if (cell[tw[0] + ',' + tw[1]] == null) { x = tw[0]; y = tw[1]; p.push([x, y, c, 1]); }
      }
    }
    if (block && p.length === delay + 1) p = [p[0]];
    out[i] = [x, y, c];
    paths[i] = p;
    if (p.length > delay + 1) moved = true;
    if (f) fell.push(i); else if (c !== 7) cell[x + ',' + y] = i;
    if (hit != null && !loop) { pushed[hit] = 1; run(hit, dx, dy, true, p.length - 1); }
  }
  for (var k2 = 0; k2 < order.length && !loop; k2++) run(order[k2], dx0, dy0, false, 0);
  if (loop) return { cr: cr.map(function (o) { return o.slice(); }), paths: cr.map(function (o) { return [o.slice()]; }), fell: [], moved: false, loop: true };
  for (var m = 0; m < out.length; m++) if (!paths[m]) paths[m] = [out[m].slice()];
  return { cr: out, paths: paths, fell: fell, moved: moved };
}

function won(g, cr) {
  var need = 0, ok = 0;
  for (var y = 0; y < g.length; y++) for (var x = 0; x < g[0].length; x++) {
    var n = NEST.indexOf(g[y][x]); if (n < 0) continue; need++;
    for (var i = 0; i < cr.length; i++) if (cr[i][0] === x && cr[i][1] === y && cr[i][2] === n) { ok++; break; }
  }
  return need > 0 && ok === need;
}

function key(cr) { return cr.map(function (o) { return o.join(':'); }).sort().join('|'); }

// Breadth-first search for the shortest solution. Returns {len, sol, states, dead}.
function solve(g, cr0, cap) {
  cap = cap || 400000;
  var start = key(cr0), seen = {}, q = [cr0], prev = {}, depth = {}, adj = {};
  seen[start] = 1; depth[start] = 0;
  var head = 0, goal = null, n = 1, winners = [];
  while (head < q.length && n < cap) {
    var cr = q[head++], ks = key(cr);
    if (won(g, cr)) { winners.push(ks); if (!goal) goal = ks; continue; }
    adj[ks] = [];
    for (var d in DIRS) {
      var r = slide(g, cr, d);
      if (!r.moved || r.fell.length) continue;
      var kn = key(r.cr); adj[ks].push(kn);
      if (seen[kn]) continue;
      seen[kn] = 1; depth[kn] = depth[ks] + 1; prev[kn] = [ks, d]; q.push(r.cr); n++;
    }
  }
  if (!goal) return { len: -1, states: n };
  var sol = [], k2 = goal; while (prev[k2]) { sol.unshift(prev[k2][1]); k2 = prev[k2][0]; }
  // dead states: reachable states that cannot reach any win (reverse BFS)
  var radj = {}; for (var a in adj) adj[a].forEach(function (b) { (radj[b] = radj[b] || []).push(a); });
  var good = {}, st = winners.slice(); winners.forEach(function (w) { good[w] = 1; });
  while (st.length) { var w = st.pop(); (radj[w] || []).forEach(function (a) { if (!good[a]) { good[a] = 1; st.push(a); } }); }
  var dead = 0; for (var s in seen) if (!good[s]) dead++;
  return { len: sol.length, sol: sol.join(''), states: n, dead: dead };
}

if (typeof module !== 'undefined') module.exports = { slide: slide, won: won, solve: solve, key: key, tileAt: tileAt, gateOpen: gateOpen, DIRS: DIRS };
