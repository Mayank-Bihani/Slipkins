// Slipkins core rules: pure functions shared by the game page and the solver.
// Tiles: '#' rock, '.' ice, 'o' hole (fall = fail), 'm' snowdrift (stops a slider),
// '1','2','3' nests for colour 0,1,2, 'X','Y','Z' berry dye that recolours to 0,1,2.
var DIRS = { U: [0, -1], D: [0, 1], L: [-1, 0], R: [1, 0] };
var NEST = '123', DYE = 'XYZ';

function slide(g, cr, d) {
  var W = g[0].length, H = g.length, dx = DIRS[d][0], dy = DIRS[d][1];
  var order = cr.map(function (_, i) { return i; }).sort(function (a, b) {
    return (cr[b][0] * dx + cr[b][1] * dy) - (cr[a][0] * dx + cr[a][1] * dy);
  });
  var occ = {}, out = cr.map(function (o) { return o.slice(); }), paths = [], fell = [], moved = false;
  for (var k = 0; k < order.length; k++) {
    var i = order[k], x = out[i][0], y = out[i][1], c = out[i][2];
    var p = [[x, y, c]], f = false;
    while (true) {
      var nx = x + dx, ny = y + dy;
      if (nx < 0 || ny < 0 || nx >= W || ny >= H) break;
      var t = g[ny][nx];
      if (t === '#' || occ[nx + ',' + ny]) break;
      x = nx; y = ny;
      if (t === 'o') { f = true; p.push([x, y, c]); break; }
      var di = DYE.indexOf(t); if (di >= 0) c = di;
      p.push([x, y, c]);
      if (t === 'm') break;
    }
    if (p.length > 1) moved = true;
    out[i] = [x, y, c];
    paths[i] = p;
    if (f) fell.push(i); else occ[x + ',' + y] = 1;
  }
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

if (typeof module !== 'undefined') module.exports = { slide: slide, won: won, solve: solve, DIRS: DIRS };
